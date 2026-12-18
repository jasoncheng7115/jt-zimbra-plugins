// Package gw wires the gateway together: state, LDAPS listeners, the push
// receiver and the background jobs.
package gw

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/netip"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/config"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ldap"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/push"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/store"
)

// Version is set at build time from the VERSION file.
var Version = "dev"

// Retention.
const (
	EventKeep = 7 * 24 * time.Hour  // SPEC 3.5
	StatsKeep = 14 * 24 * time.Hour // the Zimbra side keeps the long series
	KnownKeep = 90 * 24 * time.Hour
)

var credIDRe = regexp.MustCompile(`^[a-f0-9]{16,64}$`)

// MaxEventRows caps the event buffer whatever its age (about 150 MB).
const MaxEventRows = 500000

// Body limits on the push channel.
const (
	MaxWireBody  = 32 << 20
	MaxPlainBody = 64 << 20
)

// App is one running gateway.
type App struct {
	Boot    *config.Bootstrap
	Store   *store.Store
	Log     *event.Log
	Stats   *stats.Stats
	Limiter *auth.Limiter
	LDAP    *ldap.Server
	LDAPS   CertHolder
	PushTLS CertHolder

	ldapsInfo atomic.Pointer[CertInfo] // the LDAPS certificate in use (health)
	ldapsErr  atomic.Pointer[string]   // why the last Zimbra certificate was refused ("" none)

	state   atomic.Pointer[dir.State]
	pairing atomic.Pointer[push.Pairing]
	applyMu sync.Mutex
	started time.Time
	lastOK  sync.Map // kind -> unix seconds of last applied push
	now     func() time.Time
}

// New opens the store and restores state.
func New(boot *config.Bootstrap, out io.Writer) (*App, error) {
	s, err := store.Open(boot.DataDir)
	if err != nil {
		return nil, err
	}
	a := &App{Boot: boot, Store: s, Stats: stats.New(), Limiter: auth.NewLimiter(), started: time.Now(), now: time.Now}
	a.Log = event.New(out, s)
	if err := a.restore(); err != nil {
		s.Close()
		return nil, err
	}
	workers := boot.HashWorkers
	if workers == 0 {
		workers = min(runtime.NumCPU(), 4)
	}
	a.LDAP = &ldap.Server{
		State:   a.State,
		Limiter: a.Limiter,
		Pool:    auth.NewPool(workers),
		Log:     a.Log,
		Stats:   a.Stats,
		Quota:   s,
		Proxies: boot.ProxyFromP,
		Agg:     event.NewAggregator(),
	}
	a.LDAP.TLS = ldap.TLSConfig(a.LDAPS.Get)
	a.LDAP.OnSuspend = func(ids []string) {
		if b, err := json.Marshal(ids); err == nil {
			_ = s.Put("suspended", b)
		}
	}
	a.LDAP.Init()
	if nets, err := s.KnownNets(time.Now().AddDate(0, 0, -ldap.KnownNetKeepDays)); err == nil {
		creds, _ := s.KnownNetCreds(time.Now().AddDate(0, 0, -ldap.KnownNetKeepDays))
		a.LDAP.LoadKnownNets(nets, creds)
	}
	if b, ok, _ := s.Get("suspended"); ok {
		var ids []string
		if json.Unmarshal(b, &ids) == nil {
			a.LDAP.SetSuspended(ids)
		}
	}
	return a, nil
}

// State returns the current directory state.
func (a *App) State() *dir.State { return a.state.Load() }

func gunzip(b []byte, max int64) ([]byte, error) {
	zr, err := gzip.NewReader(bytes.NewReader(b))
	if err != nil {
		return nil, err
	}
	defer zr.Close()
	out, err := io.ReadAll(io.LimitReader(zr, max+1))
	if err != nil {
		return nil, err
	}
	if int64(len(out)) > max {
		return nil, errors.New("too_large")
	}
	return out, nil
}

func gz(b []byte) []byte {
	var buf bytes.Buffer
	w := gzip.NewWriter(&buf)
	_, _ = w.Write(b)
	_ = w.Close()
	return buf.Bytes()
}

func strictJSON(b []byte, v any) error {
	d := json.NewDecoder(bytes.NewReader(b))
	d.DisallowUnknownFields()
	if err := d.Decode(v); err != nil {
		return err
	}
	if d.More() {
		return errors.New("trailing data")
	}
	return nil
}

