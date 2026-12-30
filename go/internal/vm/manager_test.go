package vm

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// These tests boot real guests, each in a data directory of its own.

func open(t *testing.T, dir string) *Manager {
	t.Helper()
	m, err := Open(dir, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { m.Close() })
	return m
}

func create(t *testing.T, m *Manager, name string, change func(*Spec)) Info {
	t.Helper()
	spec := Defaults(BusyBox)
	spec.Name, spec.MemoryMiB, spec.Network = name, 128, NetworkOff
	if change != nil {
		change(&spec)
	}
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	return info
}

// patience is long, as the tests share few CPUs on GitHub.
const patience = time.Minute

func waitState(t *testing.T, m *Manager, id string, want State) Info {
	t.Helper()
	deadline := time.Now().Add(patience)
	for {
		info, err := m.Get(id)
		if err != nil {
			t.Fatal(err)
		}
		if info.State == want {
			return info
		}
		if time.Now().After(deadline) || (info.State == Failed && want != Failed) {
			t.Fatalf("%s is %s (%s), not %s; console:\n%s", info.Name, info.State, info.Reason, want, output(m, id))
		}
		time.Sleep(5 * time.Millisecond)
	}
}

func output(m *Manager, id string) string {
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	out, _, _ := m.Console(id).Next(ctx, 0)
	return string(out)
}

func start(t *testing.T, m *Manager, id string) {
	t.Helper()
	if err := m.Start(id); err != nil {
		t.Fatal(err)
	}
	waitState(t, m, id, Running)
}

func stop(t *testing.T, m *Manager, id string) Info {
	t.Helper()
	if err := m.Stop(id); err != nil {
		t.Fatal(err)
	}
	return waitState(t, m, id, Stopped)
}

// sh types a command at the console and returns its output and exit status.
func sh(t *testing.T, m *Manager, id, command string) (string, int) {
	t.Helper()
	return shFor(t, m, id, patience, command)
}

func shFor(t *testing.T, m *Manager, id string, limit time.Duration, command string) (string, int) {
	t.Helper()
	c := m.Console(id)
	from := c.End()
	// The quotes keep the echoed input from matching. Use a different end
	// marker for each command so output like "END OF FILE" is ordinary text.
	end := fmt.Sprintf("END-%d ", from)
	if err := c.Type("echo BE''GIN; " + command + "; echo " + end + "$?\r"); err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), limit)
	defer cancel()
	var all []byte
	for {
		out, next, err := c.Next(ctx, from)
		if err != nil {
			t.Fatalf("%q did not end; console:\n%s", command, all)
		}
		from, all = next, append(all, out...)
		_, rest, ok := strings.Cut(string(all), "BEGIN\r\n")
		if !ok {
			continue
		}
		i := strings.LastIndex(rest, end)
		if i < 0 {
			continue
		}
		line, _, complete := strings.Cut(rest[i+len(end):], "\r\n")
		if !complete {
			continue
		}
		status, err := strconv.Atoi(line)
		if err != nil {
			t.Fatalf("invalid exit status for %q: %q", command, line)
		}
		return strings.TrimSpace(strings.ReplaceAll(rest[:i], "\r", "")), status
	}
}

func must(t *testing.T, m *Manager, id, command string) string {
	t.Helper()
	out, status := sh(t, m, id, command)
	if status != 0 {
		t.Fatalf("%q exited with %d: %s", command, status, out)
	}
	return out
}

func TestLifecycle(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	id := create(t, m, "alpha", nil).ID
	if err := m.Stop(id); !errors.Is(err, ErrNotRunning) {
		t.Errorf("stopping a stopped kernel: %v", err)
	}
	start(t, m, id)
	if err := m.Start(id); err == nil {
		t.Error("a running kernel started again")
	}
	if got := must(t, m, id, "uname -s; hostname"); got != "Linux\nalpha" {
		t.Errorf("uname and hostname: %q", got)
	}
	if info := stop(t, m, id); info.Reason != "" {
		t.Errorf("a clean stop has the reason %q", info.Reason)
	}
	if !strings.Contains(output(m, id), "/data is clean") {
		t.Errorf("the disk was not unmounted:\n%s", output(m, id))
	}
	if err := m.Console(id).Type("x"); !errors.Is(err, ErrNotRunning) {
		t.Errorf("typing at a stopped kernel: %v", err)
	}

	start(t, m, id)
	if err := m.Kill(id); err != nil {
		t.Fatal(err)
	}
	if info := waitState(t, m, id, Stopped); info.Reason != "" {
		t.Errorf("a killed kernel has the reason %q", info.Reason)
	}
}

