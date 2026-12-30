package main

import "C"

import (
	"context"
	"errors"
	"os"

	"golang.org/x/sys/unix"

	"railyard-mobile/internal/vm"
)

var transferStop context.CancelFunc // while a kernel is exported or imported, guarded by mu

// railyard_export and railyard_import answer when they are done. The file stays
// the app's.
//
//export railyard_export
func railyard_export(cid *C.char, fd C.int) *C.char {
	return transfer(fd, func(ctx context.Context, m *vm.Manager, f *os.File) (any, error) {
		if err := m.Export(ctx, C.GoString(cid), f, everyPercent(notifyTransferProgress)); err != nil {
			return nil, err
		}
		// Some providers hand out a pipe or a file of their own, which cannot be synced.
		if err := f.Sync(); err != nil && !errors.Is(err, unix.EINVAL) && !errors.Is(err, errors.ErrUnsupported) {
			return nil, err
		}
		return nil, nil
	})
}

//export railyard_import
func railyard_import(fd C.int) *C.char {
	return transfer(fd, func(ctx context.Context, m *vm.Manager, f *os.File) (any, error) {
		return m.Import(ctx, f, everyPercent(notifyTransferProgress))
	})
}

//export railyard_cancel_transfer
func railyard_cancel_transfer() {
	mu.Lock()
	defer mu.Unlock()
	if transferStop != nil {
		transferStop()
	}
}

func transfer(fd C.int, f func(context.Context, *vm.Manager, *os.File) (any, error)) *C.char {
	return ask(func(m *vm.Manager) (any, error) {
		ctx, cancel := context.WithCancel(context.Background())
		defer cancel()
		mu.Lock()
		if transferStop != nil {
			mu.Unlock()
			return nil, errors.New("another export or import is running")
		}
		transferStop = cancel
		mu.Unlock()
		defer func() {
			mu.Lock()
			transferStop = nil
			mu.Unlock()
		}()

		own, err := unix.FcntlInt(uintptr(fd), unix.F_DUPFD_CLOEXEC, 0)
		if err != nil {
			return nil, err
		}
		file := os.NewFile(uintptr(own), "the file")
		defer file.Close()
		return f(ctx, m, file)
	})
}

// everyPercent spares the app the steps in between.
func everyPercent(notify func(float64)) func(float64) {
	last := -1.0
	return func(p float64) {
		if p-last >= 0.01 {
			last = p
			notify(p)
		}
	}
}