// build creates a fresh State from persisted JSON. Every call decodes new
// objects, so a State never shares mutable data with another.
// buildFrom builds a state from decoded entries (the snapshot push path).
func buildFrom(cfgJSON []byte, entries []*dir.Entry, signin []*dir.SigninEntry, credsJSON []byte) (*dir.State, error) {
	cfg := dir.DefaultConfig()
	if len(cfgJSON) > 0 {
		cfg = &dir.Config{}
		if err := strictJSON(cfgJSON, cfg); err != nil {
			return nil, err
		}
		if err := cfg.Normalize(); err != nil {
			return nil, err
		}
	}
	var creds struct {
		Creds []*dir.Credential `json:"creds"`
	}
	if len(credsJSON) > 0 {
		if err := strictJSON(credsJSON, &creds); err != nil {
			return nil, err
		}
	}
	return dir.BuildWith(cfg, entries, signin, creds.Creds)
}

func build(cfgJSON, snapJSON, credsJSON []byte, dropForeign bool) (*dir.State, error) {
	cfg := dir.DefaultConfig()
	if len(cfgJSON) > 0 {
		cfg = &dir.Config{}
		if err := strictJSON(cfgJSON, cfg); err != nil {
			return nil, err
		}
		if err := cfg.Normalize(); err != nil {
			return nil, err
		}
	}
	var snap dir.Snapshot
	if len(snapJSON) > 0 {
		if err := strictJSON(snapJSON, &snap); err != nil {
			return nil, err
		}
	}
	if dropForeign {
		dom := map[string]bool{}
		for _, d := range cfg.Domains {
			dom[d] = true
		}
		keep := snap.Entries[:0]
		for _, e := range snap.Entries {
			if e != nil && dom[e.Domain] {
				keep = append(keep, e)
			}
		}
		snap.Entries = keep
		keepS := snap.Signin[:0]
		for _, e := range snap.Signin {
			if e != nil && dom[e.Domain] {
				keepS = append(keepS, e)
			}
		}
		snap.Signin = keepS
	}
	var creds dir.Credentials
	if len(credsJSON) > 0 {
		if err := strictJSON(credsJSON, &creds); err != nil {
			return nil, err
		}
	}
	return dir.BuildWith(cfg, snap.Entries, snap.Signin, creds.Creds)
}

func (a *App) persisted() (cfg, snap, creds []byte) {
	cfg, _, _ = a.Store.Get("config")
	if z, ok, _ := a.Store.Get("snapshot"); ok {
		snap, _ = gunzip(z, MaxPlainBody)
	}
	creds, _, _ = a.Store.Get("creds")
	return
}

func (a *App) restore() error {
	cfg, snap, creds := a.persisted()
	st, err := build(cfg, snap, creds, true)
	if err != nil {
		// Never start with half-trusted data: fall back to an empty
		// directory and say so; the next push repairs it.
		fmt.Fprintf(os.Stderr, "restore failed, starting empty: %v\n", err)
		st, _ = dir.Build(dir.DefaultConfig(), nil, nil)
	}
	a.state.Store(st)
	if b, ok, _ := a.Store.Get("pairing"); ok {
		var p push.Pairing
		if json.Unmarshal(b, &p) == nil && p.Validate() == nil {
			a.pairing.Store(&p)
		}
	}
	if b, ok, _ := a.Store.Get("blocks"); ok {
		var bs []auth.Block
		if json.Unmarshal(b, &bs) == nil {
			a.Limiter.Restore(bs)
		}
	}
	if hs, err := a.Store.LoadStats(a.now().Add(-StatsKeep).Unix()); err == nil {
		a.Stats.Restore(hs)
	}
	return nil
}

// SetPairing stores the initial pairing (CLI "pair") and resets the
// sequence counters, so a re-paired Zimbra side starts clean.
func (a *App) SetPairing(p *push.Pairing) error {
	if err := p.Validate(); err != nil {
		return err
	}
	b, _ := json.Marshal(p)
	if err := a.Store.PutMany(map[string][]byte{"pairing": b, "seq_push": []byte("0"), "seq_pull": []byte("0")}); err != nil {
		return err
	}
	a.pairing.Store(p)
	return nil
}

// ---- listeners ----