func TestStopWhileBooting(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	id := create(t, m, "early", nil).ID
	if err := m.Start(id); err != nil {
		t.Fatal(err)
	}
	if info := stop(t, m, id); info.Reason != "" {
		t.Errorf("reason %q", info.Reason)
	}
}

func TestGuestEnds(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	id := create(t, m, "ends", nil).ID

	start(t, m, id)
	must(t, m, id, "touch /tmp/before")
	m.Console(id).Type("reboot\r")
	waitState(t, m, id, Booting)
	waitState(t, m, id, Running)
	if _, status := sh(t, m, id, "test -e /tmp/before"); status == 0 {
		t.Error("the guest did not restart")
	}

	m.Console(id).Type("poweroff\r")
	if info := waitState(t, m, id, Stopped); info.Reason != "" {
		t.Errorf("poweroff in the guest: %q", info.Reason)
	}

	start(t, m, id)
	m.Console(id).Type("halt -f\r")
	if info := waitState(t, m, id, Failed); !strings.Contains(info.Reason, "halted") {
		t.Errorf("halt in the guest: %q", info.Reason)
	}

	start(t, m, id)
	m.Console(id).Type("echo c > /proc/sysrq-trigger\r")
	if info := waitState(t, m, id, Failed); !strings.Contains(info.Reason, "panicked") {
		t.Errorf("a panic in the guest: %q", info.Reason)
	}
}

func TestHungGuestLosesPower(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	m.stopTimeout = time.Second
	id := create(t, m, "hung", nil).ID
	start(t, m, id)
	must(t, m, id, `for p in $(pidof cat sh); do [ $p = $$ ] || kill -STOP $p; done`)
	if info := stop(t, m, id); !strings.Contains(info.Reason, "powered off") {
		t.Errorf("reason %q", info.Reason)
	}
}

func TestDiskAndClone(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	m := open(t, dir)
	info := create(t, m, "origin", nil)
	id := info.ID
	start(t, m, id)
	must(t, m, id, "echo first > /data/file && sync")
	if _, err := m.Clone(id, "copy"); !errors.Is(err, ErrActive) {
		t.Errorf("cloning a running kernel: %v", err)
	}
	if err := m.Update(info.Spec); !errors.Is(err, ErrActive) {
		t.Errorf("changing a running kernel: %v", err)
	}
	stop(t, m, id)

	name := m.CloneName("origin")
	if name != "origin-2" {
		t.Errorf("suggested the name %q", name)
	}
	if _, err := m.Clone(id, "origin"); err == nil {
		t.Error("two kernels have one name")
	}
	clone, err := m.Clone(id, name)
	if err != nil {
		t.Fatal(err)
	}
	start(t, m, clone.ID)
	if got := must(t, m, clone.ID, "cat /data/file; hostname"); got != "first\norigin-2" {
		t.Errorf("the clone has %q", got)
	}
	must(t, m, clone.ID, "echo changed > /data/file")
	stop(t, m, clone.ID)

	// The original, larger, after a restart of railyard.
	spec := info.Spec
	spec.DiskGiB, spec.Name = 6, "renamed"
	if err := m.Update(spec); err != nil {
		t.Fatal(err)
	}
	small := spec
	small.DiskGiB = 5
	if err := m.Update(small); err == nil {
		t.Error("the disk shrank")
	}
	if err := m.Close(); err != nil {
		t.Fatal(err)
	}
	m = open(t, dir)
	if n := len(m.List()); n != 2 {
		t.Fatalf("%d kernels after a restart", n)
	}
	start(t, m, id)
	if got := must(t, m, id, "cat /data/file; hostname"); got != "first\nrenamed" {
		t.Errorf("the original has %q", got)
	}
	var kib int
	fmt.Sscan(must(t, m, id, "df -k /data | awk 'NR==2 {print $2}'"), &kib)
	if kib < 5<<20 {
		t.Errorf("the file system has %d KiB on a disk of 6 GiB", kib)
	}
	if info, _ := m.Get(id); info.DiskBytes == 0 || info.DiskBytes > 1<<30 {
		t.Errorf("the disk takes %d bytes", info.DiskBytes)
	}
}

