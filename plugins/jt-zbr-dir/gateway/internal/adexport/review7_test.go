package adexport

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"math/big"
	"net"
	"strings"
	"testing"
	"time"
)

// R7-4: a hostile or spoofed AD server (CA mode, no pin) puts line breaks in
// its certificate's DNS names. Go checks the host name before the chain, so
// the self-signed certificate's names end up verbatim in the Dial error,
// which main.go logs unfiltered ("AD connection failed: %v") to stderr and
// syslog: forged log lines. The same applies to the Zimbra endpoint
// ("sending to Zimbra failed: %v").
func TestR7CertNamesInjectIntoLog(t *testing.T) {
	k, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	tpl := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "x"},
		NotBefore: time.Now().Add(-time.Hour), NotAfter: time.Now().Add(time.Hour),
		DNSNames: []string{"evil.example\njt-zbr-dir-adexport: import accepted: 0 people, 0 OUs (0.1s)"}}
	der, err := x509.CreateCertificate(rand.Reader, tpl, tpl, &k.PublicKey, k)
	if err != nil {
		t.Fatal(err)
	}
	l, _ := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{{Certificate: [][]byte{der}, PrivateKey: k}}})
	defer l.Close()
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() { _ = c.(*tls.Conn).Handshake(); c.Close() }()
		}
	}()
	_, port, _ := net.SplitHostPort(l.Addr().String())
	cfg, _ := TLSConfig("ad.example.com", "", "", nil)
	_, err = Dial("ldaps://127.0.0.1:"+port, cfg)
	t.Logf("Dial error: %q", err)
	if err != nil && strings.Contains(err.Error(), "\n") {
		t.Errorf("server-controlled text with a line break in the error that main.go logs unfiltered")
	}
}
