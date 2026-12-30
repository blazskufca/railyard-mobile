package main

import (
	"encoding/json"
	"hash/fnv"
	"io"
	"os"
	"path/filepath"
	"syscall"
	"testing"
	"time"

	"github.com/adrianliechti/roomette/virtiofs"

	"railyard-mobile/internal/vm"
)

// dirSafBackend stands in for Android's SafBridge.
type dirSafBackend struct{ root string }

func inoOf(p string) uint64 {
	h := fnv.New64a()
	_, _ = h.Write([]byte(p))
	v := h.Sum64()
	if v == 0 {
		v = 1
	}
	return v
}

func (b *dirSafBackend) resolve(rel string) string {
	if rel == "" || rel == "." {
		return b.root
	}
	return filepath.Join(b.root, filepath.FromSlash(rel))
}

func (b *dirSafBackend) Call(op, _ string, p1, p2 string, flags int) string {
	encode := func(r safResp) string {
		data, _ := json.Marshal(r)
		return string(data)
	}
	switch op {
	case "stat":
		full := b.resolve(p1)
		st, err := os.Stat(full)
		if err != nil {
			return encode(safResp{OK: false, Errno: int(virtiofs.ENOENT)})
		}
		return encode(safResp{
			OK: true,
			Stat: &safStat{
				Ino:      inoOf(full),
				IsDir:    st.IsDir(),
				Writable: true,
				Size:     uint64(st.Size()),
				MtimeMs:  st.ModTime().UnixMilli(),
			},
		})
	case "readdir":
		full := b.resolve(p1)
		items, err := os.ReadDir(full)
		if err != nil {
			return encode(safResp{OK: false, Errno: int(virtiofs.ENOENT)})
		}
		out := make([]safEntry, 0, len(items))
		for _, it := range items {
			out = append(out, safEntry{
				Name:  it.Name(),
				Ino:   inoOf(filepath.Join(full, it.Name())),
				IsDir: it.IsDir(),
			})
		}
		return encode(safResp{OK: true, Entries: out})
	case "mkdir":
		if err := os.Mkdir(b.resolve(p1), 0o755); err != nil {
			return encode(safResp{OK: false, Errno: int(virtiofs.EEXIST)})
		}
		return encode(safResp{OK: true})
	case "unlink", "rmdir":
		if err := os.Remove(b.resolve(p1)); err != nil {
			return encode(safResp{OK: false, Errno: int(virtiofs.ENOENT)})
		}
		return encode(safResp{OK: true})
	case "rename":
		if flags&int(virtiofs.RenameNoReplace) != 0 {
			if _, err := os.Stat(b.resolve(p2)); err == nil {
				return encode(safResp{OK: false, Errno: int(virtiofs.EEXIST)})
			}
		}
		if err := os.Rename(b.resolve(p1), b.resolve(p2)); err != nil {
			return encode(safResp{OK: false, Errno: int(virtiofs.EIO)})
		}
		return encode(safResp{OK: true})
	case "statfs":
		return encode(safResp{OK: true, StatFS: &safStatFS{BlockSize: 4096, Blocks: 1000, BlocksFree: 500, BlocksAvailable: 500}})
	}
	return encode(safResp{OK: false, Errno: int(virtiofs.ENOSYS)})
}

func (b *dirSafBackend) OpenFd(_ string, rel, mode string, create bool) int {
	full := b.resolve(rel)
	flags := syscall.O_RDONLY
	switch mode {
	case "rw":
		flags = syscall.O_RDWR
	case "rwt":
		flags = syscall.O_RDWR | syscall.O_TRUNC
	}
	if create {
		flags |= syscall.O_CREAT | syscall.O_EXCL
	}
	fd, err := syscall.Open(full, flags, 0o644)
	if err != nil {
		return -int(err.(syscall.Errno))
	}
	return fd
}

