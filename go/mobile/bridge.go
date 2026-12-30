package main

import "C"

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"sync"
	"time"
	"unsafe"

	"github.com/adrianliechti/roomette/virtiofs"

	"railyard-mobile/internal/guest"
	"railyard-mobile/internal/vm"
)

var (
	mu         sync.Mutex // guards the rest
	manager    *vm.Manager
	consoleSub = map[string]*subscription{} // by kernel ID
	fetchStop  context.CancelFunc           // while the Debian image downloads
)

// reply is what every call that can fail answers, as JSON.
type reply struct {
	OK    bool   `json:"ok"`
	Error string `json:"error,omitempty"`
	Code  string `json:"code,omitempty"`
	Data  any    `json:"data,omitempty"`
}

func toJSON(r reply) *C.char {
	b, err := json.Marshal(r)
	if err != nil {
		panic(err) // every reply is made of plain structs
	}
	return C.CString(string(b))
}

func answer(data any, err error) *C.char {
	if err == nil {
		return toJSON(reply{OK: true, Data: data})
	}
	r := reply{Error: err.Error()}
	switch {
	case errors.Is(err, vm.ErrNeedsImage):
		r.Code = "needs_image" // the app then offers the download
	case errors.Is(err, context.Canceled):
		r.Code = "cancelled" // the user knows
	}
	return toJSON(r)
}

func getManager() (*vm.Manager, error) {
	mu.Lock()
	defer mu.Unlock()
	if manager == nil {
		return nil, errors.New("railyard engine is not initialized")
	}
	return manager, nil
}

func ask(f func(*vm.Manager) (any, error)) *C.char {
	m, err := getManager()
	if err != nil {
		return answer(nil, err)
	}
	return answer(f(m))
}

func tell(f func(*vm.Manager) error) *C.char {
	return ask(func(m *vm.Manager) (any, error) { return nil, f(m) })
}

func parseSpec(cspec *C.char) (spec vm.Spec, err error) {
	err = json.Unmarshal([]byte(C.GoString(cspec)), &spec)
	return spec, err
}

// engine is what the app has to know once.
type engine struct {
	Defaults   map[vm.Guest]vm.Spec `json:"defaults"`
	ImageBytes int64                `json:"image_bytes"`
	StopSpace  int64                `json:"stop_space"`
	Scripts    []guest.Script       `json:"scripts"`
}

//export railyard_init
func railyard_init(cdir *C.char) *C.char {
	mu.Lock()
	defer mu.Unlock()
	if manager != nil {
		return answer(nil, errors.New("railyard engine is initialized already"))
	}
	m, err := vm.Open(C.GoString(cdir), func() { go notifyStateChanged() })
	if err != nil {
		return answer(nil, err)
	}
	if backend := defaultSafBackend(); backend != nil {
		m.SetShareOpener(func(host string) (virtiofs.FS, io.Closer, error) {
			fsys, err := newSafFS(backend, host)
			return fsys, nil, err
		})
	}
	m.SetShowHandler(func(id string) { sendDisplayEvent(id, displayWanted, nil) })
	m.SetRequestHandler(sendRequest)
	manager = m
	e := engine{ImageBytes: vm.ImageBytes, StopSpace: vm.StopSpace, Scripts: guest.Scripts(), Defaults: map[vm.Guest]vm.Spec{}}
	for _, g := range []vm.Guest{vm.BusyBox, vm.Debian} {
		e.Defaults[g] = vm.Defaults(g)
	}
	return answer(e, nil)
}

//export railyard_list
func railyard_list() *C.char {
	return ask(func(m *vm.Manager) (any, error) { return m.List(), nil })
}

//export railyard_create
func railyard_create(cspec *C.char) *C.char {
	return ask(func(m *vm.Manager) (any, error) {
		spec, err := parseSpec(cspec)
		if err != nil {
			return nil, err
		}
		return m.Create(spec)
	})
}

//export railyard_update
func railyard_update(cspec *C.char) *C.char {
	return tell(func(m *vm.Manager) error {
		spec, err := parseSpec(cspec)
		if err != nil {
			return err
		}
		return m.Update(spec)
	})
}

//export railyard_clone
func railyard_clone(cid, cname *C.char) *C.char {
	return ask(func(m *vm.Manager) (any, error) { return m.Clone(C.GoString(cid), C.GoString(cname)) })
}

