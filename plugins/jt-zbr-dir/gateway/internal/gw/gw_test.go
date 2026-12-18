package gw

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"golang.org/x/crypto/argon2"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/config"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/push"
)

type syncBuf struct {
	mu sync.Mutex
	b  bytes.Buffer
}

func (s *syncBuf) Write(p []byte) (int, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.b.Write(p)
}
func (s *syncBuf) String() string { s.mu.Lock(); defer s.mu.Unlock(); return s.b.String() }

func freePort(t *testing.T) string {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	return l.Addr().String()
}

type env struct {
	t        *testing.T
	app      *App
	ldapAddr string
	pushAddr string
	priv     ed25519.PrivateKey
	client   *http.Client
	seq      int64
	logs     *syncBuf
	cancel   context.CancelFunc
	done     chan error
}

func clientCert(t *testing.T, dir, name string) (tls.Certificate, string) {
	k, err := GenKey(filepath.Join(dir, name+".key"))
	if err != nil {
		t.Fatal(err)
	}
	crt, err := SelfSigned(k, "zimbra push client", nil, nil, 365)
	if err != nil {
		t.Fatal(err)
	}
	os.WriteFile(filepath.Join(dir, name+".crt"), crt, 0o600)
	c, err := tls.LoadX509KeyPair(filepath.Join(dir, name+".crt"), filepath.Join(dir, name+".key"))
	if err != nil {
		t.Fatal(err)
	}
	pin, _ := Pin(crt)
	return c, pin
}

func newEnv(t *testing.T) *env { return newEnvOpt(t, false) }

// newEnvOpt optionally trusts PROXY v2 headers from 127.0.0.1, so tests can
// present any source address.
func newEnvOpt(t *testing.T, proxy bool) *env {
	dd := t.TempDir()
	os.Chmod(dd, 0o700)
	k, _ := GenKey(filepath.Join(dd, PushKey))
	crt, _ := SelfSigned(k, "push", nil, []net.IP{net.ParseIP("127.0.0.1")}, 30)
	WriteFileAtomic(filepath.Join(dd, PushCert), crt)
	serverPin, _ := Pin(crt)
	lk, _ := GenKey(filepath.Join(dd, LDAPSKey))
	lcrt, _ := SelfSigned(lk, "ldap.example.com", []string{"ldap.example.com"}, nil, 30)
	WriteFileAtomic(filepath.Join(dd, LDAPSCrt), lcrt)

	cdir := t.TempDir()
	cc, pin := clientCert(t, cdir, "client")
	pub, priv, _ := ed25519.GenerateKey(rand.Reader)

	e := &env{t: t, ldapAddr: freePort(t), pushAddr: freePort(t), priv: priv, logs: &syncBuf{}, seq: time.Now().UnixMilli()}
	boot := &config.Bootstrap{LDAPSListen: []string{e.ldapAddr}, PushListen: e.pushAddr, PushAllow: []string{"127.0.0.1/32"}, DataDir: dd}
	if proxy {
		boot.ProxyFrom = []string{"127.0.0.1"}
	}
	b, _ := json.Marshal(boot)
	boot, err := config.Parse(b)
	if err != nil {
		t.Fatal(err)
	}
	a, err := New(boot, e.logs)
	if err != nil {
		t.Fatal(err)
	}
	a.LDAP.FailDelay = 50 * time.Millisecond
	if err := a.SetPairing(&push.Pairing{SignKeys: []string{base64.StdEncoding.EncodeToString(pub)}, ClientPins: []string{pin}}); err != nil {
		t.Fatal(err)
	}
	e.app = a
	e.client = pushClient(cc, serverPin)
	ctx, cancel := context.WithCancel(context.Background())
	e.cancel = cancel
	e.done = make(chan error, 1)
	go func() { e.done <- a.Run(ctx) }()
	for i := 0; i < 100; i++ {
		if c, err := net.Dial("tcp", e.ldapAddr); err == nil {
			c.Close()
			break
		}
		time.Sleep(20 * time.Millisecond)
	}
	t.Cleanup(func() {
		cancel()
		select {
		case <-e.done:
		case <-time.After(10 * time.Second):
			t.Error("shutdown timeout")
		}
	})
	return e
}

