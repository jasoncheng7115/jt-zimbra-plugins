package ldap

import (
	"context"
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

// R13-B: a newcomer from a known network could evict an unsigned connection
// from an unknown network at any age, before its own TLS handshake, and the
// victim choice preferred connections still in their handshake. One known
// address (here made known by a password holder's own sign-in; a NAT or
// CGNAT neighbour of any user gets the same) that opens and drops bare TCP
// connections while the unsigned slots are taken (an anonymous holder flood
// that by itself locks nobody out) kept every unknown-network user out
// whose handshake takes about one internet round trip: 0/10 before 0.8.1.
// (The 0.1.0 to 0.8.0 probe did not show it: its users' handshakes took no
// time on loopback and its later phases reused networks that an earlier
// phase had made known.) Since 0.8.1 an unsigned connection younger than
// MinUnboundAge goes only when no older one can, and a known newcomer
// evicts at most YoungEvictPerMin of them a minute. Each phase uses fresh
// networks for the users, whose client waits 50 ms before each write (a TLS
// handshake of about 100 ms) and retries up to 20 times, 50 ms apart.
// Control: the same flood and the same connect loop from an address that
// never signed in, and no connect loop at all.
func TestR13KnownEvictorDoesNotLockOutUnknownUsers(t *testing.T) {
	if testing.Short() {
		t.Skip("load test (about 20 s)")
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
				done := make(chan struct{})
				go func() {
					select {
					case <-stop:
					case <-done:
					}
					nc.Close()
				}()
				buf := make([]byte, 16)
				_, _ = tc.Read(buf)
				close(done)
			}
		}(g)
	}
	time.Sleep(time.Second)
	phase := func(pi int, evictor string, trials int) (ok, attempts int, loops int64) {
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
			src := hostIn(wide48((200+pi)<<8|i), 10) // never seen before (not known)
			// A client that retries: up to 20 connection attempts, 50 ms apart.
			for a := 0; a < 20; a++ {
				attempts++
				tc, nc, err := dialRTT(addr, src, 50*time.Millisecond)
				if err != nil {
					time.Sleep(50 * time.Millisecond)
					continue
				}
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
		return ok, attempts, n.Load()
	}
	label := map[string]string{"": "no connect loop", unknown: "connect loop, unknown addr", known: "connect loop, KNOWN addr"}
	results := map[string][]int{}
	for pi, ev := range []string{"", unknown, known, unknown, known} {
		ok, att, n := phase(pi, ev, 10)
		results[label[ev]] = append(results[label[ev]], ok)
		t.Logf("%-28s unknown-network user signed in %d/10 in %d attempts (loop connections %d)", label[ev], ok, att, n)
	}
	close(stop)
	wg.Wait()
	for _, l := range []string{label[""], label[unknown]} {
		for _, v := range results[l] {
			if v < 8 {
				t.Errorf("control failed: %s already locks users out (%v)", l, results)
			}
		}
	}
	for _, v := range results[label[known]] {
		if v < 8 {
			t.Errorf("R13-B: a known address's connect loop locks unknown-network users out (%v)", results)
		}
	}
}

// rttConn waits d before each write: a client about one round trip away (its TLS handshake takes about 2 d).
type rttConn struct {
	net.Conn
	d time.Duration
}

func (r rttConn) Write(b []byte) (int, error) { time.Sleep(r.d); return r.Conn.Write(b) }

// dialRTT is dial11 with a client whose every write waits d.
func dialRTT(addr, src string, d time.Duration) (*tls.Conn, net.Conn, error) {
	nc, err := net.DialTimeout("tcp", addr, 5*time.Second)
	if err != nil {
		return nil, nil, err
	}
	if _, err := nc.Write(pp2(src)); err != nil {
		nc.Close()
		return nil, nil, err
	}
	tc := tls.Client(rttConn{nc, d}, &tls.Config{InsecureSkipVerify: true}) //nolint:gosec // test
	_ = nc.SetDeadline(time.Now().Add(5 * time.Second))
	if err := tc.Handshake(); err != nil {
		nc.Close()
		return nil, nil, err
	}
	_ = nc.SetDeadline(time.Time{})
	return tc, nc, nil
}

