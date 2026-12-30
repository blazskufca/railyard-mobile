package vm

import (
	"context"
	"io"
	"regexp"
	"strings"
	"time"

	"github.com/adrianliechti/roomette/vsock"

	"railyard-mobile/internal/guest"
)

// SetRequestHandler sets what is called, from any goroutine, when a guest wants to
// have a link opened or a text shown in a notification.
func (m *Manager) SetRequestHandler(handle func(id string, isLink bool, text string)) {
	m.mu.Lock()
	m.onRequest = handle
	m.mu.Unlock()
}

// requestInterval keeps a guest from flooding the user.
const requestInterval = 3 * time.Second

var validLink = regexp.MustCompile(`^(https?://|mailto:)\S+$`)

// awaitRequests passes on what the guest asks for, until its sockets close. The
// port is closed for a while after each request, which the guest's command then
// reports. Any program can send anything there, so the link is checked here.
func (m *Manager) awaitRequests(ctx context.Context, vm *machine, sockets *vsock.Device) {
	for {
		port, err := sockets.Listen(guest.RequestPort)
		if err != nil {
			return
		}
		conn, err := port.Accept()
		port.Close()
		if err != nil {
			return
		}
		conn.SetDeadline(time.Now().Add(requestInterval))
		request, err := io.ReadAll(io.LimitReader(conn, 8<<10))
		conn.Close()
		name, text, _ := strings.Cut(strings.TrimSpace(string(request)), " ")
		isLink := name == "xdg-open"
		isValid := isLink && validLink.MatchString(text) || name == "notify" && text != ""
		if err != nil || !isValid {
			continue // not from the command
		}
		m.mu.Lock()
		handle := m.onRequest
		m.mu.Unlock()
		if handle != nil {
			handle(vm.id, isLink, text)
		}
		select {
		case <-ctx.Done():
			return
		case <-time.After(requestInterval):
		}
	}
}
