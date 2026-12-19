package ldap

import (
	"bytes"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"fmt"
	"math/big"
	"net"
	"net/netip"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/filter"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
)

// Whole address book downloads (Config.AllowDownload, SPEC 6.2): Thunderbird's replication, its limits and logging.

// countQuota is a quota store that really counts (memQuota does not).
type countQuota struct {
	mu sync.Mutex
	m  map[string]int64
}

func (q *countQuota) AddQuota(day int64, k string, n int64) (int64, error) {
	q.mu.Lock()
	defer q.mu.Unlock()
	key := fmt.Sprint(day, "|", k)
	q.m[key] += n
	return q.m[key], nil
}
func (q *countQuota) Quota(day int64, k string) int64 {
	q.mu.Lock()
	defer q.mu.Unlock()
	return q.m[fmt.Sprint(day, "|", k)]
}
func (q *countQuota) Known(cred, net string, now time.Time) (bool, error) { return false, nil }
func (q *countQuota) NetSeen(net string, since time.Time) bool            { return true }

// sum adds every counter whose key (without the day) starts with prefix.
func (q *countQuota) sum(prefix string) int64 {
	q.mu.Lock()
	defer q.mu.Unlock()
	var n int64
	for k, v := range q.m {
		if i := strings.IndexByte(k, '|'); i >= 0 && strings.HasPrefix(k[i+1:], prefix) {
			n += v
		}
	}
	return n
}

// lockedBuf collects the event lines (event.Log writes them synchronously).
type lockedBuf struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (l *lockedBuf) Write(p []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	return l.b.Write(p)
}

// lines returns the event lines of one event name.
func (l *lockedBuf) lines(name string) []string {
	l.mu.Lock()
	defer l.mu.Unlock()
	var out []string
	for _, ln := range strings.Split(l.b.String(), "\n") {
		if strings.Contains(ln, " event="+name+" ") {
			out = append(out, ln)
		}
	}
	return out
}

type dlEnv struct {
	s    *Server
	addr string
	cur  *atomic.Pointer[dir.State]
	q    *countQuota
	log  *lockedBuf
	skew atomic.Int64 // seconds added to the server's clock
}

const (
	dlAlice  = 1 // published, example.com, OU 台北 > 業務部
	dlBob    = 2 // published, example.com, at the base
	dlHidden = 3 // sign-in only, example.com
	dlCarol  = 4 // sign-in only, example.org
	dlDave   = 5 // published, example.org (another tenant)
)

// dlState: the people above plus extra published example.com entries u0..u(extra-1) with a long title each.
func dlState(t testing.TB, allow bool, extra int, mut func(*dir.Config)) *dir.State {
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com", "example.org"}
	cfg.Fields = []string{"department", "title"}
	cfg.MaxSearchPerSec = 100
	cfg.AllowDownload = allow
	cfg.DownloadPolicy = dir.DownloadPolicyAdmin // (the 0.8.0 extension's policy: allow_download is a choice)
	if mut != nil {
		mut(cfg)
	}
	if err := cfg.Normalize(); err != nil {
		t.Fatal(err)
	}
	es := []*dir.Entry{
		{ID: soID(dlAlice), Type: "person", Domain: "example.com", UID: "alice", Mail: "alice@example.com",
			Attrs: map[string][]string{"cn": {"Alice Wang"}, "sn": {"Wang"}, "department": {"業務部"}}, Path: []string{"台北", "業務部"}},
		{ID: soID(dlBob), Type: "person", Domain: "example.com", UID: "bob", Mail: "bob@example.com",
			Attrs: map[string][]string{"cn": {"Bob Lin"}, "sn": {"Lin"}}},
		{ID: soID(dlDave), Type: "person", Domain: "example.org", UID: "dave", Mail: "dave@example.org",
			Attrs: map[string][]string{"cn": {"Dave Chen"}, "sn": {"Chen"}}},
	}
	long := strings.Repeat("職稱", 120) // 240 runes: entries of about 1 KB on the wire
	for i := 0; i < extra; i++ {
		es = append(es, &dir.Entry{ID: soID(0x10000 + i), Type: "person", Domain: "example.com", UID: fmt.Sprint("u", i),
			Mail: fmt.Sprintf("u%d@example.com", i), Attrs: map[string][]string{"cn": {fmt.Sprint("User ", i)}, "title": {long}}})
	}
	ss := []*dir.SigninEntry{
		{ID: soID(dlHidden), Domain: "example.com", Mail: "alice.hidden@example.com"},
		{ID: soID(dlCarol), Domain: "example.org", Mail: "carol@example.org"},
	}
	var creds []*dir.Credential
	for _, n := range []int{dlAlice, dlBob, dlHidden, dlCarol, dlDave} {
		creds = append(creds, soCred(n, soID(n)))
	}
	st, err := dir.BuildWith(cfg, es, ss, creds)
	if err != nil {
		t.Fatal(err)
	}
	return st
}