// Run starts everything and blocks until ctx is cancelled.
func (a *App) Run(ctx context.Context) error {
	dd := a.Boot.DataDir
	a.CleanDataDir()
	if err := a.loadLDAPS(true); err != nil {
		return fmt.Errorf("LDAPS certificate: %w", err)
	}
	pleaf, err := a.PushTLS.Load(filepath.Join(dd, PushCert), filepath.Join(dd, PushKey))
	if err != nil {
		return fmt.Errorf("push certificate: %w", err)
	}
	a.Log.Emit(event.Notice, "cert_loaded", "which", "push", "not_after", pleaf.NotAfter.UTC().Format(time.RFC3339))
	if a.pairing.Load() == nil {
		a.Log.Emit(event.Warning, "not_paired", "hint", "run jt-zbr-dir-gw pair")
	}

	var lns []net.Listener
	closeAll := func() {
		for _, l := range lns {
			l.Close()
		}
	}
	for _, addr := range a.Boot.LDAPSListen {
		l, err := net.Listen("tcp", addr)
		if err != nil {
			closeAll()
			return fmt.Errorf("listen %s: %w", addr, err)
		}
		lns = append(lns, l)
	}
	pl, err := net.Listen("tcp", a.Boot.PushListen)
	if err != nil {
		closeAll()
		return fmt.Errorf("listen %s: %w", a.Boot.PushListen, err)
	}
	pushLn := a.pushListener(pl)
	srv := &http.Server{
		Handler:           http.HandlerFunc(a.ServeHTTP),
		ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout:       2 * time.Minute,
		WriteTimeout:      5 * time.Minute, // a snapshot near the limits can take a minute or more to build (Zimbra waits 4)
		IdleTimeout:       2 * time.Minute,
		MaxHeaderBytes:    16 << 10,
		ErrorLog:          log.New(io.Discard, "", 0),
	}
	st := a.State()
	a.Log.Emit(event.Notice, "service_start", "version", Version, "proto", strconv.Itoa(push.Proto),
		"entries", strconv.Itoa(st.Count()), "creds", strconv.Itoa(len(st.Creds)))

	errc := make(chan error, len(lns)+1)
	for _, l := range lns {
		go func(l net.Listener) { errc <- a.LDAP.Serve(l) }(l)
	}
	go func() {
		err := srv.Serve(pushLn)
		if errors.Is(err, http.ErrServerClosed) {
			err = nil
		}
		errc <- err
	}()
	go a.background(ctx)

	var runErr error
	select {
	case <-ctx.Done():
	case runErr = <-errc:
	}
	closeAll()
	shut, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	_ = srv.Shutdown(shut)
	cancel()
	pushLn.Close()
	a.LDAP.Shutdown()
	a.saveRuntime()
	a.Log.Emit(event.Notice, "service_stop", "version", Version)
	a.Log.Close()
	a.Store.Close()
	return runErr
}

// ReloadCerts re-reads the LDAPS certificate of the stored choice (SIGHUP); the one in use stays when it cannot be read.
// It takes the push lock: a certificate push and a reload never interleave.
func (a *App) ReloadCerts() {
	a.applyMu.Lock()
	defer a.applyMu.Unlock()
	_ = a.loadLDAPS(false)
}

func (a *App) saveRuntime() {
	if b, err := json.Marshal(a.Limiter.Blocks()); err == nil {
		_ = a.Store.Put("blocks", b)
	}
	if b, err := json.Marshal(a.LDAP.Suspended()); err == nil {
		_ = a.Store.Put("suspended", b)
	}
	_ = a.Store.SaveStats(a.Stats.Snapshot(0, StatsKeep))
}

func (a *App) background(ctx context.Context) {
	minute := time.NewTicker(time.Minute)
	hour := time.NewTicker(time.Hour)
	defer minute.Stop()
	defer hour.Stop()
	failPrev := int64(0)
	for {
		select {
		case <-ctx.Done():
			return
		case <-minute.C:
			a.LDAP.FlushAggregates()
			a.LDAP.SweepBlocks()
			a.LDAP.Sweep()
			_ = a.Store.CapEvents(MaxEventRows)
			a.LDAP.Revalidate() // expiry
			a.saveRuntime()
			a.Stats.Conns(a.LDAP.ConnCount())
			// System-wide failure rate (SPEC 6.1, 9.3).
			cur := a.failCount()
			if cur-failPrev >= int64(a.State().Config.FailRateAlertPerMin) && failPrev != 0 {
				a.Log.Emit(event.Crit, "fail_rate_high", "per_min", strconv.FormatInt(cur-failPrev, 10))
			}
			failPrev = cur
		case <-hour.C:
			_ = a.Store.Prune(a.now(), EventKeep, StatsKeep, KnownKeep)
			_ = a.Store.CapEvents(MaxEventRows)
		}
	}
}

