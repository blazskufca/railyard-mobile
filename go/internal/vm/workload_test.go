package vm

import (
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/adrianliechti/roomette"
)

// workload is what the guest does in each round, in a directory of its own.
// Together with TestWorkload's own steps it is meant to reach every part of the
// engine: no program here matters by itself.
var workload = []struct{ name, script string }{
	{"processes", `for i in $(seq 500); do /bin/true; done
for i in $(seq 50); do echo $i | cat | tr 1 2 | wc -c; done
for i in 1 2 3; do dpkg -l; apt-cache policy; perl -MPOSIX -MData::Dumper -e 1; done`},
	{"text", `find /usr /etc -type f | sed 's|/[^/]*$||' | sort | uniq -c | sort -rn | awk '{ n += $1 } END { print n, NR }'
grep -rlE 'Copyright|License' /usr/share/doc | wc -l
perl -e 'my %h; $h{$_ % 5000} .= $_ for 1..300000; print length join "", values %h'`},
	{"pipes", `yes | head -c 40000000 | tr y z | wc -c
python3 -c '
import os
a, b = os.pipe(), os.pipe()
if os.fork() == 0:
    for _ in range(20000): os.write(b[1], os.read(a[0], 1))
    os._exit(0)
for _ in range(20000): os.write(a[1], b"x"); os.read(b[0], 1)
os.wait()'`},
	{"compile", `for i in $(seq 12); do cat > f$i.c <<END
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
static int compare(const void *a, const void *b) { return *(int *)a - *(int *)b; }
double f$i(int n) {
	int *v = malloc(n * sizeof *v); double *m = calloc(n, sizeof *m), sum = 0; char text[64];
	for (int i = 0; i < n; i++) { v[i] = (i * 7919 + $i) % n; m[i] = sin(i) * v[i]; }
	qsort(v, n, sizeof *v, compare);
	for (int k = 0; k < 20; k++) for (int i = 0; i < n; i++) sum += m[i] * v[i] + sqrt(i);
	for (int i = 0; i < n / 10; i++) { snprintf(text, sizeof text, "%d %f", v[i], m[i]); sum += strlen(text); }
	free(v); free(m); return sum;
}
END
done
{ echo '#include <stdio.h>'; for i in $(seq 12); do echo "double f$i(int);"; done
echo 'int main(void) { double s = 0;'; for i in $(seq 12); do echo "s += f$i(100000);"; done
echo 'printf("%f\n", s); }'; } > main.c
printf 'CFLAGS = -O2 -g\nmain: main.o %s\n\t$(CC) -o $@ $^ -lm\n' "$(seq -f f%g.o -s ' ' 12)" > Makefile
make -j4 && ./main`},
	{"python", `python3 -c '
import collections, decimal, hashlib, json, re, subprocess, threading, zlib
data = [{"id": i, "name": f"name {i}", "tags": [str(i % 7)] * 3, "x": i / 3} for i in range(20000)]
text = json.dumps(data); assert json.loads(text) == data
print(len(re.findall(r"name (\d+)5", text)), collections.Counter(text).most_common(3))
print(hashlib.sha256(text.encode()).hexdigest(), len(zlib.compress(text.encode())))
print(sum(decimal.Decimal(i) / 7 for i in range(20000)), sorted(data, key=lambda d: -d["x"])[0])
threads = [threading.Thread(target=lambda: sum(i * i for i in range(200000))) for _ in range(4)]
[t.start() for t in threads]; [t.join() for t in threads]
[subprocess.run(["true"]) for _ in range(50)]'`},
	{"node", `node -e '
class P { constructor(x) { this.x = x; } add(o) { return new P(this.x + o.x); } }
let p = new P(0); for (let i = 0; i < 3e6; i++) p = p.add(new P(i & 3));
const a = new Float64Array(1e6).map((_, i) => Math.sin(i)); a.sort();
const o = Object.fromEntries([...Array(50000).keys()].map(i => ["k" + i, { i, s: String(i) }]));
const s = JSON.stringify(o); JSON.parse(s); const m = new Map(Object.entries(o));
const fs = require("fs"); for (let i = 0; i < 200; i++) fs.writeFileSync("n" + i, s.slice(0, i * 50));
let n = 0; const tick = () => ++n < 20000 ? setImmediate(tick) : console.log(p.x, a[0], m.size, s.replace(/\d+/g, "").length); tick();'`},
	{"sqlite", `sqlite3 db "CREATE TABLE t(id INTEGER PRIMARY KEY, a TEXT, b INT);
WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 100000) INSERT INTO t SELECT i, 'text ' || i, i * 7919 % 1000 FROM n;
CREATE INDEX t_b ON t(b); SELECT b, count(*), max(a) FROM t GROUP BY b ORDER BY 3 DESC LIMIT 5;
SELECT count(*) FROM t x JOIN t y ON x.b = y.id WHERE y.a LIKE '%9%';"
for i in $(seq 40); do echo "INSERT INTO t(a, b) VALUES('one', $i);"; done | sqlite3 db`},
	{"git", `git init -q r && cd r && git config user.email a@example.com && git config user.name a
for i in $(seq 400); do mkdir -p d$((i % 20)); seq $i $((i + 200)) > d$((i % 20))/$i; done
git add . && git commit -qm one && sed -i s/5/five/ d*/* && git diff --stat | tail -1 && git commit -qam two
git checkout -qb side HEAD~1 && git checkout -q - && git log -p | wc -l && git gc -q && git clone -q . ../clone && git status -s`},
	{"compress", `tar -cf t /usr/lib/python3* && gzip -1k t && gunzip -c t.gz | cmp - t && zstd -q t && zstd -qdc t.zst | cmp - t
head -c 4000000 t | xz -1 | xz -d | sha256sum && sha256sum t && md5sum t
openssl enc -aes-256-ctr -pass pass:x -pbkdf2 -in t | openssl dgst -sha3-256`},
	{"disk", `cp -r /usr/share/doc /usr/lib/python3* . && sync && du -s . && find . -name '*.py' -exec cat {} + | wc && rm -r doc && sync
dd if=/dev/zero of=big bs=1M count=150 conv=fsync && dd if=big of=/dev/null bs=4k iflag=direct count=5000
for i in $(seq 100); do dd if=/dev/urandom of=big bs=4k seek=$((i * 97)) count=1 conv=notrunc,fdatasync; done`},
	{"memory", `python3 -c '
import mmap
b = bytearray(300 << 20)
for i in range(0, len(b), 4096): b[i] = 1
c = bytes(b); del b
with open("m", "wb") as f: f.write(c[:40 << 20])
with open("m", "r+b") as f:
    m = mmap.mmap(f.fileno(), 0)
    for i in range(0, len(m), 4096): m[i] = 2
    m.flush()'`},
	{"share", `mkdir /mnt/share/w && cd /mnt/share/w && for i in $(seq 400); do echo $i > $i; done && cat * | wc && ls -la | tail -1
for i in $(seq 100); do mv $i m$i && stat m$i; done && git init -q . && git add . && git status -s | wc -l
dd if=/dev/zero of=big bs=1M count=100 && cat big | wc -c && python3 -c '
import os, random
f = os.open("big", os.O_RDWR)
for _ in range(2000): os.pwrite(f, os.pread(f, 4096, random.randrange(100 << 20)), random.randrange(100 << 20))
os.fsync(f)'
cd .. && rm -r w`},
	{"network", `python3 -c '
import socket, sys
def ask(send, size=0):
    s = socket.create_connection((sys.argv[1], int(sys.argv[2]))); s.sendall(b"POST /%d HTTP/1.0\r\nContent-Length: %d\r\n\r\n" % (size, len(send)) + send)
    n = 0
    while b := s.recv(65536): n += len(b)
    assert n >= size, n
for _ in range(3): ask(b"", 60 << 20)
ask(bytes(60 << 20))
for _ in range(300): ask(b"x", 100)' $HOST $PORT`},
	{"screen", `for f in $(seq 150); do printf '\033[H'; for y in $(seq 24); do printf '\033[%d;1H\033[3%dmline %d of frame %d \033[0m%040d' $y $((y % 8)) $y $f $f; done; sleep 0.01; done > /dev/hvc0
{ ls -lR --color=always /usr/lib | head -15000; find /usr | head -15000; } > /dev/hvc0`},
}

