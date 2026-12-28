package vm

import (
	"context"
	"errors"
	"fmt"
	"io"
	"slices"
	"sync"
	"time"

	"github.com/adrianliechti/roomette/virtiofs"
)

// Info is a kernel as it is now.
type Info struct {
	Spec      `json:"spec"`
	State     State   `json:"state"`
	Reason    string  `json:"reason"`
	Memory    *Memory `json:"memory"`     // nil until a running guest reported it
	DiskBytes int64   `json:"disk_bytes"` // the space that its disk takes
}

// ShareOpener opens a shared folder (e.g. an Android SAF content:// tree URI)
// as a virtiofs.FS. The returned closer, if non-nil, is closed when the guest stops.
type ShareOpener func(host string) (virtiofs.FS, io.Closer, error)

// Manager has all the kernels of a data directory.
type Manager struct {
	store       *store
	images      *images
	lans        lans
	onChange    func()
	shareOpener ShareOpener
	onShow      func(id string)
	onRequest   func(id string, isLink bool, text string)
	// stopTimeout is how long a guest has to shut down before its power goes.
	stopTimeout time.Duration
	free        func() int64 // bytes of storage

	mu     sync.Mutex
	vms    []*machine // oldest first
	closed bool
}

// SetShareOpener sets a custom opener for shared folders (used on Android for SAF tree URIs).
func (m *Manager) SetShareOpener(opener ShareOpener) {
	m.mu.Lock()
	m.shareOpener = opener
	m.mu.Unlock()
}

// Errors that a caller may want to tell apart.
var (
	ErrNotFound   = errors.New("no such kernel")
	ErrActive     = errors.New("stop the kernel first")
	ErrBusy       = errors.New("the kernel's disk is being copied or removed")
	ErrClosed     = errors.New("railyard is closing")
	ErrNeedsImage = errors.New("the Debian image has not been downloaded")
	ErrBroken     = errors.New("the kernel's settings are damaged, so it can only be deleted")
)

// Open reads the kernels in dir. onChange, if not nil, is called from any
// goroutine after something about a kernel changed; it must not block.
func Open(dir string, onChange func()) (*Manager, error) {
	s, err := openStore(dir)
	if err != nil {
		return nil, err
	}
	specs, bad, err := s.load()
	if err != nil {
		s.close()
		return nil, err
	}
	m := &Manager{
		store: s, images: newImages(dir), onChange: onChange, stopTimeout: 15 * time.Second,
		free: func() int64 { return freeSpace(dir) },
	}
	for _, spec := range specs {
		vm := newMachine(spec)
		if err := spec.Validate(); err != nil {
			vm.reason = "Correct its settings to start it: " + err.Error()
		}
		m.vms = append(m.vms, vm)
	}
	for _, b := range bad {
		spec := Defaults(BusyBox) // for want of its own
		spec.ID, spec.Name = b.id, "damaged-"+b.id[:8]
		vm := newMachine(spec)
		vm.state, vm.reason = Broken, "Its settings cannot be read: "+b.err.Error()
		m.vms = append(m.vms, vm)
	}
	return m, nil
}

func newMachine(spec Spec) *machine {
	return &machine{id: spec.ID, spec: spec, state: Stopped, console: newConsole()}
}

func (m *Manager) changed() {
	if m.onChange != nil {
		m.onChange()
	}
}

func (m *Manager) find(id string) (*machine, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.closed {
		return nil, ErrClosed
	}
	for _, vm := range m.vms {
		if vm.id == id {
			return vm, nil
		}
	}
	return nil, ErrNotFound
}

// findReadable is find for all that needs the kernel's settings.
func (m *Manager) findReadable(id string) (*machine, error) {
	vm, err := m.find(id)
	if err == nil && vm.info().State == Broken {
		return nil, ErrBroken
	}
	return vm, err
}

func (vm *machine) info() Info {
	vm.mu.Lock()
	defer vm.mu.Unlock()
	return Info{Spec: vm.spec, State: vm.state, Reason: vm.reason, Memory: vm.memory}
}

// List is every kernel, oldest first.
func (m *Manager) List() []Info {
	m.mu.Lock()
	vms := slices.Clone(m.vms)
	m.mu.Unlock()
	out := make([]Info, len(vms))
	for i, vm := range vms {
		out[i] = vm.info()
		out[i].DiskBytes = diskUsage(m.store.disk(out[i].ID))
	}
	return out
}

// Get is one kernel.
func (m *Manager) Get(id string) (Info, error) {
	vm, err := m.find(id)
	if err != nil {
		return Info{}, err
	}
	info := vm.info()
	info.DiskBytes = diskUsage(m.store.disk(id))
	return info, nil
}

// Console is the kernel's console, or nil if there is no such kernel.
func (m *Manager) Console(id string) *Console {
	vm, err := m.find(id)
	if err != nil {
		return nil
	}
	return vm.console
}

