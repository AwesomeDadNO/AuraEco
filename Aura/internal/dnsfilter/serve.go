package dnsfilter

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"runtime"
	"strings"
	"sync"
	"syscall"
	"time"
)

// serve answers DNS over UDP and TCP on the configured address until ctx ends. When the address changes, it
// moves; when it cannot listen (port taken, not allowed), it says why and tries again every half minute.
func (f *Filter) serve(ctx context.Context) {
	for ctx.Err() == nil {
		addr := f.Config().Listen
		lctx, cancel := context.WithCancel(ctx)
		err := f.listen(lctx, addr, cancel)
		cancel()
		f.mu.Lock()
		f.listening = ""
		if err != nil {
			f.listenErr = listenProblem(addr, err)
		}
		f.mu.Unlock()
		wait := time.Second
		if err != nil {
			wait = 30 * time.Second
		}
		t := time.NewTimer(wait)
		select {
		case <-ctx.Done():
		case <-t.C:
		case <-f.moved(addr):
		}
		t.Stop()
	}
}

// moved fires when the listen address is no longer addr.
func (f *Filter) moved(addr string) <-chan struct{} {
	ch := make(chan struct{})
	go func() {
		for i := 0; i < 60; i++ {
			time.Sleep(500 * time.Millisecond)
			if f.Config().Listen != addr {
				close(ch)
				return
			}
		}
	}()
	return ch
}

func listenProblem(addr string, err error) string {
	switch {
	case errors.Is(err, syscall.EADDRINUSE) || strings.Contains(err.Error(), "address already in use") ||
		strings.Contains(err.Error(), "Only one usage"):
		return "Another program already answers DNS on " + addr + " on this machine. Stop it, or pick another address."
	case errors.Is(err, os.ErrPermission) || errors.Is(err, syscall.EACCES) || strings.Contains(err.Error(), "permission denied"):
		if runtime.GOOS == "linux" {
			return "AuraCore may not use port 53 here. Run it as a service with the right to use low ports (CAP_NET_BIND_SERVICE)."
		}
		return "AuraCore may not use port 53 on this machine."
	}
	return err.Error()
}

// listen serves addr until ctx ends or the address changes (then it returns nil).
func (f *Filter) listen(ctx context.Context, addr string, stop context.CancelFunc) error {
	var lc net.ListenConfig
	pc, err := lc.ListenPacket(ctx, "udp", addr)
	if err != nil {
		return err
	}
	ln, err := lc.Listen(ctx, "tcp", addr)
	if err != nil {
		pc.Close()
		return err
	}
	f.mu.Lock()
	f.listening, f.listenErr = addr, ""
	f.mu.Unlock()
	go func() {
		<-ctx.Done()
		pc.Close()
		ln.Close()
	}()
	go func() {
		t := time.NewTicker(time.Second)
		defer t.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-t.C:
				if f.Config().Listen != addr {
					stop()
					return
				}
			}
		}
	}()
	var wg sync.WaitGroup
	wg.Add(2)
	go func() { defer wg.Done(); f.serveUDP(ctx, pc) }()
	go func() { defer wg.Done(); f.serveTCP(ctx, ln) }()
	wg.Wait()
	return nil
}

// at most this many lookups are worked on at once.
const inFlight = 512

func (f *Filter) serveUDP(ctx context.Context, pc net.PacketConn) {
	sem := make(chan struct{}, inFlight)
	for {
		buf := make([]byte, 4096)
		n, from, err := pc.ReadFrom(buf)
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			continue
		}
		ua, ok := from.(*net.UDPAddr)
		if !ok {
			continue
		}
		ip, _ := netip.AddrFromSlice(ua.IP)
		select {
		case sem <- struct{}{}:
		default:
			continue // too busy: drop, the device asks again
		}
		go func(q []byte) {
			defer func() { <-sem }()
			qctx, cancel := context.WithTimeout(ctx, 6*time.Second)
			defer cancel()
			resp := f.Resolve(qctx, q, ip)
			if resp == nil {
				return
			}
			if len(resp) > udpLimit(q) {
				resp = truncate(resp)
			}
			pc.WriteTo(resp, from)
		}(buf[:n])
	}
}

func (f *Filter) serveTCP(ctx context.Context, ln net.Listener) {
	sem := make(chan struct{}, 128)
	for {
		c, err := ln.Accept()
		if err != nil {
			if ctx.Err() != nil {
				return
			}
			time.Sleep(50 * time.Millisecond)
			continue
		}
		select {
		case sem <- struct{}{}:
		default:
			c.Close()
			continue
		}
		go func() {
			defer func() { <-sem }()
			defer c.Close()
			ap, err := netip.ParseAddrPort(c.RemoteAddr().String())
			if err != nil {
				return
			}
			for i := 0; i < 100 && ctx.Err() == nil; i++ {
				c.SetDeadline(time.Now().Add(10 * time.Second))
				var l [2]byte
				if _, err := io.ReadFull(c, l[:]); err != nil {
					return
				}
				q := make([]byte, binary.BigEndian.Uint16(l[:]))
				if _, err := io.ReadFull(c, q); err != nil {
					return
				}
				qctx, cancel := context.WithTimeout(ctx, 6*time.Second)
				resp := f.Resolve(qctx, q, ap.Addr())
				cancel()
				if resp == nil {
					return
				}
				out := make([]byte, 2+len(resp))
				binary.BigEndian.PutUint16(out, uint16(len(resp)))
				copy(out[2:], resp)
				if _, err := c.Write(out); err != nil {
					return
				}
			}
		}()
	}
}
