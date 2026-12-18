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
	"os"
	"runtime"
	"sort"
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

// r13Server: two accounts (user01, user02), production failure floor
// (FailDelay 0), PROXY v2 from 127.0.0.1 so tests choose source addresses.
// r13State holds the state pointer of the last test server.
var r13State atomic.Pointer[atomic.Pointer[dir.State]]

func r13Server(t *testing.T, maxConns, workers int) (*Server, string) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com"}
	if maxConns > 0 {
		cfg.MaxConns = maxConns
	}
	var es []*dir.Entry
	var cs []*dir.Credential
	for i := 1; i <= 2; i++ {
		id := fmt.Sprintf("%032x", i)
		salt := make([]byte, 16)
		salt[0] = byte(i)
		h := sha256.Sum256(append(append([]byte{}, salt...), "Correct-Horse-1"...))
		es = append(es, &dir.Entry{ID: id, Type: "person", Domain: "example.com", Mail: fmt.Sprintf("user%02d@example.com", i), Attrs: map[string][]string{"cn": {"U"}}})
		cs = append(cs, &dir.Credential{ID: fmt.Sprintf("%032x", 100+i), Owner: id, Device: "d", Algo: "sha256", Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1})
	}
	st, err := dir.Build(cfg, es, cs)
	if err != nil {
		t.Fatal(err)
	}
	cur := &atomic.Pointer[dir.State]{} // swapped by tests while the server runs (as the gateway does)
	cur.Store(st)
	r13State.Store(cur)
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

func r13Bind(addr, src, name, pw string) (int64, time.Duration, error) {
	tc, nc, err := dial11(addr, src, false)
	if err != nil {
		return -1, 0, err
	}
	defer nc.Close()
	c := &ldaptest.Client{C: tc, Max: 1 << 20}
	t0 := time.Now()
	code, err := c.Bind(name, pw)
	return code, time.Since(t0), err
}

// R13-A: the per-account delay (Limiter.Gate) is kept for every name, real
// or not, but Limiter.Success clears it when the account signs in. A
// stranger who keeps a few failures on a candidate name sees two parallel
// wrong-password binds answered at the floor once the real owner has signed
// in anywhere, and seconds later for a name that does not exist. Controls:
// two unknown names, and a real account that has not signed in (delayed like
// the unknown names). Production floor (FailDelay 0); order rotated.
func TestR13DelayResetRevealsAccount(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("load-timing test: run with JTZ_TIMING=1 (not under -race)")
	}
	s, addr := r13Server(t, 0, max(runtime.NumCPU(), 4))
	floor := s.FailFloorForTest()
	names := []string{"user01@example.com", "user02@example.com", "nobody01@example.com", "nobody02@example.com"}
	// Phase 1: six failures per name, each from its own /48 (no network gets near its block limit).
	var wg sync.WaitGroup
	var bad atomic.Int32
	for ni, n := range names {
		for i := 0; i < 6; i++ {
			wg.Add(1)
			go func(ni, i int, n string) {
				defer wg.Done()
				time.Sleep(time.Duration(i) * 1500 * time.Millisecond)
				code, _, err := r13Bind(addr, hostIn(wide48((10+ni)<<8|i), 1), n, "wrong-guess")
				for try := 0; code == 51 && try < 5; try++ { // pool busy on a loaded machine: retry
					code, _, err = r13Bind(addr, hostIn(wide48((10+ni)<<8|i), 2+try), n, "wrong-guess")
				}
				if err != nil || code != 49 {
					bad.Add(1)
					t.Logf("phase1 %s #%d code=%d err=%v", n, i, code, err)
				}
			}(ni, i, n)
		}
	}
	wg.Wait()
	if bad.Load() > 0 {
		t.Fatalf("%d phase-1 binds not answered invalidCredentials", bad.Load())
	}
	// The real owner of user01 signs in once, from home.
	if code, _, err := r13Bind(addr, "203.0.113.250", "user01@example.com", "Correct-Horse-1"); err != nil || code != 0 {
		t.Fatalf("owner sign-in code=%d err=%v", code, err)
	}
	probe := func(round, ni int, n string) time.Duration {
		src := hostIn(wide48((100+round)<<8|ni), 1) // a fresh /48 per probe
		var mu sync.Mutex
		var worst time.Duration
		var wg sync.WaitGroup
		for k := 0; k < 2; k++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				code, d, err := r13Bind(addr, src, n, "another-guess")
				if err != nil || code != 49 {
					t.Errorf("probe %s code=%d err=%v", n, code, err)
				}
				mu.Lock()
				worst = max(worst, d)
				mu.Unlock()
			}()
		}
		wg.Wait()
		return worst
	}
	res := map[string][]time.Duration{}
	orders := [][]int{{0, 1, 2, 3}, {3, 2, 1, 0}, {2, 0, 3, 1}}
	for r, ord := range orders {
		for _, ni := range ord {
			res[names[ni]] = append(res[names[ni]], probe(r, ni, names[ni]))
		}
	}
	keys := append([]string{}, names...)
	sort.Strings(keys)
	for _, n := range keys {
		t.Logf("floor %v  %-22s slower of two parallel binds: %v", floor, n, res[n])
	}
	// (Regression since the fix: the owner's sign-in no longer clears the delay, so the signed-in account is
	// delayed like the unknown names and the unused account.)
	for r := range orders {
		if res[names[0]][r] < floor+time.Second {
			t.Errorf("round %d: the signed-in account is not delayed like the others (%v): a stranger can tell it", r, res[names[0]][r])
		}
	}
	if !t.Failed() {
		t.Logf("no oracle: the signed-in account looks like the unknown names (%v vs %v)", res[names[0]], res[names[2]])
	}
}

