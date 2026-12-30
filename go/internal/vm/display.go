package vm

import (
	"context"
	"fmt"
	"io"
	"net"
	"time"

	"github.com/adrianliechti/roomette/vsock"

	"railyard-mobile/internal/guest"
)

// SetShowHandler sets what is called, from any goroutine, when a guest starts a
// graphical program and wants its display to be seen.
func (m *Manager) SetShowHandler(show func(id string)) {
	m.mu.Lock()
	m.onShow = show
	m.mu.Unlock()
}

// relay is the guest's end of the stream that shows graphical programs. Each
// user of the guest has one, which dials a port of its own.
type relay struct {
	port   uint32          // 0 before the first graphical program
	wanted context.Context // ends when another relay is wanted, or the guest stops
	end    context.CancelFunc
}

func newRelay(port uint32) *relay {
	r := &relay{port: port}
	r.wanted, r.end = context.WithCancel(context.Background())
	return r
}

// accept waits for the relay's stream, which ends when another relay is wanted.
func (r *relay) accept(ctx context.Context, sockets *vsock.Device) (net.Conn, error) {
	if r.port == 0 {
		select {
		case <-ctx.Done():
			return nil, ctx.Err()
		case <-r.wanted.Done():
			return nil, r.wanted.Err()
		}
	}
	ln, err := sockets.Listen(r.port)
	if err != nil {
		return nil, err
	}
	defer ln.Close()
	defer context.AfterFunc(ctx, func() { ln.Close() })()
	defer context.AfterFunc(r.wanted, func() { ln.Close() })()
	conn, err := ln.Accept()
	if err != nil {
		return nil, err
	}
	return &relayConn{conn, context.AfterFunc(r.wanted, func() { conn.Close() })}, nil
}

// relayConn also closes when its relay ends, which can be long after its own Close.
type relayConn struct {
	net.Conn
	forget func() bool
}

func (c *relayConn) Close() error {
	c.forget()
	return c.Conn.Close()
}

// Display waits until the kernel has graphical programs and returns the stream
// that shows them, in wland's protocol. The relay dials again after a stream ends,
// and the programs go on without one. The stream also ends when another user of
// the guest starts a program, and the next one then shows theirs. Only one caller
// can wait at a time.
func (m *Manager) Display(ctx context.Context, id string) (net.Conn, error) {
	vm, err := m.find(id)
	if err != nil {
		return nil, err
	}
	for {
		vm.mu.Lock()
		sockets, relay := vm.sockets, vm.relay
		vm.mu.Unlock()
		if sockets == nil {
			return nil, ErrNotRunning
		}
		conn, err := relay.accept(ctx, sockets)
		if relay.wanted.Err() == nil || ctx.Err() != nil {
			return conn, err
		}
	}
}

// setSockets is for the start of a guest, and with nil for its end.
func (vm *machine) setSockets(sockets *vsock.Device) {
	vm.mu.Lock()
	defer vm.mu.Unlock()
	vm.sockets = sockets
	if vm.relay != nil {
		vm.relay.end()
	}
	vm.relay = newRelay(0)
}

func (vm *machine) wantRelay(port uint32) {
	vm.mu.Lock()
	defer vm.mu.Unlock()
	if vm.relay.port != port {
		vm.relay.end()
		vm.relay = newRelay(port)
	}
}

// awaitShow passes on the guest's requests until its sockets close.
func (m *Manager) awaitShow(vm *machine, requests *vsock.Listener) {
	for {
		conn, err := requests.Accept()
		if err != nil {
			return
		}
		conn.SetDeadline(time.Now().Add(10 * time.Second))
		var port uint32
		_, err = fmt.Fscanln(io.LimitReader(conn, 16), &port)
		conn.Close()
		if err != nil || port < guest.DisplayPort {
			continue // not from the wland command
		}
		vm.wantRelay(port)
		m.mu.Lock()
		show := m.onShow
		m.mu.Unlock()
		if show != nil {
			show(vm.id)
		}
	}
}
