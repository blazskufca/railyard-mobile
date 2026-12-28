package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"sync"
	"syscall"
	"time"
	"unicode/utf8"

	"github.com/adrianliechti/roomette/virtiofs"
)

// safBackend abstracts the JNI calls to Android's Storage Access Framework
// (DocumentsContract / ContentResolver) so safFS can be unit-tested on Linux.
type safBackend interface {
	Call(op, treeURI, path1, path2 string, flags int) string
	OpenFd(treeURI, relPath, mode string, create bool) int
}

type safFS struct {
	backend safBackend
	treeURI string
}

func newSafFS(backend safBackend, treeURI string) (*safFS, error) {
	if backend == nil {
		return nil, errors.New("Android SAF backend is unavailable")
	}
	fs := &safFS{backend: backend, treeURI: treeURI}
	if _, err := fs.Stat("."); err != nil {
		return nil, fmt.Errorf("folder permission is missing or revoked (%w)", err)
	}
	return fs, nil
}

type safResp struct {
	OK      bool       `json:"ok"`
	Errno   int        `json:"errno,omitempty"`
	Error   string     `json:"error,omitempty"`
	Stat    *safStat   `json:"stat,omitempty"`
	Entries []safEntry `json:"entries,omitempty"`
	StatFS  *safStatFS `json:"statfs,omitempty"`
}

type safStat struct {
	Ino      uint64 `json:"ino"`
	IsDir    bool   `json:"is_dir"`
	Writable bool   `json:"writable"`
	Size     uint64 `json:"size"`
	MtimeMs  int64  `json:"mtime_ms"`
}

type safEntry struct {
	Name  string `json:"name"`
	Ino   uint64 `json:"ino"`
	IsDir bool   `json:"is_dir"`
}

type safStatFS struct {
	BlockSize       uint32 `json:"block_size"`
	Blocks          uint64 `json:"blocks"`
	BlocksFree      uint64 `json:"blocks_free"`
	BlocksAvailable uint64 `json:"blocks_available"`
}

func (f *safFS) call(op, p1, p2 string, flags int) (safResp, error) {
	// A Linux name is any bytes. Android's are text, and JNI may end the app
	// over a string that is not.
	if !utf8.ValidString(p1) || !utf8.ValidString(p2) {
		return safResp{}, virtiofs.EINVAL
	}
	raw := f.backend.Call(op, f.treeURI, p1, p2, flags)
	if raw == "" {
		return safResp{}, virtiofs.EIO
	}
	var resp safResp
	if err := json.Unmarshal([]byte(raw), &resp); err != nil {
		return safResp{}, virtiofs.EIO
	}
	if !resp.OK {
		if resp.Errno > 0 {
			return resp, virtiofs.Errno(resp.Errno)
		}
		return resp, virtiofs.EIO
	}
	return resp, nil
}

func (s *safStat) toAttr() virtiofs.Attr {
	t := time.UnixMilli(s.MtimeMs)
	mode := uint32(virtiofs.ModeRegular | 0o644)
	nlink := uint32(1)
	if s.IsDir {
		mode = virtiofs.ModeDir | 0o755
		nlink = 2
	}
	if !s.Writable {
		mode &^= 0o222
	}
	return virtiofs.Attr{
		Ino:   s.Ino,
		Mode:  mode,
		Nlink: nlink,
		Size:  s.Size,
		Atime: t,
		Mtime: t,
		Ctime: t,
	}
}

func (f *safFS) Stat(name string) (virtiofs.Attr, error) {
	resp, err := f.call("stat", name, "", 0)
	if err != nil {
		return virtiofs.Attr{}, err
	}
	if resp.Stat == nil {
		return virtiofs.Attr{}, virtiofs.ENOENT
	}
	return resp.Stat.toAttr(), nil
}

func (f *safFS) ReadDir(name string) ([]virtiofs.Entry, error) {
	resp, err := f.call("readdir", name, "", 0)
	if err != nil {
		return nil, err
	}
	entries := make([]virtiofs.Entry, len(resp.Entries))
	for i, e := range resp.Entries {
		mode := uint32(virtiofs.ModeRegular)
		if e.IsDir {
			mode = virtiofs.ModeDir
		}
		entries[i] = virtiofs.Entry{
			Name: e.Name,
			Ino:  e.Ino,
			Mode: mode,
		}
	}
	return entries, nil
}

func (f *safFS) Readlink(string) (string, error) { return "", virtiofs.EINVAL }

func openMode(flags virtiofs.OpenFlags) string {
	switch {
	case flags&virtiofs.Truncate != 0:
		return "rwt"
	case flags.Access() == virtiofs.ReadOnly:
		return "r"
	default: // the guest's page cache reads around what a program only writes
		return "rw"
	}
}

func (f *safFS) openFd(name, mode string, create bool) (*safFile, error) {
	if !utf8.ValidString(name) {
		return nil, virtiofs.EINVAL
	}
	fd := f.backend.OpenFd(f.treeURI, name, mode, create)
	if fd < 0 {
		return nil, virtiofs.Errno(-fd)
	}
	return &safFile{f: os.NewFile(uintptr(fd), name)}, nil
}

