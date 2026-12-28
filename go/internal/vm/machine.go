package vm

import (
	"bufio"
	"context"
	"errors"
	"fmt"
	"io"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/adrianliechti/roomette"
	"github.com/adrianliechti/roomette/virtiofs"
	"github.com/adrianliechti/roomette/vsock"

	"railyard-mobile/internal/guest"
)

// State is where a kernel is in its life.
type State string

const (
	Stopped  State = "stopped"
	Booting  State = "booting"
	Running  State = "running"
	Stopping State = "stopping"
	Failed   State = "failed"
	Broken   State = "broken" // for good: its settings cannot be read
)

// Active says whether a guest exists: its disk is in use.
func (s State) Active() bool { return s == Booting || s == Running || s == Stopping }

// machine is one kernel, running or not.
type machine struct {
	id      string // never changes
	console *Console

	mu     sync.Mutex
	spec   Spec
	state  State
	reason string // why it failed, or a note about how it stopped
	memory *Memory
	rows   int
	cols   int
	run    *run // while state is Active
	// sockets are the running guest's, or nil.
	sockets *vsock.Device
	relay   *relay // whose display to show
	// busy keeps a kernel from starting while its files are copied or removed.
	busy bool
}

// run is one start of a machine, with the restarts that the guest asks for.
type run struct {
	cancel context.CancelFunc
	stop   chan struct{} // closed to ask for a clean shutdown
	once   sync.Once
	resize chan struct{} // has an item when the console's size changed
	done   chan struct{} // closed when the guest is gone and its files are closed
	killed bool          // guarded by machine.mu
	forced bool          // guarded by machine.mu: it did not shut down in time
	// noSpace is guarded by machine.mu: it is shut down as the storage is almost full.
	noSpace bool
}

func (r *run) askStop() { r.once.Do(func() { close(r.stop) }) }

func (r *run) stopping() bool {
	select {
	case <-r.stop:
		return true
	default:
		return false
	}
}

// loop boots the guest, again for each restart, until it ends.
func (m *Manager) loop(ctx context.Context, vm *machine, r *run, spec Spec) {
	var err error
	for {
		err = m.boot(ctx, vm, r, spec)
		var exit *roomette.ExitError
		restart := errors.As(err, &exit) && exit.Code == roomette.ExitRestart
		if !restart || r.stopping() || ctx.Err() != nil {
			if restart {
				err = nil // it was going down anyway
			}
			break
		}
		vm.mu.Lock()
		vm.state, vm.memory = Booting, nil
		vm.mu.Unlock()
		m.changed()
	}
	r.cancel()

	vm.mu.Lock()
	vm.state, vm.reason, vm.memory, vm.run = Stopped, "", nil, nil
	switch {
	case r.killed:
	case r.noSpace:
		vm.reason = "This device's storage is almost full, so the kernel was shut down to protect its disk."
	case r.forced:
		vm.reason = fmt.Sprintf("It did not shut down within %v, so it was powered off.", m.stopTimeout)
	case err != nil:
		vm.state, vm.reason = Failed, explain(err)
	}
	vm.mu.Unlock()
	close(r.done)
	m.changed()
}

func explain(err error) string {
	var exit *roomette.ExitError
	if errors.As(err, &exit) {
		switch exit.Code {
		case roomette.ExitHalt:
			return "The guest halted. The console may say why."
		case roomette.ExitPanic:
			return "The kernel panicked. The console says why."
		}
	}
	return err.Error()
}

// boot runs the guest once. All that it opens is closed when it returns.
func (m *Manager) boot(ctx context.Context, vm *machine, r *run, spec Spec) (err error) {
	ctx, cancel := context.WithCancel(ctx)
	var helpers sync.WaitGroup
	var closers []func()
	defer func() {
		cancel()
		for i := len(closers) - 1; i >= 0; i-- {
			closers[i]()
		}
		helpers.Wait()
	}()
	closing := func(f func()) { closers = append(closers, f) }

	closing(vm.console.reset)

	config := roomette.Config{
		Kernel:  roomette.Bundle,
		Console: vm.console,
		Memory:  int64(spec.MemoryMiB) << 20,
		CPUs:    spec.CPUs,
	}

	if spec.Guest == Debian {
		image, err := m.images.open()
		if err != nil {
			return err
		}
		closing(func() { image.Close() })
		config.Disks = append(config.Disks, image.disk())
	}
	disk, err := os.OpenFile(m.store.disk(spec.ID), os.O_RDWR, 0)
	if err != nil {
		return err
	}
	closing(func() { disk.Close() })
	st, err := disk.Stat()
	if err != nil {
		return err
	}
	config.Disks = append(config.Disks, roomette.Disk{File: disk, Size: st.Size()})

	var mounts []guest.Mount
	for i, share := range spec.Shares {
		files, closer, err := m.openShare(share.Host)
		if err != nil {
			return fmt.Errorf("share %s: %w", share.Host, err)
		}
		if closer != nil {
			closing(func() { closer.Close() })
		}
		if !share.Writable {
			files = virtiofs.ReadOnlyFS(files)
		}
		tag := fmt.Sprintf("share%d", i)
		config.Shares = append(config.Shares, roomette.Share{Tag: tag, FS: files, Timeout: time.Second})
		mounts = append(mounts, guest.Mount{Tag: tag, Dir: share.Guest, Writable: share.Writable})
	}
	if spec.Guest == Debian {
		config.InitFiles = guest.Debian(spec.Name, spec.User, mounts, spec.Scripts)
	} else {
		config.InitFiles = guest.BusyBox(spec.Name, mounts, spec.Scripts)
	}

	if spec.Network != NetworkOff {
		network, leave, err := m.lans.join(spec.Network, spec.Name)
		if err != nil {
			return err
		}
		closing(leave)
		for _, p := range spec.Ports {
			address := "127.0.0.1"
			if p.LAN {
				address = "0.0.0.0"
			}
			if err := network.Publish(p.Proto, fmt.Sprintf("%s:%d", address, p.Host), p.Guest); err != nil {
				return fmt.Errorf("port %d on this computer is not available: %w", p.Host, err)
			}
		}
		config.Network, config.Loopback = network, spec.Localhost
		// A company's proxy may sign TLS with an authority of its own.
		config.Certificates, _ = roomette.HostCertificates()
	}

	sockets := vsock.New()
	closing(func() { sockets.Close() })
	config.Sockets = sockets
	ready, err := sockets.Listen(guest.ReadyPort)
	if err != nil {
		return err
	}
	helpers.Go(func() { m.attend(ctx, vm, r, ready, sockets) })
	helpers.Go(func() { m.watchSpace(ctx, vm, r) })
	show, err := sockets.Listen(guest.ShowPort)
	if err != nil {
		return err
	}
	helpers.Go(func() { m.awaitRequests(ctx, vm, sockets) })
	vm.setSockets(sockets)
	helpers.Go(func() { m.awaitShow(vm, show) })
	closing(func() { vm.setSockets(nil) })

	keys := vm.console.attach()
	closing(func() { vm.console.detach(keys) })
	config.ConsoleInput = keys

	return roomette.Run(ctx, config)
}