func dlServer(t testing.TB, st *dir.State) *dlEnv {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	env := &dlEnv{cur: &atomic.Pointer[dir.State]{}, q: &countQuota{m: map[string]int64{}}, log: &lockedBuf{}}
	env.cur.Store(st)
	s := &Server{
		State: func() *dir.State { return env.cur.Load() }, Limiter: auth.NewLimiter(), Pool: auth.NewPool(2),
		Log: event.New(env.log, nil), Stats: stats.New(), Quota: env.q,
		TLS: TLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil }), FailDelay: 10 * time.Millisecond,
	}
	s.now = func() time.Time { return time.Now().Add(time.Duration(env.skew.Load()) * time.Second) }
	s.Init()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go s.Serve(ln)
	t.Cleanup(func() { ln.Close(); s.Shutdown() })
	env.s, env.addr = s, ln.Addr().String()
	return env
}

func (env *dlEnv) bound(t testing.TB, name string) *ldaptest.Client {
	t.Helper()
	c, err := ldaptest.Dial(env.addr)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(c.Close)
	if code, err := c.Bind(name, soPW); err != nil || code != Success {
		t.Fatalf("bind %s: %d %v", name, code, err)
	}
	return c
}

// tbReplication is the search of Thunderbird 153's "Download Now" (LDAPReplicationService): the URL's DN and
// scope (base for an Account Hub address book), "(objectclass=*)", no attributes, no limits, no controls.
func tbReplication(base string, scope int64) []byte {
	return ldaptest.SearchOp(base, scope, 0, ldaptest.Pres("objectclass"))
}

func dlDNs(es []ldaptest.Entry) string {
	var ids []string
	for _, e := range es {
		ids = append(ids, e.DN)
	}
	return strings.Join(ids, " ")
}

func hasID(es []ldaptest.Entry, n int) bool { return strings.Contains(dlDNs(es), "uid="+soID(n)+",") }

func TestDownloadDisabledKeepsListAllRefused(t *testing.T) {
	env := dlServer(t, dlState(t, false, 0, nil))
	c := env.bound(t, "bob@example.com")
	es, code, err := c.Search(tbReplication(soBase, 2))
	if err != nil || code != UnwillingToPerform || len(es) != 0 {
		t.Fatalf("list all with downloads off: %v %d %v", err, code, es)
	}
	// Base scope (Account Hub): the container, as before.
	es, code, err = c.Search(tbReplication(soBase, 0))
	if err != nil || code != Success || len(es) != 1 || es[0].DN != soBase {
		t.Fatalf("base scope with downloads off: %v %d %v", err, code, es)
	}
	if len(env.log.lines("directory_downloaded")) != 0 || len(env.log.lines("search_rejected")) != 1 {
		t.Fatalf("events: %q", env.log.b.String())
	}
}

