// Package auth verifies address-book passwords and holds the throttling
// state: per-network failure counting and blocking (IPv4 /32, IPv6 /64),
// per-account delay (never a lockout) and a cap on concurrent hashing.
package auth

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"net/netip"
	"sync"
	"time"

	"golang.org/x/crypto/argon2"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
)

// Verify checks a password against one credential.
func Verify(c *dir.Credential, pw []byte) bool {
	var got []byte
	switch c.Algo {
	case "sha256":
		h := sha256.New()
		h.Write(c.SaltBytes)
		h.Write(pw)
		got = h.Sum(nil)
	case "argon2id":
		got = argon2.IDKey(pw, c.SaltBytes, c.T, c.M, c.P, 32)
	default:
		return false
	}
	return subtle.ConstantTimeCompare(got, c.HashBytes) == 1
}

// The dummy uses the only parameters a credential may have (see
// dir.validateCreds), so each dummy call costs what a real one does.
var dummyCred = &dir.Credential{Algo: "argon2id", SaltBytes: make([]byte, dir.ArgonSalt), HashBytes: make([]byte, 32), M: dir.ArgonM,
	T: dir.ArgonT, P: dir.ArgonP}

// Dummies performs n throw-away hashes. Every failing sign-in makes exactly
// dir.MaxCredsPerOwner Argon2 calls with the same parameters: one per
// self-set credential of the account, dummies for the rest (and all of them
// for an unknown name), so the work never depends on the account.
func Dummies(pw []byte, n int) {
	for ; n > 0; n-- {
		Dummy(pw)
	}
}

// Dummy performs one throw-away hash so that a bind for an unknown account
// costs about as much as a real one.
func Dummy(pw []byte) { _ = Verify(dummyCred, pw) }

// Net returns the throttling key of an address: the address itself for
// IPv4, the /64 for IPv6 (SPEC 6.1).
func Net(a netip.Addr) netip.Prefix {
	a = a.Unmap()
	if a.Is4() {
		return netip.PrefixFrom(a, 32)
	}
	p, _ := a.Prefix(64)
	return p
}

// Net48 returns the /48 of an IPv6 address, or the /24 of an IPv4 address,
// for the wider-scale failure alert.
func Net48(a netip.Addr) netip.Prefix {
	a = a.Unmap()
	if a.Is4() {
		p, _ := a.Prefix(24)
		return p
	}
	p, _ := a.Prefix(48)
	return p
}

// Block describes one blocked network.
type Block struct {
	Net   string `json:"net"`
	Until int64  `json:"until"`
	Level int    `json:"level"` // how many times blocked within the memory window
}

type netState struct {
	fails     []int64 // unix seconds of recent failures
	until     int64
	level     int
	lastBlock int64
	lastFail  int64
	alerted   int64                  // last wide-scale alert
	narrows   map[netip.Prefix]int64 // wide prefixes: narrow prefixes seen failing, last time
}

// MinNarrows is how many different /32 or /64 networks must fail before a
// whole /24 or /48 is blocked, so one address cannot get its neighbours
// (a NAT, an office, a cloud range) blocked.
const MinNarrows = 3

type acctState struct {
	fails []int64
}

// Caps on tracked keys, so a flood of addresses or names cannot exhaust memory.
const (
	maxNets     = 200000
	maxAccounts = 100000
)

// Limiter tracks failures per network (at two levels: /32 and /24 for IPv4,
// /64 and /48 for IPv6) and per account.
type Limiter struct {
	mu       sync.Mutex
	nets     map[netip.Prefix]*netState
	accounts map[string]*acctState
	lanes    map[string]time.Time // Gate queues: earliest next attempt per (account, network)
	now      func() time.Time
}

// NewLimiter returns an empty limiter.
func NewLimiter() *Limiter {
	return &Limiter{nets: map[netip.Prefix]*netState{}, accounts: map[string]*acctState{}, lanes: map[string]time.Time{}, now: time.Now}
}

// Policy is the part of the config the limiter needs.
type Policy struct {
	FailLimit     int
	FailWindow    time.Duration
	BlockFor      time.Duration
	BlockMax      time.Duration
	AccountMaxDly time.Duration
	WideFactor    int // the wide prefix blocks at FailLimit*WideFactor failures (default 5)
	WideAlertHour int // failures per hour in one wide prefix that raise an alert
}

// Blocked reports whether a, its narrow or its wide prefix, is blocked now.
func (l *Limiter) Blocked(a netip.Addr) (bool, time.Time) {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now().Unix()
	for _, n := range []netip.Prefix{Net(a), Net48(a)} {
		if s := l.nets[n]; s != nil && s.until > now {
			return true, time.Unix(s.until, 0)
		}
	}
	return false, time.Time{}
}

