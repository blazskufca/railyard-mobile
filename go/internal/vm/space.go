package vm

import (
	"context"
	"fmt"
	"math"
	"os"
	"time"

	"golang.org/x/sys/unix"
)

// A disk's file grows as its guest writes. Once this device's storage is full
// the guest's writes fail, long after its programs were told that they worked,
// and its file system breaks off. So guests are shut down while there is space
// for what they still have to write, which the agent keeps to 64 MiB for each.
// One that writes as fast as it can takes some 200 MiB until it is down.
const (
	// StopSpace is how little may be free before running guests are shut down.
	StopSpace = 384 << 20
	// startSpace has to be free to start a guest or to make a disk. It is more,
	// so that neither has the running guests shut down at once.
	startSpace = StopSpace + 128<<20
	// spaceInterval is short, as a guest may write hundreds of MiB a second.
	spaceInterval = 250 * time.Millisecond
)

// ErrNoSpace says that this device's storage is almost full.
var ErrNoSpace = fmt.Errorf("this device's storage is almost full: free some, until there are %d MiB", startSpace>>20)

// freeSpace is how many bytes this process may still write to dir's file system.
func freeSpace(dir string) int64 {
	var st unix.Statfs_t
	if unix.Statfs(dir, &st) != nil {
		return math.MaxInt64 // not to know is no reason to stop anything
	}
	return int64(st.Bavail) * int64(st.Bsize)
}

func (m *Manager) needSpace() error {
	if m.free() < startSpace {
		return ErrNoSpace
	}
	return nil
}

// watchSpace shuts the guest down when the storage is almost full.
func (m *Manager) watchSpace(ctx context.Context, vm *machine, r *run) {
	tick := time.NewTicker(spaceInterval)
	defer tick.Stop()
	for m.free() >= StopSpace {
		select {
		case <-ctx.Done():
			return
		case <-tick.C:
		}
	}
	vm.mu.Lock()
	r.noSpace = vm.state != Stopping // or else the user stopped it
	vm.mu.Unlock()
	m.stop(vm)
}

// newDiskFile is the file of a disk that is being made. Writes fail while there
// is still space for the guests that run.
type newDiskFile struct {
	*os.File
	needSpace func() error
}

func (f newDiskFile) WriteAt(p []byte, off int64) (int, error) {
	if err := f.needSpace(); err != nil {
		return 0, err
	}
	return f.File.WriteAt(p, off)
}