func TestDownloadThunderbirdReplication(t *testing.T) {
	env := dlServer(t, dlState(t, true, 0, func(c *dir.Config) { c.DownloadIntervalMin = 1 }))
	c := env.bound(t, "bob@example.com")
	for i, scope := range []int64{0, 2, 1} { // Account Hub (base), Properties dialog (subtree), one level
		env.skew.Add(61) // past the interval
		es, code, err := c.Search(tbReplication(soBase, scope))
		if err != nil || code != Success || len(es) != 2 || !hasID(es, dlAlice) || !hasID(es, dlBob) {
			t.Fatalf("scope %d: %v %d %s", scope, err, code, dlDNs(es))
		}
		// Every attribute of a search ("no list" = all published ones), objectClass included; never anything else.
		for _, e := range es {
			if len(e.Attrs["mail"]) != 1 || len(e.Attrs["cn"]) != 1 || len(e.Attrs["objectClass"]) == 0 {
				t.Fatalf("attributes: %v", e.Attrs)
			}
			for k := range e.Attrs {
				switch k {
				case "objectClass", "cn", "sn", "mail", "department", "ou", "title":
				default:
					t.Fatalf("unexpected attribute %s", k)
				}
			}
		}
		if got := len(env.log.lines("directory_downloaded")); got != i+1 {
			t.Fatalf("directory_downloaded lines: %d", got)
		}
	}
	ln := env.log.lines("directory_downloaded")[0]
	for _, want := range []string{"account=bob@example.com", "count=2", "ip=127.0.0.1", "cred=" + soID(0x900+dlBob), "ms="} {
		if !strings.Contains(ln, want) {
			t.Fatalf("event %q lacks %s", ln, want)
		}
	}
	// Not the search quota: no daily entry counter was used.
	if env.q.sum("a:") != 0 || env.q.sum("n:") != 0 || env.q.sum("da:") != 3 || env.q.sum("dw:") != 3 {
		t.Fatalf("counters: %v", env.q.m)
	}
	// A read of the container (objectClass or ou only) is still the container.
	env.skew.Add(61)
	es, code, err := c.Search(ldaptest.SearchOp(soBase, 0, 0, ldaptest.Pres("objectClass"), "objectClass", "ou"))
	if err != nil || code != Success || len(es) != 1 || es[0].DN != soBase {
		t.Fatalf("container read: %v %d %v", err, code, es)
	}
	// Only the replication shape is a download: any other "list all" search gets the answer it had before
	// downloads existed (refused at sub scope, the container at base scope) and uses up nothing.
	before := env.q.sum("da:")
	notDL := map[string][]byte{
		"(cn=**) sub":            ldaptest.SearchOp(soBase, 2, 0, ldaptest.Sub("cn", "", nil, ""), strings.Split(tbAttrs, ",")...),
		"TB empty term sub":      ldaptest.SearchOp(soBase, 2, 100, tbQuickFilter(""), strings.Split(tbAttrs, ",")...),
		"(&) sub":                ldaptest.SearchOp(soBase, 2, 0, ldaptest.And()),
		"(mail=*) sub":           ldaptest.SearchOp(soBase, 2, 0, ldaptest.Pres("mail")),
		"objectclass with attrs": ldaptest.SearchOp(soBase, 2, 0, ldaptest.Pres("objectclass"), "cn", "mail"),
		"objectclass size 1000":  ldaptest.SearchOp(soBase, 2, 1000, ldaptest.Pres("objectclass")),
		"and of objectclass":     ldaptest.SearchOp(soBase, 2, 0, ldaptest.And(ldaptest.Pres("objectclass"), ldaptest.Pres("mail"))),
	}
	for name, op := range notDL {
		env.skew.Add(61)
		if es, code, _ := c.Search(op); len(es) != 0 || code != UnwillingToPerform {
			t.Fatalf("%s: %d entries, code %d", name, len(es), code)
		}
	}
	for name, op := range map[string][]byte{
		"(cn=**) base":       ldaptest.SearchOp(soBase, 0, 0, ldaptest.Sub("cn", "", nil, ""), strings.Split(tbAttrs, ",")...),
		"TB empty term base": ldaptest.SearchOp(soBase, 0, 100, tbQuickFilter(""), strings.Split(tbAttrs, ",")...),
		"(mail=*) base":      ldaptest.SearchOp(soBase, 0, 0, ldaptest.Pres("mail")),
	} {
		env.skew.Add(61)
		if es, code, _ := c.Search(op); code != Success || len(es) != 1 || es[0].DN != soBase {
			t.Fatalf("%s: %d %v", name, code, es)
		}
	}
	if env.q.sum("da:") != before || len(env.log.lines("directory_download_refused")) != 0 {
		t.Fatalf("a search that is not a download was counted: %d -> %d", before, env.q.sum("da:"))
	}
	// A class filter in the address book URL ((objectClass=person)) is still a replication.
	env.skew.Add(61)
	if es, code, _ := c.Search(ldaptest.SearchOp(soBase, 2, 0, ldaptest.Eq("objectClass", "person"))); code != Success || len(es) != 2 {
		t.Fatalf("(objectClass=person): %d %d", code, len(es))
	}
}

