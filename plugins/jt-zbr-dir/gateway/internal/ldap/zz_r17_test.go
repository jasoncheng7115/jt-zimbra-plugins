package ldap

import (
	"bytes"
	"context"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"net"
	"net/netip"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 17 proof tests (reviewer, scratch copy only).

func r17Evicted(s *Server) int {
	var buf bytes.Buffer
	s.Agg.Flush(event.New(&buf, nil), "source")
	n := 0
	for _, line := range strings.Split(buf.String(), "\n") {
		if strings.Contains(line, "event=conn_signed_in_evicted") {
			if i := strings.Index(line, "count="); i >= 0 {
				v, _ := strconv.Atoi(strings.Trim(strings.Fields(line[i+6:])[0], "\""))
				n += v
			}
		}
	}
	return n
}

// r17Fill fills a max_conns 20 server with 20 signed-in connections (user01 x10, user02 x10).
func r17Fill(t *testing.T, s *Server, addr string) []net.Conn {
	var ncs []net.Conn
	for i := 0; i < 20; i++ {
		user := []string{"user01@example.com", "user02@example.com"}[i%2]
		tc, nc, err := dial11(addr, hostIn(wide48((60+i%2)<<8|i/2), 1), false)
		if err != nil {
			t.Fatalf("holder conn %d: %v", i, err)
		}
		c := &ldaptest.Client{C: tc, Max: 1 << 20}
		if code, err := c.Bind(user, "Correct-Horse-1"); err != nil || code != 0 {
			t.Fatalf("holder bind %d: %d %v", i, code, err)
		}
		ncs = append(ncs, tc)
		t.Cleanup(func() { nc.Close() })
	}
	time.Sleep(100 * time.Millisecond)
	if n := s.ConnCount(); n != 20 {
		t.Fatalf("setup: %d connections", n)
	}
	return ncs
}

func r17Closed(ncs []net.Conn) int {
	closed := 0
	for _, c := range ncs {
		_ = c.SetReadDeadline(time.Now().Add(30 * time.Millisecond))
		var b [1]byte
		_, err := c.Read(b[:])
		if ne, ok := err.(net.Error); ok && ne.Timeout() {
			continue
		}
		closed++
	}
	return closed
}

// R17-A: a stranger with no password evicts signed-in connections while the
// server still holds unsigned connections (its own). pickBoundLocked is
// reached whenever no unsigned connection is evictable, which is the case
// for every unsigned connection younger than MinUnboundAge (0.5 s). Bare TCP
// connections (PROXY header only, no TLS, no bind) opened faster than one per
// 0.5 s per slot each evict one signed-in connection, up to max_conns/2 at a
// time. The design ("when the server is full of signed-in connections") allows
// one eviction here; the stranger gets ten.
func TestR17StrangerEvictsSignedIn(t *testing.T) {
	s, addr := r13Server(t, 20, 2)
	holders := r17Fill(t, s, addr)
	var raw []net.Conn
	for i := 0; i < 10; i++ { // 4 addresses of one /24: per-address 3, per-/24 10 unsigned
		nc, err := net.Dial("tcp", addr)
		if err != nil {
			t.Fatal(err)
		}
		_, _ = nc.Write(pp2(hostIn(docNet24[0], 1+i/3)))
		raw = append(raw, nc)
	}
	t.Cleanup(func() {
		for _, c := range raw {
			c.Close()
		}
	})
	time.Sleep(300 * time.Millisecond)
	closed := r17Closed(holders)
	t.Logf("stranger (no TLS, no bind): %d bare connections; signed-in connections closed %d, conn_signed_in_evicted %d",
		len(raw), closed, r17Evicted(s))
	if closed > 1 {
		t.Errorf("R17-A: a stranger without a password disconnected %d signed-in users with %d bare TCP connections in 0.3 s (server held its unsigned connections the whole time)", closed, len(raw))
	}
}

// R17-B: an evicted signed-in connection stays in s.conns and s.byOwner
// until its own goroutine runs unregister, and pickBoundLocked does not skip
// it: every newcomer registered before then picks the same, already closed,
// victim (still the longest idle of the person with the most) and is
// admitted. max_conns is exceeded by the size of the burst. Deterministic
// model of that window: victims without handler goroutines.
func TestR17SameVictimPickedAgain(t *testing.T) {
	st, _ := r13Server(t, 10, 1)
	c := st.State().Config
	mk := func(src, owner string, bound bool, idle time.Duration) *conn {
		a, b := net.Pipe()
		t.Cleanup(func() { a.Close(); b.Close() })
		ip := netip.MustParseAddr(src)
		ctx, cancel := context.WithCancel(context.Background())
		return &conn{nc: a, ip: ip, net: auth.Net(ip), wide: auth.Net48(ip), start: time.Now().Add(-idle),
			ctx: ctx, cancel: cancel, bound: bound, owner: owner, lastOp: time.Now().Add(-idle), tlsDone: true}
	}
	var bound []*conn
	st.mu.Lock()
	for i := 0; i < 10; i++ {
		owner := "A"
		if i >= 6 {
			owner = "B"
		}
		x := mk(hostIn(wide48(1<<8|i), 1), owner, true, time.Duration(10-i)*time.Second)
		bound = append(bound, x)
		st.conns[x] = struct{}{}
		st.perNet[x.net]++
		st.perWide[x.wide]++
		st.byOwner[owner]++
	}
	st.mu.Unlock()
	st.mu.Lock()
	for i := 0; i < 5; i++ { // newcomers from networks that signed in before (returning users): they may evict a signed-in one
		st.knownNets[auth.Net(netip.MustParseAddr(hostIn(wide48(2<<8|i), 1))).String()] = time.Now().Unix()
	}
	st.mu.Unlock()
	admitted := 0
	for i := 0; i < 5; i++ {
		if st.register(mk(hostIn(wide48(2<<8|i), 1), "", false, 0), c) {
			admitted++
		}
	}
	victims := 0
	for _, x := range bound {
		if x.ctx.Err() != nil {
			victims++
		}
	}
	t.Logf("max_conns %d; 5 newcomers (known networks) before any victim's handler unregisters: admitted %d, distinct signed-in victims %d, conn_signed_in_evicted %d",
		c.MaxConns, admitted, victims, r17Evicted(st))
	if admitted > victims {
		t.Errorf("R17-B: %d newcomers admitted for %d closed signed-in connections: max_conns exceeded by %d (the same closed victim picked again)", admitted, victims, admitted-victims)
	}
}

// R17-B (end to end): a burst of bare connections against a server full of
// signed-in connections. Counts newcomers admitted versus signed-in
// connections actually closed.
func TestR17BurstOvershoot(t *testing.T) {
	s, addr := r13Server(t, 20, 2)
	holders := r17Fill(t, s, addr)
	var peak atomic.Int64
	stop := make(chan struct{})
	go func() {
		for {
			select {
			case <-stop:
				return
			default:
			}
			s.mu.Lock()
			n := int64(len(s.conns) - 0)
			s.mu.Unlock()
			if n > peak.Load() {
				peak.Store(n)
			}
			time.Sleep(200 * time.Microsecond)
		}
	}()
	var wg sync.WaitGroup
	var mu sync.Mutex
	var raw []net.Conn
	burst := 40
	if v, err := strconv.Atoi(os.Getenv("R17_BURST")); err == nil {
		burst = v
	}
	for i := 0; i < burst; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			nc, err := net.Dial("tcp", addr)
			if err != nil {
				return
			}
			_, _ = nc.Write(pp2(hostIn(wide48((100+i/2500)<<8|(i/10)%250), 1+i%10)))
			mu.Lock()
			raw = append(raw, nc)
			mu.Unlock()
		}(i)
	}
	wg.Wait()
	time.Sleep(300 * time.Millisecond)
	close(stop)
	t.Cleanup(func() {
		for _, c := range raw {
			c.Close()
		}
	})
	closed := r17Closed(holders)
	ev := r17Evicted(s)
	t.Logf("burst of %d bare connections: signed-in closed %d, evictions logged %d, peak tracked conns %d (max_conns 20)",
		len(raw), closed, ev, peak.Load())
	if ev > closed || peak.Load() > 21 {
		t.Errorf("R17-B: %d evictions for %d closed connections: newcomers admitted on an already-evicted victim", ev, closed)
	}
}