func TestOwnScripts(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	m := open(t, dir)
	id := create(t, m, "own", func(s *Spec) {
		s.Scripts = map[string]string{"request": "#!/bin/sh\necho own $1", "of-an-older-app": "exit 1"}
	}).ID
	if err := m.Close(); err != nil {
		t.Fatal(err)
	}
	m = open(t, dir)
	clone, err := m.Clone(id, "copy")
	if err != nil {
		t.Fatal(err)
	}
	start(t, m, clone.ID)
	for _, command := range []string{"notify", "xdg-open"} {
		if got := must(t, m, clone.ID, command+" hello"); got != "own hello" {
			t.Errorf("the kernel's own %s says %q", command, got)
		}
	}
	stop(t, m, clone.ID)

	clone.Scripts = nil
	if err := m.Update(clone.Spec); err != nil {
		t.Fatal(err)
	}
	start(t, m, clone.ID)
	if got := must(t, m, clone.ID, "notify hello"); got != "" {
		t.Errorf("the app's script says %q", got)
	}
}

func freePort(t *testing.T) uint16 {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return uint16(ln.Addr().(*net.TCPAddr).Port)
}

func TestNetwork(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	port, lanPort := freePort(t), freePort(t)
	server := create(t, m, "server", func(s *Spec) {
		s.Network, s.Ports = NetworkInternet, []Port{{"tcp", port, 8000, false}, {"tcp", lanPort, 8000, true}}
	}).ID
	peer := create(t, m, "peer", func(s *Spec) { s.Network = NetworkInternet }).ID
	start(t, m, server)
	start(t, m, peer)
	must(t, m, server, `{ (while :; do echo "from $(hostname)" | nc -l -p 8000; done) > /dev/null 2>&1 & }`)

	if got := must(t, m, peer, "nc -w 5 server 8000 < /dev/null"); got != "from server" {
		t.Errorf("the other kernel got %q", got)
	}
	var got []byte
	for range 50 { // nc starts anew for each connection
		conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", port))
		if err != nil {
			t.Fatal(err)
		}
		conn.SetDeadline(time.Now().Add(5 * time.Second))
		got, _ = io.ReadAll(conn)
		conn.Close()
		if len(got) > 0 {
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	if string(got) != "from server\n" {
		t.Errorf("the published port sent %q", got)
	}

	// Another address of this computer, as other devices would use.
	for port, reached := range map[uint16]bool{port: false, lanPort: true} {
		conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.2:%d", port))
		if (err == nil) != reached {
			t.Errorf("port %d from the network: %v", port, err)
		}
		if err == nil {
			conn.Close()
		}
	}

	// A second kernel with the port fails with a reason, and only it.
	other := create(t, m, "other", func(s *Spec) {
		s.Network, s.Ports = NetworkInternet, []Port{{"tcp", port, 80, false}}
	}).ID
	if err := m.Start(other); err != nil {
		t.Fatal(err)
	}
	if info := waitState(t, m, other, Failed); !strings.Contains(info.Reason, fmt.Sprint(port)) {
		t.Errorf("a port that is in use: %q", info.Reason)
	}
	must(t, m, server, "true")

	stop(t, m, server)
	if ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port)); err != nil {
		t.Errorf("the port is still taken: %v", err)
	} else {
		ln.Close()
	}
}

func TestNetworkModes(t *testing.T) {
	t.Parallel()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			io.WriteString(c, "secret\n")
			c.Close()
		}
	}()
	command := fmt.Sprintf("nc -w 3 192.168.127.254 %d < /dev/null", ln.Addr().(*net.TCPAddr).Port)
	m := open(t, t.TempDir())
	for mode, reaches := range map[NetworkMode]bool{NetworkHost: true, NetworkInternet: false, NetworkOff: false} {
		id := create(t, m, string(mode), func(s *Spec) { s.Network = mode }).ID
		start(t, m, id)
		out, _ := sh(t, m, id, command)
		if got := strings.Contains(out, "secret"); got != reaches {
			t.Errorf("mode %s reaches this computer: %v (%q)", mode, got, out)
		}
		links := must(t, m, id, "ls /sys/class/net")
		if got := strings.Contains(links, "eth0"); got != (mode != NetworkOff) {
			t.Errorf("mode %s has the devices %q", mode, links)
		}
	}
}