func TestDownloadTenantsAndSigninOnly(t *testing.T) {
	env := dlServer(t, dlState(t, true, 0, nil))
	// The sign-in only account of example.com sees example.com's published people, never itself.
	es, code, err := env.bound(t, "alice.hidden@example.com").Search(tbReplication(soBase, 2))
	if err != nil || code != Success || len(es) != 2 || hasID(es, dlHidden) || hasID(es, dlCarol) || hasID(es, dlDave) {
		t.Fatalf("hidden: %v %d %s", err, code, dlDNs(es))
	}
	// example.org: only Dave (Carol is sign-in only), nothing of example.com.
	es, code, err = env.bound(t, "dave@example.org").Search(tbReplication(soBase, 2))
	if err != nil || code != Success || len(es) != 1 || !hasID(es, dlDave) {
		t.Fatalf("dave: %v %d %s", err, code, dlDNs(es))
	}
	es, code, err = env.bound(t, "carol@example.org").Search(tbReplication(soBase, 0))
	if err != nil || code != Success || len(es) != 1 || !hasID(es, dlDave) {
		t.Fatalf("carol: %v %d %s", err, code, dlDNs(es))
	}
	// An OU of another tenant: not found, as for a search.
	_, code, _ = env.bound(t, "dave@example.org").Search(tbReplication("ou=台北,"+soBase, 2))
	if code != NoSuchObject {
		t.Fatalf("other tenant's OU: %d", code)
	}
	// An OU: only the people under it.
	env.skew.Add(3600)
	es, code, err = env.bound(t, "bob@example.com").Search(tbReplication("ou=台北,"+soBase, 2))
	if err != nil || code != Success || len(es) != 1 || !hasID(es, dlAlice) {
		t.Fatalf("OU: %v %d %s", err, code, dlDNs(es))
	}
}

func TestDownloadSizeLimitAndPaging(t *testing.T) {
	env := dlServer(t, dlState(t, true, 120, func(c *dir.Config) { c.DownloadIntervalMin = 1; c.MaxResults = 10 }))
	c := env.bound(t, "bob@example.com")
	// A size limit is not Thunderbird's replication: not a download.
	es, code, err := c.Search(ldaptest.SearchOp(soBase, 2, 7, ldaptest.Pres("objectClass")))
	if err != nil || code != UnwillingToPerform || len(es) != 0 {
		t.Fatalf("size limit 7: %v %d %d", err, code, len(es))
	}
	// Not the per-search cap (10 here): everything.
	env.skew.Add(61)
	es, code, err = c.Search(tbReplication(soBase, 2))
	if err != nil || code != Success || len(es) != 122 {
		t.Fatalf("all: %v %d %d", err, code, len(es))
	}
	// Paged results (Thunderbird does not use them): one answer with every entry and an empty cookie.
	env.skew.Add(61)
	paged := ber.Seq(ber.Octets(OIDPagedResults), ber.Prim(0x04, ber.Seq(ber.Integer(5), ber.Octets(""))))
	m, _ := c.Msg(tbReplication(soBase, 2), paged)
	if err := c.Send(m); err != nil {
		t.Fatal(err)
	}
	n := 0
	for {
		p, err := c.Read()
		if err != nil {
			t.Fatal(err)
		}
		if p.Children[1].Tag == 4 {
			n++
			continue
		}
		code, _ := ber.Int(p.Children[1].Children[0])
		if code != Success || n != 122 || len(p.Children) < 3 || len(p.Children[2].Children) != 1 ||
			string(p.Children[2].Children[0].Children[0].Value) != OIDPagedResults {
			t.Fatalf("paged: code %d, %d entries, %d parts", code, n, len(p.Children))
		}
		break
	}
	if got := env.q.sum("da:"); got != 2 {
		t.Fatalf("downloads counted: %d", got)
	}
}