//export railyard_clone_name
func railyard_clone_name(cname *C.char) *C.char {
	return ask(func(m *vm.Manager) (any, error) { return m.CloneName(C.GoString(cname)), nil })
}

//export railyard_start
func railyard_start(cid *C.char) *C.char {
	return tell(func(m *vm.Manager) error { return m.Start(C.GoString(cid)) })
}

//export railyard_stop
func railyard_stop(cid *C.char) *C.char {
	return tell(func(m *vm.Manager) error { return m.Stop(C.GoString(cid)) })
}

//export railyard_kill
func railyard_kill(cid *C.char) *C.char {
	return tell(func(m *vm.Manager) error { return m.Kill(C.GoString(cid)) })
}

//export railyard_delete
func railyard_delete(cid *C.char) *C.char {
	return tell(func(m *vm.Manager) error { return m.Delete(C.GoString(cid)) })
}

//export railyard_resize
func railyard_resize(cid *C.char, cols, rows C.int) {
	if m, err := getManager(); err == nil {
		m.Resize(C.GoString(cid), int(cols), int(rows))
	}
}

// railyard_type answers nothing: a kernel that is not running has no use for keys.
//
//export railyard_type
func railyard_type(cid *C.char, data unsafe.Pointer, length C.int) {
	m, err := getManager()
	if err != nil {
		return
	}
	if console := m.Console(C.GoString(cid)); console != nil {
		console.Type(string(C.GoBytes(data, length)))
	}
}

// consoleInterval is how long output is collected before the app gets it. A guest
// writes a few bytes at a time, and a call into the app for each keeps several
// CPUs busy. It is less than a frame, and the first output after a pause does not
// wait.
const consoleInterval = 8 * time.Millisecond

//export railyard_subscribe_console
func railyard_subscribe_console(cid *C.char) {
	m, err := getManager()
	if err != nil {
		return
	}
	id := C.GoString(cid)
	console := m.Console(id)
	if console == nil {
		return
	}
	mu.Lock()
	defer mu.Unlock()
	consoleSub[id] = subscribe(console, consoleSub[id], func(out []byte) { sendConsoleData(id, out) })
}

// subscription hands the output of a console to the app.
type subscription struct {
	stop context.CancelFunc
	done chan struct{} // closed after the last output
}

// subscribe ends old first, which may be nil: the app takes one output at a time.
func subscribe(console *vm.Console, old *subscription, send func(out []byte)) *subscription {
	ctx, cancel := context.WithCancel(context.Background())
	s := &subscription{stop: cancel, done: make(chan struct{})}
	go func() {
		defer close(s.done)
		if old != nil {
			old.end()
		}
		// Next returns what is there even after the end.
		for from := int64(0); ctx.Err() == nil; {
			out, next, err := console.Next(ctx, from)
			if err != nil {
				return
			}
			send(out)
			from = next
			time.Sleep(consoleInterval)
		}
	}()
	return s
}

func (s *subscription) end() {
	s.stop()
	<-s.done
}

// railyard_unsubscribe_console returns after the last output.
//
//export railyard_unsubscribe_console
func railyard_unsubscribe_console(cid *C.char) {
	id := C.GoString(cid)
	mu.Lock()
	s := consoleSub[id]
	delete(consoleSub, id)
	mu.Unlock()
	if s != nil {
		s.end()
	}
}

//export railyard_fetch_image
func railyard_fetch_image() {
	m, err := getManager()
	if err != nil {
		notifyDownloadProgress(0, true, false, err.Error())
		return
	}
	mu.Lock()
	defer mu.Unlock()
	if fetchStop != nil {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	fetchStop = cancel

	go func() {
		err := m.FetchImage(ctx, everyPercent(func(p float64) { notifyDownloadProgress(p, false, false, "") }))
		cancel()
		// Before the app hears of the end, which may have it ask again.
		mu.Lock()
		fetchStop = nil
		mu.Unlock()
		switch {
		case errors.Is(err, context.Canceled):
			notifyDownloadProgress(0, true, true, "")
		case err != nil:
			notifyDownloadProgress(0, true, false, err.Error())
		default:
			notifyDownloadProgress(1, true, false, "")
		}
	}()
}

//export railyard_cancel_fetch
func railyard_cancel_fetch() {
	mu.Lock()
	defer mu.Unlock()
	if fetchStop != nil {
		fetchStop()
	}
}

func main() {}