func (f *safFS) Open(name string, flags virtiofs.OpenFlags) (virtiofs.File, error) {
	file, err := f.openFd(name, openMode(flags), false)
	if err != nil {
		return nil, err // and not a nil *safFile in a File
	}
	return file, nil
}

func (f *safFS) Create(name string, flags virtiofs.OpenFlags, _ uint32, _ virtiofs.Owner) (virtiofs.File, error) {
	mode := openMode(flags)
	if mode == "r" {
		mode = "rw"
	}
	file, err := f.openFd(name, mode, true)
	if err != nil {
		return nil, err
	}
	return file, nil
}

func (f *safFS) Mkdir(name string, _ uint32, _ virtiofs.Owner) error {
	_, err := f.call("mkdir", name, "", 0)
	return err
}

func (f *safFS) Mknod(string, uint32, uint32, virtiofs.Owner) error { return virtiofs.EOPNOTSUPP }
func (f *safFS) Symlink(string, string, virtiofs.Owner) error       { return virtiofs.EOPNOTSUPP }
func (f *safFS) Link(string, string) error                          { return virtiofs.EOPNOTSUPP }

func (f *safFS) Unlink(name string) error {
	_, err := f.call("unlink", name, "", 0)
	return err
}

func (f *safFS) Rmdir(name string) error {
	_, err := f.call("rmdir", name, "", 0)
	return err
}

func (f *safFS) Rename(name, to string, flags uint32) error {
	if flags&virtiofs.RenameExchange != 0 {
		return virtiofs.EOPNOTSUPP
	}
	_, err := f.call("rename", name, to, int(flags))
	return err
}

func (f *safFS) SetAttr(name string, file virtiofs.File, set virtiofs.SetAttr) error {
	if set.Size != nil {
		sf, ok := file.(*safFile)
		if !ok && name != "" {
			var err error
			if sf, err = f.openFd(name, "rw", false); err != nil {
				return err
			}
			defer sf.Close()
		}
		if sf != nil {
			if err := sf.f.Truncate(int64(*set.Size)); err != nil {
				return mapErrno(err)
			}
		}
	}
	// Mode, UID, GID, and timestamps are not directly mutable via SAF; return success
	// so tools like cp, tar, and editors do not fail with spurious EPERM.
	return nil
}

func (f *safFS) StatFS() (virtiofs.StatFS, error) {
	resp, err := f.call("statfs", ".", "", 0)
	if err != nil || resp.StatFS == nil {
		return virtiofs.StatFS{
			BlockSize:       4096,
			Blocks:          1 << 20,
			BlocksFree:      1 << 19,
			BlocksAvailable: 1 << 19,
			NameLength:      255,
		}, nil
	}
	return virtiofs.StatFS{
		BlockSize:       resp.StatFS.BlockSize,
		Blocks:          resp.StatFS.Blocks,
		BlocksFree:      resp.StatFS.BlocksFree,
		BlocksAvailable: resp.StatFS.BlocksAvailable,
		NameLength:      255,
	}, nil
}

// safFile wraps a detached OS file descriptor returned by Android's ContentResolver.
// All ReadAt/WriteAt/Sync/Stat calls go straight to the Linux kernel with zero JNI overhead.
type safFile struct {
	mu sync.Mutex
	f  *os.File
}

func (sf *safFile) ReadAt(p []byte, off int64) (int, error)  { return sf.f.ReadAt(p, off) }
func (sf *safFile) WriteAt(p []byte, off int64) (int, error) { return sf.f.WriteAt(p, off) }
func (sf *safFile) Sync() error                              { return sf.f.Sync() }
func (sf *safFile) Close() error                             { return sf.f.Close() }

func (sf *safFile) Append(p []byte) (int, error) {
	sf.mu.Lock()
	defer sf.mu.Unlock()
	off, err := sf.f.Seek(0, 2)
	if err != nil {
		return 0, mapErrno(err)
	}
	return sf.f.WriteAt(p, off)
}

func (sf *safFile) Stat() (virtiofs.Attr, error) {
	st, err := sf.f.Stat()
	if err != nil {
		return virtiofs.Attr{}, mapErrno(err)
	}
	// Without Ino, "not known": the file has another number here than FS.Stat
	// tells, and roomette takes two numbers for two files (ESTALE).
	return virtiofs.Attr{
		Mode:  virtiofs.ModeRegular | 0o644,
		Nlink: 1,
		Size:  uint64(st.Size()),
		Atime: st.ModTime(),
		Mtime: st.ModTime(),
		Ctime: st.ModTime(),
	}, nil
}

func mapErrno(err error) error {
	var errno syscall.Errno
	if errors.As(err, &errno) {
		return virtiofs.Errno(errno)
	}
	return virtiofs.EIO
}
