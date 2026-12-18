package ldap

import (
	"crypto/tls"
	"encoding/binary"
	"fmt"
	"net"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
)

// sndbufListener gives every accepted socket the send buffer the kernel
// computes for an internet peer that advertises a small MSS
// (tcp_sndbuf_expand: 2 * 10 segments * 1280 = 25600 bytes; loopback gets
// three times that because of its reordering estimate).
type sndbufListener struct {
	net.Listener
	n int
}

func (l sndbufListener) Accept() (net.Conn, error) {
	c, err := l.Listener.Accept()
	if err == nil && l.n > 0 {
		_ = c.(*net.TCPConn).SetWriteBuffer(l.n / 2) // the kernel doubles it
	}
	return c, err
}

// Test source addresses come only from the documentation ranges. IPv4 has three /24s (docNet24);
// a test that needs more wide networks uses IPv6 2001:db8::/32, where the /48 plays the part of an
// IPv4 /24 (auth.Net48) and the /64 the part of an IPv4 /32 (auth.Net).
var docNet24 = [3]string{"192.0.2", "198.51.100", "203.0.113"}

// wide48 returns the n-th test /48 ("2001:db8:<n hex>", n < 65536).
func wide48(n int) string { return fmt.Sprintf("2001:db8:%x", n) }

// hostIn returns host h of a test wide network: "<IPv4 /24>.h", or for an IPv6 /48 the h-th /64 of it.
func hostIn(wide string, h int) string {
	if strings.Contains(wide, ":") {
		return fmt.Sprintf("%s:%x::1", wide, h)
	}
	return fmt.Sprintf("%s.%d", wide, h)
}

// pp2 returns a PROXY v2 header (TCP, IPv4 or IPv6) with src as the source address.
func pp2(src string) []byte {
	a := netip.MustParseAddr(src)
	h := []byte{0x0D, 0x0A, 0x0D, 0x0A, 0x00, 0x0D, 0x0A, 0x51, 0x55, 0x49, 0x54, 0x0A, 0x21, 0x11}
	var body []byte
	if a.Is4() {
		b := a.As4()
		body = append(append(body, b[:]...), 127, 0, 0, 1, 0x30, 0x39, 0x02, 0x7c)
	} else {
		h[13] = 0x21
		b, d := a.As16(), netip.IPv6Loopback().As16()
		body = append(append(append(body, b[:]...), d[:]...), 0x30, 0x39, 0x02, 0x7c)
	}
	l := make([]byte, 2)
	binary.BigEndian.PutUint16(l, uint16(len(body)))
	return append(append(h, l...), body...)
}

func dial11(addr, src string, slow bool) (*tls.Conn, net.Conn, error) {
	d := net.Dialer{Timeout: 5 * time.Second}
	if slow {
		d.Control = func(_, _ string, rc syscall.RawConn) error {
			return rc.Control(func(fd uintptr) {
				_ = syscall.SetsockoptInt(int(fd), syscall.SOL_SOCKET, syscall.SO_RCVBUF, 2048)
				_ = syscall.SetsockoptInt(int(fd), syscall.IPPROTO_TCP, syscall.TCP_MAXSEG, 88)
			})
		}
	}
	nc, err := d.Dial("tcp", addr)
	if err != nil {
		return nil, nil, err
	}
	if _, err := nc.Write(pp2(src)); err != nil {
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

// R11-1 (default policy, max_ops_per_conn 1000): pipelined anonymous binds
// from an attacker that stops reading block the answer write inside bind(),
// where the connection is never evicted, until the sign-in deadline. No
// failure is counted and the network is never blocked; 10 connections from
// 4 addresses in one /24 keep every unsigned slot (max_conns 20 -> 10).
func TestR11AnonBindWriteBlockDefaults(t *testing.T) {
	s, _ := testServer(t)
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com"}
	cfg.MaxConns = 20
	st0 := s.State()
	st := *st0
	st.Config = cfg
	s.State = func() *dir.State { return &st }
	s.FailDelay = 0
	s.Proxies = []netip.Prefix{netip.MustParsePrefix("127.0.0.1/32")}
	buf := 25600
	if v := os.Getenv("R11_SNDBUF"); v != "" {
		buf, _ = strconv.Atoi(v)
	}
	ln0, _ := net.Listen("tcp", "127.0.0.1:0")
	go s.Serve(sndbufListener{ln0, buf})
	t.Cleanup(func() { ln0.Close() })
	addr := ln0.Addr().String()
	t.Logf("max ops per conn %d, unsigned cap %d, server send buffer %d", cfg.MaxOpsPerConn, cfg.MaxConns/2, buf)
	idle := os.Getenv("R11_CONTROL") != ""
	var stop atomic.Bool
	var wg sync.WaitGroup
	for i := 0; i < 10; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			src := hostIn(docNet24[0], 10+i/3)
			for !stop.Load() {
				tc, nc, err := dial11(addr, src, true)
				if err != nil {
					time.Sleep(20 * time.Millisecond)
					continue
				}
				t0 := time.Now()
				if !idle {
					c := &ldaptest.Client{C: tc, Max: 1 << 20}
					var batch []byte
					for k := 0; k < cfg.MaxOpsPerConn-1; k++ {
						op := ldaptest.BindOp("", "")
						switch os.Getenv("R11_KIND") {
						case "v2": // LDAPv2 bind: answered "LDAPv3 only", no event, no counter
							op = ber.Cons(0x60, ber.Integer(2), ber.Octets(""), ber.Prim(0x80, nil))
						case "sasl":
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
	time.Sleep(MinUnboundAge + 1500*time.Millisecond)
	ok, refused := 0, 0
	for i := 0; i < 20; i++ {
		tc, nc, err := dial11(addr, hostIn(wide48(200<<8|i), 5), false) // 20 other /48s
		good := false
		if err == nil {
			c := &ldaptest.Client{C: tc, Max: 1 << 20}
			_, code, err := c.Search(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass")))
			good = err == nil && code == 0
			nc.Close()
		}
		if good {
			ok++
		} else {
			refused++
		}
		time.Sleep(500 * time.Millisecond)
	}
	stop.Store(true)
	wg.Wait()
	blocked, _ := s.Limiter.Blocked(netip.MustParseAddr(hostIn(docNet24[0], 10)))
	snap := s.Stats.Snapshot(0, 48*time.Hour)
	var af, ok49 int64
	for _, h := range snap {
		af += h.Counters["auth_fail"]
		ok49 += h.Counters["conn_limit"]
	}
	t.Logf("control=%v kind=%q: attacker network blocked %v, auth_fail counter %d, conn_limit counter %d; newcomers admitted %d, refused %d",
		idle, os.Getenv("R11_KIND"), blocked, af, ok49, ok, refused)
	if !idle && refused > ok {
		t.Errorf("unsigned slots held by blocked anonymous-bind answers: %d of 20 new clients refused", refused)
	}
}
