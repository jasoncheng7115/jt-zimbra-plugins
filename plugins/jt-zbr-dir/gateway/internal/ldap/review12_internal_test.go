package ldap

import (
	"fmt"
	"net"
	"net/netip"
	"runtime"
	"sync"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// R12 leak check: churn connections through every bind path (anonymous,
// SASL, LDAPv2, unknown name, wrong password, right password, busy pool,
// client gone during padding, evicted during padding, unsigned op limit,
// unbound timeout) and searches, then check that goroutines, connection
// bookkeeping and the hash lanes return to their starting state.
func TestR12NoLeakAfterChurn(t *testing.T) {
	s, _ := testServer(t)
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com"}
	cfg.MaxConns = 40
	st0 := s.State()
	st := *st0
	st.Config = cfg
	s.State = func() *dir.State { return &st }
	s.FailDelay = 300 * time.Millisecond
	s.Pool = auth.NewPool(1)
	s.Proxies = []netip.Prefix{netip.MustParsePrefix("127.0.0.1/32")}
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	go s.Serve(ln)
	t.Cleanup(func() { ln.Close() })
	addr := ln.Addr().String()

	time.Sleep(200 * time.Millisecond)
	runtime.GC()
	g0 := runtime.NumGoroutine()
	var m0 runtime.MemStats
	runtime.ReadMemStats(&m0)

	var wg sync.WaitGroup
	for w := 0; w < 24; w++ {
		wg.Add(1)
		go func(w int) {
			defer wg.Done()
			for k := 0; k < 25; k++ {
				src := hostIn(wide48((20+w)<<8|k%200), 1+k%250) // a fresh /48 per connection
				tc, nc, err := dial11(addr, src, false)
				if err != nil {
					continue
				}
				c := &ldaptest.Client{C: tc, Max: 1 << 20}
				_ = nc.SetDeadline(time.Now().Add(15 * time.Second))
				switch (w + k) % 9 {
				case 0:
					c.Bind("", "")
				case 1:
					m, _ := c.Msg(ldaptest.SASLBindOp(""))
					c.Send(m)
					c.Read()
				case 2:
					m, _ := c.Msg(ber.Cons(0x60, ber.Integer(2), ber.Octets(""), ber.Prim(0x80, nil)))
					c.Send(m)
					c.Read()
				case 3:
					c.Bind(fmt.Sprintf("nobody-%d-%d@example.com", w, k), "x")
				case 4:
					c.Bind("user01@example.com", "wrong")
				case 5:
					if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code == 0 {
						c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Eq("mail", "user01@example.com")))
					}
				case 6: // gone during padding / pool wait
					m, _ := c.Msg(ldaptest.BindOp(fmt.Sprintf("gone-%d@example.com", k), "x"))
					c.Send(m)
					time.Sleep(50 * time.Millisecond)
				case 7: // unsigned op limit
					for i := 0; i < MaxUnsignedOps+2; i++ {
						if _, _, err := c.Search(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass"))); err != nil {
							break
						}
					}
				case 8: // never says anything: unbound timeout or eviction
					nc.Close()
					time.Sleep(10 * time.Millisecond)
					continue
				}
				nc.Close()
			}
		}(w)
	}
	wg.Wait()
	// Unsigned deadline (10 s) plus padding.
	deadline := time.Now().Add(UnboundTimeout + 5*time.Second)
	for time.Now().Before(deadline) && s.ConnCount() > 0 {
		time.Sleep(100 * time.Millisecond)
	}
	time.Sleep(500 * time.Millisecond)
	runtime.GC()
	g1 := runtime.NumGoroutine()
	var m1 runtime.MemStats
	runtime.ReadMemStats(&m1)
	s.mu.Lock()
	t.Logf("goroutines %d -> %d; heap %d KB -> %d KB; conns=%d perNet=%d perWide=%d unbound=%d ubNet=%d ubWide=%d hashing=%d byCred=%d",
		g0, g1, m0.HeapAlloc/1024, m1.HeapAlloc/1024, len(s.conns), len(s.perNet), len(s.perWide), len(s.unbound), len(s.ubNet), len(s.ubWide), len(s.hashing), len(s.byCred))
	leak := len(s.conns)+len(s.perNet)+len(s.perWide)+len(s.unbound)+len(s.ubNet)+len(s.ubWide)+len(s.hashing)+len(s.byCred) != 0
	s.mu.Unlock()
	if leak {
		t.Error("connection bookkeeping not empty after every connection closed")
	}
	if g1 > g0+3 {
		buf := make([]byte, 1<<20)
		n := runtime.Stack(buf, true)
		t.Errorf("goroutines leaked: %d -> %d\n%s", g0, g1, buf[:n])
	}
}
