package vm

import (
	"context"
	"errors"
	"io"
	"net"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
	"time"
)

// slow is patience for what downloads packages, or draws windows.
const slow = 5 * time.Minute

func fetchImage(t *testing.T, m *Manager) {
	t.Helper()
	var err error
	if image := os.Getenv("RAILYARD_IMAGE"); image != "" { // a file that is there already
		if err = os.MkdirAll(m.images.dir, 0o755); err == nil {
			err = os.Symlink(image, m.images.path())
		}
		if err != nil {
			t.Fatal(err)
		}
		return
	}
	for range 3 { // the network is not what is tested
		if err = m.FetchImage(t.Context(), nil); err == nil {
			return
		}
		time.Sleep(5 * time.Second)
	}
	t.Fatal(err)
}

// TestDebian downloads the image, about 40 MB, and installs a package from
// Debian's mirrors: RAILYARD_DEBIAN=1 go test ./internal/vm -run Debian
func TestDebian(t *testing.T) {
	if os.Getenv("RAILYARD_DEBIAN") == "" {
		t.Skip("set RAILYARD_DEBIAN=1 to download and boot Debian")
	}
	t.Parallel()
	m := open(t, t.TempDir())
	share := t.TempDir()
	spec := Defaults(Debian)
	spec.Name, spec.Shares = "trixie", []Share{{Host: share, Guest: "/mnt/share", Writable: true}}
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	id := info.ID
	if err := m.Start(id); !errors.Is(err, ErrNeedsImage) {
		t.Fatalf("starting without the image: %v", err)
	}
	fetchImage(t, m)
	m.Resize(id, 120, 40)
	began := time.Now()
	start(t, m, id)
	t.Logf("up after %v", time.Since(began))

	if got := must(t, m, id, "hostname; id -un; pwd; . /etc/os-release; echo $ID"); got != "trixie\nroot\n/root\ndebian" {
		t.Errorf("hostname, user, directory and system: %q", got)
	}
	if got := must(t, m, id, "ps -o comm= -p 1; tty"); got != "busybox\n/dev/hvc0" && got != "init\n/dev/hvc0" {
		t.Errorf("PID 1 and terminal: %q", got)
	}
	waitSize(t, m, id, "40 120")
	must(t, m, id, "echo shared > /mnt/share/file")
	if got, _ := os.ReadFile(filepath.Join(share, "file")); string(got) != "shared\n" {
		t.Errorf("the shared folder has %q", got)
	}
	began = time.Now()
	if out, status := shFor(t, m, id, slow, "apt-get -qq update && apt-get -qq install -y hello > /dev/null"); status != 0 {
		t.Fatalf("apt-get exited with %d: %s", status, out)
	}
	t.Logf("installed a package in %v", time.Since(began))
	must(t, m, id, "echo 1 > /tmp/.X1-lock") // as if left by an X server, and PID 1 always lives
	if info := stop(t, m, id); info.Reason != "" {
		t.Errorf("reason %q", info.Reason)
	}
	if !strings.Contains(output(m, id), "/data is clean") {
		t.Error("the disk was not left clean")
	}

	start(t, m, id)
	if got := must(t, m, id, "hello"); got != "Hello, world!" {
		t.Errorf("the package after a restart: %q", got)
	}
	if got := must(t, m, id, "ls /tmp/.X1-lock 2> /dev/null; true"); got != "" {
		t.Error("the lock of an X server is still there after a restart")
	}
	m.Console(id).Type("reboot\r")
	waitState(t, m, id, Booting)
	waitState(t, m, id, Running)
	must(t, m, id, "true")
	m.Console(id).Type("poweroff\r")
	if info := waitState(t, m, id, Stopped); info.Reason != "" {
		t.Errorf("poweroff in the guest: %q", info.Reason)
	}

	// The console's user, who is not there at first.
	setUser(t, m, id, "ada")
	start(t, m, id)
	if got := must(t, m, id, "id -un"); got != "root" || !strings.Contains(lastBoot(m, id), "there is no user ada") {
		t.Errorf("%q instead of a user that does not exist; console:\n%s", got, lastBoot(m, id))
	}
	m.Console(id).Type("useradd -m -s /bin/bash ada && exit\r")
	waitOutput(t, m, id, "ada has no password")
	m.Console(id).Type("echo ada:open-sesame | chpasswd && clear && exit\r")
	waitOutput(t, m, id, "Password: ")
	m.Console(id).Type("wrong\r")
	waitOutput(t, m, id, "Authentication failure", "Password: ")
	m.Console(id).Type("open-sesame\r")
	login(t, m, id)
	if got := must(t, m, id, "id -un; pwd; tty; stat -c %U $(tty); echo $TERM $LANG $HOME $0"); got != "ada\n/home/ada\n/dev/hvc0\nada\nxterm-256color C.UTF-8 /home/ada -bash" {
		t.Errorf("the session of a user: %q", got)
	}
	waitSize(t, m, id, "40 120")
	links := make(chan string, 1)
	m.SetRequestHandler(func(_ string, _ bool, text string) { links <- text })
	must(t, m, id, "xdg-open https://debian.org")
	if got := <-links; got != "https://debian.org" {
		t.Errorf("a user opened %q", got)
	}
	stop(t, m, id)

	// An init of its own that is broken, and the app's again: neither is on the disk.
	info, _ = m.Get(id)
	info.Scripts = map[string]string{"debian-init": "#!/bin/sh\nexit 1"}
	if err := m.Update(info.Spec); err != nil {
		t.Fatal(err)
	}
	if err := m.Start(id); err != nil {
		t.Fatal(err)
	}
	waitState(t, m, id, Failed)
	info.Scripts = nil
	if err := m.Update(info.Spec); err != nil {
		t.Fatal(err)
	}
	start(t, m, id)
	stop(t, m, id)
}