func prune(ts []int64, since int64) []int64 {
	i := 0
	for i < len(ts) && ts[i] < since {
		i++
	}
	return ts[i:]
}

// Outcome reports what one failure caused.
type Outcome struct {
	Blocks    []Block // newly blocked prefixes
	WideAlert string  // wide prefix whose hourly failures crossed the alert threshold
}

func (l *Limiter) evictNets(now int64) {
	if len(l.nets) < maxNets {
		return
	}
	for n, s := range l.nets {
		if s.until <= now && now-s.lastFail > 600 {
			delete(l.nets, n)
		}
	}
	if len(l.nets) >= maxNets { // still full: drop unblocked entries
		for n, s := range l.nets {
			if s.until <= now {
				delete(l.nets, n)
			}
			if len(l.nets) < maxNets*3/4 {
				break
			}
		}
	}
}

func (l *Limiter) failNet(n netip.Prefix, limit int, now time.Time, p Policy, keep int, narrow netip.Prefix) (*netState, *Block) {
	s := l.nets[n]
	if s == nil {
		l.evictNets(now.Unix())
		s = &netState{}
		l.nets[n] = s
	}
	s.lastFail = now.Unix()
	s.fails = append(prune(s.fails, now.Add(-time.Hour).Unix()), now.Unix())
	if len(s.fails) > keep {
		s.fails = s.fails[len(s.fails)-keep:]
	}
	recent := len(prune(s.fails, now.Add(-p.FailWindow).Unix()))
	if narrow.IsValid() {
		if s.narrows == nil {
			s.narrows = map[netip.Prefix]int64{}
		}
		cut := now.Add(-p.FailWindow).Unix()
		for k, t := range s.narrows {
			if t < cut {
				delete(s.narrows, k)
			}
		}
		if len(s.narrows) < 64 {
			s.narrows[narrow] = now.Unix()
		}
		if len(s.narrows) < MinNarrows {
			recent = 0 // not enough different sources to block the whole range
		}
	}
	if recent >= limit && s.until <= now.Unix() {
		// Repeat offenders within a day get double the previous block.
		if now.Unix()-s.lastBlock > 86400 {
			s.level = 0
		}
		d := p.BlockFor << s.level
		if d > p.BlockMax || d <= 0 {
			d = p.BlockMax
		}
		s.level++
		s.until = now.Add(d).Unix()
		s.lastBlock = now.Unix()
		s.fails = nil
		return s, &Block{Net: n.String(), Until: s.until, Level: s.level}
	}
	return s, nil
}

// Fail records a failed bind from a. account is the canonical account key
// ("" for failures that say nothing about an account).
func (l *Limiter) Fail(a netip.Addr, account string, p Policy) Outcome {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now()
	if p.WideFactor <= 0 {
		p.WideFactor = 5
	}
	var out Outcome
	if _, b := l.failNet(Net(a), p.FailLimit, now, p, 4*p.FailLimit, netip.Prefix{}); b != nil {
		out.Blocks = append(out.Blocks, *b)
	}
	wide := Net48(a)
	ws, b := l.failNet(wide, p.FailLimit*p.WideFactor, now, p, max(4*p.FailLimit*p.WideFactor, p.WideAlertHour+1), Net(a))
	if b != nil {
		out.Blocks = append(out.Blocks, *b)
	}
	if p.WideAlertHour > 0 && len(prune(ws.fails, now.Add(-time.Hour).Unix())) >= p.WideAlertHour && now.Unix()-ws.alerted > 3600 {
		ws.alerted = now.Unix()
		out.WideAlert = wide.String()
	}
	if account != "" {
		as := l.accounts[account]
		if as == nil {
			if len(l.accounts) >= maxAccounts {
				cut := now.Add(-10 * time.Minute).Unix()
				for k, v := range l.accounts {
					if len(v.fails) == 0 || v.fails[len(v.fails)-1] < cut {
						delete(l.accounts, k)
					}
				}
				if len(l.accounts) >= maxAccounts {
					return out // still full: do not track this one
				}
			}
			as = &acctState{}
			l.accounts[account] = as
		}
		as.fails = append(prune(as.fails, now.Add(-time.Hour).Unix()), now.Unix())
		if len(as.fails) > 64 {
			as.fails = as.fails[len(as.fails)-64:]
		}
	}
	return out
}

// Success changes nothing a stranger can measure: the account's failures
// (and so its delay) age out on their own, also after a successful sign-in.
// Clearing them would show anyone who had built up a delay on a name that the
// name is a real account and in use (round 13). A network's failure history
// is never cleared either.
func (l *Limiter) Success(account string) {}