// R13-B: a newcomer from a known network may evict an unsigned connection
// from an unknown network at any age, before its own TLS handshake. One known
// address (here made known by a password holder's own sign-in; a NAT or
// CGNAT neighbour of any user gets the same) that opens and drops bare TCP
// connections while the unsigned slots are taken (an anonymous holder flood
// that by itself locks nobody out) keeps every unknown-network user out.
// Control: the same flood and the same connect loop from an address that
// never signed in. The legitimate user needs 100 ms between TLS and the bind
// answer (about one internet round trip).
func TestR13KnownEvictorLocksOutUnknownUsers(t *testing.T) {
	if os.Getenv("R13_PROBE") == "" {
		t.Skip("exploration probe of round 13 (not reproduced as a lockout); run with R13_PROBE=1")
	}
	_, addr := r13Server(t, 20, 4) // unsigned cap 10
	known, unknown := "192.0.2.1", "198.51.100.1"
	if code, _, err := r13Bind(addr, known, "user01@example.com", "Correct-Horse-1"); err != nil || code != 0 {
		t.Fatalf("holder sign-in code=%d err=%v", code, err)
	}
	time.Sleep(200 * time.Millisecond)
	stop := make(chan struct{})
	var wg sync.WaitGroup
	// Holder flood: exactly the 10 unsigned slots, idle, from 4 unknown /48s (never binds, never counted as failures).
	for g := 0; g < 10; g++ {
		wg.Add(1)
		go func(g int) {
			defer wg.Done()
			src := hostIn(wide48((71+g/3)<<8), 1)
			for {
				select {
				case <-stop:
					return
				default:
				}
				tc, nc, err := dial11(addr, src, false)
				if err != nil {
					time.Sleep(20 * time.Millisecond)
					continue
				}
				_ = nc.SetReadDeadline(time.Now().Add(12 * time.Second))
				buf := make([]byte, 16)
				go func() { <-stop; nc.Close() }()
				_, _ = tc.Read(buf)
				nc.Close()
			}
		}(g)
	}
	time.Sleep(time.Second)
	phase := func(evictor string, trials int) (ok int, evictions int64) {
		var stopE atomic.Bool
		var n atomic.Int64
		var ewg sync.WaitGroup
		if evictor != "" {
			for k := 0; k < 2; k++ {
				ewg.Add(1)
				go func() {
					defer ewg.Done()
					for !stopE.Load() {
						nc, err := net.DialTimeout("tcp", addr, time.Second)
						if err != nil {
							continue
						}
						_, _ = nc.Write(pp2(evictor))
						time.Sleep(time.Millisecond)
						nc.Close()
						n.Add(1)
					}
				}()
			}
		}
		time.Sleep(300 * time.Millisecond)
		for i := 0; i < trials; i++ {
			host := 1 // phases with a connect loop reuse one address per trial, as before
			if evictor != "" {
				host = 10
			}
			src := hostIn(wide48(200<<8|i), host)
			// A client that retries: up to 20 connection attempts, 50 ms apart.
			for a := 0; a < 20; a++ {
				tc, nc, err := dial11(addr, src, false)
				if err != nil {
					time.Sleep(50 * time.Millisecond)
					continue
				}
				time.Sleep(100 * time.Millisecond)
				c := &ldaptest.Client{C: tc, Max: 1 << 20}
				code, err := c.Bind("user02@example.com", "Correct-Horse-1")
				nc.Close()
				if err == nil && code == 0 {
					ok++
					break
				}
				time.Sleep(50 * time.Millisecond)
			}
			time.Sleep(100 * time.Millisecond)
		}
		stopE.Store(true)
		ewg.Wait()
		return ok, n.Load()
	}
	results := map[string][]int{}
	for _, ev := range []string{"", unknown, known, unknown, known} {
		ok, n := phase(ev, 10)
		label := map[string]string{"": "no connect loop", unknown: "connect loop, unknown addr", known: "connect loop, KNOWN addr"}[ev]
		results[label] = append(results[label], ok)
		t.Logf("%-28s unknown-network user signed in %d/10 (loop connections %d)", label, ok, n)
	}
	close(stop)
	wg.Wait()
	for _, v := range append(results["connect loop, unknown addr"], results["no connect loop"]...) {
		if v < 8 {
			t.Errorf("control failed: unknown-address loop already locks users out (%v)", results)
		}
	}
	for _, v := range results["connect loop, KNOWN addr"] {
		if v > 2 {
			t.Errorf("known evictor did not lock users out (%v)", results)
		}
	}
}

