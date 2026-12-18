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

// Round 14 proof tests (reviewer, scratch copy only).

// r14Server: four people user01..user04 with uid = local part (as the
// Zimbra side pushes it), production failure floor, PROXY v2 from 127.0.0.1.
func r14Server(t *testing.T, workers int) (*Server, string) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com"}
	var es []*dir.Entry
	var cs []*dir.Credential
	for i := 1; i <= 4; i++ {
		id := fmt.Sprintf("%032x", i)
		salt := make([]byte, 16)
		salt[0] = byte(i)
		h := sha256.Sum256(append(append([]byte{}, salt...), "Correct-Horse-1"...))
		es = append(es, &dir.Entry{ID: id, Type: "person", Domain: "example.com", UID: fmt.Sprintf("user%02d", i),
			Mail: fmt.Sprintf("user%02d@example.com", i), Attrs: map[string][]string{"cn": {"U"}}})
		cs = append(cs, &dir.Credential{ID: fmt.Sprintf("%032x", 100+i), Owner: id, Device: "d", Algo: "sha256",
			Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1})
	}
	st, err := dir.Build(cfg, es, cs)
	if err != nil {
		t.Fatal(err)
	}
	s := &Server{
		State: func() *dir.State { return st }, Limiter: auth.NewLimiter(), Pool: auth.NewPool(workers),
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

// R14-A: the throttling key of a real account is its entry ("e:"+ID) for every
// login form (email, uid, uid=...,base), while an unknown name gets one key per
// typed form ("n:"+name). Failures put on "x@example.com" therefore delay
// "x" only when x is a real account. A stranger builds the delay on the email
// form, then sends two parallel binds on the uid form from a fresh /24: for a
// real account the second waits the full account delay in Limiter.Gate, for
// an unknown name neither waits. Controls: a real and an unknown name probed
// on the same form they were failed on (both delayed: the intended
// invariant). Production floor, order rotated every round.
func TestR14AliasKeyRevealsAccount(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing proof: run with JTZ_TIMING=1 (not under -race)")
	}
	s, addr := r14Server(t, max(runtime.NumCPU(), 4))
	t.Logf("floor %v", s.FailFloorForTest())
	type series struct{ label, failName, probeName string }
	all := []series{
		{"real-cross", "user01@example.com", "user01"},
		{"unknown-cross", "nobody01@example.com", "nobody01"},
		{"real-same", "user02@example.com", "user02@example.com"},
		{"unknown-same", "nobody02@example.com", "nobody02@example.com"},
	}
	// Phase 1: seven failures on the email form (delay cap), each from its own /48.
	var wg sync.WaitGroup
	for si, sr := range all {
		for i := 0; i < 7; i++ {
			wg.Add(1)
			go func(si, i int, name string) {
				defer wg.Done()
				time.Sleep(time.Duration(i*4+si) * 300 * time.Millisecond)
				r14Fail(t, addr, wide48((50+si)<<8|i), name)
			}(si, i, sr.failName)
		}
	}
	wg.Wait()
	// Phase 2: per round and series, two parallel probes from a fresh /48.
	res := map[string][]time.Duration{}
	var mu sync.Mutex
	for round := 0; round < 3; round++ {
		order := append(append([]series{}, all[round%4:]...), all[:round%4]...)
		var wg sync.WaitGroup
		for oi, sr := range order {
			wg.Add(1)
			go func(oi int, sr series) {
				defer wg.Done()
				time.Sleep(time.Duration(oi) * 50 * time.Millisecond)
				wide := wide48((100+round)<<8 | (10 + oi))
				var w2 sync.WaitGroup
				var ds [2]time.Duration
				var codes [2]int64
				for j := 0; j < 2; j++ {
					w2.Add(1)
					go func(j int) {
						defer w2.Done()
						codes[j], ds[j], _ = r13Bind(addr, hostIn(wide, 1+j), sr.probeName, "wrong-guess")
					}(j)
				}
				w2.Wait()
				slow := max(ds[0], ds[1])
				mu.Lock()
				res[sr.label] = append(res[sr.label], slow)
				mu.Unlock()
				t.Logf("round %d %-13s probe %-22s codes=%v times=%v / %v", round, sr.label, sr.probeName, codes, ds[0].Round(time.Millisecond), ds[1].Round(time.Millisecond))
			}(oi, sr)
		}
		wg.Wait()
	}
	med := func(v []time.Duration) time.Duration {
		v = append([]time.Duration{}, v...)
		sort.Slice(v, func(i, j int) bool { return v[i] < v[j] })
		return v[len(v)/2]
	}
	for _, sr := range all {
		t.Logf("%-13s median slower probe %v", sr.label, med(res[sr.label]).Round(time.Millisecond))
	}
	minOf := func(v []time.Duration) time.Duration {
		m := v[0]
		for _, x := range v {
			m = min(m, x)
		}
		return m
	}
	maxOf := func(v []time.Duration) time.Duration {
		m := v[0]
		for _, x := range v {
			m = max(m, x)
		}
		return m
	}
	if minOf(res["real-cross"]) > maxOf(res["unknown-cross"])+2*time.Second {
		t.Errorf("R14-A: uid form of a real account carries the delay built on its email form (slowest probe >= %v), an unknown name does not (<= %v)",
			minOf(res["real-cross"]).Round(time.Millisecond), maxOf(res["unknown-cross"]).Round(time.Millisecond))
	}
}

