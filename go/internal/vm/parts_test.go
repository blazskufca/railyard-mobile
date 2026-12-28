package vm

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"slices"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/klauspost/compress/zstd"
)

func TestParsePorts(t *testing.T) {
	got, err := ParsePorts("8080:80, 5353:53/udp\n22")
	want := []Port{{"tcp", 8080, 80}, {"udp", 5353, 53}, {"tcp", 22, 22}}
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("%v, %v", got, err)
	}
	if again, err := ParsePorts(FormatPorts(got)); err != nil || !reflect.DeepEqual(again, want) {
		t.Errorf("formatted and read again: %v, %v", again, err)
	}
	for _, bad := range []string{"0:80", "80:0", "70000:1", "a:b", "80/sctp", "1:2:3", ":80", "80:"} {
		if got, err := ParsePorts(bad); err == nil {
			t.Errorf("%q is %v", bad, got)
		}
	}
}

func TestParseShares(t *testing.T) {
	text := "/home/me/a b:/mnt/a\n\n /srv/x:y:/mnt/y:rw \n/etc:/mnt/etc:ro"
	want := []Share{
		{Host: "/home/me/a b", Guest: "/mnt/a", Writable: true},
		{Host: "/srv/x:y", Guest: "/mnt/y", Writable: true},
		{Host: "/etc", Guest: "/mnt/etc", Writable: false},
	}
	got, err := ParseShares(text)
	if err != nil || !reflect.DeepEqual(got, want) {
		t.Errorf("%v, %v", got, err)
	}
	if again, err := ParseShares(FormatShares(got)); err != nil || !reflect.DeepEqual(again, want) {
		t.Errorf("formatted and read again: %v, %v", again, err)
	}
	for _, bad := range []string{"/home", ":/mnt", "/home:"} {
		if got, err := ParseShares(bad); err == nil {
			t.Errorf("%q is %v", bad, got)
		}
	}
}

func TestValidate(t *testing.T) {
	good := Defaults(BusyBox)
	good.Name = "web-1"
	if err := good.Validate(); err != nil {
		t.Fatal(err)
	}
	safGood := good
	safGood.Shares = []Share{{Host: "content://com.android.externalstorage.documents/tree/primary%3ADocuments", Guest: "/mnt/Documents", Label: "Documents", Writable: true}}
	if err := safGood.Validate(); err != nil {
		t.Fatalf("SAF share should be valid: %v", err)
	}
	for name, change := range map[string]func(*Spec){
		"no name":              func(s *Spec) { s.Name = "" },
		"name with a space":    func(s *Spec) { s.Name = "a b" },
		"name that is a path":  func(s *Spec) { s.Name = "../x" },
		"name with a newline":  func(s *Spec) { s.Name = "a\nb" },
		"long name":            func(s *Spec) { s.Name = strings.Repeat("a", 33) },
		"guest":                func(s *Spec) { s.Guest = "plan9" },
		"memory":               func(s *Spec) { s.MemoryMiB = 16 },
		"Debian's memory":      func(s *Spec) { s.Guest, s.MemoryMiB, s.Image = Debian, 128, imageSum },
		"CPUs":                 func(s *Spec) { s.CPUs = 17 },
		"disk":                 func(s *Spec) { s.DiskGiB = 1 },
		"network":              func(s *Spec) { s.Network = "" },
		"port without network": func(s *Spec) { s.Network, s.Ports = NetworkOff, []Port{{"tcp", 1, 1}} },
		"port twice":           func(s *Spec) { s.Ports = []Port{{"tcp", 1, 1}, {"tcp", 1, 2}} },
		"relative share":       func(s *Spec) { s.Shares = []Share{{Host: "home", Guest: "/mnt"}} },
		"share over the root":  func(s *Spec) { s.Shares = []Share{{Host: "/home", Guest: "/"}} },
		"share with a command": func(s *Spec) { s.Shares = []Share{{Host: "/home", Guest: "/mnt/$(id)"}} },
		"share with a space":   func(s *Spec) { s.Shares = []Share{{Host: "/home", Guest: "/mnt/a b"}} },
		"share that goes up":   func(s *Spec) { s.Shares = []Share{{Host: "/home", Guest: "/mnt/../etc"}} },
		"user of BusyBox":      func(s *Spec) { s.User = "ada" },
		"user with a command":  func(s *Spec) { s.Guest, s.MemoryMiB, s.Image, s.User = Debian, 256, imageSum, "$(id)" },
		"user that is an ID":   func(s *Spec) { s.Guest, s.MemoryMiB, s.Image, s.User = Debian, 256, imageSum, "1000" },
		"another image":        func(s *Spec) { s.Guest, s.MemoryMiB, s.Image = Debian, 256, "0123" },
		"shares at one place":  func(s *Spec) { s.Shares = []Share{{Host: "/a", Guest: "/mnt"}, {Host: "/b", Guest: "/mnt"}} },
	} {
		s := good
		change(&s)
		if s.Validate() == nil {
			t.Errorf("%s: no error", name)
		}
	}
}

