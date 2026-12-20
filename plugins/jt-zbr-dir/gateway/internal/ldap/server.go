package ldap

import (
	"bufio"
	"context"
	"crypto/sha256"
	"crypto/tls"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"net/netip"
	"runtime"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/auth"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/ber"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/filter"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/proxyproto"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/stats"
)

// Tunables that are not part of the pushed policy.
const (
	MaxMessage       = 64 * 1024
	HandshakeTimeout = 10 * time.Second
	BodyTimeout      = 30 * time.Second
	WriteTimeout     = 30 * time.Second
	FailFloor        = 1500 * time.Millisecond // every failed bind takes at least this long
	HashQueueWait    = 3 * time.Second
	// UnboundTimeout: a connection must bind within this time of accept (absolute; the TLS handshake has its own
	// PreTLSTimeout). Thunderbird connects first and then asks for the password, so 10 s cut slow typists off
	// ("No contacts found"). The unsigned caps (UnboundPerNet, UnboundPerWide, max_conns/2 with eviction of the
	// oldest unsigned connection) keep slow or idle clients bounded whatever this value.
	UnboundTimeout      = 60 * time.Second
	MaxUnsignedOps      = 10                     // operations allowed before signing in (root DSE, retries)
	AcctNetDays         = 30                     // how long a network that signed in to an account queues first
	KnownNetDays        = 30                     // how long a network with a successful sign-in keeps its connections from flood eviction
	KnownNetKeepDays    = 90                     // known networks kept in memory (the longest emergency_days)
	KnownProtect        = 2 * time.Second        // a known unsigned connection cannot be evicted by unknown newcomers this long
	MaxProtectedPerCred = 4                      // protected unsigned connections per credential
	MaxConnsPerPerson   = 20                     // signed-in connections per person (all of their credentials)
	MaxAcctNets         = 200000                 // remembered (account, network) pairs
	PrioPerMin          = 5                      // first-in-queue binds per account and minute
	MaxNetsPerAcct      = 20                     // remembered networks per account (one holder cannot fill the table)
	BlockLogPerMin      = 20                     // block lines per minute; the rest are summarised
	MaxConnsPerCred     = 10                     // concurrent connections per credential
	MaxGateWait         = 10 * time.Second       // longest wait in an account's attempt queue
	FailLogPerMin       = 20                     // auth_fail lines per /32 or /64 and minute before aggregation
	FailLogWidePerMin   = 60                     // ... per /24 or /48 and minute
	FailLogAllPerMin    = 600                    // ... in total per minute
	UnboundPerNet       = 3                      // unsigned connections per /32 or /64
	UnboundPerWide      = 10                     // unsigned connections per /24 or /48
	MinUnboundAge       = 500 * time.Millisecond // an unsigned connection is not evicted younger than this (see YoungEvictPerMin)
	PreTLSTimeout       = 5 * time.Second        // TLS handshake deadline
	SearchWait          = 2 * time.Second        // longest wait for a search slot
	AnonLogAllPerMin    = 60                     // anonymous and SASL bind lines in total per minute
	BindsPerKeyPerMin   = 60                     // hashed bind attempts per account name and network per minute (any outcome)
	EventsPerCredMin    = 60                     // search and quota lines per credential per minute
	WideConnFactor      = 4                      // connections per /24 or /48 = MaxConnsPerIP * this
	// A newcomer from a known network may evict an unknown network's unsigned connection younger than MinUnboundAge
	// (a churning flood keeps every slot young), but only when no older one can go, and per known /32 or /64 at most
	// YoungEvictPerMin times a minute WITHOUT signing in afterwards: an eviction is refunded when the newcomer signs in
	// within the same minute, so returning users are admitted however often they connect, while a known address that
	// opens and drops bare TCP connections cannot keep evicting clients that are still in their TLS handshake.
	// YoungEvictMaxKeys bounds the per-minute table (a network that would be a new key once it is full gets no young
	// evictions that minute; older connections can still go).
	YoungEvictPerMin  = 10
	YoungEvictMaxKeys = 50000
	// Whole address book downloads (Config.AllowDownload): a few at a time in the whole gateway, each one ended after
	// DownloadMaxTime however slowly its client reads, written in batches of about DownloadFlush bytes.
	DownloadSlots     = 4
	DownloadMaxTime   = 10 * time.Minute
	DownloadFlush     = 32 * 1024
	DownloadCheckEach = 256    // entries between two checks of the connection, the time limit and the directory
	MaxDownloadStamps = 250000 // remembered last-download times (one per person; people are at most dir.MaxEntries)
)

// Quota is the daily counter store.
type Quota interface {
	AddQuota(day int64, k string, n int64) (int64, error)
	Quota(day int64, k string) int64
	Known(cred, net string, now time.Time) (bool, error)
	NetSeen(net string, since time.Time) bool
}

// Server is the LDAPS front end.
type Server struct {
	State   func() *dir.State
	Limiter *auth.Limiter
	Pool    *auth.Pool
	Log     *event.Log
	Stats   *stats.Stats
	Quota   Quota
	TLS     *tls.Config
	Proxies []netip.Prefix // sources allowed to send PROXY v2 headers
	Agg     *event.Aggregator
	// FailDelay is the minimum duration of a failed bind (default FailFloor).
	FailDelay time.Duration

	mu        sync.Mutex
	conns     map[*conn]struct{}
	perNet    map[netip.Prefix]int
	perWide   map[netip.Prefix]int
	unbound   map[*conn]struct{} // connections not signed in
	ubNet     map[netip.Prefix]int
	ubWide    map[netip.Prefix]int
	failLog   map[string]*[2]int64 // budget key -> {minute, count}
	failScan  int64
	knownMin  int64
	knownSeen map[string]bool
	hashing   map[string]bool // account names with a hashing bind in progress
	hashMin   int64
	newNetDay int64
	succMin   int64
	succ      map[string]int
	newNets   map[string]int
	hashUse   map[string]int
	// OnSuspend persists the suspended set when it changes (auto-suspension).
	OnSuspend   func([]string)
	credRate    map[string][]time.Time
	knownNets   map[string]int64    // networks with a successful sign-in (emergency mode), unix seconds
	acctNets    map[string]int64    // account key + "|" + /24 or /48 with a successful sign-in: first in the hash queue
	prioUse     map[string][2]int64 // account key -> {minute, first-in-queue binds in that minute}
	acctNetN    map[string]int      // account key -> remembered networks
	knownNew    map[string]int      // person -> new known networks today
	knownBy     map[string]string   // known network -> the credential that made it known
	acctBy      map[string]string   // (account, network) pair -> the credential that signed in from it
	byOwner     map[string]int      // person -> signed-in connections
	byTenant    map[string]int      // tenant -> signed-in connections (tenantAllowedLocked)
	suspAbsent  map[string]int64    // suspended credential -> since when it is missing from the state (unix)
	boundN      int                 // counted signed-in connections in all
	tenants     *tenantInfo         // domain -> tenant of the current configuration
	knownNewDay int64
	youngMin    int64          // minute of youngUse (unix minutes)
	youngUse    map[string]int // known network -> unrefunded evictions of young unsigned connections in youngMin (at most YoungEvictMaxKeys keys)
	searchSem   chan struct{}
	dlSem       chan struct{}    // download slots (DownloadSlots)
	dlLast      map[string]int64 // person -> start of their last download (unix seconds), for download_interval_min
	dlActive    map[string]bool  // "o:"+person and "w:"+/24 or /48 with a download in progress (at most 2 * DownloadSlots)
	floor       time.Duration
	byCred      map[string]map[*conn]struct{}
	suspended   map[string]bool
	multi       map[string][]netUse
	multiSent   map[string]int64
	total       atomic.Int64
	closing     atomic.Bool
	wg          sync.WaitGroup
	now         func() time.Time
	sleep       func(context.Context, time.Duration)
}

type netUse struct {
	net string
	ts  int64
}

type conn struct {
	nc          net.Conn
	tc          *tls.Conn
	ip          netip.Addr
	net         netip.Prefix
	wide        netip.Prefix
	start       time.Time
	hard        time.Time // must be signed in before this
	tlsDone     bool      // handshake finished (guarded by Server.mu)
	youngKey    string    // budget charged when this newcomer evicted a young connection (refunded at sign-in; Server.mu)
	youngMin    int64     // the minute of that charge
	binding     bool      // inside bind(): never evicted (guarded by Server.mu)
	unsignedOps int       // operations while not signed in (see MaxUnsignedOps)
	known       bool      // from a network with a recent successful sign-in (eviction priority)
	inBind      bool      // a bind in progress (guarded by Server.mu)
	knownCred   string    // the credential that made this network known (protection cap)
	evicted     bool      // closed by evictLocked, not yet unregistered (guarded by Server.mu)
	counted     bool      // counted in Server.byOwner (guarded by Server.mu)
	tenant      string    // the signed-in person's tenant (guarded by Server.mu)
	lastOp      time.Time // last operation (guarded by Server.mu; eviction of idle signed-in connections)
	credHash    []byte
	ctx         context.Context
	cancel      context.CancelFunc
	bound       bool
	credID      string
	credRev     int64
	owner       string
	account     string
	device      string
	ops         int
}

// Init prepares internal state. Call it once before Serve or any other
// method is used concurrently.
func (s *Server) Init() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.init()
}