func TestDownloadLimits(t *testing.T) {
	env := dlServer(t, dlState(t, true, 0, func(c *dir.Config) {
		c.DownloadPerAccount = 2
		c.DownloadPerNet = 3
		c.DownloadIntervalMin = 5
	}))
	bob := env.bound(t, "bob@example.com")
	ok := func(c *ldaptest.Client, who string) {
		t.Helper()
		if es, code, err := c.Search(tbReplication(soBase, 2)); err != nil || code != Success || len(es) == 0 {
			t.Fatalf("%s: download refused: %v %d", who, err, code)
		}
	}
	refused := func(c *ldaptest.Client, who, reason string) {
		t.Helper()
		before := len(env.log.lines("directory_download_refused"))
		es, code, err := c.Search(tbReplication(soBase, 2))
		if err != nil || code != UnwillingToPerform || len(es) != 0 {
			t.Fatalf("%s: not refused: %v %d %d", who, err, code, len(es))
		}
		l := env.log.lines("directory_download_refused")
		if len(l) != before+1 || !strings.Contains(l[len(l)-1], "reason="+reason) {
			t.Fatalf("%s: refusal events %q", who, l)
		}
	}
	ok(bob, "bob 1")
	refused(bob, "bob within the interval", DownloadInterval)
	// Another connection of the same person (or another of its passwords) meets the same interval.
	refused(env.bound(t, "bob@example.com"), "bob second connection", DownloadInterval)
	env.skew.Add(4 * 60)
	refused(bob, "bob after 4 minutes", DownloadInterval)
	env.skew.Add(61)
	ok(bob, "bob 2")
	if l := env.log.lines("download_limit_reached"); len(l) != 1 || !strings.Contains(l[0], "kind=account") {
		t.Fatalf("limit reached: %q", l)
	}
	env.skew.Add(6 * 60)
	refused(bob, "bob 3", DownloadAccountLimit)
	// Refusals use nothing up: the interval and counts are those of the real downloads.
	if got := env.q.sum("da:"); got != 2 {
		t.Fatalf("bob's count: %d", got)
	}
	// The /24 of 127.0.0.1: Alice gets its third download, Dave (another tenant, same network) is refused.
	ok(env.bound(t, "alice@example.com"), "alice")
	refused(env.bound(t, "dave@example.org"), "dave", DownloadNetLimit)
	if l := env.log.lines("download_limit_reached"); len(l) != 2 || !strings.Contains(l[1], "kind=ip") || !strings.Contains(l[1], "net="+netip.MustParsePrefix("127.0.0.1/24").Masked().String()) {
		t.Fatalf("net limit reached: %q", l)
	}
	// The next day starts again.
	env.skew.Add(86400)
	ok(bob, "bob next day")
	// Searching is unchanged meanwhile: a short term is still empty, a real one still answered.
	if es, code, _ := bob.Search(ldaptest.SearchOp(soBase, 2, 0, ldaptest.Sub("cn", "a", nil, ""))); code != Success || len(es) != 0 {
		t.Fatalf("short search: %d %d", code, len(es))
	}
	if es, code, _ := bob.Search(ldaptest.SearchOp(soBase, 2, 0, ldaptest.Sub("cn", "ali", nil, ""))); code != Success || len(es) != 1 {
		t.Fatalf("search: %d %d", code, len(es))
	}
	// The remembered download times are pruned after a day.
	env.skew.Add(2 * 86400)
	env.s.Sweep()
	env.s.mu.Lock()
	n := len(env.s.dlLast)
	env.s.mu.Unlock()
	if n != 0 {
		t.Fatalf("%d download times kept", n)
	}
}

// Many connections and passwords at once cannot pass the limits: the interval is taken before counting.
func TestDownloadParallel(t *testing.T) {
	env := dlServer(t, dlState(t, true, 0, func(c *dir.Config) { c.DownloadPerAccount = 100 }))
	const n = 8
	cs := make([]*ldaptest.Client, n)
	for i := range cs {
		cs[i] = env.bound(t, "bob@example.com")
	}
	var wg sync.WaitGroup
	var okN atomic.Int32
	for _, c := range cs {
		wg.Add(1)
		go func(c *ldaptest.Client) {
			defer wg.Done()
			if _, code, err := c.Search(tbReplication(soBase, 2)); err == nil && code == Success {
				okN.Add(1)
			}
		}(c)
	}
	wg.Wait()
	if okN.Load() != 1 || env.q.sum("da:") != 1 {
		t.Fatalf("%d parallel downloads succeeded, %d counted", okN.Load(), env.q.sum("da:"))
	}
}