func TestConsoleKeepsTheNewest(t *testing.T) {
	c := newConsole()
	ctx := context.Background()
	c.Write([]byte("one"))
	out, pos, _ := c.Next(ctx, 0)
	if string(out) != "one" || pos != 3 {
		t.Fatalf("%q at %d", out, pos)
	}
	c.Write([]byte("two"))
	if out, pos, _ = c.Next(ctx, pos); string(out) != "two" || pos != 6 {
		t.Fatalf("%q at %d", out, pos)
	}
	for i := range 40 {
		c.Write(bytes.Repeat([]byte{byte('a' + i%26)}, 32<<10))
	}
	c.Write([]byte("end"))
	out, end, _ := c.Next(ctx, pos)
	if len(out) != consoleKeep || !bytes.HasSuffix(out, []byte("end")) || end != c.End() {
		t.Errorf("%d bytes to %d of %d", len(out), end, c.End())
	}
}

func TestDamagedKernels(t *testing.T) {
	dir := t.TempDir()
	m := open(t, dir)
	good, invalid, broken := create(t, m, "good", nil), create(t, m, "invalid", nil), create(t, m, "broken", nil)
	spec := invalid.Spec
	spec.MemoryMiB = 1
	if err := m.store.save(spec); err != nil {
		t.Fatal(err)
	}
	m.Close()
	os.WriteFile(filepath.Join(dir, "vms", broken.ID, specFile), []byte("{"), 0o600)
	half := filepath.Join(dir, "vms", partial+"0123456789abcdef")
	os.Mkdir(half, 0o700)

	m = open(t, dir)
	l := m.List()
	if len(l) != 3 || l[0].ID != good.ID || l[1].ID != invalid.ID || l[2].ID != broken.ID {
		t.Fatalf("loaded %v", l)
	}
	if _, err := os.Stat(half); err == nil {
		t.Error("a kernel that was not finished is still there")
	}

	// Settings that are not valid can be corrected.
	if l[1].State != Stopped || !strings.Contains(l[1].Reason, "memory") {
		t.Errorf("the invalid kernel is %s (%s)", l[1].State, l[1].Reason)
	}
	var problem *Problem
	if err := m.Start(invalid.ID); !errors.As(err, &problem) || problem.Field != "memory" {
		t.Errorf("starting the invalid kernel: %v", err)
	}
	if err := m.Update(invalid.Spec); err != nil {
		t.Error(err)
	}
	if info, _ := m.Get(invalid.ID); info.Reason != "" {
		t.Errorf("the corrected kernel says %q", info.Reason)
	}
	start(t, m, invalid.ID)

	// Of one whose settings cannot be read, all that is left is to delete it.
	if l[2].State != Broken || l[2].Reason == "" || l[2].DiskBytes == 0 {
		t.Errorf("the broken kernel is %+v", l[2])
	}
	_, cloned := m.Clone(broken.ID, "copy")
	for what, err := range map[string]error{
		"start":  m.Start(broken.ID),
		"update": m.Update(l[2].Spec),
		"export": m.Export(t.Context(), broken.ID, io.Discard, nil),
		"clone":  cloned,
	} {
		if !errors.Is(err, ErrBroken) {
			t.Errorf("%s of the broken kernel: %v", what, err)
		}
	}
	if err := m.Delete(broken.ID); err != nil {
		t.Error(err)
	}
	if _, err := os.Stat(m.store.dir(broken.ID)); err == nil || len(m.List()) != 2 {
		t.Error("the broken kernel was not deleted")
	}
}

// A Debian kernel names the image that its disk was made on, wherever it goes.
func TestImageOfKernel(t *testing.T) {
	dir := t.TempDir()
	m := open(t, dir)
	spec := Defaults(Debian)
	spec.Name = "deb"
	info, err := m.Create(spec)
	if err != nil || info.Image != imageSum {
		t.Fatalf("created on %q: %v", info.Image, err)
	}
	spec = info.Spec
	spec.CPUs, spec.Image = 2, "" // as the app sends it, which does not know of images
	if err := m.Update(spec); err != nil {
		t.Fatal(err)
	}
	if spec, err := m.store.read(info.ID); err != nil || spec.CPUs != 2 || spec.Image != imageSum {
		t.Errorf("updated to %+v: %v", spec, err)
	}

	// Kernels and exports from before images were named are of the first one.
	if err := m.store.save(spec); err != nil {
		t.Fatal(err)
	}
	m.Close()
	m = open(t, dir)
	if info, _ := m.Get(info.ID); info.Image != firstImageSum || info.Reason != "" {
		t.Errorf("an older kernel is on %q (%s)", info.Image, info.Reason)
	}
	for image, want := range map[string]string{"": "", firstImageSum: "", "another": "image"} {
		spec.Image = image
		disk, _ := os.Open(m.store.disk(info.ID))
		var file bytes.Buffer
		z, _ := zstd.NewWriter(&file)
		if err := errors.Join(writeArchive(t.Context(), z, spec, disk, nil), z.Close(), disk.Close()); err != nil {
			t.Fatal(err)
		}
		got, err := m.Import(t.Context(), &file, nil)
		var problem *Problem
		if errors.As(err, &problem); want == "" && (err != nil || got.Image != firstImageSum) ||
			want != "" && (problem == nil || problem.Field != want) {
			t.Errorf("a file that names the image %q: on %q, %v", image, got.Image, err)
		}
	}
}

