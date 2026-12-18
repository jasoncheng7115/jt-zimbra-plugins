package gw

import (
	"crypto/tls"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// Round 11 proof tests (reviewer, scratch copy only). FailDelay = 0.

// dialSlow connects from src (PROXY v2) with a tiny receive buffer and a
// small MSS, as an attacker that stops reading would.
func dialSlow(addr, src string) (*tls.Conn, net.Conn, error) {
	d := net.Dialer{Timeout: 5 * time.Second, Control: func(_, _ string, rc syscall.RawConn) error {
		return rc.Control(func(fd uintptr) {
			_ = syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_RCVBUF, 2048)
			_ = syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, syscall.TCP_MAXSEG, 88)
		})
	}}
	nc, err := d.Dial("tcp", addr)
	if err != nil {
		return nil, nil, err
	}
	if _, err := nc.Write(proxyHeader(src)); err != nil {
		nc.Close()
		return nil, nil, err
	}
	tc := tls.Client(nc, &tls.Config{InsecureSkipVerify: true}) //nolint:gosec // test
	_ = nc.SetDeadline(time.Now().Add(5 * time.Second))
	if err := tc.Handshake(); err != nil {
		nc.Close()
		return nil, nil, err
	}
	_ = nc.SetDeadline(time.Time{})
	return tc, nc, nil
}

// R11-1: an unsigned connection is never evicted while it is inside bind(),
// and that includes writing the answer. Anonymous (and SASL, and LDAPv2)
// binds are answered with s.write, whose deadline for an unsigned connection
// is the sign-in deadline (10 s after accept). A client that pipelines
// anonymous binds and stops reading fills its receive window and the
// server's send buffer; the next bind answer then blocks with c.binding set
// until the sign-in deadline. Anonymous binds never count as failures, so
// the network is never blocked: a few addresses hold every unsigned slot,
// all the time, and every new client is refused.
func TestR11AnonWriteBlockHoldsUnsignedSlots(t *testing.T) {
	e := newEnvOpt(t, true)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "max_conns": 20,
		"max_conns_per_ip": 100, "max_ops_per_conn": maxOps()}, pushOpt{})
	mustOK(t, code, m)
	e.app.LDAP.FailDelay = 0
	// Root DSE reads (larger answers) first, then anonymous binds, at most
	// MaxOpsPerConn (1000) operations: the send buffer fills during the binds.
	ns, nb := 0, 3000
	if v := os.Getenv("R11_NS"); v != "" {
		ns, _ = strconv.Atoi(v)
	}
	if v := os.Getenv("R11_NB"); v != "" {
		nb, _ = strconv.Atoi(v)
	}
	idle := os.Getenv("R11_CONTROL") != "" // control: same connections, no binds (just idle)
	var stop atomic.Bool
	var wg sync.WaitGroup
	var dials atomic.Int64
	for i := 0; i < 10; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			src := fmt.Sprintf("192.0.2.%d", 10+i/3) // 3 per address, 10 per /24
			for !stop.Load() {
				tc, nc, err := dialSlow(e.ldapAddr, src)
				if err != nil {
					time.Sleep(20 * time.Millisecond)
					continue
				}
				dials.Add(1)
				t0 := time.Now()
				if !idle {
					c := &ldaptest.Client{C: tc, Max: 1 << 20}
					var batch []byte
					for k := 0; k < ns; k++ {
						req, _ := c.Msg(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass")))
						batch = append(batch, req...)
					}
					for k := 0; k < nb; k++ {
						op := ldaptest.BindOp("", "")
						if os.Getenv("R11_KIND") == "sasl" {
							op = ldaptest.SASLBindOp("")
						}
						req, _ := c.Msg(op)
						batch = append(batch, req...)
					}
					go func() { _ = nc.SetWriteDeadline(time.Now().Add(12 * time.Second)); _, _ = tc.Write(batch) }()
				}
				for time.Since(t0) < 10500*time.Millisecond && !stop.Load() {
					time.Sleep(50 * time.Millisecond)
				}
				nc.Close()
			}
		}(i)
	}
	time.Sleep(ldap.MinUnboundAge + 1500*time.Millisecond)
	ok, refused := 0, 0
	N := 20
	for i := 0; i < N; i++ {
		v, err := dialFrom(t, e.ldapAddr, hostIn(wide48(200<<8|i), 5))
		if err != nil || !alive(v) {
			refused++
		} else {
			ok++
			v.Close()
		}
		time.Sleep(500 * time.Millisecond)
	}
	stop.Store(true)
	wg.Wait()
	blocked, _ := e.app.Limiter.Blocked(netip.MustParseAddr("192.0.2.10"))
	st := e.app.Stats.Snapshot(0, 48*time.Hour)
	var fails int64
	for _, h := range st {
		fails += h.Counters["auth_fail"] - h.Counters["auth_fail_anonymous"]
	}
	t.Logf("control=%v: attacker dials %d, attacker network blocked %v, counted (non-anonymous) failures %d; newcomers admitted %d, refused %d",
		idle, dials.Load(), blocked, fails, ok, refused)
	if !idle && refused > ok {
		t.Errorf("anonymous binds whose answers cannot be written keep unsigned slots from eviction: %d of %d new clients refused", refused, N)
	}
}

// maxOps: the loopback send buffer of the test machine is about three times
// what an internet peer with a small MSS gets (loopback reordering 30 vs 3
// enters tcp_sndbuf_expand), so the default of 1000 operations is not
// enough to fill it here; R11_OPS overrides.
func maxOps() int {
	if v := os.Getenv("R11_OPS"); v != "" {
		n, _ := strconv.Atoi(v)
		return n
	}
	return 5000
}
