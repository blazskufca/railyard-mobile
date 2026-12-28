package vm

import (
	"context"
	"fmt"
	"sync"

	"github.com/adrianliechti/roomette"
)

// lans has one network for each mode while a kernel uses it. A network is
// made anew for the first kernel that joins, so it knows this computer's
// current addresses, which NetworkPublicOnly keeps from its guests.
type lans struct {
	mu   sync.Mutex
	nets map[NetworkMode]*lan
}

type lan struct {
	net   *roomette.Network
	users int
}

// join puts a kernel on the mode's network under its name. leave takes it
// off, with its published ports.
func (l *lans) join(mode NetworkMode, name string) (n *roomette.Network, leave func(), err error) {
	policy := roomette.NetworkPublicOnly
	if mode == NetworkHost {
		policy = roomette.NetworkDefault
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	shared := l.nets[mode]
	if shared == nil {
		root, err := roomette.NewNetworkWithPolicy(context.Background(), policy)
		if err != nil {
			return nil, nil, fmt.Errorf("start the network: %w", err)
		}
		shared = &lan{net: root}
		if l.nets == nil {
			l.nets = map[NetworkMode]*lan{}
		}
		l.nets[mode] = shared
	}
	release := func() {
		if shared.users == 0 {
			shared.net.Close()
			delete(l.nets, mode)
		}
	}
	n, err = shared.net.Join(name)
	if err != nil {
		release()
		return nil, nil, err
	}
	shared.users++
	return n, sync.OnceFunc(func() {
		l.mu.Lock()
		defer l.mu.Unlock()
		n.Close()
		shared.users--
		release()
	}), nil
}