func TestCopySparse(t *testing.T) {
	dir := t.TempDir()
	src, _ := os.Create(filepath.Join(dir, "src"))
	dst, _ := os.Create(filepath.Join(dir, "dst"))
	defer src.Close()
	defer dst.Close()
	src.WriteAt([]byte("start"), 0)
	src.WriteAt([]byte("middle"), 40<<20)
	src.Truncate(100 << 20)
	full := errors.New("full")
	if err := copySparse(newDiskFile{dst, func() error { return full }}, src); !errors.Is(err, full) {
		t.Errorf("without space: %v", err)
	}
	if err := copySparse(newDiskFile{dst, func() error { return nil }}, src); err != nil {
		t.Fatal(err)
	}
	a, _ := os.ReadFile(src.Name())
	b, _ := os.ReadFile(dst.Name())
	if !bytes.Equal(a, b) {
		t.Error("the copy differs")
	}
	if n := diskUsage(dst.Name()); n > 1<<20 {
		t.Errorf("the copy takes %d bytes", n)
	}
}

func TestFetchImage(t *testing.T) {
	body := bytes.Repeat([]byte("image"), 100_000)
	var asked []string
	cut := false // the connection breaks halfway
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		asked = append(asked, r.Header.Get("Range"))
		if cut {
			w.Header().Set("Content-Length", strconv.Itoa(len(body)))
			w.Write(body[:len(body)/2])
			return
		}
		http.ServeContent(w, r, "", time.Time{}, bytes.NewReader(body))
	}))
	defer srv.Close()
	sum := sha256.Sum256(body)
	i := newImages(t.TempDir())
	i.url, i.sum = srv.URL, strings.Repeat("0", 64)
	if err := i.fetch(t.Context(), nil); err == nil || !strings.Contains(err.Error(), "checksum") || i.have() {
		t.Errorf("an image with the wrong checksum: %v, kept: %v", err, i.have())
	}

	i.sum, cut = hex.EncodeToString(sum[:]), true
	if err := i.fetch(t.Context(), nil); !errors.Is(err, io.ErrUnexpectedEOF) || i.have() {
		t.Errorf("half of an image: %v, kept: %v", err, i.have())
	}
	st, err := os.Stat(i.partial())
	if err != nil {
		t.Fatal(err)
	}
	cut = false
	var steps []float64
	if err := i.fetch(t.Context(), func(p float64) { steps = append(steps, p) }); err != nil || !i.have() {
		t.Fatalf("%v, kept: %v", err, i.have())
	}
	if want := fmt.Sprintf("bytes=%d-", st.Size()); st.Size() == 0 || asked[len(asked)-1] != want {
		t.Errorf("asked for %q, not %q", asked[len(asked)-1], want)
	}
	if !slices.IsSorted(steps) || steps[0] < 0.4 || steps[len(steps)-1] != 1 {
		t.Errorf("progress from %v to %v", steps[0], steps[len(steps)-1])
	}
	if got, _ := os.ReadFile(i.path()); !bytes.Equal(got, body) {
		t.Error("the image differs")
	}

	// What is left of another file does not stay in the way.
	os.Remove(i.path())
	os.WriteFile(i.partial(), make([]byte, len(body)), 0o600)
	if err := i.fetch(t.Context(), nil); err == nil {
		t.Error("another file became the image")
	}
	if err := i.fetch(t.Context(), nil); err != nil || !i.have() {
		t.Errorf("after another file: %v", err)
	}
	if files, _ := os.ReadDir(i.dir); len(files) != 1 {
		t.Errorf("left behind: %v", files)
	}
}

func TestConsoleReset(t *testing.T) {
	for _, test := range []struct{ name, output, want string }{
		{"at the shell", "$ ", leaveScreen},
		{"after a program", enterProgram + "vi" + leaveProgram + "$ ", leaveScreen},
		{"in a program", "$ vi\r\n" + enterProgram + "~", leaveProgram},
	} {
		c := newConsole()
		io.WriteString(c, test.output)
		c.reset()
		out, _, _ := c.Next(t.Context(), 0)
		if want := test.output + test.want + resetModes; string(out) != want {
			t.Errorf("%s: %q, want %q", test.name, out, want)
		}
	}
}
