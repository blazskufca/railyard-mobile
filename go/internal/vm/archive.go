package vm

import (
	"archive/tar"
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"runtime"
	"time"

	"github.com/klauspost/compress/zstd"
)

// An exported kernel is a .tar.zst file with the two files of its directory:
// vm.json, and after it data.ext4. Any computer can unpack it. The Debian image
// is not in there: vm.json names it, and every railyard can download it.

// ErrNotExport is Import's error for a file that Export did not write.
var ErrNotExport = errors.New("this file is not a kernel that Railyard exported")

// ErrDamaged is Import's error for a file that changed since Export wrote it, or
// that has a disk which Linux would not mount.
var ErrDamaged = errors.New("this file is damaged or incomplete")

// maxSpecBytes is far more than any vm.json has.
const maxSpecBytes = 1 << 20

// Export writes a stopped kernel to w. Its ports, localhost and shared folders
// stay out: they are this device's. progress gets how much is done, from 0 to 1.
func (m *Manager) Export(ctx context.Context, id string, w io.Writer, progress func(float64)) error {
	vm, err := m.findReadable(id)
	if err != nil {
		return err
	}
	spec, err := vm.claim()
	if err != nil {
		return err
	}
	defer vm.setBusy(false)
	disk, err := os.Open(m.store.disk(id))
	if err != nil {
		return err
	}
	defer disk.Close()
	spec.ID, spec.Localhost, spec.Ports, spec.Shares = "", false, nil, nil

	// Half of the CPUs, so that the app and running kernels keep some.
	z, err := zstd.NewWriter(w,
		zstd.WithEncoderConcurrency(max(1, runtime.NumCPU()/2)), zstd.WithConcurrentBlocks(true))
	if err != nil {
		return err
	}
	return errors.Join(writeArchive(ctx, z, spec, disk, progress), z.Close())
}

func writeArchive(ctx context.Context, w io.Writer, spec Spec, disk *os.File, progress func(float64)) error {
	settings, err := json.MarshalIndent(spec, "", "  ")
	if err != nil {
		return err
	}
	st, err := disk.Stat()
	if err != nil {
		return err
	}
	t := tar.NewWriter(w)
	add := func(name string, size int64, r io.Reader) error {
		if err := t.WriteHeader(&tar.Header{Name: name, Mode: 0o600, Size: size, ModTime: time.Now()}); err != nil {
			return err
		}
		_, err := io.CopyBuffer(t, r, make([]byte, 1<<20))
		return err
	}
	if err := add(specFile, int64(len(settings)), bytes.NewReader(settings)); err != nil {
		return err
	}
	if err := add(diskFile, st.Size(), tracked(ctx, disk, st.Size(), progress)); err != nil {
		return err
	}
	return t.Close()
}

// Import makes a kernel of what Export wrote. It gets another name if there is
// a kernel with its own.
func (m *Manager) Import(ctx context.Context, r io.Reader, progress func(float64)) (Info, error) {
	z, err := zstd.NewReader(r)
	if err != nil {
		return Info{}, err
	}
	defer z.Close()
	t := tar.NewReader(z)

	if h, err := t.Next(); err != nil || h.Name != specFile {
		return Info{}, ErrNotExport
	}
	var spec Spec
	if json.NewDecoder(io.LimitReader(t, maxSpecBytes)).Decode(&spec) != nil {
		return Info{}, ErrNotExport
	}
	h, err := t.Next()
	if err != nil || h.Name != diskFile || h.Size < superblockEnd || h.Size > MaxDiskGiB<<30 {
		return Info{}, ErrNotExport
	}
	data := bufio.NewReader(tracked(ctx, exported{t}, h.Size, progress))
	begin, err := data.Peek(superblockEnd)
	if err == nil {
		err = checkExt4(begin, h.Size)
	}
	if err != nil {
		return Info{}, err
	}
	spec.Name, spec.Localhost, spec.Ports, spec.Shares = m.freeName(spec.Name), false, nil, nil
	spec.nameImage()
	return m.add(spec, func(disk string) error {
		f, err := os.OpenFile(disk, os.O_RDWR|os.O_CREATE|os.O_EXCL, 0o600)
		if err != nil {
			return err
		}
		err = writeSparse(newDiskFile{f, m.needSpace}, data, h.Size)
		if err == nil {
			// The checksum of all that was read is at the end of the file.
			_, err = io.Copy(io.Discard, tracked(ctx, exported{z}, 0, nil))
		}
		return errors.Join(err, grow(f, spec.DiskGiB), f.Sync(), f.Close())
	})
}

// exported reads what Export wrote. An error in that is one of the file.
type exported struct{ io.Reader }

func (e exported) Read(p []byte) (int, error) {
	n, err := e.Reader.Read(p)
	if err != nil && err != io.EOF {
		err = fmt.Errorf("%w: %w", ErrDamaged, err)
	}
	return n, err
}

// writeSparse leaves holes where the data is zero.
func writeSparse(f newDiskFile, r io.Reader, size int64) error {
	block, zeros := make([]byte, 64<<10), make([]byte, 64<<10)
	for off := int64(0); off < size; {
		n := min(int64(len(block)), size-off)
		if _, err := io.ReadFull(r, block[:n]); err != nil {
			return err
		}
		if !bytes.Equal(block[:n], zeros[:n]) {
			if _, err := f.WriteAt(block[:n], off); err != nil {
				return err
			}
		}
		off += n
	}
	return f.Truncate(size)
}

// tracked is r until ctx ends. progress may be nil.
func tracked(ctx context.Context, r io.Reader, size int64, progress func(float64)) io.Reader {
	return &trackedReader{ctx, r, counter{total: size, report: progress}}
}

type trackedReader struct {
	ctx context.Context
	r   io.Reader
	counter
}

func (t *trackedReader) Read(p []byte) (int, error) {
	if err := t.ctx.Err(); err != nil {
		return 0, err
	}
	n, err := t.r.Read(p)
	t.counter.Write(p[:n])
	return n, err
}
