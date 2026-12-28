// Package guest holds the scripts that railyard adds to a kernel's initramfs.
//
// Both guests run BusyBox init as PID 1, or systemd in a Debian that has it, and
// the same agent: it sets the console's size, tells the host that the guest is
// up, and powers off when the host closes that stream.
package guest

import (
	"embed"
	"fmt"
	"path"
	"strings"
)

// The AF_VSOCK ports that the host and the agent use.
const (
	ReadyPort   = 2000    // the guest opens it when it is up; closing it stops the guest
	ResizePort  = 1025    // the host opens it to send "ROWS COLUMNS\n"
	MemoryPort  = 1026    // the host opens it to read /proc/meminfo
	ShowPort    = 1027    // the guest names the port here that has the display to show
	RequestPort = 1028    // the guest opens it to send "xdg-open LINK" or "notify TEXT"
	DisplayPort = 1 << 16 // the first of those: a wland relay opens the one of its user
)

//go:embed scripts
var scripts embed.FS

// relay is the Wayland server of the guest's graphical programs, for arm64
// (update-wland.sh).
//
//go:embed wland/wlandr
var relay []byte

// satellite shows the windows of X11 programs to the relay.
//
//go:embed wland/xwayland-satellite
var satellite []byte

// Own has a kernel's own versions of scripts, by name. One that this version of
// the app no longer has is never asked for.
type Own map[string]string

// script is the kernel's own version, or else the app's.
func (own Own) script(name string) []byte {
	if text, ok := own[name]; ok {
		return []byte(text)
	}
	b, err := scripts.ReadFile("scripts/" + name)
	if err != nil {
		panic(err) // the scripts are compiled in
	}
	return b
}

// Script is one of the app's scripts, for the user who wants to change it.
type Script struct {
	Name   string `json:"name"`
	Debian bool   `json:"debian"` // whether only Debian has it
	About  string `json:"about"`  // what it does, and what stops working if it is broken
	Text   string `json:"text"`
}

// Scripts is all of the app's scripts.
func Scripts() []Script {
	list := []Script{
		{Name: "agent", About: "Tells the app that the kernel is up, and shuts Linux down when you stop it. If it is broken, the kernel stays at Booting, and Stop cuts its power, so data can be lost."},
		{Name: "request", About: "Is xdg-open and notify, which open links and show notifications on the phone. If it is broken, neither works."},
		{Name: "resize", About: "Tells Linux the size of the console. If it is broken, full-screen programs do not fit the screen."},
		{Name: "setup", About: "Mounts the shared folders at the start. If it is broken, Linux does not have them."},
		{Name: "debian-init", Debian: true, About: "Is PID 1, which starts all the rest of Debian. If it is broken, the kernel does not start."},
		{Name: "debian-networkmanager", Debian: true, About: "Hands the network to NetworkManager, if that is installed, as VPNs need it. If it is broken, they do not start, and Debian may have no network."},
		{Name: "debian-power", Debian: true, About: "Is poweroff, reboot and halt. If it is broken, these commands do not work, but the Stop button does."},
		{Name: "debian-profile", Debian: true, About: "Is read by every login shell, for colors and for programs in ~/.local/bin. If it is broken, logins show errors, or end at once."},
		{Name: "debian-shell", Debian: true, About: "Logs you in on the console. If it is broken, the console has no shell, but the Stop button still works."},
		{Name: "debian-shutdown", Debian: true, About: "Runs last when systemd shuts Debian down, and leaves the disk clean. If it is broken, the disk is left as after a power failure."},
		{Name: "debian-wland", Debian: true, About: "Is the command wland, which runs graphical programs. If it is broken, they do not start, and the Display tab stays empty."},
		{Name: "debian-xwayland", Debian: true, About: "Starts the X server that X11 programs need. If it is broken, they have no windows in the Display tab, but Wayland programs do."},
		{Name: "rescue", Debian: true, About: "Runs only if Debian's disk cannot be mounted, to say why and to end the kernel. If it is broken, the kernel hangs then."},
	}
	for i := range list {
		list[i].Text = string(Own(nil).script(list[i].Name))
	}
	return list
}

// Mount is a shared folder: a virtiofs tag and where the guest mounts it.
type Mount struct {
	Tag      string
	Dir      string
	Writable bool
}

func common(mounts []Mount, script func(name string) []byte) map[string][]byte {
	var shares strings.Builder
	for _, m := range mounts {
		mode := "ro"
		if m.Writable {
			mode = "rw"
		}
		fmt.Fprintf(&shares, "%s %s %s\n", m.Tag, mode, m.Dir)
	}
	return map[string][]byte{
		"railyard/":       nil,
		"railyard/setup":  script("setup"),
		"railyard/agent":  script("agent"),
		"railyard/resize": script("resize"),
		"railyard/shares": []byte(shares.String()),
	}
}

const inittab = `%s
::wait:/bin/sh /run/kw-lower/railyard/setup
::once:/bin/sh /run/kw-lower/railyard/agent
hvc0::respawn:%s
::ctrlaltdel:/run/kw-lower/bin/busybox reboot
::shutdown:/usr/lib/kw/shutdown
`