// r14Fail puts one failure on name from the wide network src (see hostIn), retrying "busy" from neighbours.
func r14Fail(t *testing.T, addr, src, name string) {
	for try := 0; try < 6; try++ {
		code, _, err := r13Bind(addr, hostIn(src, 1+try), name, "wrong-guess")
		if err == nil && code == 49 {
			return
		}
		time.Sleep(500 * time.Millisecond)
	}
	t.Logf("could not fail %s from %s", name, src)
}

// R14-C: Limiter.Gate queues (and hashLane, hashBudget) are keyed by account
// plus the caller's /24 (or /48), not /32 (or /64) as the priority class has
// been since round 12. A stranger in the owner's /24 who has put a few
// failures on a name (the same for any name) probes it right after the owner
// signed in: the owner's bind reserved the lane for the account delay, so the
// probe waits it out. Unknown names, idle real accounts, and the same real
// account probed from another /24 answer at the floor. Production floor,
// order rotated.
func TestR14SameWideLaneShowsOwnerActivity(t *testing.T) {
	if os.Getenv("JTZ_TIMING") == "" {
		t.Skip("timing proof: run with JTZ_TIMING=1 (not under -race)")
	}
	s, addr := r14Server(t, max(runtime.NumCPU(), 4))
	t.Logf("floor %v", s.FailFloorForTest())
	names := []string{"user01@example.com", "user02@example.com", "nobody01@example.com"}
	var wg sync.WaitGroup
	for ni, n := range names {
		for i := 0; i < 5; i++ {
			wg.Add(1)
			go func(ni, i int, n string) {
				defer wg.Done()
				time.Sleep(time.Duration(i*3+ni) * 400 * time.Millisecond)
				r14Fail(t, addr, wide48((60+ni)<<8|i), n)
			}(ni, i, n)
		}
	}
	wg.Wait()
	res := map[string][]time.Duration{}
	var mu sync.Mutex
	rec := func(label string, d time.Duration, code int64) {
		mu.Lock()
		res[label] = append(res[label], d)
		mu.Unlock()
	}
	for round := 0; round < 3; round++ {
		var wg sync.WaitGroup
		jobs := []func(){
			func() { // owner of user01 signs in from host 5 of the round's /48 (the /24 of IPv4); strangers probe right after
				code, d, err := r13Bind(addr, hostIn(wide48(20<<8|round), 5), "user01@example.com", "Correct-Horse-1")
				if err != nil || code != 0 {
					t.Logf("owner bind code=%d err=%v (%v)", code, err, d)
				}
				var w2 sync.WaitGroup
				w2.Add(2)
				go func() {
					defer w2.Done()
					code, d, _ := r13Bind(addr, hostIn(wide48(20<<8|round), 99), "user01@example.com", "wrong-guess")
					rec("real-active-same24", d, code)
				}()
				go func() {
					defer w2.Done()
					code, d, _ := r13Bind(addr, hostIn(wide48(21<<8|round), 99), "user01@example.com", "wrong-guess")
					rec("real-active-other24", d, code)
				}()
				w2.Wait()
			},
			func() {
				code, d, _ := r13Bind(addr, hostIn(wide48(22<<8|round), 99), "user02@example.com", "wrong-guess")
				rec("real-idle", d, code)
			},
			func() {
				code, d, _ := r13Bind(addr, hostIn(wide48(23<<8|round), 99), "nobody01@example.com", "wrong-guess")
				rec("unknown", d, code)
			},
		}
		for oi := range jobs {
			j := jobs[(oi+round)%len(jobs)]
			wg.Add(1)
			go func(oi int) {
				defer wg.Done()
				time.Sleep(time.Duration(oi) * 30 * time.Millisecond)
				j()
			}(oi)
		}
		wg.Wait()
	}
	for _, l := range []string{"real-active-same24", "real-active-other24", "real-idle", "unknown"} {
		var ss []string
		for _, d := range res[l] {
			ss = append(ss, d.Round(time.Millisecond).String())
		}
		t.Logf("%-20s %v", l, ss)
	}
	lo := res["real-active-same24"][0]
	for _, d := range res["real-active-same24"] {
		lo = min(lo, d)
	}
	hi := time.Duration(0)
	for _, l := range []string{"real-active-other24", "real-idle", "unknown"} {
		for _, d := range res[l] {
			hi = max(hi, d)
		}
	}
	if lo > hi+500*time.Millisecond {
		t.Errorf("R14-C: a stranger in the owner's /24 sees the owner's sign-in (slowest control %v, fastest same-/24 probe %v)",
			hi.Round(time.Millisecond), lo.Round(time.Millisecond))
	}
}

