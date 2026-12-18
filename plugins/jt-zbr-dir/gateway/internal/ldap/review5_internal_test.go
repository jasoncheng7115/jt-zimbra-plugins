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
	"testing"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldaptest"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
)

type memQuota struct{}

func (memQuota) AddQuota(day int64, k string, n int64) (int64, error) { return n, nil }
func (memQuota) Quota(day int64, k string) int64                      { return 0 }
func (memQuota) Known(cred, net string, now time.Time) (bool, error)  { return false, nil }
func (memQuota) NetSeen(net string, since time.Time) bool             { return true }

func testServer(t *testing.T) (*Server, string) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "t"}, NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour)}
	der, _ := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	cert := tls.Certificate{Certificate: [][]byte{der}, PrivateKey: k}
	cfg := dir.DefaultConfig()
	cfg.Domains = []string{"example.com"}
	id := fmt.Sprintf("%032x", 1)
	salt := make([]byte, 16)
	h := sha256.Sum256(append(append([]byte{}, salt...), "Correct-Horse-1"...))
	st, err := dir.Build(cfg, []*dir.Entry{{ID: id, Type: "person", Domain: "example.com", Mail: "user01@example.com", Attrs: map[string][]string{"cn": {"U"}}}},
		[]*dir.Credential{{ID: fmt.Sprintf("%032x", 2), Owner: id, Device: "d", Algo: "sha256", Salt: base64.StdEncoding.EncodeToString(salt), Hash: base64.StdEncoding.EncodeToString(h[:]), Rev: 1}})
	if err != nil {
		t.Fatal(err)
	}
	s := &Server{
		State: func() *dir.State { return st }, Limiter: auth.NewLimiter(), Pool: auth.NewPool(2),
		Log: event.New(io.Discard, nil), Stats: stats.New(), Quota: memQuota{},
		TLS: TLSConfig(func(*tls.ClientHelloInfo) (*tls.Certificate, error) { return &cert, nil }), FailDelay: 10 * time.Millisecond,
	}
	s.Init()
	ln, _ := net.Listen("tcp", "127.0.0.1:0")
	go s.Serve(ln)
	t.Cleanup(func() { ln.Close(); s.Shutdown() })
	return s, ln.Addr().String()
}

// R5-2: the log-budget table (failLog, capped at 100000 keys) also holds the
// per-account sign-in budget ("h:"+key). When it is full of this minute's
// keys, budget() refuses every new key, so every sign-in of an account not
// already in the table fails ("throttled", 49) until the minute ends.
// Anonymous binds alone create one "j:<wide>" key per /24 or /48, and are
// never counted toward a block. Here the table is filled as 100000
// anonymous binds from 100000 IPv6 /48s would fill it.
func TestR5BudgetTableFullRefusesAllSignIns(t *testing.T) {
	s, addr := testServer(t)
	if sec := time.Now().Second(); sec > 50 {
		time.Sleep(time.Duration(61-sec) * time.Second)
	}
	c, err := ldaptest.Dial(addr)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	if code, _ := c.Bind("user01@example.com", "Correct-Horse-1"); code != 0 {
		t.Fatal("baseline bind", code)
	}
	// Next minute starts clean for the account key; fill the table first.
	if sec := time.Now().Second(); sec > 0 {
		time.Sleep(time.Duration(61-sec) * time.Second)
	}
	base := netip.MustParseAddr("2001:db8::")
	for i := 0; i < 100000; i++ {
		b := base.As16()
		b[4], b[5] = byte(i>>8), byte(i)
		b[3] = byte(i >> 16)
		w := auth.Net48(netip.AddrFrom16(b))
		s.budget(FailLogPerMin, "j:"+w.String()) // what authFail does for an anonymous bind
	}
	c2, err := ldaptest.Dial(addr)
	if err != nil {
		t.Fatal(err)
	}
	defer c2.Close()
	code, _ := c2.Bind("user01@example.com", "Correct-Horse-1")
	t.Logf("correct bind with the budget table full of anonymous-bind keys: code %d", code)
	if code != 0 {
		t.Errorf("a full log-budget table refuses a correct sign-in (code %d)", code)
	}
}