func (s *Server) init() {
	if s.conns == nil {
		s.conns = map[*conn]struct{}{}
		s.perNet = map[netip.Prefix]int{}
		s.perWide = map[netip.Prefix]int{}
		s.failLog = map[string]*[2]int64{}
		s.unbound = map[*conn]struct{}{}
		s.ubNet = map[netip.Prefix]int{}
		s.ubWide = map[netip.Prefix]int{}
		s.credRate = map[string][]time.Time{}
		s.knownNets = map[string]int64{}
		s.acctNets = map[string]int64{}
		s.prioUse = map[string][2]int64{}
		s.acctNetN = map[string]int{}
		s.knownBy = map[string]string{}
		s.acctBy = map[string]string{}
		s.byOwner = map[string]int{}
		s.searchSem = make(chan struct{}, max(runtime.NumCPU(), 2))
		s.dlSem = make(chan struct{}, DownloadSlots)
		s.dlLast = map[string]int64{}
		s.dlActive = map[string]bool{}
		// Every failed bind takes at least as long as the costliest real
		// check (three credentials at the highest Argon2 cost), measured on
		// this machine, so timing never tells whether an account exists.
		t0 := time.Now()
		auth.Dummy([]byte("x"))
		s.floor = max(FailFloor, time.Since(t0)*time.Duration(dir.MaxCredsPerOwner)*13/10+200*time.Millisecond)
		s.byCred = map[string]map[*conn]struct{}{}
		s.suspended = map[string]bool{}
		s.multi = map[string][]netUse{}
		s.multiSent = map[string]int64{}
	}
	if s.now == nil {
		s.now = time.Now
	}
	if s.sleep == nil {
		s.sleep = func(ctx context.Context, d time.Duration) {
			if d <= 0 {
				return
			}
			t := time.NewTimer(d)
			defer t.Stop()
			select {
			case <-t.C:
			case <-ctx.Done():
			}
		}
	}
	if s.Agg == nil {
		s.Agg = event.NewAggregator()
	}
}

// TLSConfig returns the gateway's TLS settings: TLS 1.2+, AEAD suites only.
func TLSConfig(get func(*tls.ClientHelloInfo) (*tls.Certificate, error)) *tls.Config {
	return &tls.Config{
		MinVersion:     tls.VersionTLS12,
		GetCertificate: get,
		CipherSuites: []uint16{
			tls.TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256,
			tls.TLS_ECDHE_RSA_WITH_AES_128_GCM_SHA256,
			tls.TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384,
			tls.TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384,
			tls.TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256,
			tls.TLS_ECDHE_RSA_WITH_CHACHA20_POLY1305_SHA256,
		},
	}
}

// Serve accepts connections until ln is closed.
func (s *Server) Serve(ln net.Listener) error {
	s.mu.Lock()
	s.init()
	s.mu.Unlock()
	for {
		nc, err := ln.Accept()
		if err != nil {
			if s.closing.Load() || errors.Is(err, net.ErrClosed) {
				return nil
			}
			// Temporary errors (timeouts, out of file descriptors) must not stop
			// the service: back off and keep accepting.
			s.Agg.Add("accept_error", "local")
			time.Sleep(100 * time.Millisecond)
			continue
		}
		s.wg.Add(1)
		go func() {
			defer s.wg.Done()
			s.handle(nc)
		}()
	}
}

// Shutdown closes all connections and waits for handlers.
func (s *Server) Shutdown() {
	s.closing.Store(true)
	s.mu.Lock()
	for c := range s.conns {
		c.cancel()
		c.nc.Close()
	}
	s.mu.Unlock()
	s.wg.Wait()
}

func addrOf(a net.Addr) netip.Addr {
	if ta, ok := a.(*net.TCPAddr); ok {
		ip, _ := netip.AddrFromSlice(ta.IP)
		return ip.Unmap()
	}
	ap, err := netip.ParseAddrPort(a.String())
	if err != nil {
		return netip.Addr{}
	}
	return ap.Addr().Unmap()
}

func (s *Server) trustedProxy(a netip.Addr) bool {
	for _, p := range s.Proxies {
		if p.Contains(a) {
			return true
		}
	}
	return false
}

func (s *Server) handle(nc net.Conn) {
	defer nc.Close()
	ip := addrOf(nc.RemoteAddr())
	var pre io.Reader = nc
	if s.trustedProxy(ip) {
		_ = nc.SetReadDeadline(time.Now().Add(HandshakeTimeout))
		br := bufio.NewReaderSize(nc, 1024)
		src, ok, err := proxyproto.Read(br)
		if err != nil {
			s.Agg.Add("proxy_header_bad", auth.Net48(ip).String())
			return
		}
		if !ok { // LOCAL: a health check from the proxy itself
			return
		}
		ip = src
		pre = br
	}
	st := s.State()
	cfg := st.Config
	n := auth.Net(ip)
	if blocked, _ := s.Limiter.Blocked(ip); blocked {
		s.Agg.Add("conn_blocked", auth.Net48(ip).String())
		s.Stats.Inc("conn_blocked", 1)
		return
	}
	if cfg.Emergency && !s.knownNet(n.String(), s.now().AddDate(0, 0, -cfg.EmergencyDays)) {
		s.Agg.Add("conn_emergency_refused", auth.Net48(ip).String())
		s.Stats.Inc("conn_emergency_refused", 1)
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	now := time.Now()
	c := &conn{nc: nc, ip: ip, net: n, wide: auth.Net48(ip), start: now, hard: now.Add(UnboundTimeout), ctx: ctx, cancel: cancel}
	if !s.register(c, cfg) {
		return
	}
	defer s.unregister(c)

	raw := nc
	if pre != nc {
		raw = &prefixConn{Conn: nc, r: pre}
	}
	tc := tls.Server(raw, s.TLS)
	c.tc = tc
	_ = nc.SetDeadline(time.Now().Add(PreTLSTimeout))
	if err := tc.HandshakeContext(ctx); err != nil {
		s.Agg.Add("tls_fail", c.wide.String())
		s.Stats.Inc("tls_fail", 1)
		return
	}
	_ = nc.SetDeadline(time.Time{})
	s.mu.Lock()
	c.tlsDone = true
	s.mu.Unlock()
	s.loop(c)
}

type prefixConn struct {
	net.Conn
	r io.Reader
}

func (p *prefixConn) Read(b []byte) (int, error) { return p.r.Read(b) }

func (s *Server) register(c *conn, cfg *dir.Config) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.closing.Load() {
		return false
	}
	c.known = s.netKnownLocked(c.net.String())
	if c.known {
		// At most MaxProtectedPerCred unsigned connections of one credential's networks are protected: a holder
		// churning connections from its known networks cannot fill every slot.
		c.knownCred = s.knownBy[c.net.String()]
		n := 0
		for x := range s.unbound {
			if x.known && x.knownCred == c.knownCred {
				n++
			}
		}
		if n >= MaxProtectedPerCred {
			c.known = false
		}
	}
	// Network caps first, each making room only inside the same network
	// (a newcomer that is refused never costs anyone else a connection);
	// then the global caps, which may evict the oldest unsigned connection
	// anywhere. Nobody is refused while an unsigned connection older than
	// MinUnboundAge (and not in the middle of a bind) can be replaced.
	// Every cap is decided first; connections are evicted only when the
	// newcomer will then be admitted. A network cap is met inside that
	// network; the global caps anywhere (one victim can serve both).
	sameNet := func(x *conn) bool { return x.net == c.net }
	sameWide := func(x *conn) bool { return x.wide == c.wide }
	yk := youngKey(c)
	youngOK := c.known && s.youngBudgetLocked(yk)
	var victims []*conn
	if s.perNet[c.net] >= cfg.MaxConnsPerIP || s.ubNet[c.net] >= UnboundPerNet {
		v := s.pickUnboundLocked(sameNet, nil, c.known, youngOK)
		if v == nil {
			s.Agg.Add("conn_limit_ip", c.wide.String())
			s.Stats.Inc("conn_limit", 1)
			return false
		}
		victims = append(victims, v)
	}
	wideFull := s.perWide[c.wide] >= cfg.MaxConnsPerIP*WideConnFactor || s.ubWide[c.wide] >= UnboundPerWide
	if wideFull && len(victims) == 0 { // a victim of the same /32|/64 also frees its /24|/48
		v := s.pickUnboundLocked(sameWide, nil, c.known, youngOK)
		if v == nil {
			s.Agg.Add("conn_limit_net", c.wide.String())
			s.Stats.Inc("conn_limit", 1)
			return false
		}
		victims = append(victims, v)
	}
	globalFull := len(s.conns) >= cfg.MaxConns || len(s.unbound) >= max(cfg.MaxConns/2, 1)
	if globalFull && len(victims) == 0 {
		// Signed-in connections are never evicted: per person (PersonConnCap) and per tenant (tenantAllowedLocked)
		// limits keep a few password holders, or one tenant, from filling the server.
		v := s.pickUnboundLocked(nil, nil, c.known, youngOK)
		if v == nil {
			s.Agg.Add("conn_limit_total", c.wide.String())
			s.Stats.Inc("conn_limit", 1)
			return false
		}
		victims = append(victims, v)
	}
	for _, v := range victims {
		if v.start.After(time.Now().Add(-MinUnboundAge)) {
			s.useYoungLocked(c, yk)
		}
		s.evictLocked(v)
	}
	s.conns[c] = struct{}{}
	s.perNet[c.net]++
	s.perWide[c.wide]++
	s.addUnboundLocked(c)
	t := s.total.Add(1)
	s.Stats.Conns(t)
	return true
}

func (s *Server) unregister(c *conn) {
	s.mu.Lock()
	defer s.mu.Unlock()
	delete(s.conns, c)
	s.perNet[c.net]--
	if s.perNet[c.net] <= 0 {
		delete(s.perNet, c.net)
	}
	s.perWide[c.wide]--
	if s.perWide[c.wide] <= 0 {
		delete(s.perWide, c.wide)
	}
	s.unbindLocked(c)
	s.delUnboundLocked(c)
	s.total.Add(-1)
}

func (s *Server) addUnboundLocked(c *conn) {
	if _, ok := s.unbound[c]; ok {
		return
	}
	s.unbound[c] = struct{}{}
	s.ubNet[c.net]++
	s.ubWide[c.wide]++
}

func (s *Server) delUnboundLocked(c *conn) {
	if _, ok := s.unbound[c]; !ok {
		return
	}
	delete(s.unbound, c)
	if s.ubNet[c.net]--; s.ubNet[c.net] <= 0 {
		delete(s.ubNet, c.net)
	}
	if s.ubWide[c.wide]--; s.ubWide[c.wide] <= 0 {
		delete(s.ubWide, c.wide)
	}
}