// TestDebianSystemd installs systemd, which is PID 1 from the next start.
func TestDebianSystemd(t *testing.T) {
	if os.Getenv("RAILYARD_DEBIAN") == "" {
		t.Skip("set RAILYARD_DEBIAN=1 to download and boot Debian")
	}
	t.Parallel()
	dir := t.TempDir()
	m := open(t, dir)
	fetchImage(t, m)
	share := t.TempDir()
	spec := Defaults(Debian)
	spec.Name, spec.Shares = "sysd", []Share{{Host: share, Guest: "/mnt/share", Writable: true}}
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	id := info.ID
	m.Resize(id, 120, 40)
	start(t, m, id)
	if out, status := shFor(t, m, id, slow, "export DEBIAN_FRONTEND=noninteractive; apt-get -qq update && apt-get -qq install -y --no-install-recommends systemd-sysv libpam-systemd cron network-manager > /dev/null"); status != 0 {
		t.Fatalf("apt-get exited with %d: %s", status, out)
	}
	stop(t, m, id)

	began := time.Now()
	start(t, m, id)
	login(t, m, id)
	t.Logf("up after %v", time.Since(began))
	if got := must(t, m, id, "systemctl is-system-running --wait; systemctl --failed --plain --no-legend --no-pager"); got != "running" {
		t.Errorf("systemd is %q", got)
	}
	if got := must(t, m, id, "ps -o comm= -p 1; systemctl is-active cron; id -un; pwd; tty; echo $TERM $LANG $XDG_RUNTIME_DIR; hostname"); got != "systemd\nactive\nroot\n/root\n/dev/hvc0\nxterm-256color C.UTF-8 /run/user/0\nsysd" {
		t.Errorf("PID 1, a service and the session: %q", got)
	}
	// Each login shell sets the app's size, over the one that a login can leave.
	waitSize(t, m, id, "40 120")
	if got := must(t, m, id, "stty rows 24 cols 80; bash -lc 'stty size'"); got != "40 120" {
		t.Errorf("the size after a login: %q", got)
	}
	// NetworkManager has the network, and no route wins over a VPN's.
	if got := must(t, m, id, "nm-online -q; nmcli -t -f DEVICE,STATE dev | grep eth0; ip -4 route show default | grep -cv metric; getent ahostsv4 deb.debian.org > /dev/null || echo no DNS"); got != "eth0:connected\n0" {
		t.Errorf("NetworkManager: %q", got)
	}
	must(t, m, id, "echo shared > /mnt/share/file; echo kept > /root/kept")
	if got, _ := os.ReadFile(filepath.Join(share, "file")); string(got) != "shared\n" {
		t.Errorf("the shared folder has %q", got)
	}
	clean := func(info Info) {
		t.Helper()
		if info.Reason != "" {
			t.Errorf("reason %q", info.Reason)
		}
		if out := lastBoot(m, id); !strings.Contains(out, "/data is clean") {
			t.Errorf("the disk was not left clean:\n%s", out)
		}
		// ext4's superblock: its state, and the feature flag of a journal that
		// is to be replayed.
		disk, err := os.Open(filepath.Join(dir, "vms", id, "data.ext4"))
		if err != nil {
			t.Fatal(err)
		}
		defer disk.Close()
		super := make([]byte, 1024)
		if _, err := disk.ReadAt(super, 1024); err != nil {
			t.Fatal(err)
		}
		if super[0x38] != 0x53 || super[0x39] != 0xef || super[0x3a] != 1 || super[0x60]&4 != 0 {
			t.Errorf("the disk needs recovery: magic %x, state %d, features %#x", super[0x38:0x3a], super[0x3a], super[0x60])
		}
	}
	began = time.Now()
	clean(stop(t, m, id))
	t.Logf("stopped after %v", time.Since(began))

	start(t, m, id)
	login(t, m, id)
	if got := must(t, m, id, "cat /root/kept"); got != "kept" {
		t.Errorf("a file after a restart: %q", got)
	}
	m.Console(id).Type("reboot\r")
	waitState(t, m, id, Booting)
	waitState(t, m, id, Running)
	login(t, m, id)
	must(t, m, id, "useradd -m -s /bin/bash ada; echo ada:open-sesame | chpasswd")
	m.Console(id).Type("poweroff\r")
	clean(waitState(t, m, id, Stopped))

	setUser(t, m, id, "ada")
	start(t, m, id)
	// However often somebody gives up, it asks again.
	for i := range 8 {
		waitOutput(t, m, id, slices.Repeat([]string{"sysd login: ada", "Password: "}, i+1)...)
		m.Console(id).Type("\x03")
	}
	waitOutput(t, m, id, slices.Repeat([]string{"sysd login: ada", "Password: "}, 9)...)
	m.Console(id).Type("open-sesame\r")
	login(t, m, id)
	if strings.Contains(lastBoot(m, id), "open-sesame") {
		t.Error("the console shows the password")
	}
	if got := must(t, m, id, "id -un; pwd; tty; stat -c %U $(tty); echo $TERM $LANG; [ $XDG_RUNTIME_DIR = /run/user/$(id -u) ] || echo $XDG_RUNTIME_DIR"); got != "ada\n/home/ada\n/dev/hvc0\nada\nxterm-256color C.UTF-8" {
		t.Errorf("the session of a user: %q", got)
	}
	waitSize(t, m, id, "40 120")
	clean(stop(t, m, id))
}

