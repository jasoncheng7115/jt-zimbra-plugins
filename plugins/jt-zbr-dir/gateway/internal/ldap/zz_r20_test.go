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
	"strings"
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

// Round 20 reviewer proof tests (scratch copy only).

type r20Person struct{ local, domain string }

func r20Mk(i int, p r20Person) (*dir.Entry, *dir.Credential) {
	id := fmt.Sprintf("%032x", 0x2000+i)
	salt := make([]byte, 16)
	salt[0], salt[1] = byte(i), byte(i>>8)
	h := sha256.Sum256(append(append([]byte{}, salt...), "Correct-Horse-1"...))
	e := &dir.Entry{ID: id, Type: "person", Domain: p.domain, Mail: p.local + "@" + p.domain, Attrs: map[string][]string{"cn": {"U"}}}
	c := &dir.Credential{ID: fmt.Sprintf("%032x", 0xa000+i), Owner: id, Device: "d", Algo: "sha256", Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1}
	return e, c
}

func r20Server(t *testing.T, ps []r20Person, mod func(*dir.Config)) (*Server, string, *atomic.Pointer[dir.State], []*dir.Entry, []*dir.Credential) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	cfg := dir.DefaultConfig()
	seen := map[string]bool{}
	for _, p := range ps {
		if !seen[p.domain] {
			seen[p.domain] = true
			cfg.Domains = append(cfg.Domains, p.domain)
		}
	}
	if mod != nil {
		mod(cfg)
	}
	var es []*dir.Entry
	var cs []*dir.Credential
	for i, p := range ps {
		e, c := r20Mk(i, p)
		es = append(es, e)
		cs = append(cs, c)
	}
	st, err := dir.Build(cfg, es, cs)
	if err != nil {
		t.Fatal(err)
	}
	cur := &atomic.Pointer[dir.State]{}
	cur.Store(st)
	s := &Server{
		State: func() *dir.State { return cur.Load() }, Limiter: auth.NewLimiter(), Pool: auth.NewPool(4),
		Log: event.New(io.Discard, nil), Stats: stats.New(), Quota: memQuota{},
		TLS:     TLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil }),
		Proxies: []netip.Prefix{netip.MustParsePrefix("127.0.0.1/32")},
	}
	s.Init()
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	go s.Serve(ln)
	t.Cleanup(func() { ln.Close(); s.Shutdown() })
	return s, ln.Addr().String(), cur, es, cs
}

// R20-A: DomainConnCap is per domain, but a tenant is a visibility group (SPEC 6.2 "同一集團").
// One tenant with two configured domains (a.example + b.example, one visibility group) holds
// 2 x max_conns/2 = every slot; a user of a third tenant (c.example) cannot connect at all.
// max_conns 100 here (person cap 4, domain cap 50: 13 accounts per domain); with the default
// 500 the same takes 13 accounts per domain with two credentials each (MaxConnsPerCred 10).
func TestR20TwoDomainTenantFillsServer(t *testing.T) {
	defer realCapFloor()()
	var ps []r20Person
	for i := 0; i < 13; i++ {
		ps = append(ps, r20Person{fmt.Sprintf("a%02d", i), "a.example"})
	}
	for i := 0; i < 13; i++ {
		ps = append(ps, r20Person{fmt.Sprintf("b%02d", i), "b.example"})
	}
	ps = append(ps, r20Person{"victim", "c.example"})
	s, addr, _, _, _ := r20Server(t, ps, func(c *dir.Config) {
		c.MaxConns = 100
		c.VisibilityGroups = [][]string{{"a.example", "b.example"}}
	})
	cfg := s.State().Config
	pc := PersonConnCap(cfg)
	held := 0
	var ncs []net.Conn
	defer func() {
		for _, nc := range ncs {
			nc.Close()
		}
	}()
	for i := 0; i < 26; i++ {
		for j := 0; j < pc; j++ {
			tc, nc, err := dial11(addr, hostIn(wide48((100+i)<<8|j), 1), false)
			if err != nil {
				continue
			}
			c := &ldaptest.Client{C: tc, Max: 1 << 20}
			if code, err := c.Bind(ps[i].local+"@"+ps[i].domain, "Correct-Horse-1"); err == nil && code == 0 {
				held++
				ncs = append(ncs, nc)
			} else {
				nc.Close()
			}
		}
	}
	time.Sleep(200 * time.Millisecond)
	ok := 0
	for k := 0; k < 5; k++ {
		if code, _, err := r13Bind(addr, "192.0.2.9", "victim@c.example", "Correct-Horse-1"); err == nil && code == 0 {
			ok++
		}
	}
	t.Logf("tenant {a,b}.example (one visibility group): %d signed-in connections of max_conns %d (person cap %d, fair share %d); c.example user signed in %d/5",
		held, cfg.MaxConns, pc, TenantFairShare(cfg, 2), ok)
	if ok == 0 {
		t.Errorf("R20-A: one tenant with two domains holds %d of %d slots; another tenant's user is refused 5/5", held, cfg.MaxConns)
	}
}