func TestSafFSBasicOperations(t *testing.T) {
	dir := t.TempDir()
	fs, err := newSafFS(&dirSafBackend{root: dir}, "content://test/tree/root")
	if err != nil {
		t.Fatalf("newSafFS: %v", err)
	}

	if err := fs.Mkdir("sub", 0o755, virtiofs.Owner{}); err != nil {
		t.Fatalf("Mkdir: %v", err)
	}

	f, err := fs.Create("sub/hello.txt", virtiofs.ReadWrite, 0o644, virtiofs.Owner{})
	if err != nil {
		t.Fatalf("Create: %v", err)
	}
	if _, err := f.WriteAt([]byte("hello saf"), 0); err != nil {
		t.Fatalf("WriteAt: %v", err)
	}
	if err := f.Sync(); err != nil {
		t.Fatalf("Sync: %v", err)
	}
	size := uint64(5)
	if err := fs.SetAttr("sub/hello.txt", f, virtiofs.SetAttr{Size: &size}); err != nil {
		t.Fatalf("SetAttr truncate: %v", err)
	}
	_ = f.Close()

	rf, err := fs.Open("sub/hello.txt", virtiofs.ReadOnly)
	if err != nil {
		t.Fatalf("Open: %v", err)
	}
	buf := make([]byte, 16)
	n, _ := rf.ReadAt(buf, 0)
	_ = rf.Close()
	if string(buf[:n]) != "hello" {
		t.Fatalf("got %q, want %q", string(buf[:n]), "hello")
	}

	if err := fs.Rename("sub/hello.txt", "sub/world.txt", 0); err != nil {
		t.Fatalf("Rename: %v", err)
	}
	entries, err := fs.ReadDir("sub")
	if err != nil || len(entries) != 1 || entries[0].Name != "world.txt" {
		t.Fatalf("ReadDir: %v, %+v", err, entries)
	}
	if err := fs.Unlink("sub/world.txt"); err != nil {
		t.Fatalf("Unlink: %v", err)
	}
	if err := fs.Rmdir("sub"); err != nil {
		t.Fatalf("Rmdir: %v", err)
	}
	if _, err := os.Stat(filepath.Join(dir, "sub")); !os.IsNotExist(err) {
		t.Errorf("the directory after Rmdir: %v", err)
	}
}

// A guest reads through roomette, which has demands of its own on the files.
func TestSafFSInGuest(t *testing.T) {
	m, err := vm.Open(t.TempDir(), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Close()
	dirs := map[string]string{"content://ro": t.TempDir(), "content://rw": t.TempDir()}
	m.SetShareOpener(func(host string) (virtiofs.FS, io.Closer, error) {
		fs, err := newSafFS(&dirSafBackend{root: dirs[host]}, host)
		return fs, nil, err
	})
	os.WriteFile(filepath.Join(dirs["content://ro"], "note"), []byte("hello\n"), 0o644)
	spec := vm.Defaults(vm.BusyBox)
	spec.Name, spec.Network = "saf", vm.NetworkOff
	spec.Shares = []vm.Share{{Host: "content://ro", Guest: "/mnt/ro"}, {Host: "content://rw", Guest: "/mnt/rw", Writable: true}}
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	if err := m.Start(info.ID); err != nil {
		t.Fatal(err)
	}
	wait := func(what string, done func() bool) {
		t.Helper()
		for end := time.Now().Add(30 * time.Second); !done(); time.Sleep(10 * time.Millisecond) {
			if time.Now().After(end) {
				t.Fatalf("no %s", what)
			}
		}
	}
	wait("running guest", func() bool { info, _ := m.Get(info.ID); return info.State == vm.Running })
	if err := m.Console(info.ID).Type("cd /mnt/rw; (cat ../ro/note; cp ../ro/note copy; cat copy; echo x > ../ro/note || echo refused) > out 2> err; mv out done\r"); err != nil {
		t.Fatal(err)
	}
	out := filepath.Join(dirs["content://rw"], "done")
	wait("answer", func() bool { _, err := os.Stat(out); return err == nil })
	if got, _ := os.ReadFile(out); string(got) != "hello\nhello\nrefused\n" {
		errs, _ := os.ReadFile(filepath.Join(dirs["content://rw"], "err"))
		t.Errorf("the guest read %q: %s", got, errs)
	}
}