func pushClient(cc tls.Certificate, serverPin string) *http.Client {
	return &http.Client{Timeout: 20 * time.Second, Transport: &http.Transport{TLSClientConfig: &tls.Config{
		Certificates:       []tls.Certificate{cc},
		InsecureSkipVerify: true, //nolint:gosec // pinned below
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			h := sha256.Sum256(raw[0])
			if hex.EncodeToString(h[:]) != serverPin {
				return errors.New("server pin mismatch")
			}
			return nil
		},
	}}}
}

type pushOpt struct {
	seq    int64
	ts     int64
	badSig bool
	gzip   bool
	client *http.Client
}

func (e *env) post(path, kind string, v any, o pushOpt) (int, map[string]any) {
	e.t.Helper()
	body, _ := json.Marshal(v)
	if o.gzip {
		var b bytes.Buffer
		w := gzip.NewWriter(&b)
		w.Write(body)
		w.Close()
		body = b.Bytes()
	}
	if o.seq == 0 {
		e.seq++
		o.seq = e.seq
	}
	if o.ts == 0 {
		o.ts = time.Now().Unix()
	}
	hdr := push.Sign(e.priv, "POST", path, kind, o.seq, o.ts, body)
	if o.badSig {
		body = append(body, ' ')
	}
	req, _ := http.NewRequest("POST", "https://"+e.pushAddr+path, bytes.NewReader(body))
	for k, v := range hdr {
		req.Header.Set(k, v)
	}
	if o.gzip {
		req.Header.Set("Content-Encoding", "gzip")
	}
	c := e.client
	if o.client != nil {
		c = o.client
	}
	resp, err := c.Do(req)
	if err != nil {
		return -1, map[string]any{"err": err.Error()}
	}
	defer resp.Body.Close()
	var m map[string]any
	b, _ := io.ReadAll(resp.Body)
	json.Unmarshal(b, &m)
	return resp.StatusCode, m
}

func hid(s string) string { h := sha256.Sum256([]byte(s)); return hex.EncodeToString(h[:16]) }

func shaCred(id, owner, pw string, rev int64) map[string]any {
	salt := make([]byte, 16)
	rand.Read(salt)
	h := sha256.Sum256(append(append([]byte{}, salt...), pw...))
	return map[string]any{"id": id, "owner": owner, "device": "Laptop Outlook", "algo": "sha256",
		"salt": base64.StdEncoding.EncodeToString(salt), "hash": base64.StdEncoding.EncodeToString(h[:]), "rev": rev}
}

func argonCred(id, owner, pw string) map[string]any {
	salt := make([]byte, 16)
	rand.Read(salt)
	h := argon2.IDKey([]byte(pw), salt, 3, 64*1024, 1, 32)
	return map[string]any{"id": id, "owner": owner, "device": "Thunderbird", "algo": "argon2id", "m": 64 * 1024, "t": 3, "p": 1,
		"salt": base64.StdEncoding.EncodeToString(salt), "hash": base64.StdEncoding.EncodeToString(h), "rev": 1}
}

func people(n int) []map[string]any {
	var out []map[string]any
	for i := 0; i < n; i++ {
		out = append(out, map[string]any{
			"id": hid(fmt.Sprint("p", i)), "type": "person", "domain": "example.com", "uid": fmt.Sprintf("user%02d", i),
			"mail": fmt.Sprintf("user%02d@example.com", i),
			"attrs": map[string][]string{"cn": {fmt.Sprintf("Person %02d", i)}, "sn": {"Person"}, "givenName": {fmt.Sprintf("P%02d", i)},
				"displayName": {fmt.Sprintf("Person %02d", i)}, "mobile": {"0912-000-000"}, "department": {"台北 > 業務部"}},
			"path": []string{"台北", "業務部"},
		})
	}
	out = append(out, map[string]any{"id": hid("other"), "type": "person", "domain": "example.org", "uid": "jdoe", "mail": "jdoe@example.org",
		"attrs": map[string][]string{"cn": {"Person Other"}, "sn": {"Other"}}})
	return out
}

func mustOK(t *testing.T, code int, m map[string]any) {
	t.Helper()
	if code != 200 || m["ok"] != true {
		t.Fatalf("push failed: %d %v", code, m)
	}
}

