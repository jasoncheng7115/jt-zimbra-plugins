// Package dir holds the published directory in memory: entries, the OU
// tree, credentials and the pushed policy. A State is immutable; pushes
// build a new State and swap it in atomically.
package dir

import (
	"bytes"
	"encoding/base64"
	"errors"
	"fmt"
	"net/mail"
	"regexp"
	"sort"
	"strings"
	"time"
	"unicode/utf8"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/filter"
)

// Limits on pushed data (SPEC 3.3: check size, counts and field lengths).
const (
	MaxEntries        = 100000 // measured to fit (old and new state, body, hashing) in the service's memory
	MaxValuesPerAttr  = 8
	MaxValueRunes     = 256
	MaxPathDepth      = 16
	MaxPathBytes      = 1024  // all OU names of one entry's path together (memory: OU keys and DNs grow with it)
	MaxValuesPerEntry = 32    // all attribute values of one entry together
	MaxOUs            = 50000 // distinct OUs in one snapshot
	MaxCredsPerOwner  = 3

	// The only Argon2id parameters accepted for self-set passwords (Zimbra's
	// Creds.ARGON_*): m in KiB, t passes, p lanes, salt bytes.
	ArgonM         = 64 * 1024
	ArgonT         = 3
	ArgonP         = 1
	ArgonSalt      = 16
	MaxDeviceRunes = 40
)

// Entry is one published person or group.
type Entry struct {
	ID     string              `json:"id"`
	Type   string              `json:"type"` // "person" or "group"
	Domain string              `json:"domain"`
	UID    string              `json:"uid,omitempty"`
	Mail   string              `json:"mail"`
	Attrs  map[string][]string `json:"attrs"`
	Path   []string            `json:"path,omitempty"` // OU path, top level first

	ou     *ouInfo // the entry's OU (nil: directly under the base)
	base   DN
	folded map[string][]string
	fpath  []string // Path folded (the same strings when folding changes nothing)

	signinOnly bool // a SigninEntry: can sign in, is never in Entries, byID or an OU
}

// SigninEntry is an account that may sign in with its address-book
// passwords but is never published (an account hidden in the GAL, PROTOCOL
// 3.2.1): only what binding and credential ownership need. It never gets
// attributes, an OU, a uid (no bare-name login: it would make other people's
// bare names ambiguous and so show that the hidden account exists) or a
// place in any search, count or tree.
type SigninEntry struct {
	ID     string `json:"id"`
	Domain string `json:"domain"`
	Mail   string `json:"mail"`
}

// SigninOnly reports whether e is a sign-in only account (never returned by a search).
func (e *Entry) SigninOnly() bool { return e.signinOnly }

// Credential is one address-book password (hash only).
type Credential struct {
	ID      string `json:"id"`
	Owner   string `json:"owner"`
	Device  string `json:"device"`
	Algo    string `json:"algo"` // "sha256" or "argon2id"
	Salt    string `json:"salt"` // base64
	Hash    string `json:"hash"` // base64
	M       uint32 `json:"m,omitempty"`
	T       uint32 `json:"t,omitempty"`
	P       uint8  `json:"p,omitempty"`
	Expires int64  `json:"expires,omitempty"` // unix seconds, 0 = never
	Rev     int64  `json:"rev"`               // bumped by Zimbra on any change

	SaltBytes []byte `json:"-"`
	HashBytes []byte `json:"-"`
}

type ouInfo struct {
	path    []string
	domains map[string]bool // domains with entries under this OU
	key     string          // DN key (built once, from the parent's)
}

// ouChildKey finds an OU from its parent and folded name (Build: no DN key rebuilt per entry and level).
type ouChildKey struct {
	parent *ouInfo
	name   string
}

// Snapshot is the pushed directory content (kind "snapshot").
type Snapshot struct {
	Entries   []*Entry       `json:"entries"`
	Signin    []*SigninEntry `json:"signin,omitempty"`    // sign-in only accounts (not counted by the safety valve)
	Confirmed bool           `json:"confirmed,omitempty"` // admin confirmed a safety-valve hold
}

// Credentials is the pushed credential set (kind "credentials"); it always
// replaces the whole set.
type Credentials struct {
	Creds []*Credential `json:"creds"`
}

