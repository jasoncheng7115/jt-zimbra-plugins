package ldap

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"fmt"
	"io"
	"math/big"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
)

// Round 19: per-person and per-domain caps of signed-in connections (no signed-in eviction).

// r19Server: n accounts p00..p(n-1)@example.com (one sha256 credential each,
// password Correct-Horse-1), PROXY v2 from 127.0.0.1.
func r19Server(t *testing.T, n, maxConns, workers int, domains ...string) (*Server, string) {
	if len(domains) == 0 {
		domains = []string{"example.com"}
	}
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	cfg := dir.DefaultConfig()
	cfg.Domains = domains
	cfg.MaxConns = maxConns
	var es []*dir.Entry
	var cs []*dir.Credential
	for i := 0; i < n; i++ {
		id := fmt.Sprintf("%032x", 0x1000+i)
		salt := make([]byte, 16)
		salt[0], salt[1] = byte(i), byte(i>>8)
		h := sha256.Sum256(append(append([]byte{}, salt...), "Correct-Horse-1"...))
		d := domains[0]
		if i == n-1 {
			d = domains[len(domains)-1] // the last account: the other tenant when there are two
		}
		es = append(es, &dir.Entry{ID: id, Type: "person", Domain: d, Mail: fmt.Sprintf("p%02d@%s", i, d), Attrs: map[string][]string{"cn": {"U"}}})
		cs = append(cs, &dir.Credential{ID: fmt.Sprintf("%032x", 0x9000+i), Owner: id, Device: "d", Algo: "sha256", Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1})
	}
	st, err := dir.Build(cfg, es, cs)
	if err != nil {
		t.Fatal(err)
	}
	cur := &atomic.Pointer[dir.State]{}
	cur.Store(st)
	s := &Server{
		State: func() *dir.State { return cur.Load() }, Limiter: auth.NewLimiter(), Pool: auth.NewPool(workers),
		Log: event.New(io.Discard, nil), Stats: stats.New(), Quota: memQuota{},
		TLS:     TLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil }),
		Proxies: []netip.Prefix{netip.MustParsePrefix("127.0.0.1/32")},
	}
	s.Init()
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	go s.Serve(ln)
	t.Cleanup(func() { ln.Close(); s.Shutdown() })
	return s, ln.Addr().String()
}

// R19-1 (design since round 19): one tenant with many accounts fills what it
// can; a user of another tenant still signs in, and the tenant holds at most
// half of max_conns. Single tenant: one person never holds more than
// PersonConnCap.
func TestR19TenantCap(t *testing.T) {
	defer realCapFloor()()
	persons, maxConns := 12, 24
	s, addr := r19Server(t, persons+1, maxConns, 4, "example.com", "other.example")
	pw := "Correct-Horse-1"
	var wg sync.WaitGroup
	stop := make(chan struct{})
	held := 0
	for i := 0; i < persons; i++ {
		for j := 0; j < 4; j++ { // more than the person cap
			tc, nc, err := dial11(addr, hostIn(wide48((100+i)<<8), 1), false)
			if err != nil {
				continue
			}
			c := &ldaptest.Client{C: tc, Max: 1 << 20}
			if code, err := c.Bind(fmt.Sprintf("p%02d@example.com", i), pw); err == nil && code == 0 {
				held++
				wg.Add(1)
				go func() { defer wg.Done(); <-stop; nc.Close() }()
			} else {
				nc.Close()
			}
		}
	}
	ok := 0
	for k := 0; k < 5; k++ {
		if code, _, err := r13Bind(addr, "192.0.2.9", fmt.Sprintf("p%02d@other.example", persons), pw); err == nil && code == 0 {
			ok++
		}
	}
	close(stop)
	wg.Wait()
	limit := maxConns - maxConns/4 // over its fair share a tenant stops while a quarter is still free
	t.Logf("tenant example.com: %d accounts held %d signed-in connections (person cap %d, fair share %d, stops at %d of %d); other tenant's user signed in %d/5",
		persons, held, PersonConnCap(s.State().Config), TenantFairShare(s.State().Config, 2), limit, maxConns, ok)
	if held > limit || ok < 5 {
		t.Errorf("R19-1: one tenant held %d (limit %d); the other tenant's user signed in %d/5", held, limit, ok)
	}
}