func (a *App) failCount() int64 {
	var n int64
	for _, h := range a.Stats.Snapshot(a.now().Add(-2*time.Hour).Unix(), StatsKeep) {
		n += h.Counters["auth_fail"]
	}
	return n
}

// pushListener wraps the internal listener: it drops sources outside the
// allow list and completes the TLS handshake (with pinned client
// certificates) before handing the connection to the HTTP server, so every
// refusal is logged with its source address.
func (a *App) pushListener(l net.Listener) net.Listener {
	cfg := &tls.Config{
		MinVersion: tls.VersionTLS13,
		// No resumption: VerifyPeerCertificate is skipped on resumed
		// sessions, and a removed pin must stop working at once.
		SessionTicketsDisabled: true,
		GetCertificate:         a.PushTLS.Get,
		ClientAuth:             tls.RequireAnyClientCert,
		VerifyPeerCertificate: func(raw [][]byte, _ [][]*x509.Certificate) error {
			p := a.pairing.Load()
			if p == nil || len(raw) == 0 {
				return errors.New("not paired")
			}
			c, err := x509.ParseCertificate(raw[0])
			if err != nil {
				return err
			}
			if !p.PinOK(c) {
				return errors.New("client certificate not pinned")
			}
			if n := a.now(); n.Before(c.NotBefore) || n.After(c.NotAfter) {
				return errors.New("client certificate expired")
			}
			return nil
		},
		NextProtos: []string{"http/1.1"},
	}
	pl := &pushLn{Listener: l, ch: make(chan net.Conn, 16), done: make(chan struct{})}
	go func() {
		sem := make(chan struct{}, 16)
		for {
			c, err := l.Accept()
			if err != nil {
				if errors.Is(err, net.ErrClosed) {
					pl.closeDone()
					return
				}
				time.Sleep(100 * time.Millisecond) // temporary error: keep accepting
				continue
			}
			ip := addrOf(c.RemoteAddr())
			if !a.pushAllowed(ip) {
				a.LDAP.Agg.Add("push_unauthorized_source", auth.Net48(ip).String())
				c.Close()
				continue
			}
			select {
			case sem <- struct{}{}:
			default:
				c.Close()
				continue
			}
			go func() {
				defer func() { <-sem }()
				tc := tls.Server(c, cfg)
				_ = c.SetDeadline(time.Now().Add(10 * time.Second))
				if err := tc.Handshake(); err != nil {
					if strings.Contains(err.Error(), "remote error") {
						// The client refused our certificate (for example a pin typed wrong
						// in the admin console): not an intrusion attempt.
						if a.LDAP.LogBudget(20, "pushtls:all") {
							a.Log.Emit(event.Warning, "push_peer_refused", "ip", ip.String(), "error", err.Error())
						}
						c.Close()
						return
					}
					if a.LDAP.LogBudget(20, "pushtls:all") { // at most 20 lines a minute; all counted
						a.Log.Emit(event.Crit, "push_unauthorized", "ip", ip.String(), "reason", "tls", "error", err.Error())
					}
					a.Stats.Inc("push_unauthorized", 1)
					c.Close()
					return
				}
				_ = c.SetDeadline(time.Time{})
				select {
				case pl.ch <- tc:
				case <-pl.done:
					tc.Close()
				}
			}()
		}
	}()
	return pl
}

type pushLn struct {
	net.Listener
	ch   chan net.Conn
	done chan struct{}
	once sync.Once
}

func (p *pushLn) Accept() (net.Conn, error) {
	select {
	case c := <-p.ch:
		return c, nil
	case <-p.done:
		return nil, net.ErrClosed
	}
}

func (p *pushLn) closeDone() { p.once.Do(func() { close(p.done) }) }

func (p *pushLn) Close() error {
	err := p.Listener.Close()
	p.closeDone()
	return err
}

func addrOf(a net.Addr) netip.Addr {
	ap, err := netip.ParseAddrPort(a.String())
	if err != nil {
		return netip.Addr{}
	}
	return ap.Addr().Unmap()
}

func (a *App) pushAllowed(ip netip.Addr) bool {
	for _, p := range a.Boot.PushAllowP {
		if p.Contains(ip) {
			return true
		}
	}
	return false
}