// State is one immutable generation of the directory.
type State struct {
	Config  *Config
	Base    DN
	BaseKey string
	Entries []*Entry
	byID    map[string]*Entry // published entries only (search bases, DNs)
	signin  map[string]*Entry // sign-in only accounts by id: bind and credential ownership, nothing else
	byLogin map[string][]*Entry
	ous     map[string]*ouInfo // DN key -> OU
	Creds   map[string]*Credential
	byOwner map[string][]*Credential
	Loaded  time.Time
}

var idRe = regexp.MustCompile(`^[a-f0-9]{16,64}$`)
var uidRe = regexp.MustCompile(`^[a-z0-9._+-]{1,64}$`)

// ValidationError marks pushed data that must be refused.
type ValidationError struct{ Msg string }

func (e *ValidationError) Error() string { return e.Msg }

func verr(f string, a ...any) error { return &ValidationError{Msg: fmt.Sprintf(f, a...)} }

func cleanValue(s string) bool {
	return filter.Clean(s) && utf8.RuneCountInString(s) <= MaxValueRunes
}

// checkMail validates an entry's address and returns it in lower case: a
// clean value the mail parser takes unchanged, inside the entry's own domain
// (an entry of one tenant can never carry another tenant's address).
func checkMail(raw, domain string) (string, bool) {
	m := strings.ToLower(raw)
	if !cleanValue(m) || strings.ContainsAny(m, " <>\"(),;:") {
		return "", false
	}
	if a, err := mail.ParseAddress(m); err != nil || a.Address != m {
		return "", false
	}
	if at := strings.LastIndexByte(m, '@'); at < 1 || m[at+1:] != domain {
		return "", false
	}
	return m, true
}

// Validate checks entries against the policy. It never trusts the pusher:
// field names, lengths, characters, ids and domains are all rechecked.
// Sign-in only accounts share the id and address checks (no two entries of
// either kind with one id or one folded address) and the entry limit.
func validateEntries(cfg *Config, es []*Entry, ss []*SigninEntry) error {
	if len(es) > MaxEntries || len(ss) > MaxEntries-len(es) {
		return verr("too many entries")
	}
	domains := map[string]bool{}
	for _, d := range cfg.Domains {
		domains[d] = true
	}
	ids := map[string]bool{}
	mails := map[string]bool{}
	uids := map[string]bool{}
	for i, s := range ss {
		if s == nil {
			return verr("signin %d: null", i)
		}
		if !idRe.MatchString(s.ID) || ids[s.ID] {
			return verr("signin %d: bad or duplicate id", i)
		}
		ids[s.ID] = true
		if !domains[s.Domain] {
			return verr("signin %d: domain not configured", i)
		}
		m, ok := checkMail(s.Mail, s.Domain)
		if !ok {
			return verr("signin %d: bad mail", i)
		}
		if mails[filter.Fold(m)] {
			return verr("signin %d: duplicate mail", i)
		}
		mails[filter.Fold(m)] = true
		s.Mail = m
	}
	for i, e := range es {
		if e == nil {
			return verr("entry %d: null", i)
		}
		if !idRe.MatchString(e.ID) || ids[e.ID] {
			return verr("entry %d: bad or duplicate id", i)
		}
		ids[e.ID] = true
		if e.Type != "person" && e.Type != "group" {
			return verr("entry %d: bad type", i)
		}
		if !domains[e.Domain] {
			return verr("entry %d: domain not configured", i)
		}
		m, ok := checkMail(e.Mail, e.Domain)
		if !ok {
			return verr("entry %d: bad mail", i)
		}
		if mails[filter.Fold(m)] { // the folded form, as logins are matched (full-width twins are duplicates)
			return verr("entry %d: duplicate mail", i)
		}
		mails[filter.Fold(m)] = true
		e.Mail = m
		if e.UID != "" {
			e.UID = strings.ToLower(e.UID)
			if !uidRe.MatchString(e.UID) {
				return verr("entry %d: bad uid", i)
			}
			if uids[e.Domain+"/"+e.UID] {
				return verr("entry %d: duplicate uid", i)
			}
			uids[e.Domain+"/"+e.UID] = true
		}
		if len(e.Attrs) > len(allFields) {
			return verr("entry %d: too many attributes", i)
		}
		total := 0
		for k, vs := range e.Attrs {
			if !allFields[k] {
				return verr("entry %d: unknown attribute", i)
			}
			if len(vs) > MaxValuesPerAttr {
				return verr("entry %d: too many values", i)
			}
			if total += len(vs); total > MaxValuesPerEntry {
				return verr("entry %d: too many values", i) // memory: a snapshot's size counts, not only its entries
			}
			for _, v := range vs {
				if !cleanValue(v) {
					return verr("entry %d: bad value", i)
				}
			}
		}
		if len(e.Path) > MaxPathDepth {
			return verr("entry %d: path too deep", i)
		}
		pb := 0
		for _, p := range e.Path {
			pb += len(p)
		}
		if pb > MaxPathBytes {
			return verr("entry %d: path too long", i)
		}
		for _, p := range e.Path {
			if p == "" || !cleanValue(p) {
				return verr("entry %d: bad path", i)
			}
		}
	}
	return nil
}

