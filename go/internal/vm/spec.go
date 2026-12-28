// Package vm creates, runs and manages Linux kernels that are built as
// WebAssembly, with roomette. It knows nothing about the user interface.
package vm

import (
	"errors"
	"fmt"
	"path"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"time"

	"github.com/adrianliechti/roomette"
)

// Guest is what a kernel boots into.
type Guest string

const (
	BusyBox Guest = "busybox"
	Debian  Guest = "debian"
)

// NetworkMode is what a kernel can reach. Kernels in the same mode share a
// network and reach each other by name.
type NetworkMode string

const (
	NetworkOff      NetworkMode = "off"
	NetworkInternet NetworkMode = "internet" // public addresses only
	NetworkHost     NetworkMode = "host"     // also the LAN and this computer's localhost
)

// Port publishes a guest port on 127.0.0.1.
type Port struct {
	Proto string `json:"proto"` // tcp or udp
	Host  uint16 `json:"host"`
	Guest uint16 `json:"guest"`
}

func (p Port) String() string { return fmt.Sprintf("%d:%d/%s", p.Host, p.Guest, p.Proto) }

// Share is a directory of this device (filesystem path or Android SAF content:// tree URI)
// that the guest mounts.
type Share struct {
	Host     string `json:"host"`
	Guest    string `json:"guest"`
	Label    string `json:"label,omitempty"`
	Writable bool   `json:"writable,omitempty"`
}

// Spec is what the user chose for a kernel.
type Spec struct {
	ID        string      `json:"id"`
	Name      string      `json:"name"`
	Guest     Guest       `json:"guest"`
	MemoryMiB int         `json:"memory_mib"`
	CPUs      int         `json:"cpus"`
	DiskGiB   int         `json:"disk_gib"`
	Network   NetworkMode `json:"network"`
	Ports     []Port      `json:"ports,omitempty"`
	Shares    []Share     `json:"shares,omitempty"`
	User      string      `json:"user,omitempty"` // whose password Debian's console asks for, instead of being root's
	// Image is the checksum of the Debian image that the disk was made on. The
	// disk holds only what changed since, so it is of no use on another one.
	Image   string    `json:"image,omitempty"`
	Created time.Time `json:"created"`
}

// Limits of a Spec.
const (
	MinDiskGiB      = 4 // the size of the kernel's disk template
	MaxDiskGiB      = 4096
	minMemoryMiB    = roomette.MinMemory >> 20
	maxMemoryMiB    = roomette.MaxMemory >> 20
	minDebianMemory = 256
	maxShares       = 16
)

// Defaults is a new kernel's Spec, for the guest. Android tells no app this
// device's addresses, which NetworkInternet has to know to keep guests from them.
func Defaults(g Guest) Spec {
	s := Spec{Guest: g, MemoryMiB: 256, CPUs: 1, DiskGiB: MinDiskGiB, Network: NetworkInternet}
	if runtime.GOOS == "android" {
		s.Network = NetworkHost
	}
	if g == Debian {
		s.MemoryMiB = 1024
	}
	return s
}

