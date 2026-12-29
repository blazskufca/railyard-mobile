package vm

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"testing"
	"time"

	"railyard-mobile/internal/guest"
)

// TestDisplay has BusyBox do what the wland command and its relay do in Debian,
// which TestDebianDisplay tests with real programs.
func TestDisplay(t *testing.T) {
	t.Parallel()
	m := open(t, t.TempDir())
	shown := make(chan string, 8)
	m.SetShowHandler(func(id string) { shown <- id })
	id := create(t, m, "draws", nil).ID
	if _, err := m.Display(t.Context(), id); !errors.Is(err, ErrNotRunning) {
		t.Errorf("the display of a stopped kernel: %v", err)
	}
	start(t, m, id)

	type result struct {
		conn net.Conn
		err  error
	}
	display := func(ctx context.Context) <-chan result {
		c := make(chan result, 1)
		go func() {
			conn, err := m.Display(ctx, id)
			c <- result{conn, err}
		}()
		return c
	}
	await := func(what string, c <-chan result) result {
		t.Helper()
		select {
		case r := <-c:
			return r
		case <-time.After(patience):
			t.Fatalf("%s: nothing came; console:\n%s", what, output(m, id))
			return result{}
		}
	}
	want := func(port int) {
		t.Helper()
		must(t, m, id, fmt.Sprintf("/usr/bin/kwbox vsock open 1=%d -- echo %d", guest.ShowPort, port))
	}
	awaitShown := func() {
		t.Helper()
		select {
		case got := <-shown:
			if got != id {
				t.Errorf("asked to show %q", got)
			}
		case <-time.After(patience):
			t.Fatal("no request to show the display")
		}
	}
	// As the relay does, it dials until the app listens.
	relay := func(port int, command string) {
		t.Helper()
		must(t, m, id, fmt.Sprintf("(until /usr/bin/kwbox vsock open 0,1=%d -- %s; do sleep 0.1; done 2> /dev/null &)", port, command))
	}
	const roots, guests = guest.DisplayPort, guest.DisplayPort + 1000

	ctx, cancel := context.WithCancel(t.Context())
	none := display(ctx)
	cancel()
	if r := await("a viewer that left", none); !errors.Is(r.err, context.Canceled) {
		t.Errorf("a viewer that left: %v", r.err)
	}

	// A viewer that is there first gets the first program's stream, both ways.
	first := display(t.Context())
	want(guest.DisplayPort - 1) // not a relay's port, so it asks for nothing
	want(roots)
	awaitShown()
	relay(roots, "cat")
	r := await("the first program", first)
	if r.err != nil {
		t.Fatal(r.err)
	}
	r.conn.SetDeadline(time.Now().Add(patience))
	if _, err := r.conn.Write([]byte("record")); err != nil {
		t.Error(err)
	}
	echo := make([]byte, 6)
	if _, err := io.ReadFull(r.conn, echo); err != nil || string(echo) != "record" {
		t.Errorf("the relay sent back %q, %v", echo, err)
	}

	// Another user's program takes the place of root's.
	want(guests)
	awaitShown()
	if _, err := r.conn.Read(make([]byte, 1)); err == nil || errors.Is(err, os.ErrDeadlineExceeded) {
		t.Errorf("root's display goes on after another user's took its place: %v", err)
	}
	second := display(t.Context())
	relay(guests, "echo theirs")
	r = await("the other user's program", second)
	if r.err != nil {
		t.Fatal(r.err)
	}
	r.conn.SetDeadline(time.Now().Add(patience))
	if got, err := io.ReadAll(r.conn); string(got) != "theirs\n" {
		t.Errorf("the other user's display has %q, %v", got, err)
	}
	r.conn.Close()

	// One that waits learns when the guest is gone.
	last := display(t.Context())
	stop(t, m, id)
	if r := await("a kernel that stopped", last); r.err == nil {
		t.Error("a stopped kernel has a display")
	}
	if len(shown) > 0 {
		t.Error("asked to show a display once too often")
	}
}