func (e *env) seed() {
	t := e.t
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "fields": []string{"department"}}, pushOpt{})
	mustOK(t, code, m)
	code, m = e.post("/v1/push", "snapshot", map[string]any{"entries": people(60)}, pushOpt{gzip: true})
	mustOK(t, code, m)
	code, m = e.post("/v1/push", "credentials", map[string]any{"creds": []any{
		shaCred(hid("c1"), hid("p1"), "Correct-Horse-1", 1),
		argonCred(hid("c2"), hid("p2"), "Battery-Staple-2"),
		shaCred(hid("c3"), hid("other"), "Other-Domain-3", 1),
	}}, pushOpt{})
	mustOK(t, code, m)
}

func dial(t *testing.T, addr string) *ldaptest.Client {
	t.Helper()
	c, err := ldaptest.Dial(addr)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(c.Close)
	return c
}

func TestBindRules(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("", ""); code != ldap.InvalidCredentials {
		t.Error("anonymous bind:", code)
	}
	if code, _ := c.Bind("user01@example.com", ""); code != ldap.InvalidCredentials {
		t.Error("unauthenticated bind:", code)
	}
	m, _ := c.Msg(ldaptest.SASLBindOp(""))
	c.Send(m)
	p, _ := c.Read()
	if _, code, _ := ldaptest.Result(p); code != ldap.AuthMethodNotSupported {
		t.Error("sasl:", code)
	}
	t0 := time.Now()
	if code, _ := c.Bind("user01@example.com", "wrong"); code != ldap.InvalidCredentials {
		t.Error("wrong password:", code)
	}
	if time.Since(t0) < 50*time.Millisecond {
		t.Error("failure floor not applied")
	}
	t0 = time.Now()
	if code, _ := c.Bind("nobody@example.com", "x"); code != ldap.InvalidCredentials {
		t.Error("unknown account:", code)
	}
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != ldap.Success {
		t.Fatal("good bind:", code)
	}
	if code, _ := c.Bind("USER02", "Battery-Staple-2"); code != ldap.Success {
		t.Error("uid + argon2id bind:", code)
	}
	if code, _ := c.Bind("uid=user01,ou=people,dc=directory", "Correct-Horse-1"); code != ldap.Success {
		t.Error("dn bind:", code)
	}
	if !strings.Contains(e.logs.String(), "event=auth_fail") || !strings.Contains(e.logs.String(), "reason=no_account") {
		t.Error("auth_fail not logged")
	}
	if strings.Contains(e.logs.String(), "Correct-Horse-1") || strings.Contains(e.logs.String(), "wrong") {
		t.Error("password in log")
	}
}