func (m *Manager) openShare(host string) (virtiofs.FS, io.Closer, error) {
	m.mu.Lock()
	opener := m.shareOpener
	m.mu.Unlock()
	if opener != nil && strings.HasPrefix(host, "content://") {
		return opener(host)
	}
	dir, err := virtiofs.NewDir(host)
	if err != nil {
		return nil, nil, err
	}
	// What the guest's root makes belongs to the user here.
	dir.Owner = virtiofs.Owner{}
	return dir, dir, nil
}

// attend waits for the guest to be up, then sets its console's size, reads
// its memory statistics, and tells it when to shut down.
func (m *Manager) attend(ctx context.Context, vm *machine, r *run, ready *vsock.Listener, sockets *vsock.Device) {
	unblock := context.AfterFunc(ctx, func() { ready.Close() })
	defer unblock()
	up, err := ready.Accept()
	if err != nil {
		return // the guest ended before it was up
	}
	defer up.Close()

	vm.mu.Lock()
	if vm.state == Booting {
		vm.state = Running
	}
	vm.mu.Unlock()
	m.changed()

	m.sendSize(ctx, vm, sockets)
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		m.readMemory(ctx, vm, sockets)
		select {
		case <-ctx.Done():
			return
		case <-r.stop:
			return // closing the stream has the guest power off
		case <-r.resize:
			m.sendSize(ctx, vm, sockets)
		case <-tick.C:
		}
	}
}

// Memory is how a guest's kernel uses its memory, in bytes.
type Memory struct {
	Total     uint64 `json:"total"`
	Free      uint64 `json:"free"`
	Available uint64 `json:"available"`
	Cached    uint64 `json:"cached"`
}

// Used is what cannot be had without stopping a program.
func (m Memory) Used() uint64 { return m.Total - min(m.Total, m.Available) }

// readMemory asks the guest's agent. roomette.Monitor is meant for this, but
// in v0.2.8 it never answers: it misses the buffer that Linux gives the
// balloon device before the device starts.
func (m *Manager) readMemory(ctx context.Context, vm *machine, sockets *vsock.Device) {
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	conn, err := sockets.Dial(ctx, guest.MemoryPort)
	if err != nil {
		return
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(2 * time.Second))
	memory, err := parseMeminfo(io.LimitReader(conn, 64<<10))
	if err != nil {
		return // the last ones stay
	}
	vm.mu.Lock()
	vm.memory = &memory
	vm.mu.Unlock()
	m.changed()
}

func parseMeminfo(r io.Reader) (Memory, error) {
	var m Memory
	lines := bufio.NewScanner(r)
	for lines.Scan() {
		name, value, _ := strings.Cut(lines.Text(), ":")
		field := map[string]*uint64{"MemTotal": &m.Total, "MemFree": &m.Free, "MemAvailable": &m.Available, "Cached": &m.Cached}[name]
		if field == nil {
			continue
		}
		kib, err := strconv.ParseUint(strings.TrimSuffix(strings.TrimSpace(value), " kB"), 10, 54)
		if err != nil {
			return Memory{}, err
		}
		*field = kib << 10
	}
	if err := lines.Err(); err != nil {
		return Memory{}, err
	}
	if m.Total == 0 {
		return Memory{}, errors.New("no MemTotal")
	}
	return m, nil
}

func (m *Manager) sendSize(ctx context.Context, vm *machine, sockets *vsock.Device) {
	vm.mu.Lock()
	rows, cols := vm.rows, vm.cols
	vm.mu.Unlock()
	if rows == 0 || cols == 0 {
		return
	}
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	conn, err := sockets.Dial(ctx, guest.ResizePort)
	if err != nil {
		return // the console keeps the size it had
	}
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(2 * time.Second))
	fmt.Fprintf(conn, "%d %d\n", rows, cols)
	conn.CloseWrite()
	// Wait for the script to end, so that two sizes cannot overtake each other.
	conn.Read(make([]byte, 1))
}