// add puts a new kernel in the list, with the disk that fill writes.
func (m *Manager) add(spec Spec, fill func(disk string) error) (Info, error) {
	spec.ID, spec.Created = newID(), time.Now().UTC()
	if err := spec.Validate(); err != nil {
		return Info{}, err
	}
	if err := m.needSpace(); err != nil {
		return Info{}, err
	}
	vm := newMachine(spec)
	vm.busy = true
	m.mu.Lock()
	err := m.nameFree(spec)
	if err == nil && m.closed {
		err = ErrClosed
	}
	if err == nil {
		m.vms = append(m.vms, vm) // which takes the name
	}
	m.mu.Unlock()
	if err != nil {
		return Info{}, err
	}
	if err := m.store.create(spec, fill); err != nil {
		m.drop(vm)
		return Info{}, err
	}
	vm.setBusy(false)
	m.changed()
	return m.Get(spec.ID)
}

func (m *Manager) drop(vm *machine) {
	m.mu.Lock()
	m.vms = slices.DeleteFunc(m.vms, func(o *machine) bool { return o == vm })
	m.mu.Unlock()
	m.changed()
}

// nameFree: a name is a host name on the kernels' network. The caller holds mu.
func (m *Manager) nameFree(spec Spec) error {
	for _, vm := range m.vms {
		vm.mu.Lock()
		taken := vm.id != spec.ID && vm.spec.Name == spec.Name
		vm.mu.Unlock()
		if taken {
			return &Problem{"name", fmt.Sprintf("there is a kernel named %q already", spec.Name)}
		}
	}
	return nil
}

func (vm *machine) setBusy(busy bool) {
	vm.mu.Lock()
	vm.busy = busy
	vm.mu.Unlock()
}

// claim takes a stopped kernel's files, until setBusy(false).
func (vm *machine) claim() (Spec, error) {
	vm.mu.Lock()
	defer vm.mu.Unlock()
	switch {
	case vm.busy:
		return Spec{}, ErrBusy
	case vm.state.Active():
		return Spec{}, ErrActive
	}
	vm.busy = true
	return vm.spec, nil
}

// Create makes a kernel. The spec's ID, Image and Created are set here.
func (m *Manager) Create(spec Spec) (Info, error) {
	if spec.Image = ""; spec.Guest == Debian {
		spec.Image = imageSum
	}
	return m.add(spec, func(disk string) error { return newDisk(disk, spec.DiskGiB) })
}

// Clone copies a stopped kernel with its disk. The copy publishes no ports,
// which the two could not both have.
func (m *Manager) Clone(id, name string) (Info, error) {
	vm, err := m.findReadable(id)
	if err != nil {
		return Info{}, err
	}
	spec, err := vm.claim()
	if err != nil {
		return Info{}, err
	}
	defer vm.setBusy(false)
	from := m.store.disk(id)
	spec.Name, spec.Ports, spec.Shares = name, nil, slices.Clone(spec.Shares)
	return m.add(spec, func(disk string) error { return cloneDisk(from, disk, m.needSpace) })
}

// freeName is the name itself if no kernel has it.
func (m *Manager) freeName(name string) string {
	m.mu.Lock()
	err := m.nameFree(Spec{Name: name})
	m.mu.Unlock()
	if err != nil {
		return m.CloneName(name)
	}
	return name
}

// CloneName suggests a free name for a copy.
func (m *Manager) CloneName(name string) string {
	m.mu.Lock()
	defer m.mu.Unlock()
	for i := 2; ; i++ {
		suffix := fmt.Sprintf("-%d", i)
		try := name[:min(len(name), 32-len(suffix))] + suffix
		if m.nameFree(Spec{Name: try}) == nil {
			return try
		}
	}
}

// Update changes a stopped kernel's settings. Its guest stays what it is, and
// its disk does not shrink.
func (m *Manager) Update(spec Spec) error {
	vm, err := m.findReadable(spec.ID)
	if err != nil {
		return err
	}
	old, err := vm.claim()
	if err != nil {
		return err
	}
	defer vm.setBusy(false)
	spec.Guest, spec.Image, spec.Created = old.Guest, old.Image, old.Created
	if err := spec.Validate(); err != nil {
		return err
	}
	if spec.DiskGiB < old.DiskGiB {
		return &Problem{"disk", fmt.Sprintf("the disk is %d GiB and cannot shrink", old.DiskGiB)}
	}
	// The name is checked and taken in one step.
	m.mu.Lock()
	err = m.nameFree(spec)
	if err == nil {
		vm.mu.Lock()
		vm.spec = spec
		vm.mu.Unlock()
	}
	m.mu.Unlock()
	if err != nil {
		return err
	}
	if spec.DiskGiB > old.DiskGiB {
		err = growDisk(m.store.disk(spec.ID), spec.DiskGiB)
	}
	if err == nil {
		err = m.store.save(spec)
	}
	vm.mu.Lock()
	if err != nil {
		vm.spec = old
	} else if old.Validate() != nil {
		vm.reason = "" // which was about that
	}
	vm.mu.Unlock()
	m.changed()
	return err
}