// R13-C: networks made known with a credential stay known (eviction
// priority, emergency-mode allow list) after that credential is revoked;
// only a restart drops them (the store forgets the revoked credential's rows,
// the in-memory table keeps them up to 366 days).
func TestR13RevokedCredKeepsNetworksKnown(t *testing.T) {
	s, addr := r13Server(t, 0, 2)
	if code, _, err := r13Bind(addr, "192.0.2.1", "user01@example.com", "Correct-Horse-1"); err != nil || code != 0 {
		t.Fatalf("sign-in code=%d err=%v", code, err)
	}
	st0 := s.State()
	cfg := *st0.Config
	cfg.Emergency = true
	var es []*dir.Entry
	for _, e := range st0.Entries {
		es = append(es, e)
	}
	var cs []*dir.Credential
	for _, c := range st0.AllCreds() {
		if c.Owner != fmt.Sprintf("%032x", 1) { // user01's credential revoked
			cs = append(cs, c)
		}
	}
	st, err := dir.Build(&cfg, es, cs)
	if err != nil {
		t.Fatal(err)
	}
	r13State.Load().Store(st)
	s.Revalidate()
	s.mu.Lock()
	known := s.netKnownLocked("192.0.2.1/32")
	s.mu.Unlock()
	t.Logf("after revocation: eviction priority=%v, emergency allow=%v", known, s.knownNet("192.0.2.1/32", time.Now().AddDate(0, 0, -cfg.EmergencyDays)))
	tc, nc, err := dial11(addr, "192.0.2.1", false)
	if err == nil {
		_ = tc
		nc.Close()
	}
	_, _, err2 := dial11(addr, "198.51.100.1", false)
	t.Logf("emergency mode: revoked holder's network admitted=%v, never-seen network admitted=%v", err == nil, err2 == nil)
	// (Regression since the fix: the revoked credential's network is no longer known.)
	if known {
		t.Error("a revoked credential's network still has eviction priority")
	}
}