// waitOutput waits until the newest boot printed the texts, one after another.
func waitOutput(t *testing.T, m *Manager, id string, texts ...string) {
	t.Helper()
	for end := time.Now().Add(patience); time.Now().Before(end); time.Sleep(50 * time.Millisecond) {
		out, found := lastBoot(m, id), true
		for _, text := range texts {
			var ok bool
			_, out, ok = strings.Cut(out, text)
			found = found && ok
		}
		if found {
			return
		}
	}
	t.Fatalf("no %q; console:\n%s", texts, lastBoot(m, id))
}

func setUser(t *testing.T, m *Manager, id, user string) {
	t.Helper()
	info, err := m.Get(id)
	if err != nil {
		t.Fatal(err)
	}
	info.User = user
	if err := m.Update(info.Spec); err != nil {
		t.Fatal(err)
	}
}

// lastBoot is the console's text since the newest boot. Each run ends with a reset.
func lastBoot(m *Manager, id string) string {
	out := strings.TrimSuffix(output(m, id), resetModes)
	return out[max(strings.LastIndex(out, resetModes), 0):]
}

// login waits for the shell. systemd's login drops what is typed before it.
func login(t *testing.T, m *Manager, id string) {
	t.Helper()
	for end := time.Now().Add(patience); time.Now().Before(end); time.Sleep(200 * time.Millisecond) {
		if strings.Contains(lastBoot(m, id), "up-42") {
			return
		}
		m.Console(id).Type("echo up-$((40+2))\r")
	}
	t.Fatalf("no shell; console:\n%s", lastBoot(m, id))
}