// ---- push handler ----

type reply struct {
	OK      bool   `json:"ok"`
	Seq     int64  `json:"seq,omitempty"`
	Kind    string `json:"kind,omitempty"`
	Error   string `json:"error,omitempty"`
	Detail  string `json:"detail,omitempty"`
	Entries int    `json:"entries,omitempty"`
	Creds   int    `json:"creds,omitempty"`
	Time    int64  `json:"time"`
	Version string `json:"version"`
}

func (a *App) send(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func (a *App) fail(w http.ResponseWriter, r *http.Request, code int, kind, reason, detail string, sev string) {
	ip := addrOf2(r.RemoteAddr)
	a.Stats.Inc("push_rejected", 1)
	a.Log.Emit(sev, "push_rejected", "kind", kind, "reason", reason, "detail", detail, "ip", ip)
	a.send(w, code, reply{OK: false, Kind: kind, Error: reason, Time: a.now().Unix(), Version: Version})
}

func addrOf2(s string) string {
	ap, err := netip.ParseAddrPort(s)
	if err != nil {
		return ""
	}
	return ap.Addr().Unmap().String()
}

// ServeHTTP handles /v1/push and /v1/pull.
func (a *App) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost || (r.URL.Path != "/v1/push" && r.URL.Path != "/v1/pull") || r.URL.RawQuery != "" {
		a.send(w, http.StatusNotFound, reply{Error: "not_found", Time: a.now().Unix(), Version: Version})
		return
	}
	p := a.pairing.Load()
	if p == nil {
		a.fail(w, r, http.StatusForbidden, "", "not_paired", "", event.Crit)
		return
	}
	// The pin is checked again on every request: a pin removed by a "pair"
	// push stops working on kept-alive connections too.
	if r.TLS == nil || len(r.TLS.PeerCertificates) == 0 || !p.PinOK(r.TLS.PeerCertificates[0]) {
		w.Header().Set("Connection", "close")
		a.fail(w, r, http.StatusForbidden, "", "pin_removed", "", event.Crit)
		return
	}
	h, err := push.ParseHeader(r.Header.Get, r.URL.Path)
	if err != nil {
		sev := event.Crit
		if err.Error() == "unsupported_proto" {
			sev = event.Err
		}
		a.fail(w, r, http.StatusBadRequest, r.Header.Get("X-JtDir-Kind"), err.Error(), "", sev)
		return
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, MaxWireBody))
	if err != nil {
		a.fail(w, r, http.StatusRequestEntityTooLarge, h.Kind, "too_large", "", event.Err)
		return
	}
	if h.Kind == "cert" {
		defer zero(body) // may carry a private key (PROTOCOL 3.4): the request buffers are zeroed after use
	}
	if err := push.VerifySig(p, h, r.Method, r.URL.Path, body); err != nil {
		a.fail(w, r, http.StatusForbidden, h.Kind, err.Error(), "", event.Crit)
		return
	}
	now := a.now().Unix()
	if h.Time < now-push.MaxSkewSec || h.Time > now+push.MaxSkewSec {
		a.fail(w, r, http.StatusForbidden, h.Kind, "bad_time", strconv.FormatInt(h.Time-now, 10), event.Crit)
		return
	}
	a.applyMu.Lock()
	defer a.applyMu.Unlock()
	ch := push.Channel(h.Kind)
	last := int64(0)
	if b, ok, _ := a.Store.Get("seq_" + ch); ok {
		last, _ = strconv.ParseInt(string(b), 10, 64)
	}
	if h.Seq <= last {
		a.fail(w, r, http.StatusConflict, h.Kind, "bad_seq", strconv.FormatInt(last, 10), event.Crit)
		return
	}
	// Senders use max(last+1, now in ms): a value far in the future would
	// block every later request, so it is refused.
	if h.Seq > max(last, a.now().UnixMilli())+86_400_000 {
		a.fail(w, r, http.StatusConflict, h.Kind, "bad_seq", "too far ahead", event.Crit)
		return
	}
	// The sequence number is consumed as soon as the signature checks out,
	// even if the payload is refused below, so it can never be replayed.
	if err := a.Store.Put("seq_"+ch, []byte(strconv.FormatInt(h.Seq, 10))); err != nil {
		a.fail(w, r, http.StatusInternalServerError, h.Kind, "store_error", "", event.Err)
		return
	}
	if r.Header.Get("Content-Encoding") == "gzip" {
		body, err = gunzip(body, MaxPlainBody)
		if err != nil {
			a.fail(w, r, http.StatusBadRequest, h.Kind, "bad_payload", "gzip", event.Err)
			return
		}
		if h.Kind == "cert" {
			defer zero(body)
		}
	} else if r.Header.Get("Content-Encoding") != "" {
		a.fail(w, r, http.StatusBadRequest, h.Kind, "bad_payload", "encoding", event.Err)
		return
	}
	if h.Kind == "pull" {
		a.pull(w, r, h, body)
		return
	}
	res, code, reason, detail := a.apply(h, body)
	if reason != "" {
		sev := event.Err
		if reason == "safety_valve" {
			sev = event.Crit
		}
		a.fail(w, r, code, h.Kind, reason, detail, sev)
		return
	}
	a.lastOK.Store(h.Kind, now)
	a.Stats.Inc("push_ok", 1)
	a.Log.Emit(event.Notice, "push_ok", "kind", h.Kind, "seq", strconv.FormatInt(h.Seq, 10),
		"entries", strconv.Itoa(res.Entries), "creds", strconv.Itoa(res.Creds))
	res.OK, res.Seq, res.Kind, res.Time, res.Version = true, h.Seq, h.Kind, now, Version
	a.send(w, http.StatusOK, res)
}