// A new snapshot during a download ends it (the old directory is not kept next to the new one). Most of the address
// book had left already, so the download stays counted (refundOnChange: only one stopped at its first check is
// handed back).
func TestDownloadEndsOnNewSnapshot(t *testing.T) {
	env := dlServer(t, dlState(t, true, 5000, nil))
	c := env.bound(t, "bob@example.com")
	m, _ := c.Msg(tbReplication(soBase, 2))
	if err := c.Send(m); err != nil {
		t.Fatal(err)
	}
	if p, err := c.Read(); err != nil || p.Children[1].Tag != 4 {
		t.Fatalf("first entry: %v", err)
	}
	time.Sleep(200 * time.Millisecond) // the server is blocked writing (the client does not read)
	env.cur.Store(dlState(t, true, 5000, nil))
	n := 1
	for {
		p, err := c.Read()
		if err != nil {
			t.Fatal(err)
		}
		if p.Children[1].Tag == 4 {
			n++
			continue
		}
		code, _ := ber.Int(p.Children[1].Children[0])
		if code != Unavailable || n >= 5002 {
			t.Fatalf("after a new snapshot: code %d after %d entries", code, n)
		}
		break
	}
	if got := env.q.sum("da:"); got != 1 {
		t.Fatalf("a download that sent %d entries was handed back: %d", n, got)
	}
	if l := env.log.lines("directory_downloaded"); len(l) != 1 || !strings.Contains(l[0], "reason=directory_changed") {
		t.Fatalf("events: %q", l)
	}
	if _, code, _ := c.Search(tbReplication(soBase, 2)); code != UnwillingToPerform {
		t.Fatalf("download again at once (interval kept): %d", code)
	}
	if !refundOnChange(0) || !refundOnChange(DownloadCheckEach-1) || refundOnChange(DownloadCheckEach) {
		t.Fatal("refundOnChange")
	}
}

// One download at a time per person and per /24 or /48 (DownloadSlots is for the whole gateway).
func TestDownloadOnePerPersonAndNetwork(t *testing.T) {
	env := dlServer(t, dlState(t, true, 5000, func(c *dir.Config) { c.DownloadIntervalMin = 1 }))
	c := env.bound(t, "bob@example.com")
	m, _ := c.Msg(tbReplication(soBase, 2))
	if err := c.Send(m); err != nil {
		t.Fatal(err)
	}
	if p, err := c.Read(); err != nil || p.Children[1].Tag != 4 {
		t.Fatalf("first entry: %v", err)
	}
	time.Sleep(200 * time.Millisecond) // bob's download waits on his connection
	env.skew.Add(120)                  // past the interval: only the running download stops the next one
	for _, who := range []string{"bob@example.com", "alice@example.com"} {
		if _, code, _ := env.bound(t, who).Search(tbReplication(soBase, 2)); code != Busy {
			t.Fatalf("%s during bob's download: %d", who, code)
		}
	}
	for {
		p, err := c.Read()
		if err != nil {
			t.Fatal(err)
		}
		if p.Children[1].Tag != 4 {
			break
		}
	}
	if _, code, _ := env.bound(t, "alice@example.com").Search(tbReplication(soBase, 2)); code != Success {
		t.Fatalf("alice after bob's download: %d", code)
	}
	if env.q.sum("da:") != 2 || len(env.log.lines("directory_download_refused")) != 0 {
		t.Fatalf("busy answers used something up: %v", env.q.m)
	}
}