func validateCreds(cs []*Credential, byID map[string]*Entry) error {
	if len(cs) > MaxEntries*MaxCredsPerOwner {
		return verr("too many credentials")
	}
	ids := map[string]bool{}
	per := map[string]int{}
	for i, c := range cs {
		if c == nil || !idRe.MatchString(c.ID) || ids[c.ID] {
			return verr("cred %d: bad or duplicate id", i)
		}
		ids[c.ID] = true
		if !idRe.MatchString(c.Owner) {
			return verr("cred %d: bad owner", i)
		}
		per[c.Owner]++
		if per[c.Owner] > MaxCredsPerOwner {
			return verr("cred %d: owner has too many credentials", i)
		}
		if !filter.Clean(c.Device) || utf8.RuneCountInString(c.Device) > MaxDeviceRunes {
			return verr("cred %d: bad device name", i)
		}
		salt, err1 := base64.StdEncoding.DecodeString(c.Salt)
		hash, err2 := base64.StdEncoding.DecodeString(c.Hash)
		if err1 != nil || err2 != nil || len(salt) < 16 || len(salt) > 64 || len(hash) != 32 {
			return verr("cred %d: bad salt or hash", i)
		}
		switch c.Algo {
		case "sha256":
			if c.M != 0 || c.T != 0 || c.P != 0 {
				return verr("cred %d: bad parameters", i)
			}
		case "argon2id":
			// Exactly one parameter set (the one Zimbra uses, and the one of
			// the dummy hash auth.Dummy): every Argon2 call of a sign-in then
			// costs the same, so timing cannot tell an account's credentials
			// from dummy work, and a hostile push cannot make a memory bomb.
			if c.M != ArgonM || c.T != ArgonT || c.P != ArgonP || len(salt) != ArgonSalt {
				return verr("cred %d: bad parameters", i)
			}
		default:
			return verr("cred %d: bad algorithm", i)
		}
		if c.Expires < 0 || c.Rev < 0 {
			return verr("cred %d: bad expiry or revision", i)
		}
		c.SaltBytes, c.HashBytes = salt, hash
		if e := byID[c.Owner]; e != nil && e.Type != "person" {
			return verr("cred %d: owner is not a person", i)
		}
	}
	return nil
}

// ObjectClasses returned for each entry type.
var personOC = []string{"top", "person", "organizationalPerson", "inetOrgPerson"}
var groupOC = []string{"top", "groupOfNames"}

// ObjectClasses returns the objectClass values of e.
func (e *Entry) ObjectClasses() []string {
	if e.Type == "group" {
		return groupOC
	}
	return personOC
}

// DN returns the entry's DN.
func (e *Entry) DN() string {
	// Built when needed (search results), not stored: with long escaped OU names a stored DN and its key per
	// entry were hundreds of MB at the entry limit.
	return append(DN{{Attr: "uid", Value: e.ID}}, ouDN(e.Path, e.base)...).String()
}

