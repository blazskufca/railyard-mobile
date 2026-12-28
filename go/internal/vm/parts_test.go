package vm

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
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
		"Debian's memory":      func(s *Spec) { s.Guest, s.MemoryMiB = Debian, 128 },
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
		"user with a command":  func(s *Spec) { s.Guest, s.MemoryMiB, s.User = Debian, 256, "$(id)" },
		"user that is an ID":   func(s *Spec) { s.Guest, s.MemoryMiB, s.User = Debian, 256, "1000" },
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

func TestLoadSkipsWhatIsBroken(t *testing.T) {
	dir := t.TempDir()
	m := open(t, dir)
	good, broken := create(t, m, "good", nil), create(t, m, "broken", nil)
	m.Close()
	os.WriteFile(filepath.Join(dir, "vms", broken.ID, specFile), []byte("{"), 0o600)
	half := filepath.Join(dir, "vms", partial+"0123456789abcdef")
	os.Mkdir(half, 0o700)

	m, err := Open(dir, nil)
	if m == nil {
		t.Fatal(err)
	}
	defer m.Close()
	if err == nil || !strings.Contains(err.Error(), broken.ID) {
		t.Errorf("the broken kernel: %v", err)
	}
	if l := m.List(); len(l) != 1 || l[0].ID != good.ID {
		t.Errorf("loaded %v", l)
	}
	if _, err := os.Stat(half); err == nil {
		t.Error("a kernel that was not finished is still there")
	}
	if _, err := os.Stat(filepath.Join(dir, "vms", broken.ID, diskFile)); err != nil {
		t.Errorf("the broken kernel's disk: %v", err)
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
	if err := copySparse(dst, src); err != nil {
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
	body := bytes.Repeat([]byte("image"), 1000)
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.Write(body) }))
	defer srv.Close()
	sum := sha256.Sum256(body)
	i := newImages(t.TempDir())
	i.url = srv.URL
	if err := i.fetch(t.Context(), nil); err == nil || !strings.Contains(err.Error(), "checksum") || i.have() {
		t.Errorf("an image with the wrong checksum: %v, kept: %v", err, i.have())
	}
	i.sum = hex.EncodeToString(sum[:])
	var last float64
	if err := i.fetch(t.Context(), func(p float64) { last = p }); err != nil || !i.have() || last != 1 {
		t.Errorf("%v, kept: %v, progress %v", err, i.have(), last)
	}
	if left, _ := filepath.Glob(filepath.Join(i.dir, ".partial-*")); len(left) > 0 {
		t.Errorf("left behind: %v", left)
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