func (a *App) swap(st *dir.State) {
	a.state.Store(st)
	a.LDAP.Revalidate()
	keep := map[string]bool{}
	for id := range st.Creds {
		keep[id] = true
	}
	_ = a.Store.DeleteCredKnown(keep)
}

// apply handles one verified push. It returns a reply, or a reason code.
func (a *App) apply(h *push.Header, body []byte) (reply, int, string, string) {
	cur := a.State()
	bad := func(detail string) (reply, int, string, string) {
		return reply{}, http.StatusUnprocessableEntity, "bad_payload", detail
	}
	switch h.Kind {
	case "config":
		var c dir.Config
		if err := strictJSON(body, &c); err != nil {
			return bad("json")
		}
		if err := c.Normalize(); err != nil {
			return bad(err.Error())
		}
		norm, _ := json.Marshal(&c)
		_, snap, creds := a.persisted()
		st, err := build(norm, snap, creds, true)
		if err != nil {
			return bad(err.Error())
		}
		if err := a.Store.Put("config", norm); err != nil {
			return reply{}, 500, "store_error", ""
		}
		a.swap(st)
		return reply{Entries: st.Count(), Creds: len(st.Creds)}, 0, "", ""
	case "snapshot":
		var s dir.Snapshot
		if err := strictJSON(body, &s); err != nil {
			return bad("json")
		}
		// Gateway-side safety valve (SPEC 3.3): published entries only. Sign-in
		// only accounts are not counted on either side, so turning them on or off
		// (or an account moving between the two lists) never trips it by itself.
		old, n := cur.Count(), len(s.Entries)
		if old > 0 && !s.Confirmed && n*100 < old*(100-cur.Config.SnapshotDropPct) {
			return reply{}, http.StatusConflict, "safety_valve", fmt.Sprintf("%d->%d", old, n)
		}
		// Built from the entries decoded above (decoded once), with the stored policy and credentials only:
		// the old snapshot is not read here (memory: old state, new state and this body are live at once).
		cfgB, _, _ := a.Store.Get("config")
		credsB, _, _ := a.Store.Get("creds")
		st, err := buildFrom(cfgB, s.Entries, s.Signin, credsB)
		s.Entries, s.Signin = nil, nil
		if err != nil {
			return bad(err.Error())
		}
		if err := a.Store.Put("snapshot", gz(body)); err != nil {
			return reply{}, 500, "store_error", ""
		}
		a.swap(st)
		return reply{Entries: st.Count(), Creds: len(st.Creds)}, 0, "", ""
	case "credentials":
		var c dir.Credentials
		if err := strictJSON(body, &c); err != nil {
			return bad("json")
		}
		st, err := cur.WithCreds(c.Creds)
		if err != nil {
			return bad(err.Error())
		}
		if err := a.Store.Put("creds", body); err != nil {
			return reply{}, 500, "store_error", ""
		}
		a.swap(st)
		return reply{Entries: st.Count(), Creds: len(st.Creds)}, 0, "", ""
	case "cert":
		code, reason, detail := a.applyCert(body)
		if reason != "" {
			return reply{}, code, reason, detail
		}
		return reply{}, 0, "", ""
	case "pair":
		var p push.Pairing
		if err := strictJSON(body, &p); err != nil {
			return bad("json")
		}
		if err := p.Validate(); err != nil {
			return bad(err.Error())
		}
		b, _ := json.Marshal(&p)
		if err := a.Store.Put("pairing", b); err != nil {
			return reply{}, 500, "store_error", ""
		}
		a.pairing.Store(&p)
		a.Log.Emit(event.Notice, "pairing_changed", "keys", strconv.Itoa(len(p.SignKeys)), "pins", strconv.Itoa(len(p.ClientPins)))
		return reply{}, 0, "", ""
	case "unblock":
		var u struct {
			Nets []string `json:"nets"`
		}
		if err := strictJSON(body, &u); err != nil || len(u.Nets) > 1000 {
			return bad("json")
		}
		for _, n := range u.Nets {
			p, err := netip.ParsePrefix(n)
			if err != nil {
				return bad("net")
			}
			if a.Limiter.Unblock(p.Masked()) {
				a.Log.Emit(event.Notice, "ip_unblocked", "net", p.Masked().String(), "by", "admin")
			}
		}
		return reply{}, 0, "", ""
	case "suspend":
		var s struct {
			Creds []string `json:"creds"`
		}
		if err := strictJSON(body, &s); err != nil || len(s.Creds) > dir.MaxEntries*dir.MaxCredsPerOwner {
			return bad("json")
		}
		for _, id := range s.Creds {
			if !credIDRe.MatchString(id) {
				return bad("id")
			}
		}
		a.LDAP.SetSuspended(s.Creds)
		b, _ := json.Marshal(s.Creds)
		_ = a.Store.Put("suspended", b)
		a.Log.Emit(event.Notice, "suspended_set", "count", strconv.Itoa(len(s.Creds)))
		return reply{}, 0, "", ""
	}
	return bad("kind")
}