// pickUnboundLocked chooses the eviction victim without evicting it.
//
// Nobody evicts a connection in its pool turn (binding), and a newcomer from
// an unknown network never evicts a known connection while it signs in (a
// bind, or its first KnownProtect). A connection younger than MinUnboundAge is
// evicted only by a newcomer from a known network (a successful sign-in from
// that /32 or /64 in the last KnownNetDays), only when it is itself unknown,
// and only within that newcomer's YoungEvictPerMin budget (youngOK): a flood
// that churns connections faster than anyone else cannot keep returning users
// out, and one known address cannot keep evicting first-time users while they
// are still one round trip into their TLS handshake. Victims, in this order:
// unprotected before protected, older than MinUnboundAge before younger; among
// the older ones a connection still without TLS first (a slow or idle
// handshake), then the oldest; among the younger ones the oldest.
func (s *Server) pickUnboundLocked(match func(*conn) bool, skip *conn, newcomerKnown, youngOK bool) *conn {
	var victim *conn
	var vkp, vyoung bool
	now := time.Now()
	cut, pcut := now.Add(-MinUnboundAge), now.Add(-KnownProtect)
	for c := range s.unbound {
		if c == skip || (match != nil && !match(c)) || c.binding {
			continue
		}
		// A known connection is protected while it is signing in (a bind in progress, or its first
		// KnownProtect after connecting); idle ones from known networks cannot hold slots against everyone.
		kp := c.known && (c.inBind || c.start.After(pcut))
		if kp && !newcomerKnown {
			continue
		}
		young := c.start.After(cut)
		if young && (kp || !newcomerKnown || !youngOK) {
			continue
		}
		better := victim == nil
		if !better {
			switch {
			case kp != vkp:
				better = !kp
			case young != vyoung:
				better = !young
			case young:
				better = c.start.Before(victim.start)
			default:
				better = (!c.tlsDone && victim.tlsDone) || (c.tlsDone == victim.tlsDone && c.start.Before(victim.start))
			}
		}
		if better {
			victim, vkp, vyoung = c, kp, young
		}
	}
	return victim
}

// youngKey is the YoungEvictPerMin budget of a newcomer: its own /32 or /64 (a neighbour behind the same NAT shares it
// on that network only, never a user's budget on their other networks).
func youngKey(c *conn) string { return "n:" + c.net.String() }

// youngBudgetLocked reports whether k may still evict a young unsigned connection this minute.
func (s *Server) youngBudgetLocked(k string) bool {
	if m := s.now().Unix() / 60; m != s.youngMin || s.youngUse == nil {
		s.youngMin, s.youngUse = m, map[string]int{}
	}
	if n, ok := s.youngUse[k]; ok {
		return n < YoungEvictPerMin
	}
	return len(s.youngUse) < YoungEvictMaxKeys
}

// useYoungLocked charges k for newcomer c's eviction of a young unsigned connection (after youngBudgetLocked in the
// same register) and remembers it on c, so that c's sign-in refunds it (youngRefundLocked).
func (s *Server) useYoungLocked(c *conn, k string) {
	if s.youngUse != nil {
		s.youngUse[k]++
		c.youngKey, c.youngMin = k, s.youngMin
	}
}

// youngRefundLocked returns c's young-eviction charge when c signs in within the minute of the charge: only evictions
// by newcomers that never sign in count against the network's budget.
func (s *Server) youngRefundLocked(c *conn) {
	if c.youngKey != "" && c.youngMin == s.youngMin && s.youngUse != nil {
		if s.youngUse[c.youngKey]--; s.youngUse[c.youngKey] <= 0 {
			delete(s.youngUse, c.youngKey)
		}
	}
	c.youngKey, c.youngMin = "", 0
}

// netKnownLocked reports a successful sign-in from n in the last KnownNetDays.
func (s *Server) netKnownLocked(n string) bool {
	return s.now().Unix()-s.knownNets[n] < KnownNetDays*86400
}

// uncountLocked releases a counted signed-in connection from the person and domain counts.
func (s *Server) uncountLocked(c *conn) {
	if s.byOwner[c.owner]--; s.byOwner[c.owner] <= 0 {
		delete(s.byOwner, c.owner)
	}
	s.boundN--
	if s.byTenant[c.tenant]--; s.byTenant[c.tenant] <= 0 {
		delete(s.byTenant, c.tenant)
	}
}

// PersonConnCap is the most signed-in connections of one person: MaxConnsPerPerson, and at most a 25th of
// max_conns (at least 2), so a few people never fill a small server.
func PersonConnCap(dc *dir.Config) int {
	return min(MaxConnsPerPerson, max(PersonCapFloor, dc.MaxConns/25))
}

// SuspendAbsentDays is how long a suspension is kept for a credential that is no longer pushed; MaxSuspended
// bounds the set (credentials missing from the state are dropped first).
const (
	SuspendAbsentDays = 90
	MaxSuspended      = 200000
)

// PersonCapFloor is the smallest per-person cap (2). Only tests change it: older tests open more signed-in
// connections of one person on very small servers than production would allow.
var PersonCapFloor = 2

// Tenants and fair shares of signed-in connections. A tenant is a set of domains joined by visibility groups
// (one company with several domains is one tenant). With several tenants, a tenant may hold more than its fair
// share (max_conns / tenants) only while a reserve of a quarter of max_conns stays free, so no tenant, alone or
// together with another, takes the last slots from the others. With one tenant nothing is limited beyond the
// per-person cap.
type tenantInfo struct {
	cfg    *dir.Config
	of     map[string]string // domain -> tenant (its smallest domain)
	tenant int               // number of tenants
}

func buildTenants(dc *dir.Config) *tenantInfo {
	parent := map[string]string{}
	var find func(string) string
	find = func(d string) string {
		for parent[d] != d {
			parent[d] = parent[parent[d]]
			d = parent[d]
		}
		return d
	}
	add := func(d string) {
		if _, ok := parent[d]; !ok {
			parent[d] = d
		}
	}
	union := func(a, b string) {
		ra, rb := find(a), find(b)
		if ra == rb {
			return
		}
		if rb < ra {
			ra, rb = rb, ra
		}
		parent[rb] = ra
	}
	for _, d := range dc.Domains {
		add(d)
	}
	for _, g := range dc.VisibilityGroups {
		for _, d := range g {
			add(d)
			union(g[0], d)
		}
	}
	t := &tenantInfo{cfg: dc, of: map[string]string{}}
	roots := map[string]bool{}
	for d := range parent {
		r := find(d)
		t.of[d] = r
		roots[r] = true
	}
	t.tenant = max(1, len(roots))
	return t
}

// tenantsLocked returns the tenant table of the current configuration (rebuilt when it changes).
func (s *Server) tenantsLocked(dc *dir.Config) *tenantInfo {
	if s.tenants == nil || s.tenants.cfg != dc {
		s.tenants = buildTenants(dc)
	}
	return s.tenants
}

// TenantFairShare is a tenant's fair share of signed-in connections (all of max_conns with one tenant).
func TenantFairShare(dc *dir.Config, tenants int) int {
	if tenants <= 1 {
		return dc.MaxConns
	}
	return max(dc.MaxConns/tenants, PersonConnCap(dc))
}

// tenantAllowedLocked: under its fair share, or while more than a quarter of max_conns is still free.
func (s *Server) tenantAllowedLocked(dc *dir.Config, tenant string) bool {
	t := s.tenantsLocked(dc)
	if t.tenant <= 1 || s.byTenant[tenant] < TenantFairShare(dc, t.tenant) {
		return true
	}
	return dc.MaxConns-s.boundN > dc.MaxConns/4
}

func (s *Server) evictLocked(victim *conn) {
	if victim.counted {
		victim.counted = false
		s.uncountLocked(victim)
	}
	victim.evicted = true
	s.delUnboundLocked(victim)
	victim.cancel()
	victim.nc.Close()
	s.Agg.Add("conn_unbound_evicted", victim.wide.String())
}

func (s *Server) knownNet(n string, since time.Time) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.knownNets[n] >= since.Unix()
}

// LoadKnownNets fills the emergency-mode allow list from the store.
func (s *Server) LoadKnownNets(nets map[string]int64, creds map[string]string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.init()
	// At most MaxNewNetsPerDay networks per credential are restored (the newest): a restart does not hand a
	// holder more known networks than one day's allowance per credential.
	per := map[string]int{}
	type kv struct {
		k string
		v int64
	}
	all := make([]kv, 0, len(nets))
	for k, v := range nets {
		all = append(all, kv{k, v})
	}
	sort.Slice(all, func(i, j int) bool { return all[i].v > all[j].v })
	for _, x := range all {
		if len(s.knownNets) >= 200000 {
			break
		}
		c := creds[x.k]
		if c != "" {
			if per[c] >= MaxNewNetsPerDay {
				continue
			}
			per[c]++
			s.knownBy[x.k] = c // so a later revocation or suspension drops it again (Revalidate)
		}
		s.knownNets[x.k] = x.v
	}
}

func (s *Server) unbindLocked(c *conn) {
	if c.bound && !c.evicted { // (an evicted one is on its way out: never back in the eviction pool)
		s.addUnboundLocked(c)
		c.hard = time.Now().Add(UnboundTimeout) // a rebind gets a fresh sign-in deadline
	}
	if c.credID != "" {
		if m := s.byCred[c.credID]; m != nil {
			delete(m, c)
			if len(m) == 0 {
				delete(s.byCred, c.credID)
			}
		}
	}
	if c.counted {
		c.counted = false
		s.uncountLocked(c)
	}
	c.bound, c.credID, c.owner, c.account, c.device, c.credHash = false, "", "", "", "", nil
}

// ConnCount returns the number of open connections.
func (s *Server) ConnCount() int64 { return s.total.Load() }

func (s *Server) write(c *conn, b []byte) error {
	dl := time.Now().Add(WriteTimeout)
	if !c.bound && c.hard.Before(dl) {
		dl = c.hard // an unsigned client that does not read its replies keeps no slot past the deadline
	}
	_ = c.nc.SetWriteDeadline(dl)
	_, err := c.tc.Write(b)
	return err
}

func (s *Server) readMsg(c *conn, idle time.Duration) ([]byte, error) {
	_ = c.nc.SetReadDeadline(time.Now().Add(idle))
	r := &deadlineReader{c: c}
	return ber.ReadMessage(r, MaxMessage)
}

