package auraconnect

import (
	"net/http"
	"sync"
)

// Hub is AuraCore's single realtime event & module routing bus for AuraConnect.
type subscriptionKey struct {
	id      string
	guarded bool
}

type Hub struct {
	store      *Store
	authorizer func(http.ResponseWriter, *http.Request) bool

	mu      sync.RWMutex
	clients map[subscriptionKey]chan Envelope
}

func NewHub(store *Store) *Hub {
	return &Hub{
		store:   store,
		clients: make(map[subscriptionKey]chan Envelope),
	}
}

// Store returns the underlying SQLite snapshot store.
func (h *Hub) Store() *Store {
	return h.store
}

// SetAuthorizer installs an optional HTTP auth/TLS gate checked before every AuraConnect route.
func (h *Hub) SetAuthorizer(fn func(http.ResponseWriter, *http.Request) bool) {
	h.authorizer = fn
}

// Broadcast delivers env to matching connected clients (excluding SenderID) without blocking slow subscribers.
func (h *Hub) Broadcast(env Envelope) {
	h.mu.RLock()
	defer h.mu.RUnlock()

	for subscriber, ch := range h.clients {
		if env.guardedProfile != "" && !subscriber.guarded {
			continue
		}
		deviceID := subscriber.id
		if deviceID == env.SenderID {
			continue
		}
		if env.TargetID != "" && env.TargetID != "broadcast" && env.TargetID != "core" && env.TargetID != deviceID {
			continue
		}
		select {
		case ch <- env:
		default:
			// Drop if a client buffer is full so the hub bus never stalls.
		}
	}
}

// ConnectedCount returns the number of currently open AuraConnect stream clients.
func (h *Hub) ConnectedCount() int {
	h.mu.RLock()
	defer h.mu.RUnlock()
	return len(h.clients)
}

func (h *Hub) subscribe(deviceID string, guarded bool) (chan Envelope, func()) {
	ch := make(chan Envelope, 64)
	key := subscriptionKey{id: deviceID, guarded: guarded}
	h.mu.Lock()
	h.clients[key] = ch
	h.mu.Unlock()
	return ch, func() {
		h.mu.Lock()
		if cur, ok := h.clients[key]; ok && cur == ch {
			delete(h.clients, key)
		}
		h.mu.Unlock()
	}
}