// R20-B: an automatic suspension (cred_multi_location with multi_location_suspend) exists only in the
// gateway. Revalidate now drops suspended ids absent from the current state. Zimbra leaves a
// credential out of the credentials push while its account is not active or hidden from the GAL
// (Sync.credsMessage: locked, maintenance during a mailbox move, closed...), and pushes the same id
// again when the account is active: the suspension is gone and the stolen password works again.
func TestR20SuspensionLiftedByTemporaryAbsence(t *testing.T) {
	ps := []r20Person{{"alice", "example.com"}, {"bob", "example.com"}}
	s, addr, cur, _, cs := r20Server(t, ps, nil)
	victim := cs[0].ID
	s.SetSuspended([]string{victim}) // as checkMulti does on cred_multi_location (persisted via OnSuspend)
	if code, _, err := r13Bind(addr, "192.0.2.1", "alice@example.com", "Correct-Horse-1"); err != nil || code == 0 {
		t.Fatalf("suspended credential should be refused first: %d %v", code, err)
	}
	// Admin locks alice (incident response) or her mailbox is moved: creds push without her credential.
	st1, err := cur.Load().WithCreds([]*dir.Credential{cs[1]})
	if err != nil {
		t.Fatal(err)
	}
	cur.Store(st1)
	s.Revalidate()
	// Account active again: Zimbra pushes the same credential again (unchanged id, rev, hash).
	st2, err := cur.Load().WithCreds([]*dir.Credential{cs[0], cs[1]})
	if err != nil {
		t.Fatal(err)
	}
	cur.Store(st2)
	s.Revalidate()
	code, _, err := r13Bind(addr, "192.0.2.1", "alice@example.com", "Correct-Horse-1")
	t.Logf("suspended after absence: %v; bind result %d %v", s.isSuspended(victim), code, err)
	if err == nil && code == 0 {
		t.Errorf("R20-B: the automatically suspended credential signs in again after its account was briefly inactive (suspension silently dropped)")
	}
}

// R20-C (soundness, expected to pass): person and domain counts return to zero after churn with
// rebinds to other accounts, over-cap binds, revocations and closes.
func TestR20CountsNoDrift(t *testing.T) {
	var ps []r20Person
	for i := 0; i < 6; i++ {
		ps = append(ps, r20Person{fmt.Sprintf("u%d", i), []string{"a.example", "b.example"}[i%2]})
	}
	s, addr, cur, _, cs := r20Server(t, ps, func(c *dir.Config) { c.MaxConns = 60 })
	var wg sync.WaitGroup
	for g := 0; g < 12; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			for r := 0; r < 6; r++ {
				tc, nc, err := dial11(addr, hostIn(wide48((50+g)<<8|r), 1), false)
				if err != nil {
					continue
				}
				c := &ldaptest.Client{C: tc, Max: 1 << 20}
				for b := 0; b < 3; b++ {
					p := ps[(g+r+b)%len(ps)]
					_, _ = c.Bind(p.local+"@"+p.domain, "Correct-Horse-1")
				}
				if r%2 == 0 {
					nc.Close()
				} else {
					go func() { time.Sleep(300 * time.Millisecond); nc.Close() }()
				}
			}
		}(g)
	}
	time.Sleep(150 * time.Millisecond)
	var fresh []*dir.Credential // new objects, as a real push decodes them (the live ones are read by binds)
	for _, c := range cs[1:] {
		cp := *c
		fresh = append(fresh, &cp)
	}
	st, _ := cur.Load().WithCreds(fresh) // revoke one credential mid-churn
	cur.Store(st)
	s.Revalidate()
	wg.Wait()
	deadline := time.Now().Add(5 * time.Second)
	for time.Now().Before(deadline) && s.ConnCount() > 0 {
		time.Sleep(50 * time.Millisecond)
	}
	s.mu.Lock()
	o, d, b, u := len(s.byOwner), len(s.byTenant), len(s.byCred), len(s.unbound)
	ow := fmt.Sprint(s.byOwner, s.byTenant)
	s.mu.Unlock()
	if o != 0 || d != 0 || b != 0 || u != 0 || s.ConnCount() != 0 {
		t.Errorf("drift: byOwner %d byTenant %d byCred %d unbound %d conns %d %s", o, d, b, u, s.ConnCount(), ow)
	}
	_ = strings.TrimSpace
}
