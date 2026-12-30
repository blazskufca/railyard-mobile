package main

import "C"

import (
	"bufio"
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"sync"
	"time"
	"unsafe"

	"railyard-mobile/internal/vm"
)

// What the app hears of a kernel's display. NativeBridge.kt has the same numbers.
const (
	displayWanted    = 0 // a graphical program started
	displayConnected = 1
	displayRecord    = 2 // comes with the record
	displayClosed    = 3
)

// maxRecord is far more than the pixels of any phone's screen.
const maxRecord = 64 << 20

// sendTimeout is how long the guest may take no record before its stream ends,
// and its relay dials again. All else that the app asks of the display waits for
// send, even to close it.
const sendTimeout = 5 * time.Second

// display passes the records of wland's protocol between a guest and the app.
type display struct {
	stop context.CancelFunc
	done chan struct{} // closed after the last event

	mu   sync.Mutex // also keeps records whole
	conn net.Conn   // nil while no graphical program was started
}

var displays = map[string]*display{} // by kernel ID, guarded by mu

//export railyard_open_display
func railyard_open_display(cid *C.char) {
	m, err := getManager()
	if err != nil {
		return
	}
	id := C.GoString(cid)
	ctx, cancel := context.WithCancel(context.Background())
	d := &display{stop: cancel, done: make(chan struct{})}
	mu.Lock()
	old := displays[id]
	displays[id] = d
	mu.Unlock()
	go func() {
		if old != nil {
			old.stop()
			<-old.done
		}
		d.run(ctx, m, id)
		close(d.done)
		mu.Lock()
		if displays[id] == d {
			delete(displays, id)
		}
		mu.Unlock()
	}()
}

//export railyard_close_display
func railyard_close_display(cid *C.char) {
	id := C.GoString(cid)
	mu.Lock()
	defer mu.Unlock()
	// It stays in the map until its end, for which the next one waits.
	if d := displays[id]; d != nil {
		d.stop()
	}
}

//export railyard_send_display
func railyard_send_display(cid *C.char, data unsafe.Pointer, length C.int) {
	mu.Lock()
	d := displays[C.GoString(cid)]
	mu.Unlock()
	if d != nil {
		d.send(C.GoBytes(data, length))
	}
}

// run serves one connection after another until the guest stops or ctx ends.
func (d *display) run(ctx context.Context, m *vm.Manager, id string) {
	defer d.stop()
	for {
		conn, err := m.Display(ctx, id)
		if err != nil {
			return
		}
		unblock := context.AfterFunc(ctx, func() { conn.Close() })
		d.setConn(conn)
		sendDisplayEvent(id, displayConnected, nil)
		readRecords(conn, func(record []byte) { sendDisplayEvent(id, displayRecord, record) })
		d.setConn(nil)
		unblock()
		conn.Close()
		sendDisplayEvent(id, displayClosed, nil)
	}
}

func (d *display) setConn(conn net.Conn) {
	d.mu.Lock()
	d.conn = conn
	d.mu.Unlock()
}

// send drops the record when there is no guest to take it, as the app then
// learns that the display closed.
func (d *display) send(record []byte) {
	d.mu.Lock()
	defer d.mu.Unlock()
	if d.conn != nil && len(record) > 0 {
		b := binary.LittleEndian.AppendUint32(make([]byte, 0, 4+len(record)), uint32(len(record)))
		d.conn.SetWriteDeadline(time.Now().Add(sendTimeout))
		if _, err := d.conn.Write(append(b, record...)); err != nil {
			d.conn.Close() // a part of a record may have gone, and nothing can follow that
		}
	}
}

// readRecords hands over each record of the stream: its length in four bytes,
// little-endian, comes before it. The slice is only valid during the call.
func readRecords(r io.Reader, handle func(record []byte)) error {
	in := bufio.NewReaderSize(r, 256<<10)
	var header [4]byte
	var buf []byte
	for {
		if _, err := io.ReadFull(in, header[:]); err != nil {
			return err
		}
		n := int(binary.LittleEndian.Uint32(header[:]))
		if n < 1 || n > maxRecord {
			return errors.New("not a record of wland's protocol")
		}
		if cap(buf) < n {
			buf = make([]byte, n)
		}
		if _, err := io.ReadFull(in, buf[:n]); err != nil {
			return err
		}
		handle(buf[:n])
	}
}