func TestSearchRules(t *testing.T) {
	e := newEnv(t)
	e.seed()
	pc0, pm0 := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "fields": []string{"department"}, "max_search_per_sec": 100}, pushOpt{})
	mustOK(t, pc0, pm0)
	// before bind
	c := dial(t, e.ldapAddr)
	es, code, _ := c.Search(ldaptest.SearchOp("", 0, 0, ldaptest.Pres("objectClass")))
	if code != 0 || len(es) != 1 || es[0].Attrs["supportedLDAPVersion"][0] != "3" || es[0].Attrs["namingContexts"] != nil {
		t.Error("root dse", code, es)
	}
	if _, code, _ := c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Sub("cn", "Pe", nil, ""))); code != ldap.InsufficientAccessRights {
		t.Error("search before bind:", code)
	}
	c.Bind("user01@example.com", "Correct-Horse-1")
	base := "ou=people,dc=directory"
	check := func(name string, f []byte, wantN int, wantCode int64) []ldaptest.Entry {
		t.Helper()
		es, code, err := c.Search(ldaptest.SearchOp(base, 2, 0, f))
		if err != nil || code != wantCode || len(es) != wantN {
			t.Errorf("%s: n=%d code=%d err=%v (want n=%d code=%d)", name, len(es), code, err, wantN, wantCode)
		}
		return es
	}
	check("list all", ldaptest.Pres("objectClass"), 0, ldap.UnwillingToPerform)
	check("mail=*", ldaptest.Pres("mail"), 0, ldap.UnwillingToPerform)
	check("NOT", ldaptest.Not(ldaptest.Eq("cn", "x")), 0, ldap.UnwillingToPerform)
	check("approx", ldaptest.Approx("cn", "Person"), 0, ldap.UnwillingToPerform)
	check("too short", ldaptest.Sub("cn", "P", nil, ""), 0, ldap.Success)
	es = check("prefix capped", ldaptest.Sub("cn", "Pe", nil, ""), 50, ldap.SizeLimitExceeded)
	if len(es) > 0 {
		if es[0].Attrs["mobile"] != nil {
			t.Error("unpublished mobile returned")
		}
		if es[0].Attrs["department"] == nil || es[0].Attrs["ou"] == nil || es[0].Attrs["mail"] == nil {
			t.Error("published fields missing", es[0].Attrs)
		}
		if !strings.HasPrefix(es[0].DN, "uid=") || !strings.HasSuffix(es[0].DN, ",ou=業務部,ou=台北,ou=people,dc=directory") {
			t.Error("dn", es[0].DN)
		}
	}
	check("mobile probe", ldaptest.Sub("mobile", "0912", nil, ""), 0, ldap.Success)
	check("cross domain", ldaptest.Eq("mail", "jdoe@example.org"), 0, ldap.Success)
	check("cross domain by name", ldaptest.Sub("cn", "Person Oth", nil, ""), 0, ldap.Success)
	check("thunderbird", ldaptest.Or(ldaptest.Sub("cn", "Person 0", nil, ""), ldaptest.Sub("mail", "Person 0", nil, "")), 10, ldap.Success)
	check("department path", ldaptest.Sub("department", "", []string{"業務"}, ""), 50, ldap.SizeLimitExceeded)
	// per-connection search rate (default 5/s, raised to 100 here)

	// requested attributes
	got, _, _ := c.Search(ldaptest.SearchOp(base, 2, 0, ldaptest.Eq("mail", "user05@example.com"), "cn", "mobile", "userPassword", "+"))
	if len(got) != 1 || len(got[0].Attrs) != 1 || got[0].Attrs["cn"][0] != "Person 05" {
		t.Error("requested attrs", got)
	}
	// base read of an entry DN (Outlook "properties")
	if len(got) == 1 {
		dn := ""
		all, _, _ := c.Search(ldaptest.SearchOp(base, 2, 0, ldaptest.Eq("mail", "user05@example.com")))
		dn = all[0].DN
		r, code, _ := c.Search(ldaptest.SearchOp(dn, 0, 0, ldaptest.Pres("objectClass")))
		if code != 0 || len(r) != 1 {
			t.Error("base read of entry", code, len(r))
		}
	}
	// OU as base
	if r, code, _ := c.Search(ldaptest.SearchOp("ou=業務部,ou=台北,"+base, 2, 5, ldaptest.Sub("cn", "Pe", nil, ""))); code != ldap.SizeLimitExceeded || len(r) != 5 {
		t.Error("ou base + client size limit", code, len(r))
	}
	if _, code, _ := c.Search(ldaptest.SearchOp("ou=nope,"+base, 2, 0, ldaptest.Sub("cn", "Pe", nil, ""))); code != ldap.NoSuchObject {
		t.Error("unknown base", code)
	}
	// paged results: one page only
	pc := ber.Seq(ber.Octets(ldap.OIDPagedResults), ber.Boolean(true), ber.Prim(0x04, ber.Seq(ber.Integer(10), ber.Octets(""))))
	if r, code, _ := c.Search(ldaptest.SearchOp(base, 2, 0, ldaptest.Sub("cn", "Pe", nil, "")), pc); code != ldap.SizeLimitExceeded || len(r) != 10 {
		t.Error("paged", code, len(r))
	}
	// write operations and StartTLS
	m, _ := c.Msg(ber.Prim(0x4a, []byte("uid=x,"+base)))
	c.Send(m)
	p, _ := c.Read()
	if app, code, _ := ldaptest.Result(p); app != 11 || code != ldap.UnwillingToPerform {
		t.Error("delete", app, code)
	}
	m, _ = c.Msg(ber.Cons(0x77, ber.Prim(0x80, []byte(ldap.OIDStartTLS))))
	c.Send(m)
	p, _ = c.Read()
	if app, code, _ := ldaptest.Result(p); app != 24 || code != ldap.UnwillingToPerform {
		t.Error("starttls", app, code)
	}
	// unsupported critical control (an RFC 5612 example OID)
	cc := ber.Seq(ber.Octets("1.3.6.1.4.1.32473.1"), ber.Boolean(true))
	if _, code, _ := c.Search(ldaptest.SearchOp(base, 2, 0, ldaptest.Sub("cn", "Pe", nil, "")), cc); code != ldap.UnavailableCriticalExtension {
		t.Error("critical control", code)
	}
	// oversized message closes the connection
	big := ber.Seq(ber.Integer(99), ber.Cons(0x63, ber.Octets(strings.Repeat("x", 70000))))
	c.Send(big)
	if _, err := c.Read(); err == nil {
		// a notice of disconnection may arrive first
		if _, err := c.Read(); err == nil {
			t.Error("connection still open after oversized message")
		}
	}
}