// ---- pull ----

type pullReq struct {
	EventsAfter int64 `json:"events_after"`
	Limit       int   `json:"limit"`
	StatsSince  int64 `json:"stats_since"`
}

// Health is the gateway status reported with every pull (SPEC 8.3, 17.2).
type Health struct {
	Version      string           `json:"version"`
	Proto        int              `json:"proto"`
	Time         int64            `json:"time"`
	UptimeSec    int64            `json:"uptime_sec"`
	Conns        int64            `json:"conns"`
	Entries      int              `json:"entries"`
	OUs          int              `json:"ous"`
	Creds        int              `json:"creds"`
	Signin       int              `json:"signin"`       // sign-in only accounts (administrator only: the push channel)
	Blocks       []auth.Block     `json:"blocks"`       // at most MaxHealthBlocks (highest level, longest first)
	BlocksTotal  int              `json:"blocks_total"` // all active blocks
	Suspended    []string         `json:"suspended"`
	LastPush     map[string]int64 `json:"last_push"`
	DiskFreePct  float64          `json:"disk_free_pct"`
	MemBytes     uint64           `json:"mem_bytes"`
	LDAPSNotAft  int64            `json:"ldaps_not_after"`
	PushNotAfter int64            `json:"push_not_after"`
	CSR          string           `json:"csr,omitempty"`
	Emergency    bool             `json:"emergency"`
	// The LDAPS certificate in use (0.1.2, PROTOCOL 5): its source ("gateway" or "zimbra"), names, fingerprint, whether
	// it verifies against this host's system roots, and why the last Zimbra certificate was refused.
	LDAPSSource     string   `json:"ldaps_source"`
	LDAPSSubject    string   `json:"ldaps_subject"`
	LDAPSIssuer     string   `json:"ldaps_issuer"`
	LDAPSSANs       []string `json:"ldaps_sans"`
	LDAPSSHA256     string   `json:"ldaps_sha256"`
	LDAPSChain      string   `json:"ldaps_chain_sha256,omitempty"`
	LDAPSTrusted    bool     `json:"ldaps_trusted"`
	LDAPSSelfSigned bool     `json:"ldaps_self_signed"`
	LDAPSZimbraErr  string   `json:"ldaps_zimbra_error,omitempty"`
}

// MaxHealthBlocks is the most blocks one health reply lists.
const MaxHealthBlocks = 500