// deadlineReader shortens the read deadline once the first byte of a
// message has arrived, so a slow sender cannot hold a message open.
type deadlineReader struct {
	c       *conn
	started bool
}

func (d *deadlineReader) Read(b []byte) (int, error) {
	n, err := d.c.tc.Read(b)
	if n > 0 && !d.started {
		d.started = true
		dl := time.Now().Add(BodyTimeout)
		if !d.c.bound && d.c.hard.Before(dl) {
			dl = d.c.hard // the sign-in deadline also bounds a message being read
		}
		_ = d.c.nc.SetReadDeadline(dl)
	}
	return n, err
}

func (s *Server) loop(c *conn) {
	for {
		st := s.State()
		cfg := st.Config
		idle := time.Duration(cfg.IdleTimeoutSec) * time.Second
		if !c.bound {
			// Not signed in: an absolute deadline from accept, which no
			// root DSE read or failed bind extends.
			left := time.Until(c.hard)
			if left <= 0 {
				s.Agg.Add("conn_unbound_timeout", c.wide.String())
				return
			}
			idle = min(idle, left)
		}
		raw, err := s.readMsg(c, idle)
		if err != nil {
			if errors.Is(err, ber.ErrTooLarge) || errors.Is(err, ber.ErrBadTag) || errors.Is(err, ber.ErrBadLength) {
				s.protoError(c, "message_invalid")
			}
			return
		}
		c.ops++
		s.mu.Lock()
		c.lastOp = time.Now()
		s.mu.Unlock()
		if !c.bound {
			c.unsignedOps++
		} else {
			c.unsignedOps = 0
		}
		if c.unsignedOps > MaxUnsignedOps {
			// A real client signs in within its first few operations; a
			// connection that keeps sending without signing in is closed.
			_ = s.write(c, NoticeOfDisconnection(AdminLimitExceeded, "sign in first"))
			s.Agg.Add("conn_ops_limit", c.wide.String())
			return
		}
		if c.ops > cfg.MaxOpsPerConn {
			_ = s.write(c, NoticeOfDisconnection(AdminLimitExceeded, "too many operations"))
			s.Agg.Add("conn_ops_limit", c.wide.String())
			return
		}
		m, err := Decode(raw)
		if err != nil {
			s.protoError(c, "decode")
			return
		}
		if !s.dispatch(c, m) {
			return
		}
	}
}

func (s *Server) protoError(c *conn, kind string) {
	s.Agg.Add("proto_error_"+kind, c.wide.String())
	s.Stats.Inc("proto_error", 1)
	_ = s.write(c, NoticeOfDisconnection(ProtocolError, "protocol error"))
}

// dispatch handles one message; false closes the connection.
func (s *Server) dispatch(c *conn, m *Message) bool {
	for _, ctl := range m.Controls {
		if ctl.Critical && !(m.App == AppSearchRequest && ctl.OID == OIDPagedResults) {
			if t := ResponseTag(m.App); t >= 0 {
				return s.write(c, Result(m.ID, t, UnavailableCriticalExtension, "unsupported critical control")) == nil
			}
			return true
		}
	}
	switch m.App {
	case AppBindRequest:
		return s.bind(c, m)
	case AppUnbindRequest:
		return false
	case AppSearchRequest:
		return s.search(c, m)
	case AppAbandonRequest:
		return true // operations are processed in order; nothing to abandon
	case AppExtendedRequest:
		s.Stats.Inc("op_refused", 1)
		return s.write(c, ExtendedResponse(m.ID, UnwillingToPerform, "not supported")) == nil
	default:
		s.Stats.Inc("op_refused", 1)
		if t := ResponseTag(m.App); t >= 0 {
			return s.write(c, Result(m.ID, t, UnwillingToPerform, "read-only directory")) == nil
		}
		return false
	}
}

// ---- bind ----

func normName(name string) string { return filter.Fold(strings.TrimSpace(name)) }

// Policy returns the limiter policy for a config (exported for tests).
func (s *Server) Policy(cfg *dir.Config) auth.Policy { return s.policy(cfg) }

func (s *Server) policy(cfg *dir.Config) auth.Policy {
	return auth.Policy{
		FailLimit:     cfg.IPFailLimit,
		FailWindow:    time.Duration(cfg.IPFailWindowSec) * time.Second,
		BlockFor:      time.Duration(cfg.IPBlockSec) * time.Second,
		BlockMax:      time.Duration(cfg.IPBlockMaxSec) * time.Second,
		AccountMaxDly: time.Duration(cfg.AccountDelayMax) * time.Millisecond,
		WideFactor:    5,
		WideAlertHour: cfg.Net48AlertPerHour,
	}
}

func (s *Server) bind(c *conn, m *Message) bool {
	start := s.now()
	b := m.Bind
	// A new bind always drops the previous authentication (RFC 4513 5.1); a
	// signed-in connection that rebinds gets a fresh sign-in deadline.
	s.mu.Lock()
	c.binding = false // protected from eviction only from its pool turn to its answer (see below)
	c.inBind = true   // (known networks: protected from unknown newcomers for the whole bind)
	wasBound := c.bound
	s.unbindLocked(c)
	hard := c.hard
	s.mu.Unlock()
	// The bind's queues and hashing end at the sign-in deadline.
	bctx, cancel := context.WithDeadline(c.ctx, hard)
	defer cancel()
	defer func() {
		s.mu.Lock()
		c.binding = false
		c.inBind = false
		s.mu.Unlock()
	}()

	st := s.State()
	cfg := st.Config
	// Answers without hashing are written with the connection evictable: a
	// client that never reads its answers cannot hold a slot with them.
	if b.Version != 3 {
		s.authFail(c, "", "", "ldapv2", cfg)
		s.setBinding(c, false)
		return s.writeAnswer(c, BindResponse(m.ID, ProtocolError, "LDAPv3 only")) == nil
	}
	if !b.Simple {
		s.authFail(c, "", "", "sasl", cfg)
		s.setBinding(c, false)
		return s.writeAnswer(c, BindResponse(m.ID, AuthMethodNotSupported, "simple bind only")) == nil
	}
	if b.Name == "" && len(b.Password) == 0 {
		s.authFail(c, "", "", "anonymous", cfg)
		s.setBinding(c, false)
		return s.writeAnswer(c, BindResponse(m.ID, InvalidCredentials, "")) == nil
	}
	logName := normName(b.Name)
	key := ""      // throttling key: the typed name (the same way for real accounts and unknown names)
	ownerKey := "" // the account's own state (its known networks, its priority binds)
	reason := ""
	var owner *dir.Entry
	var good *dir.Credential
	blocked, _ := s.Limiter.Blocked(c.ip)
	switch {
	case blocked:
		// Checked first for every kind of attempt: a blocked network adds
		// nothing to any counter (it cannot get its neighbours blocked).
		reason = "ip_blocked"
	case len(b.Password) == 0:
		reason = "unauthenticated_bind"
	case !filter.Clean(b.Name) || utf8.RuneCountInString(b.Name) > 320:
		reason = "bad_name"
		logName = ""
	default:
		e, k, err := st.Lookup(b.Name)
		key = shortKey(k) // tables keep 34 bytes per name, however long the typed name
		if e != nil {
			ownerKey = "e:" + e.ID
		}
		switch {
		case errors.Is(err, dir.ErrAmbiguous):
			reason = "ambiguous_name"
		case e == nil:
			reason = "no_account"
		}
		// Attempts on one account from one /24 or /48 are spaced across all
		// connections. The queue is per network, so an attacker's queue
		// never delays the owner signing in from elsewhere.
		// The account delay's queue and the one-hash-at-a-time lane are per address (/32, IPv6 /64): nobody
		// queues behind anyone else, so a stranger on the same /24 or /48 never sees when the owner signs in
		// (also from an address the owner has not used before). The hashing budget stays per /24 or /48, and
		// failures still count toward the address and network blocks, so more addresses buy no more guesses.
		lane := key + "|" + c.net.String()
		budgetLane := key + "|" + c.wide.String()
		wait, ok := s.Limiter.Gate(key, lane, s.policy(cfg), MaxGateWait)
		if !ok { // the caller's own lane is full: rate, not a wrong password
			s.Stats.Inc("auth_rate", 1)
			return s.busyAnswer(c, m, wasBound)
		}
		s.sleep(bctx, wait)
		// Hashing work per account name is capped whatever the outcome (also
		// successful binds and rebinds), the same for unknown names, so it
		// says nothing about whether the account exists.
		// Per account name AND source network: strangers elsewhere cannot use
		// up the owner's allowance (that would be a lockout).
		if !s.hashBudget(key, budgetLane) {
			// Rate, not a wrong password: "busy" (the same for unknown names),
			// so a client that rebinds often retries instead of asking again.
			s.Stats.Inc("auth_rate", 1)
			s.Agg.Add("auth_rate", c.wide.String())
			return s.busyAnswer(c, m, wasBound)
		}
		var creds []*dir.Credential
		if e != nil && reason == "" {
			creds = st.CredsOf(e.ID)
			if len(creds) == 0 {
				reason = "no_credential"
			}
			// (No early "too many sessions" refusal: answered before any
			// hashing it would show a stranger that the account exists and is
			// in use. It is decided after the password check, in attach.)
		}
		// One hashing bind per account name at a time: a user (or a stolen
		// password) hammering one account cannot take more than one hash
		// worker, so other users' sign-ins keep getting slots.
		release, okLane := s.hashLane(bctx, lane)
		if !okLane {
			s.Stats.Inc("auth_rate", 1)
			return s.busyAnswer(c, m, wasBound)
		}
		released := false
		releaseOnce := func() {
			if !released {
				released = true
				release()
			}
		}
		defer releaseOnce()
		now := s.now()
		expiredHit := false
		suspendedHit := false
		// One pool turn per bind, and every failing turn makes the same
		// Argon2 calls (dir.MaxCredsPerOwner, one parameter set): an unknown
		// name, an account with one system password and one with three
		// self-set passwords cost the same, so no
		// wait before or after the turn (account delay, the name's lane, the
		// pool queue, chained binds, a loaded machine) can show which it is.
		// The pool's fairness (accounts, then networks) keeps one account from
		// taking more than its turn.
		var perr error
		{
			// A network that signed in to this account in the last 30 days
			// queues first: a flood of other names cannot keep returning
			// users out. Only someone with the password can make a network
			// known, so the class says nothing about other accounts.
			// Only the first PrioPerMin binds of an account in a minute: a
			// password holder who rebinds without end queues like everyone
			// else and cannot starve other users from a known network.
			s.mu.Lock()
			known := ownerKey != "" && s.now().Unix()-s.acctNets[ownerKey+"|"+c.net.String()] < AcctNetDays*86400
			if known {
				minute := s.now().Unix() / 60
				u := s.prioUse[ownerKey]
				if u[0] != minute {
					u = [2]int64{minute, 0}
				}
				if u[1] >= PrioPerMin || (len(s.prioUse) >= MaxAcctNets && s.prioUse[ownerKey][0] == 0) {
					known = false
				} else {
					u[1]++
					s.prioUse[ownerKey] = u
				}
			}
			s.mu.Unlock()
			perr = s.Pool.DoPrio(bctx, s.hashWait(), key, c.wide.String(), known, func() {
				// During its turn the connection cannot be evicted; while it only
				// waits in the queue, or pads after the turn, it can be.
				s.setBinding(c, true)
				if reason != "" {
					auth.Dummies(b.Password, dir.MaxCredsPerOwner)
					return
				}
				calls := 0
				for _, cr := range creds {
					if cr.Algo == "argon2id" {
						calls++
					}
					if !auth.Verify(cr, b.Password) {
						continue
					}
					switch {
					case cr.Expires != 0 && now.Unix() >= cr.Expires:
						expiredHit = true
					case s.isSuspended(cr.ID):
						suspendedHit = true
					default:
						if good == nil {
							good = cr
						}
					}
				}
				if good == nil {
					auth.Dummies(b.Password, dir.MaxCredsPerOwner-calls)
				}
			})
		}
		releaseOnce() // the lane is held for the hashing only, not the failure delay or the reply
		// Protected only while hashing: every failing turn does the same work, so an eviction during the
		// padding shows nothing, and a flood cannot keep its connections unevictable for the whole floor.
		s.setBinding(c, false)
		if perr != nil {
			s.Stats.Inc("auth_busy", 1)
			s.Agg.Add("auth_busy", c.wide.String())
			// The queue was full for hashWait (the same for every name): answered
			// at once, and an unsigned connection is closed after the answer.
			s.setBinding(c, false)
			ok := s.writeAnswer(c, BindResponse(m.ID, Busy, "server busy")) == nil
			return ok && wasBound
		}
		owner = e
		if reason == "" && good == nil {
			switch {
			case expiredHit:
				reason = "expired"
			case suspendedHit:
				reason = "suspended"
			default:
				reason = "bad_password"
			}
		}
	}
	if reason == "" && good != nil && !s.successAllowed(good.ID) {
		// Successful sign-ins per credential and minute are capped (a device
		// that rebinds without end). It is the right password, so the answer
		// is "busy", never "invalid": the client retries instead of asking
		// for the password, and other devices of the person are not affected.
		s.Stats.Inc("auth_cred_rate", 1)
		s.Agg.Add("auth_cred_rate", good.ID)
		return s.busyAnswer(c, m, wasBound)
	}
	overCap := false
	if reason == "" && good != nil {
		if !s.attach(c, owner, good) {
			reason = "too_many_sessions"
			overCap = true
		} else {
			return s.bindOK(c, m, st, owner, good, key)
		}
	}
	s.authFail(c, logName, key, reason, cfg)
	// Every failure takes at least the failure floor (three hashes measured
	// at startup). Meanwhile the connection can be evicted (it did the same
	// work as any other failure, so that shows nothing); the answer has its
	// own write deadline.
	s.sleep(bctx, s.failFloor()-s.now().Sub(start)) // never past the sign-in deadline
	s.setBinding(c, false)                          // the answer itself is written evictable
	if overCap {
		// The right password over a session cap: "busy", so the client retries instead of asking for the
		// password again (only reachable with the right password: shows nothing to a guesser).
		return s.writeAnswer(c, BindResponse(m.ID, Busy, "")) == nil
	}
	return s.writeAnswer(c, BindResponse(m.ID, InvalidCredentials, "")) == nil
}