func TestRevocationAndQuota(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatal("bind", code)
	}
	// revoke c1 by pushing a set without it
	code, m := e.post("/v1/push", "credentials", map[string]any{"creds": []any{argonCred(hid("c2"), hid("p2"), "Battery-Staple-2")}}, pushOpt{})
	mustOK(t, code, m)
	if _, _, err := c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Sub("cn", "Pe", nil, ""))); err == nil {
		t.Error("revoked connection still usable")
	}
	if !strings.Contains(e.logs.String(), "event=conn_revoked") {
		t.Error("conn_revoked not logged")
	}
	c2 := dial(t, e.ldapAddr)
	if code, _ := c2.Bind("user01@example.com", "Correct-Horse-1"); code != ldap.InvalidCredentials {
		t.Error("revoked password still works", code)
	}
	// quota: 55 per account per day
	code, m = e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "daily_quota_account": 55}, pushOpt{})
	mustOK(t, code, m)
	c3 := dial(t, e.ldapAddr)
	if code, _ := c3.Bind("user02@example.com", "Battery-Staple-2"); code != 0 {
		t.Fatal("bind2", code)
	}
	f := ldaptest.Sub("cn", "Pe", nil, "")
	r1, _, _ := c3.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, f))
	r2, _, _ := c3.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, f))
	time.Sleep(1100 * time.Millisecond)
	_, code3, _ := c3.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, f))
	if len(r1) != 50 || len(r2) != 5 || code3 != ldap.AdminLimitExceeded {
		t.Error("quota", len(r1), len(r2), code3)
	}
	if !strings.Contains(e.logs.String(), "event=quota_80") {
		t.Error("quota_80 not logged")
	}
}

func TestPushSecurity(t *testing.T) {
	e := newEnv(t)
	e.seed()
	cfg := map[string]any{"domains": []string{"example.com", "example.org"}}
	if code, m := e.post("/v1/push", "config", cfg, pushOpt{badSig: true}); code != 403 || m["error"] != "bad_signature" {
		t.Error("bad signature", code, m)
	}
	e.seq++
	s := e.seq
	code, m := e.post("/v1/push", "config", cfg, pushOpt{seq: s})
	mustOK(t, code, m)
	if code, m := e.post("/v1/push", "config", cfg, pushOpt{seq: s}); code != 409 || m["error"] != "bad_seq" {
		t.Error("replay", code, m)
	}
	if code, m := e.post("/v1/push", "config", cfg, pushOpt{ts: time.Now().Unix() - 3600}); code != 403 || m["error"] != "bad_time" {
		t.Error("old timestamp", code, m)
	}
	// unknown key
	_, other, _ := ed25519.GenerateKey(rand.Reader)
	saved := e.priv
	e.priv = other
	if code, m := e.post("/v1/push", "config", cfg, pushOpt{}); code != 403 || m["error"] != "unknown_key" {
		t.Error("unknown key", code, m)
	}
	e.priv = saved
	// unpinned client certificate: TLS fails
	cc, _ := clientCert(t, t.TempDir(), "rogue")
	pinH := sha256.Sum256(e.app.PushTLS.Leaf().Raw)
	rogue := pushClient(cc, hex.EncodeToString(pinH[:]))
	if code, _ := e.post("/v1/push", "config", cfg, pushOpt{client: rogue}); code != -1 {
		t.Error("rogue client cert accepted", code)
	}
	time.Sleep(100 * time.Millisecond)
	if !strings.Contains(e.logs.String(), "event=push_unauthorized") {
		t.Error("push_unauthorized not logged")
	}
	// safety valve
	if code, m := e.post("/v1/push", "snapshot", map[string]any{"entries": people(10)}, pushOpt{}); code != 409 || m["error"] != "safety_valve" {
		t.Error("safety valve", code, m)
	}
	if code, m := e.post("/v1/push", "snapshot", map[string]any{"entries": people(10), "confirmed": true}, pushOpt{}); code != 200 {
		t.Error("confirmed snapshot", code, m)
	}
	// external email refused
	bad := people(1)
	bad[0]["mail"] = "it-help@attacker.example"
	if code, m := e.post("/v1/push", "snapshot", map[string]any{"entries": bad, "confirmed": true}, pushOpt{}); code != 422 {
		t.Error("external mail accepted", code, m)
	}
	// unknown JSON field
	if code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com"}, "admin": true}, pushOpt{}); code != 422 {
		t.Error("unknown field accepted", code, m)
	}
	// wrong path / method
	req, _ := http.NewRequest("GET", "https://"+e.pushAddr+"/v1/push", nil)
	if resp, err := e.client.Do(req); err != nil || resp.StatusCode != 404 {
		t.Error("GET accepted")
	} else {
		resp.Body.Close()
	}
	// pull
	time.Sleep(1200 * time.Millisecond) // event batch flush
	code, m = e.post("/v1/pull", "pull", map[string]any{"events_after": 0, "limit": 100}, pushOpt{})
	if code != 200 || m["ok"] != true {
		t.Fatal("pull", code, m)
	}
	evs, _ := m["events"].([]any)
	if len(evs) == 0 {
		t.Error("no events pulled")
	}
	h, _ := m["health"].(map[string]any)
	if h["entries"].(float64) != 11 || h["version"] != Version {
		t.Error("health", h)
	}
	// pull with a push kind is refused
	if code, m := e.post("/v1/pull", "config", map[string]any{}, pushOpt{}); code != 400 {
		t.Error("kind/path mismatch", code, m)
	}
}

