package vm

import (
	"archive/tar"
	"bytes"
	"context"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"math/rand/v2"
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
	spec.Network, spec.Localhost = NetworkHost, true
	spec.Ports = []Port{{Proto: "tcp", Host: 8080, Guest: 80}}
	spec.Shares = []Share{{Host: "/secret/folder", Guest: "/mnt/x"}}
	spec.Scripts = map[string]string{"rescue": "exit"}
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
	if len(steps) == 0 {
		t.Error("no export progress")
	} else if !slices.IsSorted(steps) || steps[0] >= 1 || steps[len(steps)-1] != 1 {
		t.Errorf("export progress from %v to %v", steps[0], steps[len(steps)-1])
	}
	if file.Len() > 16<<20 {
		t.Errorf("an empty disk takes %d bytes", file.Len())
	}
	// Import also strips device settings, so check the archive itself.
	z, err := zstd.NewReader(bytes.NewReader(file.Bytes()))
	if err != nil {
		t.Fatal(err)
	}
	r := tar.NewReader(z)
	if h, err := r.Next(); err != nil || h.Name != specFile {
		t.Fatalf("first entry: %v, %v", h, err)
	}
	raw, err := io.ReadAll(r)
	z.Close()
	if err != nil {
		t.Fatal(err)
	}
	if bytes.Contains(raw, []byte("secret")) {
		t.Errorf("a shared folder of this device is in the file: %s", raw)
	}
	var settings Spec
	if err := json.Unmarshal(raw, &settings); err != nil {
		t.Fatal(err)
	}
	if settings.Name != spec.Name || settings.ID != "" || settings.Localhost || len(settings.Ports) != 0 || len(settings.Shares) != 0 {
		t.Errorf("exported settings: %+v", settings)
	}

	during := 0
	got, err := m.Import(t.Context(), bytes.NewReader(file.Bytes()), func(p float64) {
		if during == 0 && p > 0.5 {
			during = len(m.List())
		}
	})
	if err != nil {
		t.Fatal(err)
	}
	if during != 1 {
		t.Errorf("%d kernels while one is imported", during)
	}
	if n := len(m.List()); n != 2 {
		t.Errorf("%d kernels after the import", n)
	}
	if got.ID == info.ID || got.Name != "travel-2" || got.CPUs != 2 || got.DiskGiB != 5 || got.Localhost || got.Ports != nil || got.Shares != nil || got.Scripts["rescue"] != "exit" {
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
		if _, err := disk.ReadAt(a, off); err != nil {
			t.Fatal(err)
		}
		if _, err := copied.ReadAt(b, off); err != nil {
			t.Fatal(err)
		}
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
	if _, err := m.Import(t.Context(), bytes.NewReader(file.Bytes()[:file.Len()/2]), nil); !errors.Is(err, ErrDamaged) {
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

// importWithSpec makes an archive with settings that Export would change.
func importWithSpec(t *testing.T, m *Manager, spec Spec) (Info, error) {
	t.Helper()
	disk, err := os.Open(m.store.disk(spec.ID))
	if err != nil {
		t.Fatal(err)
	}
	defer disk.Close()
	var file bytes.Buffer
	z, err := zstd.NewWriter(&file)
	if err != nil {
		t.Fatal(err)
	}
	if err := errors.Join(writeArchive(t.Context(), z, spec, disk, nil), z.Close()); err != nil {
		t.Fatal(err)
	}
	return m.Import(t.Context(), &file, nil)
}

func TestImportDropsDeviceSettings(t *testing.T) {
	m := open(t, t.TempDir())
	spec := create(t, m, "other", nil).Spec
	spec.Network, spec.Localhost = NetworkHost, true
	spec.Ports = []Port{{Proto: "tcp", Host: 8080, Guest: 80}}
	spec.Shares = []Share{{Host: "/other/device", Guest: "/mnt/x"}}
	got, err := importWithSpec(t, m, spec)
	if err != nil {
		t.Fatal(err)
	}
	if got.Localhost || len(got.Ports) != 0 || len(got.Shares) != 0 {
		t.Errorf("imported device settings: %+v", got.Spec)
	}
}

func TestImportDiskLargerThanItsSettings(t *testing.T) {
	m := open(t, t.TempDir())
	spec := create(t, m, "large", func(s *Spec) { s.DiskGiB = 5 }).Spec
	spec.DiskGiB = 4
	got, err := importWithSpec(t, m, spec)
	if err != nil {
		t.Fatal(err)
	}
	if got.DiskGiB != 5 {
		t.Errorf("a disk of 5 GiB is said to have %d", got.DiskGiB)
	}
}

func TestCheckExt4(t *testing.T) {
	const size = 4 << 30
	le := binary.LittleEndian
	for _, test := range []struct {
		name            string
		blocks, high    uint32
		blockSize, bits uint32
		isGood          bool
	}{
		{name: "as large as the disk", blocks: size >> 12, blockSize: 2, isGood: true},
		{name: "larger", blocks: size>>12 + 1, blockSize: 2},
		{name: "no blocks", blocks: 0, blockSize: 2},
		{name: "blocks of a size that Linux does not have", blocks: 1, blockSize: 7},
		{name: "a block size that overflows", blocks: 1 << 31, blockSize: 0xfffffff6},
		{name: "larger by its high bits", blocks: 1, high: 1, blockSize: 2, bits: 0x80},
		{name: "high bits that do not count", blocks: 1, high: 1, blockSize: 2, isGood: true},
	} {
		begin := make([]byte, superblockEnd)
		super := begin[1024:]
		le.PutUint32(super[4:], test.blocks)
		le.PutUint32(super[0x18:], test.blockSize)
		le.PutUint16(super[0x38:], 0xef53)
		le.PutUint32(super[0x60:], test.bits)
		copy(super[0x78:], "kwdata")
		le.PutUint32(super[0x150:], test.high)
		if err := checkExt4(begin, size); (err == nil) != test.isGood || err != nil && !errors.Is(err, ErrDamaged) {
			t.Errorf("%s: %v", test.name, err)
		}
	}
}

// moved is a copy of the kernel by way of an exported file, which change gets in between.
func moved(t *testing.T, m *Manager, id string, change func(file []byte)) (Info, error) {
	t.Helper()
	var file bytes.Buffer
	if err := m.Export(t.Context(), id, &file, nil); err != nil {
		t.Fatal(err)
	}
	if change != nil {
		change(file.Bytes())
	}
	return m.Import(t.Context(), &file, nil)
}

func TestImportGoodDisks(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	info := create(t, m, "origin", nil)
	check := func(what string) {
		t.Helper()
		got, err := moved(t, m, info.ID, nil)
		if err != nil {
			t.Fatalf("%s: %v", what, err)
		}
		start(t, m, got.ID)
		if out := must(t, m, got.ID, "cat /data/file"); out != "kept" {
			t.Errorf("%s: the file has %q", what, out)
		}
		stop(t, m, got.ID)
	}
	start(t, m, info.ID)
	must(t, m, info.ID, "echo kept > /data/file; sync")
	if err := m.Kill(info.ID); err != nil {
		t.Fatal(err)
	}
	waitState(t, m, info.ID, Stopped)
	disk, err := os.Open(m.store.disk(info.ID))
	if err != nil {
		t.Fatal(err)
	}
	defer disk.Close()
	features := make([]byte, 1)
	if _, err := disk.ReadAt(features, 1024+0x60); err != nil || features[0]&4 == 0 {
		t.Fatalf("the journal of a killed kernel is not to be replayed: %#x, %v", features, err)
	}
	check("killed")

	info.DiskGiB = 6
	if err := m.Update(info.Spec); err != nil {
		t.Fatal(err)
	}
	check("larger than its file system")
	start(t, m, info.ID) // which grows the file system
	stop(t, m, info.ID)
	check("grown")
}

func TestImportBadDisks(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	id := create(t, m, "origin", nil).ID
	disk, err := os.OpenFile(m.store.disk(id), os.O_RDWR, 0)
	if err != nil {
		t.Fatal(err)
	}
	defer disk.Close()
	noise := make([]byte, 4<<20) // does not compress, so the middle of the file is in there
	rand.NewChaCha8([32]byte{}).Read(noise)
	if _, err := disk.WriteAt(noise, 1<<30); err != nil {
		t.Fatal(err)
	}
	refused := func(want string, change func(file []byte)) {
		t.Helper()
		if _, err := moved(t, m, id, change); err == nil || !strings.Contains(err.Error(), want) {
			t.Errorf("not refused with %q: %v", want, err)
		}
	}
	refused("damaged or incomplete: CRC check failed", func(file []byte) { file[len(file)/2] ^= 1 })

	begin := make([]byte, superblockEnd)
	if _, err := disk.ReadAt(begin, 0); err != nil {
		t.Fatal(err)
	}
	for offset, want := range map[int]string{ // in the superblock
		0x38:  "no ext4 file system", // the magic number
		0x78:  "no ext4 file system", // the label
		0x3fc: "checksum of its disk's superblock",
	} {
		bad := bytes.Clone(begin)
		bad[1024+offset] ^= 1
		if _, err := disk.WriteAt(bad, 0); err != nil {
			t.Fatal(err)
		}
		refused(want, nil)
	}
	if _, err := disk.WriteAt(begin, 0); err != nil {
		t.Fatal(err)
	}
	for _, cut := range []struct {
		size int64
		want string
	}{
		{4<<30 - 4096, "smaller than the file system"},
		{superblockEnd - 1, ErrNotExport.Error()},
		{0, ErrNotExport.Error()},
	} {
		if err := disk.Truncate(cut.size); err != nil {
			t.Fatal(err)
		}
		refused(cut.want, nil)
	}

	if n := len(m.List()); n != 1 {
		t.Errorf("%d kernels are left", n)
	}
	if entries, _ := os.ReadDir(m.store.dir("")); len(entries) != 1 {
		t.Errorf("%d directories are left", len(entries))
	}
}