// units are what systemd needs of railyard, as files of /run/systemd.
var units = map[string]string{
	"system/railyard-agent.service": `[Unit]
Description=Railyard agent
After=basic.target railyard-console.service

[Service]
ExecStart=/bin/sh /run/kw-lower/railyard/agent
`,
	// The login on the console, as with BusyBox init. It takes the place of
	// serial-getty@hvc0, which waits for udev to announce the console, and the
	// image has no udev.
	"system/railyard-console.service": `[Unit]
Description=Railyard console
After=systemd-user-sessions.service
Before=getty.target
IgnoreOnIsolate=yes
StartLimitIntervalSec=0

[Service]
Type=exec
Environment=LANG=C.UTF-8
ExecStart=-/bin/sh /run/kw-lower/railyard/shell
Restart=always
RestartSec=0
UtmpIdentifier=hvc0
StandardInput=tty
StandardOutput=tty
TTYPath=/dev/hvc0
TTYReset=yes
TTYVHangup=yes
KillMode=process
SendSIGHUP=yes
`,
	// Less than the time that the host gives the guest to stop.
	"system.conf.d/railyard.conf": "[Manager]\nDefaultTimeoutStopSec=8s\n",
}

// BusyBox is the initramfs of the small guest: roomette's base shell, with
// its data disk at /data.
func BusyBox(hostname string, mounts []Mount, own Own) map[string][]byte {
	script := own.script
	files := common(mounts, script)
	files["etc/hostname"] = []byte(hostname + "\n")
	files["etc/inittab"] = fmt.Appendf(nil, inittab, "::sysinit:/kw/lib/sysinit", "-/bin/sh")
	files["usr/bin/notify"] = script("request")
	files["usr/bin/xdg-open"] = script("request")
	return files
}

// Debian is the initramfs of the Debian guest. What is below kw/layer/ is
// laid over the image's root. The console asks for the password of user, or logs
// in as root if that is empty or cannot log in.
func Debian(hostname, user string, mounts []Mount, own Own) map[string][]byte {
	script := own.script
	files := common(mounts, script)
	files["railyard/user"] = []byte(user + "\n")
	files["railyard/shell"] = script("debian-shell")
	files["railyard/networkmanager"] = script("debian-networkmanager")
	files["railyard/rescue"] = script("rescue")
	// Used only when the Debian root does not mount.
	files["etc/inittab"] = []byte("::sysinit:/bin/sh /railyard/rescue\n")
	files["kw/layer/etc/"] = nil
	files["kw/layer/etc/hostname"] = []byte(hostname + "\n")
	files["kw/layer/etc/hosts"] = fmt.Appendf(nil, "127.0.0.1\tlocalhost\n127.0.1.1\t%s\n::1\tlocalhost ip6-localhost ip6-loopback\n", hostname)
	files["kw/layer/etc/inittab"] = fmt.Appendf(nil, inittab, "# railyard: read by BusyBox init", "-/run/kw-lower/railyard/shell")
	files["kw/layer/etc/profile.d/"] = nil
	files["kw/layer/etc/profile.d/railyard.sh"] = script("debian-profile")
	files["kw/layer/usr/local/sbin/"] = nil
	files["kw/layer/usr/local/sbin/kw-init"] = script("debian-init")
	files["kw/layer/usr/local/bin/"] = nil
	files["kw/layer/usr/local/bin/wland"] = script("debian-wland")
	files["kw/layer/usr/local/bin/notify"] = script("request")
	files["kw/layer/usr/local/bin/xdg-open"] = script("request")
	files["kw/layer/usr/lib/railyard/"] = nil
	files["kw/layer/usr/lib/railyard/wlandr"] = relay
	files["kw/layer/usr/lib/railyard/xwayland-satellite"] = satellite
	files["kw/layer/usr/lib/railyard/x11/"] = nil
	files["kw/layer/usr/lib/railyard/x11/Xwayland"] = script("debian-xwayland")
	// Where unkernel, whose kernel this is, has the command.
	files["kw/layer/usr/lib/kw/"] = nil
	files["kw/layer/usr/lib/kw/bin/"] = nil
	files["kw/layer/usr/lib/kw/bin/wland"] = script("debian-wland")
	files["kw/layer/usr/lib/systemd/"] = nil
	files["kw/layer/usr/lib/systemd/system-shutdown/"] = nil
	files["kw/layer/usr/lib/systemd/system-shutdown/railyard"] = script("debian-shutdown")
	for name, unit := range units {
		dir := "railyard/systemd/"
		for _, part := range strings.SplitAfter(path.Dir(name)+"/", "/") {
			files[dir] = nil
			dir += part
		}
		files[dir] = nil
		files["railyard/systemd/"+name] = []byte(unit)
	}
	for _, name := range []string{"poweroff", "reboot", "halt"} {
		files["kw/layer/usr/local/sbin/"+name] = script("debian-power")
	}
	return files
}