func TestSearchRate(t *testing.T) {
	e := newEnv(t)
	e.seed()
	c := dial(t, e.ldapAddr)
	c.Bind("user01@example.com", "Correct-Horse-1")
	codes := map[int64]int{}
	for i := 0; i < 8; i++ {
		_, code, _ := c.Search(ldaptest.SearchOp("ou=people,dc=directory", 2, 0, ldaptest.Eq("mail", "user03@example.com")))
		codes[code]++
	}
	if codes[0] != 5 || codes[ldap.AdminLimitExceeded] != 3 {
		t.Error("rate limit", codes)
	}
}

func TestIPBlock(t *testing.T) {
	e := newEnv(t)
	e.seed()
	code, m := e.post("/v1/push", "config", map[string]any{"domains": []string{"example.com", "example.org"}, "ip_fail_limit": 3}, pushOpt{})
	mustOK(t, code, m)
	c := dial(t, e.ldapAddr)
	for i := 0; i < 3; i++ {
		c.Bind("user01@example.com", "bad")
	}
	// even the right password now fails on this connection
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != ldap.InvalidCredentials {
		t.Error("blocked ip could bind", code)
	}
	// new connections are dropped
	if c2, err := ldaptest.Dial(e.ldapAddr); err == nil {
		if _, err := c2.Bind("user01@example.com", "Correct-Horse-1"); err == nil {
			t.Error("blocked ip connected")
		}
		c2.Close()
	}
	if !strings.Contains(e.logs.String(), "event=ip_blocked") {
		t.Error("ip_blocked not logged")
	}
	// admin unblock
	code, m = e.post("/v1/push", "unblock", map[string]any{"nets": []string{"127.0.0.1/32"}}, pushOpt{})
	mustOK(t, code, m)
	c3 := dial(t, e.ldapAddr)
	if code, _ := c3.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Error("after unblock", code)
	}
}

func TestRestart(t *testing.T) {
	e := newEnv(t)
	e.seed()
	e.cancel()
	<-e.done
	e.done = make(chan error, 1)
	e.done <- nil // for cleanup
	// reopen the same data dir
	a, err := New(e.app.Boot, &syncBuf{})
	if err != nil {
		t.Fatal(err)
	}
	defer a.Store.Close()
	if a.State().Count() != 61 || len(a.State().Creds) != 3 || a.pairing.Load() == nil {
		t.Error("state not restored", a.State().Count(), len(a.State().Creds))
	}
	st, _ := os.Stat(filepath.Join(e.app.Boot.DataDir, "gw.db"))
	if st.Mode().Perm() != 0o600 {
		t.Error("db mode", st.Mode())
	}
}
