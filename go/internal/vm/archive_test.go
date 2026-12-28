package vm

import (
	"archive/tar"
	"bytes"
	"context"
	"errors"
	"io"
	"os"
	"slices"
	"strings"
	"testing"

	"github.com/klauspost/compress/zstd"
)

func TestExportImport(t *testing.T) {
	m := open(t, t.TempDir())
	spec := Defaults(BusyBox)
	spec.Name, spec.CPUs, spec.DiskGiB = "travel", 2, 5
	spec.Ports = []Port{{Proto: "tcp", Host: 8080, Guest: 80}}
	spec.Shares = []Share{{Host: "/secret/folder", Guest: "/mnt/x"}}
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	mark := []byte("far into the disk")
	disk, err := os.OpenFile(m.store.disk(info.ID), os.O_RDWR, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer disk.Close()
	if _, err := disk.WriteAt(mark, 3<<30+123); err != nil {
		t.Fatal(err)
	}

	var file bytes.Buffer
	var steps []float64
	if err := m.Export(t.Context(), info.ID, &file, func(p float64) { steps = append(steps, p) }); err != nil {
		t.Fatal(err)
	}
	if !slices.IsSorted(steps) || steps[len(steps)-1] != 1 {
		t.Errorf("the progress ends with %v", steps[len(steps)-1])
	}
	if file.Len() > 16<<20 {
		t.Errorf("an empty disk takes %d bytes", file.Len())
	}
	z, _ := zstd.NewReader(bytes.NewReader(file.Bytes()))
	r := tar.NewReader(z)
	r.Next()
	if settings, _ := io.ReadAll(r); bytes.Contains(settings, []byte("secret")) {
		t.Errorf("a shared folder of this device is in the file: %s", settings)
	}
	z.Close()

	got, err := m.Import(t.Context(), bytes.NewReader(file.Bytes()), nil)
	if err != nil {
		t.Fatal(err)
	}
	if got.ID == info.ID || got.Name != "travel-2" || got.CPUs != 2 || got.DiskGiB != 5 || got.Ports != nil || got.Shares != nil {
		t.Errorf("imported as %+v", got.Spec)
	}
	if old := diskUsage(m.store.disk(info.ID)); got.DiskBytes > old+16<<20 {
		t.Errorf("the imported disk takes %d bytes, the old one %d", got.DiskBytes, old)
	}
	copied, err := os.Open(m.store.disk(got.ID))
	if err != nil {
		t.Fatal(err)
	}
	defer copied.Close()
	if st, _ := copied.Stat(); st.Size() != 5<<30 {
		t.Errorf("the imported disk has %d bytes", st.Size())
	}
	for _, off := range []int64{0, 1 << 20, 3 << 30} { // the superblock and the mark
		a, b := make([]byte, 1<<20), make([]byte, 1<<20)
		disk.ReadAt(a, off)
		copied.ReadAt(b, off)
		if !bytes.Equal(a, b) {
			t.Errorf("the disks differ at %d", off)
		}
	}
	start(t, m, got.ID)
	if out := must(t, m, got.ID, "hostname"); out != "travel-2" {
		t.Errorf("the imported kernel is %q", out)
	}
	if err := m.Export(t.Context(), got.ID, io.Discard, nil); !errors.Is(err, ErrActive) {
		t.Errorf("the export of a running kernel: %v", err)
	}
	stop(t, m, got.ID)

	// What goes wrong leaves nothing behind.
	ctx, cancel := context.WithCancel(t.Context())
	if err := m.Export(ctx, info.ID, io.Discard, func(p float64) { cancel() }); !errors.Is(err, context.Canceled) {
		t.Errorf("a cancelled export: %v", err)
	}
	ctx, cancel = context.WithCancel(t.Context())
	if _, err := m.Import(ctx, bytes.NewReader(file.Bytes()), func(float64) { cancel() }); !errors.Is(err, context.Canceled) {
		t.Errorf("a cancelled import: %v", err)
	}
	if _, err := m.Import(t.Context(), bytes.NewReader(file.Bytes()[:file.Len()/2]), nil); !errors.Is(err, io.ErrUnexpectedEOF) {
		t.Errorf("half of a file: %v", err)
	}
	for _, other := range []string{"", "not an export", strings.Repeat("x", 1<<20)} {
		if _, err := m.Import(t.Context(), strings.NewReader(other), nil); !errors.Is(err, ErrNotExport) {
			t.Errorf("another file: %v", err)
		}
	}
	if n := len(m.List()); n != 2 {
		t.Errorf("%d kernels are left", n)
	}
	if entries, _ := os.ReadDir(m.store.dir("")); len(entries) != 2 {
		t.Errorf("%d directories are left", len(entries))
	}
}
