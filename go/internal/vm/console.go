package vm

import (
	"bytes"
	"context"
	"errors"
	"io"
	"sync"
)

const (
	consoleKeep = 256 << 10 // how much output a console remembers
	inputMax    = 1 << 20   // how much typed input waits for the guest
)

// Console is a kernel's console. It outlives the guest's restarts. Output
// goes into a buffer that keeps the newest part, so a guest never waits for
// whoever reads it.
type Console struct {
	mu   sync.Mutex
	buf  []byte
	end  int64         // how much was written in all; buf ends there
	more chan struct{} // closed at the next write
	in   *input        // the running guest's, or nil
}

func newConsole() *Console { return &Console{more: make(chan struct{})} }

// Write takes the guest's output. It never fails and never waits.
func (c *Console) Write(p []byte) (int, error) {
	if len(p) == 0 {
		return 0, nil
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	c.buf = append(c.buf, p...)
	c.end += int64(len(p))
	// Trimming at twice the size keeps the copying rare.
	if len(c.buf) > 2*consoleKeep {
		c.buf = append(c.buf[:0], c.buf[len(c.buf)-consoleKeep:]...)
	}
	close(c.more)
	c.more = make(chan struct{})
	return len(p), nil
}

// What a terminal is told to end what a guest left behind.
const (
	enterProgram = "\x1b[?1049h"       // keep the text and the cursor, and give a full-screen program its own screen
	leaveProgram = "\x1b[?1049l"       // go back to both
	leaveScreen  = "\x1b[?1047l"       // go back to the text only
	resetModes   = "\x1b[!p\r\n\x1b[J" // end every mode and color, and go on below the text
)

// reset readies the terminal for the next boot after a guest that may have
// stopped anywhere, such as in a full-screen program. leaveProgram is only for
// that case: without a kept cursor it goes to the top, and the next boot would
// write over the text there.
func (c *Console) reset() {
	c.mu.Lock()
	inProgram := bytes.LastIndex(c.buf, []byte(enterProgram)) > bytes.LastIndex(c.buf, []byte(leaveProgram))
	c.mu.Unlock()
	leave := leaveScreen
	if inProgram {
		leave = leaveProgram
	}
	io.WriteString(c, leave+resetModes)
}

// Next waits for output after the position from, and returns it with the
// position to ask for next. From 0 it starts with the oldest that is kept.
func (c *Console) Next(ctx context.Context, from int64) ([]byte, int64, error) {
	for {
		c.mu.Lock()
		if c.end > from {
			kept := c.buf[max(0, len(c.buf)-consoleKeep):]
			if n := c.end - from; n < int64(len(kept)) {
				kept = kept[int64(len(kept))-n:]
			}
			out, end := append([]byte(nil), kept...), c.end
			c.mu.Unlock()
			return out, end, nil
		}
		more := c.more
		c.mu.Unlock()
		select {
		case <-more:
		case <-ctx.Done():
			return nil, from, ctx.Err()
		}
	}
}

// End is the position after the newest output.
func (c *Console) End() int64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.end
}

// ErrNotRunning is Type's error without a guest.
var ErrNotRunning = errors.New("the kernel is not running")

// Type sends keys to the guest. It never waits.
func (c *Console) Type(keys string) error {
	c.mu.Lock()
	in := c.in
	c.mu.Unlock()
	if in == nil {
		return ErrNotRunning
	}
	return in.add(keys)
}

func (c *Console) attach() *input {
	in := &input{}
	in.cond.L = &in.mu
	c.mu.Lock()
	c.in = in
	c.mu.Unlock()
	return in
}

func (c *Console) detach(in *input) {
	c.mu.Lock()
	if c.in == in {
		c.in = nil
	}
	c.mu.Unlock()
	in.close()
}

// input is what was typed and the guest has not read. Its Read ends with the
// guest, so that nothing is left waiting for a key.
type input struct {
	mu     sync.Mutex
	cond   sync.Cond
	buf    []byte
	closed bool
}

func (i *input) add(s string) error {
	i.mu.Lock()
	defer i.mu.Unlock()
	if i.closed {
		return ErrNotRunning
	}
	if len(i.buf)+len(s) > inputMax {
		return errors.New("the kernel is not reading its console")
	}
	i.buf = append(i.buf, s...)
	i.cond.Signal()
	return nil
}

func (i *input) Read(p []byte) (int, error) {
	i.mu.Lock()
	defer i.mu.Unlock()
	for len(i.buf) == 0 && !i.closed {
		i.cond.Wait()
	}
	if i.closed {
		return 0, io.EOF
	}
	n := copy(p, i.buf)
	i.buf = i.buf[n:]
	return n, nil
}

func (i *input) close() {
	i.mu.Lock()
	i.closed = true
	i.cond.Broadcast()
	i.mu.Unlock()
}
