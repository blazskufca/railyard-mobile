package vm

import (
	"errors"
	"fmt"
	"io"
	"os"

	"github.com/adrianliechti/roomette"
	"golang.org/x/sys/unix"
)

// newDisk makes a sparse ext4 data disk. The guest grows its file system to
// the disk's size when it boots.
func newDisk(path string, gib int) error {
	template, err := roomette.DataDiskTemplate(roomette.Bundle)
	if err != nil {
		return err
	}
	f, err := os.OpenFile(path, os.O_RDWR|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	return errors.Join(roomette.Seed(f, template), grow(f, gib), f.Close())
}

func growDisk(path string, gib int) error {
	f, err := os.OpenFile(path, os.O_RDWR, 0)
	if err != nil {
		return err
	}
	return errors.Join(grow(f, gib), f.Close())
}

// grow never makes the disk smaller, which would cut its file system.
func grow(f *os.File, gib int) error {
	st, err := f.Stat()
	if err != nil {
		return err
	}
	if size := int64(gib) << 30; size > st.Size() {
		return f.Truncate(size)
	}
	return nil
}

// cloneDisk copies a disk that no guest has open. File systems such as Btrfs
// and XFS share the blocks until one side changes them; elsewhere only the
// parts that hold data are copied.
func cloneDisk(from, to string, needSpace func() error) error {
	src, err := os.Open(from)
	if err != nil {
		return err
	}
	defer src.Close()
	dst, err := os.OpenFile(to, os.O_RDWR|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	if err = unix.IoctlFileClone(int(dst.Fd()), int(src.Fd())); err != nil {
		err = copySparse(newDiskFile{dst, needSpace}, src)
	}
	return errors.Join(err, dst.Sync(), dst.Close())
}

func copySparse(dst newDiskFile, src *os.File) error {
	st, err := src.Stat()
	if err != nil {
		return err
	}
	if err := dst.Truncate(st.Size()); err != nil {
		return err
	}
	for off := int64(0); off < st.Size(); {
		data, err := unix.Seek(int(src.Fd()), off, unix.SEEK_DATA)
		if errors.Is(err, unix.ENXIO) {
			return nil // only a hole is left
		}
		if err != nil {
			return fmt.Errorf("copy %s: %w", src.Name(), err)
		}
		hole, err := unix.Seek(int(src.Fd()), data, unix.SEEK_HOLE)
		if err != nil {
			return fmt.Errorf("copy %s: %w", src.Name(), err)
		}
		if _, err := io.Copy(io.NewOffsetWriter(dst, data), io.NewSectionReader(src, data, hole-data)); err != nil {
			return err
		}
		off = hole
	}
	return nil
}

// diskUsage is the space that the file takes, not its size.
func diskUsage(path string) int64 {
	var st unix.Stat_t
	if unix.Stat(path, &st) != nil {
		return 0
	}
	return st.Blocks * 512
}