var (
	// The name is also the guest's host name.
	validName = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,30}[a-z0-9])?$`)
	// What Debian's useradd takes.
	validUser = regexp.MustCompile(`^[a-z_][a-z0-9_-]{0,31}$`)
	// The guest's scripts read the path from a line of words.
	validGuestPath = regexp.MustCompile(`^/[A-Za-z0-9._/-]+$`)
)

// nameImage fills in the image of a kernel from before Spec.Image.
func (s *Spec) nameImage() {
	if s.Guest == Debian && s.Image == "" {
		s.Image = firstImageSum
	}
}

// Problem is something wrong with one field of a Spec: name, guest, memory,
// cpus, disk, network, ports, shares, user or image.
type Problem struct{ Field, Text string }

func (p *Problem) Error() string { return p.Text }

// Validate says everything that is wrong with the spec, as Problems.
func (s Spec) Validate() error {
	var errs []error
	bad := func(field, format string, a ...any) {
		errs = append(errs, &Problem{field, fmt.Sprintf(format, a...)})
	}
	if !validName.MatchString(s.Name) {
		bad("name", "the name must be 1 to 32 lowercase letters, digits or dashes, and not start or end with a dash")
	}
	least := minMemoryMiB
	switch s.Guest {
	case BusyBox:
	case Debian:
		least = minDebianMemory
	default:
		bad("guest", "unknown guest %q", s.Guest)
	}
	if s.MemoryMiB < least || s.MemoryMiB > maxMemoryMiB {
		bad("memory", "memory must be %d to %d MiB", least, maxMemoryMiB)
	}
	if s.CPUs < 1 || s.CPUs > roomette.MaxCPUs {
		bad("cpus", "CPUs must be 1 to %d", roomette.MaxCPUs)
	}
	if s.DiskGiB < MinDiskGiB || s.DiskGiB > MaxDiskGiB {
		bad("disk", "the disk must be %d to %d GiB", MinDiskGiB, MaxDiskGiB)
	}
	switch s.Network {
	case NetworkOff:
		if len(s.Ports) > 0 {
			bad("ports", "published ports need a network")
		}
	case NetworkInternet, NetworkHost:
	default:
		bad("network", "unknown network mode %q", s.Network)
	}
	ports := map[string]bool{}
	for _, p := range s.Ports {
		if (p.Proto != "tcp" && p.Proto != "udp") || p.Host == 0 || p.Guest == 0 {
			bad("ports", "port %s is not valid", p)
			continue
		}
		key := fmt.Sprint(p.Proto, p.Host)
		if ports[key] {
			bad("ports", "port %d/%s is published twice", p.Host, p.Proto)
		}
		ports[key] = true
	}
	if len(s.Shares) > maxShares {
		bad("shares", "at most %d folders can be shared", maxShares)
	}
	dirs := map[string]bool{}
	for _, sh := range s.Shares {
		if !filepath.IsAbs(sh.Host) && !strings.HasPrefix(sh.Host, "content://") {
			bad("shares", "shared folder %q must be an absolute path or Android folder URI", sh.Host)
		}
		if !validGuestPath.MatchString(sh.Guest) || path.Clean(sh.Guest) != sh.Guest {
			bad("shares", "mount point %q must be a plain absolute path such as /mnt/work", sh.Guest)
		}
		if dirs[sh.Guest] {
			bad("shares", "two folders are mounted at %s", sh.Guest)
		}
		dirs[sh.Guest] = true
	}
	if s.User != "" && s.Guest != Debian {
		bad("user", "only Debian has users")
	} else if s.User != "" && !validUser.MatchString(s.User) {
		bad("user", "the user must be 1 to 32 lowercase letters, digits, dashes or underscores, and start with a letter or underscore")
	}
	if s.Guest == Debian && s.Image != imageSum {
		bad("image", "it was made on a Debian image that this version of Railyard does not have; a newer version may")
	}
	return errors.Join(errs...)
}

// ParsePorts reads ports as "8080:80, 5353:53/udp". A lone number is the
// same port on both sides.
func ParsePorts(text string) ([]Port, error) {
	var ports []Port
	for _, f := range fields(text) {
		p := Port{Proto: "tcp"}
		spec, proto, ok := strings.Cut(f, "/")
		if ok {
			p.Proto = strings.ToLower(proto)
		}
		host, guest, ok := strings.Cut(spec, ":")
		if !ok {
			guest = host
		}
		var err error
		if p.Host, err = port(host); err == nil {
			p.Guest, err = port(guest)
		}
		if err != nil || (p.Proto != "tcp" && p.Proto != "udp") {
			return nil, fmt.Errorf("port %q must look like 8080:80 or 5353:53/udp", f)
		}
		ports = append(ports, p)
	}
	return ports, nil
}

// FormatPorts is what ParsePorts reads.
func FormatPorts(ports []Port) string {
	var out []string
	for _, p := range ports {
		s := fmt.Sprintf("%d:%d", p.Host, p.Guest)
		if p.Proto != "tcp" {
			s += "/" + p.Proto
		}
		out = append(out, s)
	}
	return strings.Join(out, ", ")
}

// ParseShares reads one folder a line, as "/home/me/src:/mnt/src" with ":ro"
// after it for one that the guest may only read.
func ParseShares(text string) ([]Share, error) {
	var shares []Share
	for line := range strings.Lines(text) {
		line = strings.TrimSpace(line)
		if line == "" {
			continue
		}
		s := Share{Writable: true}
		rest := strings.TrimSuffix(line, ":rw")
		if r, ok := strings.CutSuffix(line, ":ro"); ok {
			rest, s.Writable = r, false
		}
		// The host's path may hold a colon; the guest's may not.
		i := strings.LastIndex(rest, ":")
		if i <= 0 || i == len(rest)-1 {
			return nil, fmt.Errorf("shared folder %q must look like /home/me/src:/mnt/src or /home/me/src:/mnt/src:ro", line)
		}
		s.Host, s.Guest = rest[:i], rest[i+1:]
		shares = append(shares, s)
	}
	return shares, nil
}

// FormatShares is what ParseShares reads.
func FormatShares(shares []Share) string {
	var out []string
	for _, s := range shares {
		line := s.Host + ":" + s.Guest
		if !s.Writable {
			line += ":ro"
		}
		out = append(out, line)
	}
	return strings.Join(out, "\n")
}