// writeAnswer writes a bind answer with its own write deadline (not the
// sign-in deadline).
func (s *Server) writeAnswer(c *conn, b []byte) error {
	_ = c.nc.SetWriteDeadline(time.Now().Add(5 * time.Second)) // a bind answer is small
	_, err := c.tc.Write(b)
	return err
}

// busyAnswer answers a rate refusal: "busy" at once, with
// the connection evictable meanwhile; an unsigned connection is closed
// after the answer (it cannot hold a slot with free busy answers).
func (s *Server) busyAnswer(c *conn, m *Message, wasBound bool) bool {
	// A rate refusal is decided per name and network before any account
	// lookup matters (unknown names run into it the same way), so it needs no
	// padding: it is answered at once, and an unsigned connection is closed,
	// so it holds no slot while it waits.
	s.setBinding(c, false)
	ok := s.writeAnswer(c, BindResponse(m.ID, Busy, "too many sign-ins, try again shortly")) == nil
	return ok && wasBound
}

func (s *Server) setBinding(c *conn, v bool) {
	s.mu.Lock()
	c.binding = v
	s.mu.Unlock()
}

// knownDue allows one "known networks" store write per credential and
// network per minute (its own bounded table, independent of the log budgets).
func (s *Server) knownDue(k string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	minute := s.now().Unix() / 60
	if s.knownMin != minute {
		s.knownMin = minute
		s.knownSeen = map[string]bool{}
	}
	if s.knownSeen[k] || len(s.knownSeen) >= 100000 {
		return false
	}
	s.knownSeen[k] = true
	return true
}

// hashLane waits (up to MaxGateWait) until no other bind of the same account
// name is hashing, and returns the release function.
func (s *Server) hashLane(ctx context.Context, key string) (func(), bool) {
	if key == "" {
		return func() {}, true
	}
	deadline := time.Now().Add(MaxGateWait)
	for {
		s.mu.Lock()
		if s.hashing == nil {
			s.hashing = map[string]bool{}
		}
		if !s.hashing[key] {
			s.hashing[key] = true
			s.mu.Unlock()
			return func() {
				s.mu.Lock()
				delete(s.hashing, key)
				s.mu.Unlock()
			}, true
		}
		s.mu.Unlock()
		if time.Now().After(deadline) || ctx.Err() != nil {
			return func() {}, false
		}
		time.Sleep(20 * time.Millisecond)
	}
}

// SuccessPerMin caps successful sign-ins per credential and minute.
const SuccessPerMin = 60

// hashWait is how long a bind may queue for the hash pool: at least
// HashQueueWait, and at least two full turns (the measured floor covers one
// turn with the costliest credentials) on a slow machine.
func (s *Server) hashWait() time.Duration {
	return max(HashQueueWait, 3*s.floor) // covers the other class's turn as well (the classes take turns)
}

func (s *Server) failFloor() time.Duration {
	if s.FailDelay != 0 {
		return s.FailDelay
	}
	return s.floor
}

func (s *Server) successAllowed(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.succMin != s.now().Unix()/60 {
		return true
	}
	return s.succ[id] < SuccessPerMin
}

func (s *Server) countSuccess(id string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	minute := s.now().Unix() / 60
	if s.succMin != minute {
		s.succMin = minute
		s.succ = map[string]int{}
	}
	s.succ[id]++
}

// MaxNewNetsPerDay bounds new networks recorded per credential and day.
const MaxNewNetsPerDay = 50

func (s *Server) newNetAllowed(cred string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	day := s.now().Unix() / 86400
	if s.newNetDay != day {
		s.newNetDay = day
		s.newNets = map[string]int{}
	}
	return s.newNets[cred] < MaxNewNetsPerDay
}

func (s *Server) countNewNet(cred string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.newNets == nil {
		s.newNets = map[string]int{}
	}
	if len(s.newNets) < 200000 {
		s.newNets[cred]++
	}
}

// hashBudget allows BindsPerKeyPerMin hashed binds per (account name,
// network) and minute, in its own table: the log budgets can fill up without
// ever refusing a sign-in. When this table is full, every name is let
// through without a budget (existing and unknown names alike).
func (s *Server) hashBudget(key, lane string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	minute := s.now().Unix() / 60
	if s.hashMin != minute {
		s.hashMin = minute
		s.hashUse = map[string]int{}
	}
	n, ok := s.hashUse[lane]
	if !ok && len(s.hashUse) >= 500000 {
		return true // full table: no budget for anyone (existing and unknown names alike)
	}
	if n >= BindsPerKeyPerMin {
		return false
	}
	s.hashUse[lane] = n + 1
	return true
}

