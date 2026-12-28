package vm

import (
	"context"
	"net"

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

// Display waits until the kernel has graphical programs and returns the stream
// that shows them: wland's protocol, whose guest end is the relay that the
// guest's wland command starts. The relay dials again after a stream ends, and
// the programs go on without one. Only one caller can wait at a time.
func (m *Manager) Display(ctx context.Context, id string) (net.Conn, error) {
	vm, err := m.find(id)
	if err != nil {
		return nil, err
	}
	vm.mu.Lock()
	sockets := vm.sockets
	vm.mu.Unlock()
	if sockets == nil {
		return nil, ErrNotRunning
	}
	ln, err := sockets.Listen(guest.DisplayPort)
	if err != nil {
		return nil, err
	}
	defer ln.Close()
	defer context.AfterFunc(ctx, func() { ln.Close() })()
	return ln.Accept()
}

func (vm *machine) setSockets(sockets *vsock.Device) {
	vm.mu.Lock()
	vm.sockets = sockets
	vm.mu.Unlock()
}

// awaitShow passes on the guest's requests to show its display, until the
// guest's sockets close.
func (m *Manager) awaitShow(vm *machine, requests *vsock.Listener) {
	for {
		conn, err := requests.Accept()
		if err != nil {
			return
		}
		conn.Close()
		m.mu.Lock()
		show := m.onShow
		m.mu.Unlock()
		if show != nil {
			show(vm.id)
		}
	}
}