// R13-B (unit): the victim order and the budget behind the fix. An unsigned
// connection younger than MinUnboundAge goes only when no older one can go,
// only to a known newcomer, only when it is itself unprotected, and only
// within YoungEvictPerMin unrefunded evictions per known network and minute
// (refunded when the newcomer signs in; at most YoungEvictMaxKeys networks).
func TestR13YoungEvictionBudget(t *testing.T) {
	s, _ := r13Server(t, 20, 1)
	mk := func(src string, age time.Duration, tlsDone, known bool) *conn {
		a, b := net.Pipe()
		t.Cleanup(func() { a.Close(); b.Close() })
		ip := netip.MustParseAddr(src)
		return &conn{nc: a, ip: ip, net: auth.Net(ip), wide: auth.Net48(ip), start: time.Now().Add(-age), tlsDone: tlsDone, known: known,
			cancel: func() {}}
	}
	old := mk("198.51.100.1", 3*time.Second, true, false)           // idle holder, TLS done
	young := mk("198.51.100.2", 100*time.Millisecond, false, false) // a client one round trip into its handshake
	youngKnown := mk("192.0.2.7", 100*time.Millisecond, false, true)
	s.mu.Lock()
	defer s.mu.Unlock()
	set := func(cs ...*conn) {
		clear(s.unbound)
		for _, c := range cs {
			s.unbound[c] = struct{}{}
		}
	}
	defer clear(s.unbound)
	set(old, young)
	if v := s.pickUnboundLocked(nil, nil, true, true); v != old {
		t.Errorf("known newcomer evicts the young connection in its handshake before the older idle one (got %v)", v == young)
	}
	set(young)
	if v := s.pickUnboundLocked(nil, nil, false, true); v != nil {
		t.Error("unknown newcomer evicts a young connection")
	}
	if v := s.pickUnboundLocked(nil, nil, true, false); v != nil {
		t.Error("known newcomer without budget evicts a young connection")
	}
	if v := s.pickUnboundLocked(nil, nil, true, true); v != young {
		t.Error("known newcomer with budget cannot evict a young connection (churn floods would lock returning users out)")
	}
	set(youngKnown)
	if v := s.pickUnboundLocked(nil, nil, true, true); v != nil {
		t.Error("a young protected known connection was evicted")
	}
	base := time.Date(2026, 12, 20, 10, 0, 5, 0, time.UTC)
	cur := base
	s.now = func() time.Time { return cur }
	defer func() { s.now = time.Now }()
	var dummy conn
	for i := 0; i < YoungEvictPerMin; i++ {
		if !s.youngBudgetLocked("n:a") {
			t.Fatalf("budget refused after %d", i)
		}
		s.useYoungLocked(&dummy, "n:a")
	}
	if s.youngBudgetLocked("n:a") {
		t.Errorf("more than %d unrefunded young evictions a minute for one network", YoungEvictPerMin)
	}
	if !s.youngBudgetLocked("n:b") {
		t.Error("one network's budget used up another's")
	}
	s.youngRefundLocked(&dummy) // the last newcomer signed in
	if !s.youngBudgetLocked("n:a") || dummy.youngKey != "" {
		t.Error("a sign-in does not refund its newcomer's young eviction")
	}
	s.useYoungLocked(&dummy, "n:a")
	cur = base.Add(time.Minute)
	if !s.youngBudgetLocked("n:a") {
		t.Error("the budget does not renew the next minute")
	}
	s.youngRefundLocked(&dummy) // a charge of the previous minute: nothing to refund in the new table
	if s.youngUse["n:a"] != 0 || len(s.youngUse) != 0 {
		t.Errorf("a refund of last minute's charge changed this minute's table: %v", s.youngUse)
	}
	for i := 0; i < YoungEvictMaxKeys; i++ {
		s.youngUse[fmt.Sprintf("n:%d", i)] = 1
	}
	if s.youngBudgetLocked("n:new") || !s.youngBudgetLocked("n:7") || len(s.youngUse) > YoungEvictMaxKeys {
		t.Errorf("key cap: keys=%d", len(s.youngUse))
	}
}