// entryByDN finds an entry from its parsed DN: uid=<id> directly under its own OU (or the base).
func (st *State) entryByDN(dn DN) *Entry {
	if len(dn) < 1 || dn[0].Attr != "uid" {
		return nil
	}
	e := st.byID[filter.Fold(dn[0].Value)]
	if e == nil {
		return nil
	}
	want := st.BaseKey
	if e.ou != nil {
		want = e.ou.key
	}
	if DN(dn[1:]).Key() != want {
		return nil
	}
	return e
}

// Folded implements filter.Entry.
func (e *Entry) Folded(field string) []string { return e.folded[field] }

// HasObjectClass implements filter.Entry.
func (e *Entry) HasObjectClass(v string) bool {
	for _, oc := range e.ObjectClasses() {
		if strings.ToLower(oc) == v {
			return true
		}
	}
	return false
}

// Values returns the published values of a canonical field.
func (e *Entry) Values(field string) []string {
	if field == "mail" {
		return []string{e.Mail}
	}
	return e.Attrs[field]
}

func ouDN(path []string, base DN) DN {
	dn := make(DN, 0, len(path)+len(base))
	for i := len(path) - 1; i >= 0; i-- {
		dn = append(dn, RDN{Attr: "ou", Value: path[i]})
	}
	return append(dn, base...)
}

// Build validates pushed content and returns a new State. creds may be nil
// to keep none; entries are copied into indexes.
func Build(cfg *Config, entries []*Entry, creds []*Credential) (*State, error) {
	return BuildWith(cfg, entries, nil, creds)
}

// BuildWith is Build with sign-in only accounts. They go into the login index
// (by address only) and the owner index, never into Entries, byID or the OU
// tree, so no search, base read, count or tree can reach them.
func BuildWith(cfg *Config, entries []*Entry, signin []*SigninEntry, creds []*Credential) (*State, error) {
	base, err := ParseDN(cfg.BaseDN)
	if err != nil {
		return nil, verr("bad base dn")
	}
	if err := validateEntries(cfg, entries, signin); err != nil {
		return nil, err
	}
	st := &State{
		Config:  cfg,
		Base:    base,
		BaseKey: base.Key(),
		byID:    make(map[string]*Entry, len(entries)),
		signin:  make(map[string]*Entry, len(signin)),
		byLogin: make(map[string][]*Entry, len(entries)*2),
		ous:     map[string]*ouInfo{},
		Creds:   map[string]*Credential{},
		byOwner: map[string][]*Credential{},
		Loaded:  time.Now(),
	}
	baseKey := st.BaseKey
	children := map[ouChildKey]*ouInfo{} // (dropped after Build)
	for _, e := range entries {
		if e.Type == "group" && !cfg.PublishGroups {
			continue
		}
		e.folded = map[string][]string{}
		for _, f := range cfg.Fields {
			for _, v := range e.Values(f) {
				e.folded[f] = append(e.folded[f], filter.Fold(v))
			}
		}
		e.fpath = make([]string, len(e.Path))
		for i, x := range e.Path {
			if f := filter.Fold(x); f != x {
				e.fpath[i] = f
			} else {
				e.fpath[i] = x // shared: no copy for names that fold to themselves
			}
		}
		var node *ouInfo // nil: the base
		for i := 1; i <= len(e.Path); i++ {
			ck := ouChildKey{node, e.fpath[i-1]}
			o := children[ck]
			if o == nil {
				if len(st.ous) >= MaxOUs {
					return nil, verr("too many OUs") // every distinct OU costs memory: a bounded tree
				}
				parentKey := baseKey
				if node != nil {
					parentKey = node.key
				}
				k := "ou=" + EscapeValue(e.fpath[i-1]) // (fpath is folded: the same key as DN.Key)
				if parentKey != "" {
					k += "," + parentKey
				}
				if o = st.ous[k]; o == nil {
					o = &ouInfo{path: append([]string(nil), e.Path[:i]...), domains: map[string]bool{}, key: k}
					st.ous[k] = o
				}
				children[ck] = o
			}
			o.domains[e.Domain] = true
			node = o
		}
		e.ou, e.base = node, base
		st.byID[e.ID] = e
		st.Entries = append(st.Entries, e)
		if e.Type == "person" {
			st.byLogin[filter.Fold(e.Mail)] = append(st.byLogin[filter.Fold(e.Mail)], e)
			if e.UID != "" {
				st.byLogin[e.UID] = append(st.byLogin[e.UID], e)
			}
		}
	}
	sort.Slice(st.Entries, func(i, j int) bool { return st.Entries[i].Mail < st.Entries[j].Mail })
	for _, s := range signin {
		e := &Entry{ID: s.ID, Type: "person", Domain: s.Domain, Mail: s.Mail, base: base, signinOnly: true}
		st.signin[e.ID] = e
		st.byLogin[filter.Fold(e.Mail)] = append(st.byLogin[filter.Fold(e.Mail)], e)
	}
	if err := st.setCreds(creds); err != nil {
		return nil, err
	}
	return st, nil
}