// AccountDelay returns the extra delay for an account with recent failures:
// none for the first three, then 0.5 s doubling, capped (SPEC 6.1).
func (l *Limiter) AccountDelay(account string, p Policy) time.Duration {
	l.mu.Lock()
	defer l.mu.Unlock()
	as := l.accounts[account]
	if as == nil {
		return 0
	}
	return delayFor(len(prune(as.fails, l.now().Add(-time.Hour).Unix())), p)
}

func delayFor(n int, p Policy) time.Duration {
	if n < 3 {
		return 0
	}
	d := 500 * time.Millisecond << uint(min(n-3, 8))
	if d > p.AccountMaxDly {
		d = p.AccountMaxDly
	}
	return d
}

// Gate reserves the next attempt slot of an account, shared by every
// connection: attempts on one account are spaced by its current delay, so
// parallel connections do not multiply the guessing rate. It returns how
// long the caller must wait before hashing; ok is false when the queue is
// longer than maxWait (the attempt is refused without hashing).
//
// The delay comes from the account's failures (account key); the queue is
// kept per lane (account key plus the caller's network), so attempts from an
// attacker's network never queue ahead of the owner's.
func (l *Limiter) Gate(account, lane string, p Policy, maxWait time.Duration) (wait time.Duration, ok bool) {
	if account == "" {
		return 0, true
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	as := l.accounts[account]
	if as == nil {
		return 0, true
	}
	now := l.now()
	d := delayFor(len(prune(as.fails, now.Add(-time.Hour).Unix())), p)
	if d == 0 {
		return 0, true
	}
	start := l.lanes[lane]
	if start.Before(now) {
		start = now
	}
	wait = start.Sub(now)
	if wait > maxWait {
		return 0, false
	}
	if _, exists := l.lanes[lane]; !exists && len(l.lanes) >= maxAccounts {
		return max(wait, d), true // table full: no queue kept, but the account delay still applies
	}
	l.lanes[lane] = start.Add(d)
	return wait, true
}

// Unblock removes a block (admin action via push).
func (l *Limiter) Unblock(n netip.Prefix) bool {
	l.mu.Lock()
	defer l.mu.Unlock()
	s := l.nets[n]
	if s == nil || s.until == 0 {
		return false
	}
	s.until = 0
	s.fails = nil
	return true
}

// Blocks lists active blocks.
func (l *Limiter) Blocks() []Block {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now().Unix()
	var out []Block
	for n, s := range l.nets {
		if s.until > now {
			out = append(out, Block{Net: n.String(), Until: s.until, Level: s.level})
		}
	}
	return out
}

// Restore loads persisted blocks.
func (l *Limiter) Restore(bs []Block) {
	l.mu.Lock()
	defer l.mu.Unlock()
	for _, b := range bs {
		p, err := netip.ParsePrefix(b.Net)
		if err != nil {
			continue
		}
		l.nets[p] = &netState{until: b.Until, level: b.Level, lastBlock: b.Until}
	}
}

// Expired returns and forgets blocks that ended, plus idle state, so the
// caller can log unblock events.
func (l *Limiter) Expired() []string {
	l.mu.Lock()
	defer l.mu.Unlock()
	now := l.now().Unix()
	var out []string
	for n, s := range l.nets {
		if s.until != 0 && s.until <= now {
			out = append(out, n.String())
			s.until = 0
		}
		if s.until == 0 && now-s.lastFail > 3600 && now-s.lastBlock > 86400 {
			delete(l.nets, n)
		}
	}
	for a, as := range l.accounts {
		if len(prune(as.fails, now-3600)) == 0 {
			delete(l.accounts, a)
		}
	}
	for k, t := range l.lanes {
		if t.Unix() < now {
			delete(l.lanes, k)
		}
	}
	return out
}

// ErrBusy means the hashing queue was full for too long.
var ErrBusy = errors.New("auth: busy")

// Pool caps concurrent password hashing (SPEC 6.1) and hands out its slots
// fairly in two levels: round robin over accounts, and within an account
// round robin over source networks. One account (for example a holder of a
// valid password rebinding from many addresses) gets at most its turn, never
// the whole pool; and strangers guessing an account from other networks queue
// in their own lanes, not ahead of the owner's.
type Pool struct {
	mu    sync.Mutex
	slots int
	busy  int
	cls   [2]*poolClass // 0: networks that signed in to that account before, 1: everyone else
	run   int           // grants to the first class in a row
}

// poolClass is one fair queue: accounts in round-robin order, then the
// networks (lanes) of each account.
type poolClass struct {
	order []string // accounts with waiters, in round-robin order
	next  int
	accts map[string]*poolAcct
}

type poolAcct struct {
	lanes []string
	next  int
	q     map[string][]*waiter
}

type waiter struct {
	ch      chan struct{}
	granted bool
}

// PrioRun is how many grants in a row the known-network class gets while (one: the classes take turns)
// others wait (then one for the others), so neither can starve the other.
const PrioRun = 1

// NewPool returns a pool with n slots.
func NewPool(n int) *Pool {
	if n < 1 {
		n = 1
	}
	return &Pool{slots: n, cls: [2]*poolClass{{accts: map[string]*poolAcct{}}, {accts: map[string]*poolAcct{}}}}
}

// dispatch grants free slots to waiters, fairly. Called with mu held.
func (p *Pool) dispatch() {
	for p.busy < p.slots && (len(p.cls[0].order) > 0 || len(p.cls[1].order) > 0) {
		c := p.cls[1]
		if len(p.cls[0].order) > 0 && (len(p.cls[1].order) == 0 || p.run < PrioRun) {
			c = p.cls[0]
			p.run++
		} else {
			p.run = 0
		}
		w := c.take()
		w.granted = true
		p.busy++
		close(w.ch)
	}
}

// take removes the next waiter of the class (it has at least one).
func (c *poolClass) take() *waiter {
	if c.next >= len(c.order) {
		c.next = 0
	}
	name := c.order[c.next]
	a := c.accts[name]
	if a.next >= len(a.lanes) {
		a.next = 0
	}
	lane := a.lanes[a.next]
	w := a.q[lane][0]
	a.q[lane] = a.q[lane][1:]
	if len(a.q[lane]) == 0 {
		delete(a.q, lane)
		a.lanes = append(a.lanes[:a.next], a.lanes[a.next+1:]...)
	} else {
		a.next++
	}
	if len(a.lanes) == 0 {
		delete(c.accts, name)
		c.order = append(c.order[:c.next], c.order[c.next+1:]...)
	} else {
		c.next++
	}
	return w
}

func (c *poolClass) remove(account, lane string, w *waiter) {
	a := c.accts[account]
	if a == nil {
		return
	}
	q := a.q[lane]
	for i, x := range q {
		if x == w {
			a.q[lane] = append(q[:i], q[i+1:]...)
			break
		}
	}
	if len(a.q[lane]) == 0 {
		delete(a.q, lane)
		for i, l := range a.lanes {
			if l == lane {
				a.lanes = append(a.lanes[:i], a.lanes[i+1:]...)
				if a.next > i {
					a.next--
				}
				break
			}
		}
	}
	if len(a.lanes) == 0 {
		delete(c.accts, account)
		for i, n := range c.order {
			if n == account {
				c.order = append(c.order[:i], c.order[i+1:]...)
				if c.next > i {
					c.next--
				}
				break
			}
		}
	}
}

// Do runs f in a slot, waiting at most wait for one. account and lane decide
// the fair order (lane: the source network).
func (p *Pool) Do(ctx context.Context, wait time.Duration, account, lane string, f func()) error {
	return p.DoPrio(ctx, wait, account, lane, false, f)
}

// DoPrio is Do with a class: known is true for a network that signed in to
// this account before. Those go first (PrioRun grants in a row), so a flood
// of other names cannot keep returning users out; an attacker without the
// password has no such network for any account, real or not.
func (p *Pool) DoPrio(ctx context.Context, wait time.Duration, account, lane string, known bool, f func()) error {
	c := p.cls[1]
	if known {
		c = p.cls[0]
	}
	w := &waiter{ch: make(chan struct{})}
	p.mu.Lock()
	a := c.accts[account]
	if a == nil {
		a = &poolAcct{q: map[string][]*waiter{}}
		c.accts[account] = a
		c.order = append(c.order, account)
	}
	if _, ok := a.q[lane]; !ok {
		a.lanes = append(a.lanes, lane)
	}
	a.q[lane] = append(a.q[lane], w)
	p.dispatch()
	p.mu.Unlock()

	t := time.NewTimer(wait)
	defer t.Stop()
	select {
	case <-w.ch:
	case <-t.C:
	case <-ctx.Done():
	}
	p.mu.Lock()
	if !w.granted {
		c.remove(account, lane, w)
		p.mu.Unlock()
		if ctx.Err() != nil {
			return ctx.Err()
		}
		return ErrBusy
	}
	p.mu.Unlock()
	defer func() {
		p.mu.Lock()
		p.busy--
		p.dispatch()
		p.mu.Unlock()
	}()
	if ctx.Err() != nil {
		return ctx.Err() // the connection went away while queued: the slot is given back unused
	}
	f()
	return nil
}
