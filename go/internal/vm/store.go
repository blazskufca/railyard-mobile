package vm

import (
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strconv"
	"strings"

	"golang.org/x/sys/unix"
)

func fields(text string) []string {
	return strings.FieldsFunc(text, func(r rune) bool { return r == ',' || r == ' ' || r == '\n' || r == '\t' })
}

func port(s string) (uint16, error) {
	n, err := strconv.ParseUint(s, 10, 16)
	if err == nil && n == 0 {
		err = errors.New("port 0")
	}
	return uint16(n), err
}

// ErrInUse is Open's error while another railyard has the data directory.
var ErrInUse = errors.New("another railyard is already running")

var validID = regexp.MustCompile(`^[0-9a-f]{16}$`)

const (
	specFile = "vm.json"
	diskFile = "data.ext4"
	// A directory with this prefix is a kernel that was not finished.
	partial = ".new-"
)

// store keeps each kernel in a directory of its own: vms/ID/{vm.json,data.ext4}.
type store struct {
	root string
	lock *os.File
}

// DefaultDir is $XDG_DATA_HOME/railyard, or ~/.local/share/railyard.
func DefaultDir() (string, error) {
	if dir := os.Getenv("XDG_DATA_HOME"); filepath.IsAbs(dir) {
		return filepath.Join(dir, "railyard"), nil
	}
	home, err := os.UserHomeDir()
	if err != nil {
		return "", err
	}
	return filepath.Join(home, ".local", "share", "railyard"), nil
}

// openStore locks the directory: two guests must never have one data disk.
func openStore(root string) (*store, error) {
	if err := os.MkdirAll(filepath.Join(root, "vms"), 0o700); err != nil {
		return nil, err
	}
	lock, err := os.OpenFile(filepath.Join(root, "lock"), os.O_RDWR|os.O_CREATE, 0o600)
	if err != nil {
		return nil, err
	}
	if err := unix.Flock(int(lock.Fd()), unix.LOCK_EX|unix.LOCK_NB); err != nil {
		lock.Close()
		if errors.Is(err, unix.EWOULDBLOCK) {
			return nil, ErrInUse
		}
		return nil, fmt.Errorf("lock %s: %w", root, err)
	}
	return &store{root: root, lock: lock}, nil
}

func (s *store) close() error { return s.lock.Close() }

func (s *store) dir(id string) string  { return filepath.Join(s.root, "vms", id) }
func (s *store) disk(id string) string { return filepath.Join(s.dir(id), diskFile) }

// unreadable is a kernel whose settings cannot be read. Its disk is there.
type unreadable struct {
	id  string
	err error
}

// load reads every kernel, oldest first. The settings may be ones that
// Validate has something against.
func (s *store) load() ([]Spec, []unreadable, error) {
	entries, err := os.ReadDir(filepath.Join(s.root, "vms"))
	if err != nil {
		return nil, nil, err
	}
	var specs []Spec
	var bad []unreadable
	for _, e := range entries {
		id := e.Name()
		if strings.HasPrefix(id, partial) {
			os.RemoveAll(s.dir(id)) // or the next time
			continue
		}
		if !e.IsDir() || !validID.MatchString(id) {
			continue
		}
		if spec, err := s.read(id); err == nil {
			specs = append(specs, spec)
		} else {
			bad = append(bad, unreadable{id, err})
		}
	}
	slices.SortFunc(specs, func(a, b Spec) int { return a.Created.Compare(b.Created) })
	return specs, bad, nil
}

func (s *store) read(id string) (Spec, error) {
	data, err := os.ReadFile(filepath.Join(s.dir(id), specFile))
	if err != nil {
		return Spec{}, err
	}
	var spec Spec
	if err := json.Unmarshal(data, &spec); err != nil {
		return Spec{}, err
	}
	if spec.ID != id {
		return Spec{}, fmt.Errorf("they are of the kernel %q", spec.ID)
	}
	if spec.Guest != BusyBox && spec.Guest != Debian {
		return Spec{}, fmt.Errorf("unknown guest %q", spec.Guest)
	}
	spec.nameImage()
	return spec, nil
}

func newID() string {
	var b [8]byte
	rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

func writeSpec(dir string, spec Spec) error {
	data, err := json.MarshalIndent(spec, "", "  ")
	if err != nil {
		return err
	}
	f, err := os.CreateTemp(dir, ".vm-*")
	if err != nil {
		return err
	}
	defer os.Remove(f.Name())
	_, err = f.Write(append(data, '\n'))
	err = errors.Join(err, f.Sync(), f.Close())
	if err != nil {
		return err
	}
	return os.Rename(f.Name(), filepath.Join(dir, specFile))
}

func (s *store) save(spec Spec) error { return writeSpec(s.dir(spec.ID), spec) }

// create makes the kernel's directory with the disk that fill writes. It
// appears complete or not at all.
func (s *store) create(spec Spec, fill func(disk string) error) error {
	tmp := s.dir(partial + spec.ID)
	if err := os.Mkdir(tmp, 0o700); err != nil {
		return err
	}
	err := fill(filepath.Join(tmp, diskFile))
	if err == nil {
		err = writeSpec(tmp, spec)
	}
	if err == nil {
		err = os.Rename(tmp, s.dir(spec.ID))
	}
	if err != nil {
		os.RemoveAll(tmp)
	}
	return err
}

func (s *store) remove(id string) error {
	if !validID.MatchString(id) {
		return fmt.Errorf("%q is not a kernel's ID", id)
	}
	return os.RemoveAll(s.dir(id))
}