// attach marks c as signed in with cr, unless the credential already has
// MaxConnsPerCred connections (checked and added under one lock).
func (s *Server) attach(c *conn, e *dir.Entry, cr *dir.Credential) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if c.evicted || len(s.byCred[cr.ID]) >= MaxConnsPerCred || s.byOwner[e.ID] >= PersonConnCap(s.State().Config) ||
		!s.tenantAllowedLocked(s.State().Config, s.tenantsLocked(s.State().Config).of[e.Domain]) {
		return false
	}
	// Checked again against the current state: a revocation pushed while this bind was hashing wins.
	if st := s.State(); !st.CredValid(cr.ID, cr.Rev, e.ID, cr.HashBytes, s.now()) || s.suspended[cr.ID] {
		return false
	}
	c.counted = true
	s.delUnboundLocked(c)
	s.youngRefundLocked(c)
	c.bound, c.credID, c.credRev, c.owner, c.account, c.device, c.credHash = true, cr.ID, cr.Rev, e.ID, e.Mail, cr.Device, cr.HashBytes
	s.byOwner[e.ID]++
	if s.byTenant == nil {
		s.byTenant = map[string]int{}
	}
	c.tenant = s.tenantsLocked(s.State().Config).of[e.Domain]
	s.byTenant[c.tenant]++
	s.boundN++
	if s.byCred[cr.ID] == nil {
		s.byCred[cr.ID] = map[*conn]struct{}{}
	}
	s.byCred[cr.ID][c] = struct{}{}
	// Known networks (emergency mode, eviction priority): at most MaxNewNetsPerDay new ones per credential and day,
	// so one password holder rotating addresses cannot fill the table for everyone.
	if _, ok := s.knownNets[c.net.String()]; ok {
		s.knownNets[c.net.String()] = s.now().Unix()
	} else if len(s.knownNets) < 200000 {
		if d := s.now().Unix() / 86400; d != s.knownNewDay {
			s.knownNewDay, s.knownNew = d, map[string]int{}
		}
		if s.knownNew[e.ID] < MaxNewNetsPerDay { // per person (all of their credentials, however often renewed)
			s.knownNew[e.ID]++
			s.knownNets[c.net.String()] = s.now().Unix()
		}
	}
	if _, ok := s.knownNets[c.net.String()]; ok {
		s.knownBy[c.net.String()] = cr.ID // dropped when this credential is revoked or suspended (Revalidate)
	}
	return true
}

func (s *Server) isSuspended(id string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.suspended[id]
}

// logFail reports whether this failure gets its own event line: the first
// FailLogPerMin per network and minute do, the rest are aggregated so a
// flood cannot fill the disk (event store, Zimbra's audit.log).
func (s *Server) logFail(c *conn) bool {
	return s.budget(FailLogPerMin, "f:"+c.net.String()) && s.budget(FailLogWidePerMin, "fw:"+c.wide.String()) &&
		s.budget(FailLogAllPerMin, "f:all")
}

// budget counts one use of key in the current minute and reports whether it
// is within limit. Old minutes are dropped entry by entry, never by wiping
// the map (which would reset every budget at once).
func (s *Server) budget(limit int, key string) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	minute := s.now().Unix() / 60
	e := s.failLog[key]
	if e == nil || e[0] != minute {
		if e == nil && len(s.failLog) >= 100000 {
			if s.failScan == minute {
				return false // already scanned this minute: aggregate
			}
			s.failScan = minute
			for k, v := range s.failLog {
				if v[0] != minute {
					delete(s.failLog, k)
				}
			}
			if len(s.failLog) >= 100000 {
				return false // full of this minute's keys: aggregate
			}
		}
		e = &[2]int64{minute, 0}
		s.failLog[key] = e
	}
	e[1]++
	return e[1] <= int64(limit)
}

// authFail records a failed bind. Only failures that say something about a
// password guess count toward blocking (not anonymous or SASL attempts).
func (s *Server) authFail(c *conn, name, key, reason string, cfg *dir.Config) {
	s.Stats.Inc("auth_fail", 1)
	s.Stats.Inc("auth_fail_"+reason, 1)
	logIt := false
	if reason == "anonymous" || reason == "sasl" || reason == "ldapv2" {
		// No information: a small budget of their own, never the shared one.
		logIt = s.budget(FailLogPerMin, "j:"+c.wide.String()) && s.budget(AnonLogAllPerMin, "j:all")
	} else {
		logIt = s.logFail(c)
	}
	if logIt {
		s.Log.Emit(event.Notice, "auth_fail", "account", name, "ip", c.ip.String(), "reason", reason)
	} else {
		s.Agg.Add("auth_fail_aggregated", c.wide.String())
	}
	switch reason {
	case "anonymous", "sasl", "ip_blocked":
		return
	case "too_many_sessions": // caused by valid sign-ins: never counted against the network
		return
	case "unauthenticated_bind", "bad_name", "throttled":
		key = "" // counts for the network, says nothing about the account
	}
	out := s.Limiter.Fail(c.ip, key, s.policy(cfg))
	for _, b := range out.Blocks {
		s.Stats.Inc("ip_blocked", 1)
		if s.budget(BlockLogPerMin, "blk:all") {
			s.Log.Emit(event.Warning, "ip_blocked", "net", b.Net, "until", time.Unix(b.Until, 0).UTC().Format(time.RFC3339), "level", fmt.Sprint(b.Level))
		} else {
			s.Agg.Add("ip_blocked_aggregated", c.wide.String()) // beyond the budget: one summary line per wide network
		}
	}
	if out.WideAlert != "" {
		s.Stats.Inc("net_wide_alert", 1)
		if s.budget(BlockLogPerMin, "wide:all") {
			s.Log.Emit(event.Crit, "net_wide_failures", "net", out.WideAlert, "per_hour", fmt.Sprint(cfg.Net48AlertPerHour))
		} else {
			s.Agg.Add("net_wide_failures_aggregated", out.WideAlert)
		}
	}
}

func (s *Server) bindOK(c *conn, m *Message, st *dir.State, e *dir.Entry, cr *dir.Credential, key string) bool {
	s.Limiter.Success(key)
	s.countSuccess(cr.ID)
	s.mu.Lock()
	// The address itself (/32, or /64 for IPv6), not its /24: a stranger on the same wider network gets no
	// priority, so the queue says nothing to them. At most MaxNetsPerAcct remembered per account.
	ok := "e:" + e.ID
	if k := ok + "|" + c.net.String(); s.acctNets[k] != 0 {
		s.acctNets[k] = s.now().Unix()
		s.acctBy[k] = cr.ID
	} else if len(s.acctNets) < MaxAcctNets && s.acctNetN[ok] < MaxNetsPerAcct {
		s.acctNets[k] = s.now().Unix()
		s.acctBy[k] = cr.ID // dropped when this credential goes (Revalidate)
		s.acctNetN[ok]++
	}
	s.mu.Unlock()

	tlsv := "1.2"
	if c.tc.ConnectionState().Version == tls.VersionTLS13 {
		tlsv = "1.3"
	}
	s.Stats.Inc("auth_ok", 1)
	if s.budget(30, "ok:"+cr.ID) {
		s.Log.Emit(event.Info, "auth_ok", "account", e.Mail, "cred", cr.ID, "device", cr.Device, "ip", c.ip.String(), "tls", tlsv)
	} else {
		s.Agg.Add("auth_ok_aggregated", e.Mail)
	}
	// One store write per credential and network per minute at most.
	if !s.knownDue(cr.ID + "|" + c.net.String()) {
		s.checkMulti(c, st.Config, e, cr)
		return s.write(c, BindResponse(m.ID, Success, "")) == nil
	}
	// New networks per credential and day are bounded (an address-book
	// password used from ever new IPv6 /64s must not grow state or mail).
	if s.newNetAllowed(cr.ID) {
		if isNew, err := s.Quota.Known(cr.ID, c.net.String(), s.now()); err == nil && isNew {
			s.countNewNet(cr.ID)
			s.Log.Emit(event.Notice, "cred_new_ip", "account", e.Mail, "cred", cr.ID, "device", cr.Device, "ip", c.ip.String())
		}
	}
	s.checkMulti(c, st.Config, e, cr)
	return s.write(c, BindResponse(m.ID, Success, "")) == nil
}

// checkMulti detects one credential used from many networks within the
// window (SPEC 6.1, gap 11). IPv4 counts per /24, IPv6 per /64.
func (s *Server) checkMulti(c *conn, cfg *dir.Config, e *dir.Entry, cr *dir.Credential) {
	now := s.now().Unix()
	key := auth.Net48(c.ip).String()
	if c.ip.Is6() {
		key = c.net.String()
	}
	s.mu.Lock()
	list := s.multi[cr.ID]
	cut := now - int64(cfg.MultiLocWindowSec)
	out := list[:0]
	seen := false
	for _, u := range list {
		if u.ts < cut {
			continue
		}
		if u.net == key {
			u.ts = now
			seen = true
		}
		out = append(out, u)
	}
	if !seen {
		out = append(out, netUse{net: key, ts: now})
	}
	if keep := max(32, cfg.MultiLocNets+1); len(out) > keep {
		out = out[len(out)-keep:]
	}
	s.multi[cr.ID] = out
	trigger := len(out) > cfg.MultiLocNets && now-s.multiSent[cr.ID] > int64(cfg.MultiLocWindowSec)
	var nets []string
	if trigger {
		s.multiSent[cr.ID] = now
		for _, u := range out {
			nets = append(nets, u.net)
		}
		if cfg.MultiLocSuspend {
			s.suspended[cr.ID] = true
		}
	}
	s.mu.Unlock()
	if trigger {
		s.Stats.Inc("cred_multi_location", 1)
		s.Log.Emit(event.Crit, "cred_multi_location", "account", e.Mail, "cred", cr.ID, "device", cr.Device,
			"nets", strings.Join(nets, ","), "suspended", fmt.Sprint(cfg.MultiLocSuspend))
		if cfg.MultiLocSuspend {
			s.Revalidate()
			if s.OnSuspend != nil {
				s.OnSuspend(s.Suspended()) // persisted at once, so a restart cannot lift it
			}
		}
	}
}

// Suspended returns the suspended credential ids.
func (s *Server) Suspended() []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	var out []string
	for id := range s.suspended {
		out = append(out, id)
	}
	return out
}

// SetSuspended replaces the suspended set (restore or admin action).
func (s *Server) SetSuspended(ids []string) {
	s.mu.Lock()
	s.init()
	s.suspended = map[string]bool{}
	for _, id := range ids {
		s.suspended[id] = true
	}
	s.mu.Unlock()
	s.Revalidate()
}