// R17 leak check: after signed-in evictions and a burst, every table drains and the goroutines return.
func TestR17EvictionNoLeak(t *testing.T) {
	s, addr := r13Server(t, 20, 2)
	time.Sleep(100 * time.Millisecond)
	g0 := runtime.NumGoroutine()
	holders := r17Fill(t, s, addr)
	var raw []net.Conn
	for i := 0; i < 200; i++ {
		nc, err := net.Dial("tcp", addr)
		if err != nil {
			continue
		}
		_, _ = nc.Write(pp2(hostIn(wide48((120+i/2500)<<8|(i/10)%250), 1+i%10)))
		raw = append(raw, nc)
	}
	time.Sleep(300 * time.Millisecond)
	for _, c := range append(raw, holders...) {
		c.Close()
	}
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) && s.ConnCount() != 0 {
		time.Sleep(50 * time.Millisecond)
	}
	time.Sleep(200 * time.Millisecond)
	s.mu.Lock()
	t.Logf("after: conns %d unbound %d byOwner %d byCred %d perNet %d perWide %d hashing %d; goroutines %d (before %d)",
		len(s.conns), len(s.unbound), len(s.byOwner), len(s.byCred), len(s.perNet), len(s.perWide), len(s.hashing), runtime.NumGoroutine(), g0)
	bad := len(s.conns)+len(s.unbound)+len(s.byOwner)+len(s.byCred)+len(s.perNet)+len(s.perWide) != 0
	s.mu.Unlock()
	if bad || runtime.NumGoroutine() > g0+5 {
		t.Errorf("leak after eviction churn")
	}
}