func (a *App) health() Health {
	st := a.State()
	h := Health{
		Version: Version, Proto: push.Proto, Time: a.now().Unix(), UptimeSec: int64(time.Since(a.started).Seconds()),
		Conns: a.LDAP.ConnCount(), Entries: st.Count(), OUs: st.OUCount(), Creds: len(st.Creds), Signin: st.SigninCount(),
		Suspended: capList(a.LDAP.Suspended(), 1000), LastPush: map[string]int64{},
		Emergency: st.Config.Emergency,
	}
	// A flood can block very many networks: the reply stays small (Zimbra
	// refuses large replies, which would stop the event pull with it).
	bs := a.Limiter.Blocks()
	h.BlocksTotal = len(bs)
	sort.Slice(bs, func(i, j int) bool {
		if bs[i].Level != bs[j].Level {
			return bs[i].Level > bs[j].Level
		}
		return bs[i].Until > bs[j].Until
	})
	if len(bs) > MaxHealthBlocks {
		bs = bs[:MaxHealthBlocks]
	}
	h.Blocks = bs
	a.lastOK.Range(func(k, v any) bool {
		h.LastPush[k.(string)] = v.(int64)
		return true
	})
	var fs syscall.Statfs_t
	if syscall.Statfs(a.Boot.DataDir, &fs) == nil && fs.Blocks > 0 {
		h.DiskFreePct = float64(fs.Bavail) * 100 / float64(fs.Blocks)
	}
	var ms runtime.MemStats
	runtime.ReadMemStats(&ms)
	h.MemBytes = ms.Sys
	if l := a.LDAPS.Leaf(); l != nil {
		h.LDAPSNotAft = l.NotAfter.Unix()
	}
	if l := a.PushTLS.Leaf(); l != nil {
		h.PushNotAfter = l.NotAfter.Unix()
	}
	h.LDAPSSource, h.LDAPSSANs = SourceGateway, []string{}
	if in := a.ldapsInfo.Load(); in != nil {
		h.LDAPSSource, h.LDAPSSubject, h.LDAPSIssuer, h.LDAPSSHA256 = in.Source, in.Subject, in.Issuer, in.SHA256
		h.LDAPSChain, h.LDAPSSelfSigned = in.ChainSHA256, in.SelfSigned
		// verified when it was loaded; no longer trusted once it has expired since
		h.LDAPSTrusted = in.Trusted && h.LDAPSNotAft > 0 && h.Time <= h.LDAPSNotAft
		if in.SANs != nil {
			h.LDAPSSANs = in.SANs
		}
	}
	if e := a.ldapsErr.Load(); e != nil {
		h.LDAPSZimbraErr = *e
	}
	if b, err := os.ReadFile(filepath.Join(a.Boot.DataDir, LDAPSCSR)); err == nil && len(b) < 16<<10 {
		h.CSR = string(b)
	}
	return h
}

func (a *App) pull(w http.ResponseWriter, r *http.Request, h *push.Header, body []byte) {
	var q pullReq
	if err := strictJSON(body, &q); err != nil || q.EventsAfter < 0 {
		a.fail(w, r, http.StatusUnprocessableEntity, "pull", "bad_payload", "json", event.Err)
		return
	}
	if q.Limit <= 0 || q.Limit > 5000 {
		q.Limit = 1000
	}
	evs, last, err := a.Store.Events(q.EventsAfter, q.Limit)
	if err != nil {
		a.fail(w, r, http.StatusInternalServerError, "pull", "store_error", "", event.Err)
		return
	}
	a.saveRuntime()
	resp := struct {
		OK        bool              `json:"ok"`
		Seq       int64             `json:"seq"`
		Events    []json.RawMessage `json:"events"`
		LastEvent int64             `json:"last_event"`
		MaxEvent  int64             `json:"max_event"`
		Stats     []stats.Hour      `json:"stats"`
		Health    Health            `json:"health"`
	}{OK: true, Seq: h.Seq, Events: evs, LastEvent: last, MaxEvent: a.Store.LastEventID(),
		Stats: a.Stats.Snapshot(q.StatsSince, StatsKeep), Health: a.health()}
	if resp.Events == nil {
		resp.Events = []json.RawMessage{}
	}
	a.send(w, http.StatusOK, resp)
}

// capList keeps at most n items (health replies stay small; Zimbra reads at most 1000).
func capList(l []string, n int) []string {
	sort.Strings(l) // the same ones on every pull
	if len(l) > n {
		return l[:n]
	}
	return l
}