func TestLocalhost(t *testing.T) {
	t.Parallel()
	here, there := freePort(t), freePort(t)
	ln, err := net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", here))
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	m := open(t, t.TempDir())
	for name, shared := range map[string]bool{"alone": false, "shared": true} {
		id := create(t, m, name, func(s *Spec) { s.Network, s.Localhost = NetworkHost, shared }).ID
		start(t, m, id)
		if _, status := sh(t, m, id, fmt.Sprintf("nc -w 3 127.0.0.1 %d < /dev/null", here)); (status == 0) != shared {
			t.Errorf("%s: nc to this computer's port exited with %d", name, status)
		}
		must(t, m, id, fmt.Sprintf("{ nc -l -s 127.0.0.1 -p %d > /dev/null 2>&1 & }", there))
		reached, limit := false, 3*time.Second
		if shared {
			limit = patience
		}
		for end := time.Now().Add(limit); !reached && time.Now().Before(end); time.Sleep(50 * time.Millisecond) {
			conn, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", there))
			if reached = err == nil; reached {
				conn.Close()
			}
		}
		if reached != shared {
			t.Errorf("%s: the guest's port is reached: %v", name, reached)
		}
		stop(t, m, id)
	}
}

func TestRequests(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	requests := make(chan string, 8)
	m.SetRequestHandler(func(id string, isLink bool, text string) { requests <- fmt.Sprint(id, isLink, text) })
	id := create(t, m, "asks", nil).ID
	start(t, m, id)

	raw := "/usr/bin/kwbox vsock open 1=1028 -- echo "
	if _, status := sh(t, m, id, "xdg-open /etc/passwd"); status != 2 {
		t.Errorf("xdg-open of a file exits with %d", status)
	}
	for _, bad := range []string{"xdg-open", "notify", "xdg-open file:///etc/passwd", "xdg-open 'intent://x#Intent;end'", "xdg-open 'https://a b'", "other text"} {
		must(t, m, id, "until "+raw+bad+" 2> /dev/null; do sleep 0.1; done")
	}
	for command, want := range map[string]string{
		"xdg-open 'https://example.com/?a=b&c=$d'": "truehttps://example.com/?a=b&c=$d",
		`notify "two  words" 'and
a "line" ✓'`: "falsetwo  words and\na \"line\" ✓",
	} {
		must(t, m, id, "until "+command+" 2> /dev/null; do sleep 0.1; done")
		if out, status := sh(t, m, id, "notify again"); status != 1 || !strings.Contains(out, "too soon") {
			t.Errorf("right after %q, notify exits with %d: %s", command, status, out)
		}
		if got := <-requests; got != id+want {
			t.Errorf("%q asked for %q", command, got)
		}
	}
	stop(t, m, id)
	if len(requests) > 0 {
		t.Errorf("also asked for %q", <-requests)
	}
}

func TestShares(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	ro, rw := t.TempDir(), t.TempDir()
	os.WriteFile(filepath.Join(ro, "note"), []byte("hello\n"), 0o644)
	id := create(t, m, "shares", func(s *Spec) {
		s.Shares = []Share{{Host: ro, Guest: "/mnt/ro"}, {Host: rw, Guest: "/mnt/deep/rw", Writable: true}}
	}).ID
	start(t, m, id)
	if got := must(t, m, id, "cat /mnt/ro/note"); got != "hello" {
		t.Errorf("read %q", got)
	}
	for _, c := range []string{"echo x > /mnt/ro/note", "touch /mnt/ro/new", "rm -f /mnt/ro/note", "mount -o remount,rw /mnt/ro && touch /mnt/ro/new"} {
		if _, status := sh(t, m, id, c); status == 0 {
			t.Errorf("a read-only folder allowed %q", c)
		}
	}
	must(t, m, id, "echo written > /mnt/deep/rw/file")
	if got, _ := os.ReadFile(filepath.Join(rw, "file")); string(got) != "written\n" {
		t.Errorf("this computer has %q", got)
	}
	// Deleting a running kernel leaves the folders alone.
	if err := m.Delete(id); err != nil {
		t.Fatal(err)
	}
	for _, f := range []string{filepath.Join(ro, "note"), filepath.Join(rw, "file")} {
		if _, err := os.Stat(f); err != nil {
			t.Errorf("a shared file is gone: %v", err)
		}
	}

	gone := create(t, m, "gone", func(s *Spec) { s.Shares = []Share{{Host: "/does/not/exist", Guest: "/mnt/x"}} }).ID
	if err := m.Start(gone); err != nil {
		t.Fatal(err)
	}
	if info := waitState(t, m, gone, Failed); !strings.Contains(info.Reason, "/does/not/exist") {
		t.Errorf("a folder that is missing: %q", info.Reason)
	}
}