// Revalidate closes every connection whose credential was revoked, changed,
// expired, suspended or lost its owner (SPEC 6.1, gap 5). Call it after
// every state change.
func (s *Server) Revalidate() {
	st := s.State()
	now := s.now()
	type hit struct {
		account, device string
		n               int
	}
	hits := map[string]*hit{}
	s.mu.Lock()
	s.init()
	// Networks made known by a credential that is gone or suspended are no longer known (eviction priority,
	// emergency mode).
	gone := func(id string) bool {
		c := st.Creds[id]
		return c == nil || s.suspended[id] || (c.Expires != 0 && now.Unix() >= c.Expires)
	}
	// A suspension stays while its credential is absent (an account can be inactive for a while and come back
	// with the same credential): it is dropped only after SuspendAbsentDays of absence, and the set is bounded.
	if len(st.Creds) > 0 || len(st.Entries) > 0 || st.SigninCount() > 0 {
		if s.suspAbsent == nil {
			s.suspAbsent = map[string]int64{}
		}
		for id := range s.suspended {
			if st.Creds[id] != nil {
				delete(s.suspAbsent, id)
			} else if s.suspAbsent[id] == 0 {
				s.suspAbsent[id] = now.Unix()
			} else if now.Unix()-s.suspAbsent[id] > SuspendAbsentDays*86400 {
				delete(s.suspended, id)
				delete(s.suspAbsent, id)
			}
		}
		for id := range s.suspAbsent {
			if !s.suspended[id] {
				delete(s.suspAbsent, id) // lifted meanwhile
			}
		}
		for id := range s.suspended { // hard bound: absent ones go first (any order)
			if len(s.suspended) <= MaxSuspended {
				break
			}
			if s.suspAbsent[id] != 0 {
				delete(s.suspended, id)
				delete(s.suspAbsent, id)
			}
		}
	}
	for n, id := range s.knownBy {
		if gone(id) {
			delete(s.knownBy, n)
			delete(s.knownNets, n)
		}
	}
	for k, id := range s.acctBy {
		if gone(id) {
			delete(s.acctBy, k)
			if _, ok := s.acctNets[k]; ok {
				delete(s.acctNets, k)
				if i := strings.LastIndexByte(k, '|'); i > 0 {
					if s.acctNetN[k[:i]]--; s.acctNetN[k[:i]] <= 0 {
						delete(s.acctNetN, k[:i])
					}
				}
			}
		}
	}
	for id, m := range s.byCred {
		for c := range m {
			if st.CredValid(id, c.credRev, c.owner, c.credHash, now) && !s.suspended[id] {
				continue
			}
			h := hits[id]
			if h == nil {
				h = &hit{account: c.account, device: c.device}
				hits[id] = h
			}
			h.n++
			c.cancel()
			c.nc.Close()
		}
	}
	s.mu.Unlock()
	for id, h := range hits {
		s.Stats.Inc("conn_revoked", int64(h.n))
		s.Log.Emit(event.Notice, "conn_revoked", "account", h.account, "cred", id, "device", h.device, "conns", fmt.Sprint(h.n))
	}
}

// ---- search ----

func (s *Server) search(c *conn, m *Message) bool {
	start := s.now()
	req := m.Search
	st := s.State()
	cfg := st.Config
	pagedSize := int64(0)
	hasPaged := false
	for _, ctl := range m.Controls {
		if ctl.OID == OIDPagedResults {
			hasPaged = true
			if p, err := ber.Parse(ctl.Value, ber.Limits{MaxDepth: 2, MaxElements: 4}); err == nil && len(p.Children) == 2 {
				if v, err := ber.Int(p.Children[0]); err == nil && v > 0 {
					pagedSize = v
				}
				if len(p.Children[1].Value) > 0 {
					// A cookie means "next page"; there are no further pages.
					return s.write(c, SearchDone(m.ID, Success, "", PagedControl())) == nil
				}
			}
		}
	}
	done := func(code int, diag string) bool {
		if hasPaged {
			return s.write(c, SearchDone(m.ID, code, diag, PagedControl())) == nil
		}
		return s.write(c, SearchDone(m.ID, code, diag)) == nil
	}

	tgt, ok := st.Resolve(req.Base)
	if ok && tgt.RootDSE {
		if req.Scope != 0 {
			if !c.bound {
				return done(InsufficientAccessRights, "bind required")
			}
			return done(NoSuchObject, "")
		}
		return s.rootDSE(c, m, cfg, st) && done(Success, "")
	}
	if !c.bound {
		s.Stats.Inc("search_unauth", 1)
		return done(InsufficientAccessRights, "bind required")
	}
	if !st.CredValid(c.credID, c.credRev, c.owner, c.credHash, s.now()) || s.isSuspended(c.credID) {
		s.Revalidate()
		return false
	}
	owner := st.Owner(c.owner) // the signed-in account itself (also a sign-in only one): only its domain is used
	if owner == nil {
		s.Revalidate()
		return false
	}
	visible := cfg.Visible(owner.Domain)
	// Unknown bases and bases of another tenant get the same answer, before
	// any other check whose result could differ between them.
	if !ok || !tgt.VisibleTo(visible) {
		return done(NoSuchObject, "")
	}
	if !s.throttle(c, cfg) {
		s.reject(c, "rate", req)
		return done(AdminLimitExceeded, "too many searches")
	}
	f, err := filter.Parse(req.Filter, filter.DefaultLimits, cfg.Published)
	if err != nil {
		if r := filter.Reason(err); r == filter.ReasonMalformed || r == filter.ReasonUnsupported {
			// operators and attribute names only (never values), so an unexpected client filter can be diagnosed
			s.rejectShape(c, r, filter.Shape(req.Filter))
		} else {
			s.reject(c, r, req)
		}
		return done(UnwillingToPerform, "filter not allowed")
	}

	// A base-scope search on the base DN or an OU: a read of the container
	// (objectClass and other non-restrictive filters) answers the container
	// itself. A person search (a restrictive filter) is answered from the
	// subtree, with every rule of a normal search: Thunderbird's Account Hub
	// (153) stores LDAP address books without a scope, so its searches come
	// as base scope on the base DN and would otherwise find nobody.
	check := ""
	if tgt.Entry == nil {
		check = filter.Check(f, cfg.MinLen())
	}
	// While downloads are allowed, a search with the shape of Thunderbird's replication (Offline > Download Now:
	// one objectClass term, no attribute list, no size limit; download.go) on the base DN or an OU is a download of
	// everything this person may see (its own limits, not the per-search cap or the daily entry quota). Any other
	// "list all" filter ((cn=**), (&), (mail=*), ...) gets the answer it had before downloads existed.
	if cfg.AllowDownload && tgt.Container && check == filter.ReasonListAll && replicationSearch(f, req) {
		return s.download(c, m, st, tgt, f, visible, done, start)
	}
	if tgt.Container && req.Scope == 0 && check != "" {
		return s.containerEntry(c, m, tgt) && done(Success, "")
	}

	limit := int64(cfg.MaxResults)
	if req.SizeLimit > 0 && req.SizeLimit < limit {
		limit = req.SizeLimit
	}
	if pagedSize > 0 && pagedSize < limit {
		limit = pagedSize
	}
	if tgt.Entry == nil {
		if r := check; r != "" {
			s.reject(c, r, req)
			if r == filter.ReasonTooShort {
				// Clients search while the user types; a short prefix gets an
				// empty answer, not an error dialog.
				return done(Success, "")
			}
			return done(UnwillingToPerform, "filter not allowed")
		}
	}
	day := s.now().Unix() / 86400
	accKey, ipKey, wideKey := "a:"+c.owner, "n:"+c.net.String(), "w:"+c.wide.String()
	// Reserve the quota before searching, so parallel connections cannot
	// all read the same "used" value and overshoot it; unused entries are
	// handed back afterwards. The /24 or /48 gets four times the IP quota.
	ta, errA := s.Quota.AddQuota(day, accKey, limit)
	ti, errI := s.Quota.AddQuota(day, ipKey, limit)
	tw, errW := s.Quota.AddQuota(day, wideKey, limit)
	if errA != nil || errI != nil || errW != nil {
		if errA == nil {
			_, _ = s.Quota.AddQuota(day, accKey, -limit)
		}
		if errI == nil {
			_, _ = s.Quota.AddQuota(day, ipKey, -limit)
		}
		if errW == nil {
			_, _ = s.Quota.AddQuota(day, wideKey, -limit)
		}
		return done(Unavailable, "")
	}
	remain := min(int64(cfg.DailyQuotaAccount)-(ta-limit), int64(cfg.DailyQuotaIP)-(ti-limit), 4*int64(cfg.DailyQuotaIP)-(tw-limit))
	if remain <= 0 {
		_, _ = s.Quota.AddQuota(day, accKey, -limit)
		_, _ = s.Quota.AddQuota(day, ipKey, -limit)
		_, _ = s.Quota.AddQuota(day, wideKey, -limit)
		s.Stats.Inc("quota_exceeded", 1)
		if s.budget(EventsPerCredMin, "q:"+c.credID) {
			s.Log.Emit(event.Warning, "quota_exceeded", "account", c.account, "ip", c.ip.String())
		} else {
			s.Agg.Add("quota_exceeded_aggregated", c.account)
		}
		return done(AdminLimitExceeded, "daily limit reached")
	}
	reserved := limit
	if remain < limit {
		limit = remain
	}
	usedA, usedI := ta-reserved, ti-reserved
	var sent int64
	defer func() {
		if back := reserved - sent; back > 0 {
			_, _ = s.Quota.AddQuota(day, accKey, -back)
			_, _ = s.Quota.AddQuota(day, ipKey, -back)
			_, _ = s.Quota.AddQuota(day, wideKey, -back)
		}
	}()
	// Searches scan in memory: a global cap keeps them from taking every
	// CPU, whatever the number of connections.
	tm := time.NewTimer(SearchWait)
	select {
	case s.searchSem <- struct{}{}:
		tm.Stop()
	case <-tm.C:
		s.Stats.Inc("search_busy", 1)
		return done(Busy, "server busy")
	case <-c.ctx.Done():
		tm.Stop()
		return false
	}
	released := false
	release := func() {
		if !released {
			released = true
			<-s.searchSem
		}
	}
	defer release()

	var hits []*dir.Entry
	more := false
	// (Sign-in only accounts are never in st.Entries nor a Resolve target; the
	// SigninOnly checks only make sure a later change cannot send one out.)
	if tgt.Entry != nil {
		if visible[tgt.Entry.Domain] && !tgt.Entry.SigninOnly() && filter.Match(f, tgt.Entry) {
			hits = append(hits, tgt.Entry)
		}
	} else {
		fp := dir.FoldPath(tgt.Path) // folded once, not per entry
		for _, e := range st.Entries {
			if !visible[e.Domain] || e.SigninOnly() || !dir.InFoldedPath(e, fp) {
				continue
			}
			if filter.Match(f, e) {
				if int64(len(hits)) >= limit {
					more = true
					break
				}
				hits = append(hits, e)
			}
		}
	}
	release() // writing to a slow client does not hold a search slot
	plan := planAttrs(req.Attrs, cfg)
	for _, e := range hits {
		if err := s.write(c, SearchEntry(m.ID, e.DN(), plan.of(e), req.TypesOnly)); err != nil {
			sent = int64(len(hits)) // entries may have left; count them
			return false
		}
	}
	n := int64(len(hits))
	sent = n
	s.quotaWarn(c, usedA, usedA+n, int64(cfg.DailyQuotaAccount), "account")
	s.quotaWarn(c, usedI, usedI+n, int64(cfg.DailyQuotaIP), "ip")
	el := s.now().Sub(start)
	s.Stats.Inc("search", 1)
	s.Stats.Inc("search_entries", n)
	s.Stats.Latency(el)
	if s.budget(EventsPerCredMin, "s:"+c.credID) {
		s.Log.Emit(event.Info, "search", "account", c.account, "ip", c.ip.String(), "filter", filter.Summary(f),
			"count", fmt.Sprint(n), "ms", fmt.Sprint(el.Milliseconds()))
	} else {
		s.Agg.Add("search_aggregated", c.account)
	}
	if more {
		return done(SizeLimitExceeded, "")
	}
	return done(Success, "")
}