func (st *State) setCreds(creds []*Credential) error {
	if err := validateCreds(creds, st.byID); err != nil {
		return err
	}
	st.Creds = make(map[string]*Credential, len(creds))
	st.byOwner = make(map[string][]*Credential, len(creds))
	for _, c := range creds {
		// Credentials whose owner is not published are kept out: they can
		// never be used (SPEC 3.4).
		if st.Owner(c.Owner) == nil {
			continue
		}
		st.Creds[c.ID] = c
		st.byOwner[c.Owner] = append(st.byOwner[c.Owner], c)
	}
	return nil
}

// WithCreds returns a copy of st with a new credential set.
func (st *State) WithCreds(creds []*Credential) (*State, error) {
	n := *st
	if err := n.setCreds(creds); err != nil {
		return nil, err
	}
	n.Loaded = time.Now()
	return &n, nil
}

// AllCreds returns the credential list (for persistence).
func (st *State) AllCreds() []*Credential {
	out := make([]*Credential, 0, len(st.Creds))
	for _, c := range st.Creds {
		out = append(out, c)
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// ErrAmbiguous means a login name matches more than one person.
var ErrAmbiguous = errors.New("ambiguous login")

// Lookup resolves a bind name to a person. Accepted forms: email, account
// name, uid=<account>,<base DN>, mail=<email>,<base DN>, and the entry's own
// DN. It also returns the throttling key of the name: built from the typed
// form only (folded), the same way for real accounts and unknown names, so
// the counters never show whether two spellings belong to one account.
func (st *State) Lookup(name string) (*Entry, string, error) {
	n := strings.TrimSpace(name)
	if strings.Contains(n, "=") {
		// The key comes from the syntax alone, before any lookup, so it is built the same way whether or not
		// the name exists: uid=X,<base> and mail=X,<base> are the name X; any other DN that parses is its
		// canonical form (every spelling of one DN shares it); what does not parse keeps its typed text.
		dn, err := ParseDN(n)
		if err != nil || len(dn) < 2 {
			return nil, "dn:" + filter.Fold(n), nil
		}
		short := (dn[0].Attr == "uid" || dn[0].Attr == "mail") && DN(dn[1:]).Key() == st.BaseKey
		if !short {
			if e := st.entryByDN(dn); e != nil && e.Type == "person" {
				return e, "dn:" + dn.Key(), nil
			}
			return nil, "dn:" + dn.Key(), nil
		}
		// A sign-in only account's own DN (uid=<id>,<base>) signs in too; it is keyed like every short name.
		e := st.entryByDN(dn)
		if e == nil {
			e = st.signinByDN(dn)
		}
		if e != nil && e.Type == "person" {
			return e, "n:" + filter.Fold(dn[0].Value), nil // an entry DN of the short form: keyed like the name
		}
		n = dn[0].Value
	}
	key := filter.Fold(n)
	es := st.byLogin[key]
	switch len(es) {
	case 0:
		return nil, "n:" + key, nil
	case 1:
		return es[0], "n:" + key, nil
	}
	return nil, "n:" + key, ErrAmbiguous
}

// signinByDN finds a sign-in only account from its DN, uid=<id>,<base>
// (for bind names only: Resolve never looks here).
func (st *State) signinByDN(dn DN) *Entry {
	if len(dn) < 1 || dn[0].Attr != "uid" || DN(dn[1:]).Key() != st.BaseKey {
		return nil
	}
	return st.signin[filter.Fold(dn[0].Value)]
}

// CredsOf returns the credentials of a person.
func (st *State) CredsOf(owner string) []*Credential { return st.byOwner[owner] }

// Entry returns a published entry by id (never a sign-in only account).
func (st *State) Entry(id string) *Entry { return st.byID[id] }

// Owner returns the account behind a credential owner id: a published person
// or a sign-in only account. For the signed-in user's own state (domain,
// visibility) only, never for anything sent back as a search result.
func (st *State) Owner(id string) *Entry {
	if e := st.byID[id]; e != nil {
		return e
	}
	return st.signin[id]
}

// SigninCount returns the number of sign-in only accounts (health, for the
// administrator only; never shown to LDAP clients).
func (st *State) SigninCount() int { return len(st.signin) }

// AllSignin returns the sign-in only accounts (tests and persistence checks).
func (st *State) AllSignin() []*SigninEntry {
	out := make([]*SigninEntry, 0, len(st.signin))
	for _, e := range st.signin {
		out = append(out, &SigninEntry{ID: e.ID, Domain: e.Domain, Mail: e.Mail})
	}
	sort.Slice(out, func(i, j int) bool { return out[i].ID < out[j].ID })
	return out
}

// CredValid reports whether a credential is still present with the same
// revision and unexpired (SPEC 6.1: recheck before every search).
func (st *State) CredValid(id string, rev int64, owner string, hash []byte, now time.Time) bool {
	c := st.Creds[id]
	if c == nil || c.Rev != rev || c.Owner != owner || !bytes.Equal(c.HashBytes, hash) {
		return false
	}
	if c.Expires != 0 && now.Unix() >= c.Expires {
		return false
	}
	return st.Owner(c.Owner) != nil
}

// Target is what a search base resolves to.
type Target struct {
	RootDSE   bool
	Container bool     // base DN or an OU
	Path      []string // OU path when Container is an OU (nil for the base)
	Entry     *Entry   // when the base names an entry
	DN        string
	Domains   map[string]bool // domains under an OU (nil for the base)
}

// VisibleTo reports whether a user who sees the given domains may learn that
// the target exists (SPEC 6.2 domain isolation also covers OU names).
func (t Target) VisibleTo(visible map[string]bool) bool {
	switch {
	case t.Entry != nil:
		return visible[t.Entry.Domain]
	case t.Domains != nil:
		for d := range t.Domains {
			if visible[d] {
				return true
			}
		}
		return false
	}
	return true
}

// Resolve maps a search base DN to a target. ok is false for unknown DNs.
func (st *State) Resolve(base string) (Target, bool) {
	dn, err := ParseDN(base)
	if err != nil {
		return Target{}, false
	}
	if len(dn) == 0 {
		return Target{RootDSE: true}, true
	}
	k := dn.Key()
	if k == st.BaseKey {
		return Target{Container: true, DN: st.Base.String()}, true
	}
	if o, ok := st.ous[k]; ok {
		return Target{Container: true, Path: o.path, Domains: o.domains, DN: ouDN(o.path, st.Base).String()}, true
	}
	if e := st.entryByDN(dn); e != nil {
		return Target{Entry: e, DN: e.DN()}, true
	}
	return Target{}, false
}

// InPath reports whether e sits under the OU path p.
func InPath(e *Entry, p []string) bool {
	return InFoldedPath(e, FoldPath(p))
}

// FoldPath folds every name of an OU path (for InFoldedPath).
func FoldPath(p []string) []string {
	out := make([]string, len(p))
	for i, x := range p {
		out[i] = filter.Fold(x)
	}
	return out
}

// InFoldedPath is InPath with the target already folded (no allocation per entry).
func InFoldedPath(e *Entry, fp []string) bool {
	if len(fp) > len(e.fpath) {
		return false
	}
	for i := range fp {
		if fp[i] != e.fpath[i] {
			return false
		}
	}
	return true
}

// Count returns the number of published entries (sign-in only accounts are not counted).
func (st *State) Count() int { return len(st.Entries) }

// OUCount returns the number of OU containers.
func (st *State) OUCount() int { return len(st.ous) }