// TestDebianDisplay runs a graphical program, which goes on while nobody looks.
func TestDebianDisplay(t *testing.T) {
	if os.Getenv("RAILYARD_DEBIAN") == "" {
		t.Skip("set RAILYARD_DEBIAN=1 to download and boot Debian")
	}
	t.Parallel()
	m := open(t, t.TempDir())
	fetchImage(t, m)
	shown := make(chan string, 8)
	m.SetShowHandler(func(id string) { shown <- id })
	spec := Defaults(Debian)
	spec.Name = "desk"
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	id := info.ID
	if _, err := m.Display(t.Context(), id); !errors.Is(err, ErrNotRunning) {
		t.Errorf("the display of a stopped kernel: %v", err)
	}
	start(t, m, id)
	if out, status := shFor(t, m, id, slow, "apt-get -qq update && apt-get -qq install -y --no-install-recommends foot > /dev/null"); status != 0 {
		t.Fatalf("apt-get exited with %d: %s", status, out)
	}
	must(t, m, id, "(wland foot > /tmp/foot.log 2>&1 &)")
	select {
	case got := <-shown:
		if got != id {
			t.Errorf("asked to show %q", got)
		}
	case <-time.After(patience):
		out, _ := sh(t, m, id, "cat /tmp/foot.log /run/user/0/wlandr.log")
		t.Fatalf("no request to show the display: %s", out)
	}
	for range 2 {
		ctx, cancel := context.WithTimeout(t.Context(), patience)
		conn, err := m.Display(ctx, id)
		if err != nil {
			t.Fatal(err)
		}
		conn.SetDeadline(time.Now().Add(patience))
		if n, err := io.ReadAtLeast(conn, make([]byte, 4096), 16); err != nil {
			t.Errorf("read %d bytes of the display: %v", n, err)
		}
		conn.Close()
		cancel()
	}
	if got := must(t, m, id, "pidof foot > /dev/null && echo alive"); got != "alive" {
		t.Errorf("foot after its display closed: %q", got)
	}

	// An X11 program, first without what it needs.
	if out, status := shFor(t, m, id, slow, "apt-get -qq install -y --no-install-recommends x11-apps x11-utils > /dev/null 2>&1"); status != 0 {
		t.Fatalf("apt-get exited with %d: %s", status, out)
	}
	if out, _ := sh(t, m, id, "wland xeyes"); !strings.Contains(out, "apt-get install xwayland") {
		t.Errorf("xeyes without xwayland: %q", out)
	}
	// Then in the background, as people start it.
	if out, status := shFor(t, m, id, slow, "apt-get -qq install -y --no-install-recommends xwayland > /dev/null 2>&1"); status != 0 {
		t.Fatalf("apt-get exited with %d: %s", status, out)
	}
	must(t, m, id, "(/usr/lib/kw/bin/wland xeyes > /tmp/xeyes.log 2>&1 &)")
	if out, status := shFor(t, m, id, slow, "(export DISPLAY=$(cat /run/user/0/wayland-0.x11); for i in $(seq 50); do timeout 5 xwininfo -name xeyes 2> /dev/null | grep -q IsViewable && exit 0; sleep 1; done; cat /tmp/xeyes.log /run/user/0/wlandr.log; exit 1)"); status != 0 {
		t.Errorf("xeyes has no window: %s", out)
	}

	// Another user has a display of their own, and the app shows whose is wanted.
	show := func(cmd string) net.Conn {
		t.Helper()
		must(t, m, id, "("+cmd+" > /tmp/last.log 2>&1 &)")
		ctx, cancel := context.WithTimeout(t.Context(), patience)
		defer cancel()
		select {
		case <-shown:
		case <-ctx.Done():
			out, _ := sh(t, m, id, "cat /tmp/last.log")
			t.Fatalf("no request to show the display: %s", out)
		}
		conn, err := m.Display(ctx, id)
		if err != nil {
			t.Fatal(err)
		}
		conn.SetDeadline(time.Now().Add(patience))
		if _, err := io.ReadAtLeast(conn, make([]byte, 4096), 16); err != nil {
			t.Errorf("nothing to see of %q: %v", cmd, err)
		}
		return conn
	}
	for len(shown) > 0 {
		<-shown
	}
	must(t, m, id, "useradd -m -s /bin/bash guest")
	roots := show("wland foot")
	guests := show("su - guest -c 'wland xeyes'")
	if _, err := io.Copy(io.Discard, roots); errors.Is(err, os.ErrDeadlineExceeded) {
		t.Error("root's display goes on after another user's took its place")
	}
	guests.Close() // as it is no real viewer, new windows would wait for its first message
	if out, status := shFor(t, m, id, slow, `su - guest -c 'export DISPLAY=$(cat /tmp/runtime-*/*.x11); for i in $(seq 50); do timeout 5 xwininfo -name xeyes 2> /dev/null | grep -q IsViewable && exit; sleep 1; done; cat /tmp/last.log /tmp/runtime-*/wlandr.log; exit 1'`); status != 0 {
		t.Errorf("the other user's xeyes: %s", out)
	}
	if out := must(t, m, id, "cat /tmp/last.log"); strings.Contains(out, "wland:") {
		t.Errorf("wland for another user says %q", out)
	}
	show("wland foot").Close()
	stop(t, m, id)
}