func TestFullStorage(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	var free atomic.Int64
	free.Store(1 << 40)
	m.free = free.Load
	id := create(t, m, "full", nil).ID
	start(t, m, id)
	must(t, m, id, "echo kept > /data/file") // which is not on the disk yet
	free.Store(StopSpace - 1)
	if info := waitState(t, m, id, Stopped); !strings.Contains(info.Reason, "storage") {
		t.Errorf("the reason is %q", info.Reason)
	}
	if !strings.Contains(output(m, id), "/data is clean") {
		t.Errorf("the disk was not unmounted:\n%s", output(m, id))
	}

	// Enough to go on is not enough to begin.
	free.Store(StopSpace)
	_, created := m.Create(func() Spec { s := Defaults(BusyBox); s.Name = "new"; return s }())
	_, cloned := m.Clone(id, "copy")
	for what, err := range map[string]error{"start": m.Start(id), "create": created, "clone": cloned} {
		if !errors.Is(err, ErrNoSpace) {
			t.Errorf("%s: %v", what, err)
		}
	}
	free.Store(1 << 40)
	start(t, m, id)
	if got := must(t, m, id, "cat /data/file"); got != "kept" {
		t.Errorf("the file has %q", got)
	}
	free.Store(StopSpace)
	time.Sleep(2 * spaceInterval)
	if info, _ := m.Get(id); info.State != Running {
		t.Errorf("a guest is %s with just enough space", info.State)
	}
}

func TestDelete(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	m := open(t, dir)
	a, b := create(t, m, "a", nil).ID, create(t, m, "b", nil).ID
	start(t, m, a)
	if err := m.Delete(a); err != nil {
		t.Fatal(err)
	}
	if _, err := os.Stat(filepath.Join(dir, "vms", a)); !errors.Is(err, os.ErrNotExist) {
		t.Errorf("the deleted kernel's directory: %v", err)
	}
	if _, err := os.Stat(filepath.Join(dir, "vms", b, diskFile)); err != nil {
		t.Errorf("the other kernel's disk: %v", err)
	}
	if err := m.Delete(a); !errors.Is(err, ErrNotFound) {
		t.Errorf("deleting twice: %v", err)
	}
	create(t, m, "a", nil) // the name is free again
}

func TestConsoleSize(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	id := create(t, m, "size", nil).ID
	m.Resize(id, 100, 30)
	start(t, m, id)
	waitSize(t, m, id, "30 100")
	m.Resize(id, 132, 43)
	waitSize(t, m, id, "43 132")
}

// waitSize waits for "ROWS COLUMNS", which the app sends once the kernel runs.
func waitSize(t *testing.T, m *Manager, id, want string) {
	t.Helper()
	var got string
	for end := time.Now().Add(patience); time.Now().Before(end); time.Sleep(20 * time.Millisecond) {
		if got = must(t, m, id, "stty size"); got == want {
			return
		}
	}
	t.Errorf("the guest's console is %q, not %q", got, want)
}

func TestParseMeminfo(t *testing.T) {
	const sample = "MemTotal:  131072 kB\nMemFree:  4096 kB\nMemAvailable:  8192 kB\nCached:  2048 kB\n"
	got, err := parseMeminfo(strings.NewReader(sample))
	if err != nil || got != (Memory{Total: 128 << 20, Available: 8 << 20}) {
		t.Errorf("memory: %+v, %v", got, err)
	}
}

func TestStats(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	id := create(t, m, "stats", nil).ID
	start(t, m, id)
	for end := time.Now().Add(patience); time.Now().Before(end); time.Sleep(50 * time.Millisecond) {
		if info, _ := m.Get(id); info.Memory != nil {
			if s := info.Memory; s.Total < 64<<20 || s.Total > 128<<20 || s.Available == 0 || s.Available >= s.Total {
				t.Errorf("of 128 MiB: %+v", *s)
			}
			return
		}
	}
	t.Error("no statistics")
}

func TestClose(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	m := open(t, dir)
	a, b := create(t, m, "a", nil).ID, create(t, m, "b", nil).ID
	start(t, m, a)
	start(t, m, b)
	if _, err := Open(dir, nil); !errors.Is(err, ErrInUse) {
		t.Errorf("a second railyard: %v", err)
	}
	consoles := []*Console{m.Console(a), m.Console(b)}
	if err := m.Close(); err != nil {
		t.Fatal(err)
	}
	for _, c := range consoles {
		out, _, _ := c.Next(context.Background(), 0)
		if !bytes.Contains(out, []byte("/data is clean")) {
			t.Errorf("a disk was not unmounted:\n%s", out)
		}
	}
	if err := m.Start(a); !errors.Is(err, ErrClosed) {
		t.Errorf("starting after Close: %v", err)
	}
	open(t, dir) // the lock is free
}