// R14-D: a holder of one valid password makes a few networks known (here 4
// addresses, max_conns 20 -> 10 unsigned slots; the production 500 -> 250
// slots needs about 100 known networks in 25 /24s or /48s: two days of the
// per-person cap of 50) and keeps every unsigned slot filled with idle
// connections from them, rotating each one before the sign-in deadline. A
// newcomer from an unknown network can never evict a known connection, so
// first-time users (and everyone on a new address) are refused, without a
// single failure being counted. Controls: the same newcomers before the
// holder starts, and a returning user from a known network during the attack.
func TestR14HolderFillsUnsignedSlots(t *testing.T) {
	_, addr := r13Server(t, 20, 4)
	login := func(src, name string) bool {
		tc, nc, err := dial11(addr, src, false)
		if err != nil {
			return false
		}
		defer nc.Close()
		c := &ldaptest.Client{C: tc, Max: 1 << 20}
		code, err := c.Bind(name, "Correct-Horse-1")
		return err == nil && code == 0
	}
	for i := 1; i <= 4; i++ { // the holder's own networks
		if !login(hostIn(docNet24[0], i), "user01@example.com") {
			t.Fatal("holder sign-in")
		}
	}
	if !login("198.51.100.1", "user02@example.com") { // a returning user's network
		t.Fatal("returning user sign-in")
	}
	ok := 0
	for k := 0; k < 5; k++ {
		if login(hostIn(wide48(97<<8|k), 1), "user02@example.com") {
			ok++
		}
	}
	t.Logf("control, no holder: newcomers from unknown networks signed in %d/5", ok)

	stop := make(chan struct{})
	var wg sync.WaitGroup
	var held, refusedOwn atomic.Int32
	wg.Add(1)
	go func() { // the holder: one new idle connection every 250 ms, cycling its 4 addresses
		defer wg.Done()
		for i := 0; ; i++ {
			select {
			case <-stop:
				return
			case <-time.After(250 * time.Millisecond):
			}
			_, nc, err := dial11(addr, hostIn(docNet24[0], 1+i%4), false)
			if err != nil {
				refusedOwn.Add(1)
				continue
			}
			held.Add(1)
			go func() {
				defer nc.Close()
				buf := make([]byte, 64)
				for {
					if _, err := nc.Read(buf); err != nil {
						return
					}
				}
			}()
			go func() { <-stop; nc.Close() }()
		}
	}()
	time.Sleep(3 * time.Second)
	newOK, newN := 0, 20
	for k := 0; k < newN; k++ {
		if login(hostIn(wide48(98<<8|k), 1), "user02@example.com") {
			newOK++
		}
		time.Sleep(400 * time.Millisecond)
	}
	retOK := 0
	for k := 0; k < 5; k++ {
		if login("198.51.100.1", "user02@example.com") {
			retOK++
		}
	}
	close(stop)
	wg.Wait()
	t.Logf("holder: %d connections opened, %d refused; newcomers from unknown networks signed in %d/%d; returning user %d/5",
		held.Load(), refusedOwn.Load(), newOK, newN, retOK)
	if ok == 5 && newOK == 0 {
		t.Errorf("R14-D: one password holder with 4 known addresses keeps every newcomer from an unknown network out (0/%d)", newN)
	}
}