func (s *Server) quotaWarn(c *conn, before, after, max int64, kind string) {
	th := max * 8 / 10
	if before < th && after >= th {
		s.Stats.Inc("quota_80", 1)
		s.Log.Emit(event.Warning, "quota_80", "kind", kind, "account", c.account, "ip", c.ip.String())
	}
	if before < max && after >= max {
		s.Stats.Inc("quota_reached", 1)
		s.Log.Emit(event.Warning, "quota_reached", "kind", kind, "account", c.account, "ip", c.ip.String())
	}
}

func (s *Server) reject(c *conn, reason string, req *SearchRequest) {
	s.Stats.Inc("search_rejected", 1)
	s.Stats.Inc("search_rejected_"+reason, 1)
	if s.budget(FailLogPerMin, "r:"+c.credID) && s.budget(FailLogAllPerMin, "r:all") {
		s.Log.Emit(event.Notice, "search_rejected", "account", c.account, "ip", c.ip.String(), "reason", reason)
	} else {
		s.Agg.Add("search_rejected_aggregated", c.account)
	}
}

// rejectShape is reject with the filter's shape (filter.Shape: no values) in the event.
func (s *Server) rejectShape(c *conn, reason, shape string) {
	s.Stats.Inc("search_rejected", 1)
	s.Stats.Inc("search_rejected_"+reason, 1)
	if s.budget(FailLogPerMin, "r:"+c.credID) && s.budget(FailLogAllPerMin, "r:all") {
		s.Log.Emit(event.Notice, "search_rejected", "account", c.account, "ip", c.ip.String(), "reason", reason, "filter", shape)
	} else {
		s.Agg.Add("search_rejected_aggregated", c.account)
	}
}

// throttle allows MaxSearchPerSec searches in any one-second window per
// credential, across all its connections.
func (s *Server) throttle(c *conn, cfg *dir.Config) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.now()
	ts := s.credRate[c.credID]
	keep := ts[:0]
	for _, t := range ts {
		if now.Sub(t) < time.Second {
			keep = append(keep, t)
		}
	}
	if len(keep) >= cfg.MaxSearchPerSec {
		s.credRate[c.credID] = keep
		return false
	}
	s.credRate[c.credID] = append(keep, now)
	return true
}

// attrNames maps canonical fields to the LDAP names returned for "*".
var attrNames = map[string][]string{
	"department": {"department", "ou"},
	"company":    {"company", "o"},
}

func (s *Server) attrs(e *dir.Entry, req []string, cfg *dir.Config) []Attribute {
	return planAttrs(req, cfg).of(e)
}

// attrPlan is the attribute selection of one search request: worked out once per request (a download applies it
// to every entry), never per entry.
type attrPlan struct {
	oc bool
	ws []attrWant
}

type attrWant struct{ name, field string }

func planAttrs(req []string, cfg *dir.Config) attrPlan {
	all := len(req) == 0
	var wantOC bool
	type want = attrWant
	var ws []want
	seen := map[string]bool{}
	for _, r := range req {
		switch r {
		case "*":
			all = true
			continue
		case "+", "1.1":
			continue
		}
		base := r
		if i := strings.IndexByte(base, ';'); i >= 0 {
			base = base[:i]
		}
		f := filter.Canonical(base)
		if f == filter.ObjectClass {
			wantOC = true
			continue
		}
		if f == "" || !cfg.Published(f) || seen["field:"+f] {
			continue
		}
		seen["field:"+f] = true // one name per field: aliases do not repeat values
		seen[strings.ToLower(base)] = true
		ws = append(ws, want{name: base, field: f})
	}
	if all {
		wantOC = true
		for _, f := range cfg.Fields {
			if seen["field:"+f] {
				continue
			}
			names := attrNames[f]
			if names == nil {
				names = []string{f}
			}
			for _, n := range names {
				if !seen[strings.ToLower(n)] {
					seen[strings.ToLower(n)] = true
					ws = append(ws, want{name: n, field: f})
				}
			}
		}
	}
	return attrPlan{oc: wantOC, ws: ws}
}

// of returns the attributes of e under the plan.
func (p attrPlan) of(e *dir.Entry) []Attribute {
	out := make([]Attribute, 0, len(p.ws)+1)
	if p.oc {
		out = append(out, Attribute{Name: "objectClass", Values: e.ObjectClasses()})
	}
	for _, w := range p.ws {
		v := e.Values(w.field)
		if len(v) == 0 {
			continue
		}
		out = append(out, Attribute{Name: w.name, Values: v})
	}
	return out
}

func (s *Server) rootDSE(c *conn, m *Message, cfg *dir.Config, st *dir.State) bool {
	attrs := []Attribute{
		{Name: "objectClass", Values: []string{"top"}},
		{Name: "supportedLDAPVersion", Values: []string{"3"}},
	}
	if cfg.ExposeNamingContexts {
		attrs = append(attrs, Attribute{Name: "namingContexts", Values: []string{st.Base.String()}})
	}
	return s.write(c, SearchEntry(m.ID, "", attrs, m.Search.TypesOnly)) == nil
}

func (s *Server) containerEntry(c *conn, m *Message, t dir.Target) bool {
	attrs := []Attribute{{Name: "objectClass", Values: []string{"top", "organizationalUnit"}}}
	if len(t.Path) > 0 {
		attrs = append(attrs, Attribute{Name: "ou", Values: []string{t.Path[len(t.Path)-1]}})
	}
	return s.write(c, SearchEntry(m.ID, t.DN, attrs, m.Search.TypesOnly)) == nil
}

// FlushAggregates emits the aggregated noisy events.
func (s *Server) FlushAggregates() { s.Agg.Flush(s.Log, "source") }

// Sweep prunes per-credential and per-network bookkeeping (every minute).
func (s *Server) Sweep() {
	s.mu.Lock()
	defer s.mu.Unlock()
	now := s.now()
	for k, ts := range s.acctNets {
		if now.Unix()-ts >= AcctNetDays*86400 {
			delete(s.acctNets, k)
			delete(s.acctBy, k)
			if i := strings.LastIndexByte(k, '|'); i > 0 {
				a := k[:i]
				if s.acctNetN[a]--; s.acctNetN[a] <= 0 {
					delete(s.acctNetN, a)
				}
			}
		}
	}
	for k, u := range s.prioUse {
		if u[0] != now.Unix()/60 {
			delete(s.prioUse, k)
		}
	}
	for k, ts := range s.credRate {
		if len(ts) == 0 || now.Sub(ts[len(ts)-1]) > time.Minute {
			delete(s.credRate, k)
		}
	}
	s.pruneDownloadsLocked(now)
	minute := now.Unix() / 60
	for k, v := range s.failLog {
		if v[0] != minute {
			delete(s.failLog, k)
		}
	}
	cut := now.Unix() - 86400
	for k, list := range s.multi {
		if len(list) == 0 || list[len(list)-1].ts < cut {
			delete(s.multi, k)
		}
	}
	for k, t := range s.multiSent {
		if t < cut {
			delete(s.multiSent, k)
		}
	}
	kcut := now.AddDate(0, 0, -KnownNetKeepDays).Unix()
	for k, t := range s.knownNets {
		if t < kcut {
			delete(s.knownNets, k)
			delete(s.knownBy, k)
		}
	}
}

// SweepBlocks logs expired IP blocks.
func (s *Server) SweepBlocks() {
	for _, n := range s.Limiter.Expired() {
		if s.budget(BlockLogPerMin, "unblk:all") { // like the block lines: the rest only counted
			s.Log.Emit(event.Notice, "ip_unblocked", "net", n)
		} else {
			s.Stats.Inc("ip_unblocked_unlogged", 1)
		}
	}
}

// LogBudget reports whether one more line under key fits this minute's limit (for other packages' noisy lines).
func (s *Server) LogBudget(limit int, key string) bool { return s.budget(limit, key) }

// FailFloorForTest and HashWaitForTest expose the timing parameters to tests.
func (s *Server) FailFloorForTest() time.Duration { return s.failFloor() }

// HashWaitForTest returns the current pool wait.
func (s *Server) HashWaitForTest() time.Duration { return s.hashWait() }

// shortKey keeps the kind prefix and replaces the name with a hash: every
// table keyed by names stays small (names may be 320 characters).
func shortKey(k string) string {
	i := strings.IndexByte(k, ':')
	if i < 0 || len(k) <= 40 {
		return k
	}
	h := sha256.Sum256([]byte(k))
	return k[:i+1] + "#" + hex.EncodeToString(h[:12])
}
