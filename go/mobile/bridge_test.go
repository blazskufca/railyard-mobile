package main

import (
	"sync/atomic"
	"testing"
	"time"

	"railyard-mobile/internal/vm"
)

// A guest that prints without a pause must not keep a subscription going after its end.
func TestSubscriptionEnds(t *testing.T) {
	m, err := vm.Open(t.TempDir(), nil)
	if err != nil {
		t.Fatal(err)
	}
	defer m.Close()
	spec := vm.Defaults(vm.BusyBox)
	spec.Name = "prints"
	info, err := m.Create(spec)
	if err != nil {
		t.Fatal(err)
	}
	console := m.Console(info.ID)
	stop := make(chan struct{})
	defer close(stop)
	go func() {
		for {
			select {
			case <-stop:
				return
			default:
				console.Write([]byte("more\n"))
			}
		}
	}()

	var sending, first, second atomic.Int64
	count := func(n *atomic.Int64) func([]byte) {
		return func([]byte) {
			if sending.Add(1) != 1 {
				t.Error("two subscriptions send at once")
			}
			time.Sleep(time.Millisecond)
			n.Add(1)
			sending.Add(-1)
		}
	}
	await := func(what string, n *atomic.Int64) {
		t.Helper()
		for end := time.Now().Add(10 * time.Second); n.Load() < 3; time.Sleep(time.Millisecond) {
			if time.Now().After(end) {
				t.Fatalf("%s sent nothing", what)
			}
		}
	}
	old := subscribe(console, nil, count(&first))
	await("the first", &first)
	s := subscribe(console, old, count(&second))
	await("the second", &second)
	before := first.Load()
	s.end()
	after := second.Load()
	time.Sleep(5 * consoleInterval)
	if first.Load() != before || second.Load() != after {
		t.Error("output came after the end")
	}
}