// TestWorkload is what people do in a Debian kernel, for profile-go.sh to see
// where the engine spends its time. RAILYARD_WORKLOAD says how many rounds.
func TestWorkload(t *testing.T) {
	rounds, _ := strconv.Atoi(os.Getenv("RAILYARD_WORKLOAD"))
	if rounds == 0 {
		t.Skip("set RAILYARD_WORKLOAD=1 for one round, which downloads Debian and 150 MB of packages")
	}
	m := open(t, t.TempDir())
	fetchImage(t, m)
	host := serveBytes(t)
	guestPort := freePort(t)
	spec := Defaults(Debian)
	spec.Name, spec.Network = "work", NetworkHost
	spec.Shares = []Share{{Host: t.TempDir(), Guest: "/mnt/share", Writable: true}}
	spec.Ports = []Port{{"tcp", guestPort, 8000, false}}
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	id := info.ID

	took := map[string]time.Duration{}
	var steps []string
	defer func() {
		for _, name := range steps {
			t.Logf("%-9s %7d ms", name, took[name].Milliseconds())
		}
	}()
	step := func(name string, do func()) {
		began := time.Now()
		do()
		if _, ok := took[name]; !ok {
			steps = append(steps, name)
		}
		took[name] += time.Since(began)
	}
	run := func(script string) {
		t.Helper()
		if out, status := shFor(t, m, id, 30*time.Minute, script); status != 0 {
			t.Fatalf("exited with %d: %s", status, out[max(0, len(out)-2000):])
		}
	}
	boot := func() {
		if err := m.Start(id); err != nil {
			t.Fatal(err)
		}
		waitState(t, m, id, Running)
		run("true")
	}

	step("boot", boot)
	step("install", func() {
		run("export DEBIAN_FRONTEND=noninteractive; { apt-get -q update && apt-get -qy install --no-install-recommends gcc git libc6-dev make nodejs openssl python3 sqlite3 xz-utils zstd; } > /tmp/log 2>&1 || { tail /tmp/log; false; }")
	})
	for round := range rounds {
		for _, w := range workload {
			// From a file, as a console takes no long lines. Each has its own, as
			// the guest may trust what it knows of a shared file for a second.
			script := fmt.Sprintf("set -e\nexport HOST=%s PORT=%d\nrm -rf /root/w && mkdir /root/w && cd /root/w\n%s\n", roomette.HostIP, host, w.script)
			if err := os.WriteFile(filepath.Join(spec.Shares[0].Host, w.name), []byte(script), 0o644); err != nil {
				t.Fatal(err)
			}
			step(w.name, func() { run("bash /mnt/share/" + w.name + " > /tmp/log 2>&1 || { tail /tmp/log; false; }") })
		}
		step("serve", func() {
			run("(cd /usr/share/doc && python3 -m http.server > /dev/null 2>&1 & echo $! > /tmp/server); until (: < /dev/tcp/127.0.0.1/8000) 2> /dev/null; do sleep 0.1; done")
			for range 100 {
				resp, err := http.Get(fmt.Sprintf("http://127.0.0.1:%d/", guestPort))
				if err != nil {
					t.Fatal(err)
				}
				io.Copy(io.Discard, resp.Body)
				resp.Body.Close()
			}
			run("kill $(cat /tmp/server)")
		})
		step("typing", func() {
			for range 200 {
				m.Console(id).Type("x")
				time.Sleep(10 * time.Millisecond)
			}
			m.Console(id).Type("\x15") // Ctrl+U
			run("true")
		})
		step("idle", func() { time.Sleep(3 * time.Second) })
		step("stop", func() { stop(t, m, id) })
		step("export", func() {
			file, err := os.Create(filepath.Join(t.TempDir(), "export"))
			if err != nil {
				t.Fatal(err)
			}
			defer func() { file.Close(); os.Remove(file.Name()) }()
			if err := m.Export(t.Context(), id, file, nil); err != nil {
				t.Fatal(err)
			}
			if _, err := file.Seek(0, io.SeekStart); err != nil {
				t.Fatal(err)
			}
			copied, err := m.Import(t.Context(), file, nil)
			if err != nil {
				t.Fatal(err)
			}
			if err := m.Delete(copied.ID); err != nil {
				t.Fatal(err)
			}
		})
		if round+1 == rounds {
			break
		}
		// Several CPUs work in another way than one, in every second round.
		info, err := m.Get(id)
		if err != nil {
			t.Fatal(err)
		}
		info.CPUs = 5 - info.CPUs
		if err := m.Update(info.Spec); err != nil {
			t.Fatal(err)
		}
		step("boot", boot)
	}
}

// serveBytes answers on this computer: /5 with 5 bytes, after what it is sent.
func serveBytes(t *testing.T) int {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	server := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.Copy(io.Discard, r.Body)
		size, _ := strconv.Atoi(strings.TrimPrefix(r.URL.Path, "/"))
		for chunk := make([]byte, 64<<10); size > 0; size -= len(chunk) {
			if _, err := w.Write(chunk[:min(size, len(chunk))]); err != nil {
				return
			}
		}
	})}
	go server.Serve(listener)
	t.Cleanup(func() { server.Close() })
	return listener.Addr().(*net.TCPAddr).Port
}