// Start boots a kernel and returns at once. What goes wrong later is in the
// kernel's Info.
func (m *Manager) Start(id string) error {
	vm, err := m.findReadable(id)
	if err != nil {
		return err
	}
	info := vm.info()
	if err := info.Validate(); err != nil {
		return err
	}
	if err := m.needSpace(); err != nil {
		return err
	}
	if info.Guest == Debian && !m.images.have() {
		return ErrNeedsImage
	}
	ctx, cancel := context.WithCancel(context.Background())
	r := &run{cancel: cancel, stop: make(chan struct{}), resize: make(chan struct{}, 1), done: make(chan struct{})}
	// Close waits for the kernels that it finds running, so one must not
	// start once it looked.
	m.mu.Lock()
	vm.mu.Lock()
	switch {
	case m.closed:
		err = ErrClosed
	case vm.busy:
		err = ErrBusy
	case vm.state.Active():
		err = errors.New("the kernel is running already")
	default:
		vm.state, vm.reason, vm.memory, vm.run = Booting, "", nil, r
	}
	spec := vm.spec
	vm.mu.Unlock()
	m.mu.Unlock()
	if err != nil {
		cancel()
		return err
	}
	m.changed()
	go m.loop(ctx, vm, r, spec)
	return nil
}

// Stop asks the guest to shut down and returns at once. A guest that has not
// after stopTimeout loses its power.
func (m *Manager) Stop(id string) error {
	vm, err := m.find(id)
	if err != nil {
		return err
	}
	if m.stop(vm) == nil {
		return ErrNotRunning
	}
	return nil
}

// stop returns the run that it stops, or nil.
func (m *Manager) stop(vm *machine) *run {
	vm.mu.Lock()
	r := vm.run
	first := r != nil && vm.state != Stopping
	if first {
		vm.state = Stopping
	}
	vm.mu.Unlock()
	if !first {
		return r
	}
	m.changed()
	r.askStop()
	go func() {
		timer := time.NewTimer(m.stopTimeout)
		defer timer.Stop()
		select {
		case <-r.done:
		case <-timer.C:
			vm.mu.Lock()
			r.forced = true
			vm.mu.Unlock()
			r.cancel()
		}
	}()
	return r
}

// Kill takes the guest's power away. What it had not written to its disk is
// lost.
func (m *Manager) Kill(id string) error {
	vm, err := m.find(id)
	if err != nil {
		return err
	}
	vm.mu.Lock()
	r := vm.run
	if r != nil {
		r.killed = true
		vm.state = Stopping
	}
	vm.mu.Unlock()
	if r == nil {
		return ErrNotRunning
	}
	m.changed()
	r.cancel()
	return nil
}

// Wait returns once the kernel is not running.
func (m *Manager) Wait(ctx context.Context, id string) error {
	vm, err := m.find(id)
	if err != nil {
		return err
	}
	vm.mu.Lock()
	r := vm.run
	vm.mu.Unlock()
	if r == nil {
		return nil
	}
	select {
	case <-r.done:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

// Delete stops the kernel, cleanly so that shared folders get what it had to
// write, and removes it with its disk.
func (m *Manager) Delete(id string) error {
	vm, err := m.find(id)
	if err != nil {
		return err
	}
	if r := m.stop(vm); r != nil {
		<-r.done
	}
	if _, err := vm.claim(); err != nil {
		return err
	}
	if err := m.store.remove(id); err != nil {
		vm.setBusy(false)
		return err
	}
	m.drop(vm)
	return nil
}

// Resize gives the kernel's console another size, now and when it next boots.
func (m *Manager) Resize(id string, cols, rows int) {
	vm, err := m.find(id)
	if err != nil || cols < 1 || rows < 1 {
		return
	}
	vm.mu.Lock()
	defer vm.mu.Unlock()
	if vm.cols == cols && vm.rows == rows {
		return
	}
	vm.cols, vm.rows = cols, rows
	if vm.run != nil {
		select {
		case vm.run.resize <- struct{}{}:
		default: // it is to look at the size anyway
		}
	}
}

// Close stops every kernel, all at once, and gives up the directory.
func (m *Manager) Close() error {
	m.mu.Lock()
	if m.closed {
		m.mu.Unlock()
		return nil
	}
	m.closed = true
	vms := slices.Clone(m.vms)
	m.mu.Unlock()
	var runs []*run
	for _, vm := range vms {
		if r := m.stop(vm); r != nil {
			runs = append(runs, r)
		}
	}
	for _, r := range runs {
		<-r.done
	}
	return m.store.close()
}