// R13-B review (0.8.1): under a flood that keeps every unsigned slot younger
// than MinUnboundAge, every admission of a returning user from a known
// network needs a young eviction. With a budget charged for every such
// eviction, the user got 10 of 30 connections in a minute (conn_limit_total
// for the rest; 0.8.0: 30/30). Evictions are charged only to newcomers that
// do not sign in: a returning user who signs in each time is admitted every
// time, while bare connections from the same network still stop after
// YoungEvictPerMin. Real register and attach (the bind's sign-in step).
func TestR13ReturningUserUnderYoungFlood(t *testing.T) {
	s, _ := r13Server(t, 20, 1) // unsigned cap 10
	st := s.State()
	cfg := st.Config
	var e *dir.Entry
	for _, x := range st.Entries {
		if x.Mail == "user01@example.com" {
			e = x
		}
	}
	var cr *dir.Credential
	for _, x := range st.AllCreds() {
		if e != nil && x.Owner == e.ID {
			cr = x
		}
	}
	if e == nil || cr == nil {
		t.Fatal("test account missing")
	}
	mk := func(src string, age time.Duration) *conn {
		a, b := net.Pipe()
		t.Cleanup(func() { a.Close(); b.Close() })
		ip := netip.MustParseAddr(src)
		ctx, cancel := context.WithCancel(context.Background())
		t.Cleanup(cancel)
		return &conn{nc: a, ip: ip, net: auth.Net(ip), wide: auth.Net48(ip), start: time.Now().Add(-age), ctx: ctx, cancel: cancel}
	}
	known := "192.0.2.9"
	kn := auth.Net(netip.MustParseAddr(known)).String()
	s.mu.Lock()
	s.knownNets[kn] = s.now().Unix()
	s.knownBy[kn] = cr.ID
	s.mu.Unlock()
	flood := 0
	fill := func() { // young flood connections up to the unsigned cap
		s.mu.Lock()
		defer s.mu.Unlock()
		for len(s.unbound) < max(cfg.MaxConns/2, 1) {
			x := mk(hostIn(wide48(500+flood), 1), 50*time.Millisecond)
			flood++
			s.conns[x] = struct{}{}
			s.perNet[x.net]++
			s.perWide[x.wide]++
			s.addUnboundLocked(x)
		}
	}
	run := func(signIn bool, n int) (ok int) {
		for i := 0; i < n; i++ {
			fill()
			c := mk(known, 0)
			if !s.register(c, cfg) {
				continue
			}
			ok++
			if signIn && !s.attach(c, e, cr) {
				t.Errorf("sign-in %d refused", i)
			}
			s.unregister(c) // the user leaves again
		}
		return ok
	}
	cleanup := func() {
		s.mu.Lock()
		defer s.mu.Unlock()
		for x := range s.unbound {
			delete(s.conns, x)
			s.delUnboundLocked(x)
		}
		clear(s.perNet)
		clear(s.perWide)
	}
	defer cleanup()
	// stay inside one minute of the budget table
	if sec := time.Now().Second(); sec > 50 {
		time.Sleep(time.Duration(61-sec) * time.Second)
	}
	got := run(true, 3*YoungEvictPerMin)
	t.Logf("returning user who signs in: admitted %d/%d under a young flood", got, 3*YoungEvictPerMin)
	if got != 3*YoungEvictPerMin {
		t.Errorf("a returning user who signs in each time was refused under a young flood: %d/%d", got, 3*YoungEvictPerMin)
	}
	bare := run(false, 3*YoungEvictPerMin)
	t.Logf("bare connections from the same network: admitted %d/%d", bare, 3*YoungEvictPerMin)
	if bare != YoungEvictPerMin {
		t.Errorf("bare connections from a known network evicted %d young connections in a minute (budget %d)", bare, YoungEvictPerMin)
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