// 50,000 entries of about 1 KB each are streamed: while the client does not read, the gateway holds only a small
// buffer (it waits on the connection instead of collecting the answer), and all of them arrive.
func TestDownloadLargeStreams(t *testing.T) {
	if testing.Short() {
		t.Skip("50,000 entries")
	}
	const n = 50000
	st := dlState(t, true, n-2, nil)
	env := dlServer(t, st)
	c := env.bound(t, "bob@example.com")
	runtime.GC()
	var m0 runtime.MemStats
	runtime.ReadMemStats(&m0)
	msg, _ := c.Msg(tbReplication(soBase, 2))
	if err := c.Send(msg); err != nil {
		t.Fatal(err)
	}
	if p, err := c.Read(); err != nil || p.Children[1].Tag != 4 {
		t.Fatalf("first entry: %v", err)
	}
	time.Sleep(500 * time.Millisecond) // the gateway fills the socket buffers and waits
	runtime.GC()
	var m1 runtime.MemStats
	runtime.ReadMemStats(&m1)
	if statSum(env.s, "download") != 0 {
		t.Fatal("the download finished while the client was not reading: not streamed")
	}
	grow := int64(m1.HeapAlloc) - int64(m0.HeapAlloc)
	got, total := 1, int64(0)
	start := time.Now()
	for {
		p, err := c.Read()
		if err != nil {
			t.Fatal(err)
		}
		if p.Children[1].Tag == 4 {
			got++
			total += int64(len(p.Children[1].Children[0].Value))
			continue
		}
		code, _ := ber.Int(p.Children[1].Children[0])
		if code != Success || got != n {
			t.Fatalf("code %d, %d entries", code, got)
		}
		break
	}
	t.Logf("%d entries in %v; live heap growth while waiting %d KB", got, time.Since(start), grow/1024)
	if grow > 8<<20 { // the whole answer is about 50 MB
		t.Fatalf("live heap grew by %d KB while the client was not reading", grow/1024)
	}
}

func statSum(s *Server, name string) int64 {
	var n int64
	for _, h := range s.Stats.Snapshot(0, 48*time.Hour) {
		n += h.Counters[name]
	}
	return n
}

func TestReplicationShape(t *testing.T) {
	parse := func(b []byte) *filter.Node {
		p, err := ber.Parse(b, ber.Limits{MaxDepth: 10, MaxElements: 100})
		if err != nil {
			t.Fatal(err)
		}
		f, err := filter.Parse(p, filter.DefaultLimits, func(string) bool { return true })
		if err != nil {
			t.Fatal(err)
		}
		return f
	}
	for name, c := range map[string]struct {
		f     []byte
		size  int64
		attrs []string
		want  bool
	}{
		"thunderbird":        {ldaptest.Pres("objectclass"), 0, nil, true},
		"star attrs":         {ldaptest.Pres("objectClass"), 0, []string{"*"}, true},
		"class filter":       {ldaptest.Eq("objectClass", "person"), 0, nil, true},
		"size limit":         {ldaptest.Pres("objectclass"), 100, nil, false},
		"attribute list":     {ldaptest.Pres("objectclass"), 0, []string{"cn"}, false},
		"(cn=**)":            {ldaptest.Sub("cn", "", nil, ""), 0, nil, false},
		"(mail=*)":           {ldaptest.Pres("mail"), 0, nil, false},
		"(&)":                {ldaptest.And(), 0, nil, false},
		"and objectclass":    {ldaptest.And(ldaptest.Pres("objectclass")), 0, nil, false},
		"or of empty terms":  {tbQuickFilter(""), 0, nil, false},
		"objectclass substr": {ldaptest.Sub("objectclass", "pers", nil, ""), 0, nil, false},
	} {
		if got := replicationSearch(parse(c.f), &SearchRequest{SizeLimit: c.size, Attrs: c.attrs}); got != c.want {
			t.Errorf("%s: %v", name, got)
		}
	}
}

// An older extension sends no allow_download: downloads stay off.
func TestDownloadConfigDefaults(t *testing.T) {
	c := dir.DefaultConfig()
	if c.AllowDownload || c.DownloadPerAccount != 4 || c.DownloadPerNet != 100 || c.DownloadIntervalMin != 5 {
		t.Fatalf("defaults: %+v", c)
	}
	c = &dir.Config{AllowDownload: true, DownloadPolicy: dir.DownloadPolicyAdmin, DownloadPerAccount: 1000, DownloadPerNet: -5, DownloadIntervalMin: 99999}
	if err := c.Normalize(); err != nil || !c.AllowDownload || c.DownloadPerAccount != 100 || c.DownloadPerNet != 1 || c.DownloadIntervalMin != 1440 {
		t.Fatalf("bounds: %+v %v", c, err)
	}
	// a policy from a 0.1.x extension (no download_policy): its allow_download was the old default, so off (0.8.0)
	c = &dir.Config{AllowDownload: true}
	if err := c.Normalize(); err != nil || c.AllowDownload {
		t.Fatalf("0.1.x policy: %+v %v", c, err)
	}
}
