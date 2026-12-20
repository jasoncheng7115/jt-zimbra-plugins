package ldap

import (
	"fmt"
	"time"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/dir"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/event"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/filter"
)

// Whole address book downloads (0.1.1, SPEC 6.2): while the administrator allows them (Config.AllowDownload), a
// "list all" search by a signed-in person returns every entry that person may see, for mail programs that keep an
// offline copy. Thunderbird 153 (LDAPReplicationService, "Offline > Download Now") binds on a new connection and
// sends one search: the address book URL's base DN and scope (base for an Account Hub address book), the URL's
// filter ("(objectclass=*)" by default), no attribute list, size and time limit 0 and no controls (no paged
// results): so the whole answer goes out in one search.
//
// Searching is unchanged (minimum length, max_results, daily entry quota). A download has its own limits instead:
// downloads per person and per /24 or /48 a day (counted in the quota store: a restart does not reset them), a
// minimum interval per person, DownloadSlots at a time in the whole gateway and DownloadMaxTime each.

// Refusal reasons (event directory_download_refused).
const (
	DownloadAccountLimit = "account_limit"
	DownloadNetLimit     = "net_limit"
	DownloadInterval     = "interval"
)

// replicationSearch reports whether a search has the shape of Thunderbird 153's replication ("Download Now",
// LDAPReplicationService): the address book URL's filter, which is "(objectclass=*)" unless the user set one in the
// address book's advanced properties, no attribute list and size limit 0. Narrowly: the filter is one objectClass
// term, present or equality ((objectclass=*), (objectClass=person)); the attribute list is empty or only "*"; the
// size limit is 0. Any other "list all" search ((cn=**) for an empty search term, (&), (mail=*), ORs of empty
// terms, a size limit) is not a download and gets the answer it had before downloads existed.
func replicationSearch(f *filter.Node, req *SearchRequest) bool {
	if f == nil || req.SizeLimit != 0 || f.Attr != filter.ObjectClass || (f.Kind != filter.Present && f.Kind != filter.Equal) {
		return false
	}
	for _, a := range req.Attrs {
		if a != "*" {
			return false
		}
	}
	return true
}

// sameEntries reports whether two states hold the same published entries (a credentials push keeps them; a
// snapshot or config push builds new ones).
func sameEntries(a, b *dir.State) bool {
	if a == b {
		return true
	}
	if a == nil || b == nil || len(a.Entries) != len(b.Entries) {
		return false
	}
	return len(a.Entries) == 0 || &a.Entries[0] == &b.Entries[0]
}

// download streams the entries under tgt that match f and that the signed-in person may see (visible domains,
// never sign-in only accounts), entry by entry: nothing is collected beyond a write buffer of about DownloadFlush
// bytes. The client's size limit is kept; the per-search cap and the daily entry quota are not used.
func (s *Server) download(c *conn, m *Message, st *dir.State, tgt dir.Target, f *filter.Node, visible map[string]bool,
	done func(int, string) bool, start time.Time) bool {
	req := m.Search
	cfg := st.Config
	// A slot first: a busy gateway never uses up anybody's downloads.
	tm := time.NewTimer(SearchWait)
	select {
	case s.dlSem <- struct{}{}:
		tm.Stop()
	case <-tm.C:
		s.Stats.Inc("download_busy", 1)
		return done(Busy, "server busy")
	case <-c.ctx.Done():
		tm.Stop()
		return false
	}
	// The slot and the "in progress" marks are given back before the answer is written: a client that sends its
	// next search as soon as it has the answer must not find its own finished download still running.
	slot, active := true, false
	release := func() {
		if active {
			active = false
			s.downloadEnd(c)
		}
		if slot {
			slot = false
			<-s.dlSem
		}
	}
	defer release()
	// One download at a time per person and per /24 or /48: many connections cannot multiply the slots.
	if !s.downloadBegin(c) {
		s.Stats.Inc("download_busy", 1)
		release()
		return done(Busy, "download in progress")
	}
	active = true

	day := s.now().Unix() / 86400
	reason, usedA, usedN := s.reserveDownload(c, cfg, day)
	switch reason {
	case "":
	case "store":
		release()
		return done(Unavailable, "")
	case "busy":
		s.Stats.Inc("download_busy", 1)
		release()
		return done(Busy, "server busy")
	default:
		s.downloadRefused(c, reason)
		release()
		return done(UnwillingToPerform, "download limit reached")
	}
	if usedA == int64(cfg.DownloadPerAccount) {
		s.downloadLimitReached(c, "account")
	}
	if usedN == int64(cfg.DownloadPerNet) {
		s.downloadLimitReached(c, "ip")
	}

	plan := planAttrs(req.Attrs, cfg) // once for the whole download
	fp := dir.FoldPath(tgt.Path)
	deadline := start.Add(DownloadMaxTime)
	buf := make([]byte, 0, DownloadFlush+DownloadFlush/2)
	var n int64
	code, diag, end := Success, "", ""
	for i, e := range st.Entries {
		if i > 0 && i%DownloadCheckEach == 0 {
			if c.ctx.Err() != nil { // closed: revoked, suspended, shut down or evicted
				s.downloaded(c, f, n, s.now().Sub(start), "closed")
				return false
			}
			if s.now().After(deadline) {
				code, diag, end = TimeLimitExceeded, "download took too long", "time_limit"
				break
			}
			if !sameEntries(s.State(), st) {
				// A new snapshot is in: stop rather than keep the old directory in memory next to the new one.
				code, diag, end = Unavailable, "address book updated, download again", "directory_changed"
				break
			}
		}
		if !visible[e.Domain] || e.SigninOnly() || !dir.InFoldedPath(e, fp) || !filter.Match(f, e) {
			continue
		}
		if req.SizeLimit > 0 && n >= req.SizeLimit {
			code, end = SizeLimitExceeded, "size_limit"
			break
		}
		buf = append(buf, SearchEntry(m.ID, e.DN(), plan.of(e), req.TypesOnly)...)
		n++
		if len(buf) >= DownloadFlush {
			if err := s.write(c, buf); err != nil {
				s.downloaded(c, f, n, s.now().Sub(start), "closed")
				return false
			}
			buf = buf[:0]
		}
	}
	if len(buf) > 0 {
		if err := s.write(c, buf); err != nil {
			s.downloaded(c, f, n, s.now().Sub(start), "closed")
			return false
		}
	}
	if end == "directory_changed" && refundOnChange(n) {
		// Not the person's fault and almost nothing went out: not counted (nor its interval), start again at once.
		s.unreserveDownload(c, day)
	}
	s.downloaded(c, f, n, s.now().Sub(start), end)
	release()
	return done(code, diag)
}

// refundOnChange: a download ended by a new snapshot is handed back only when fewer entries than DownloadCheckEach
// went out (it stopped at its first check); a larger part of the address book that left stays counted.
func refundOnChange(sent int64) bool { return sent < DownloadCheckEach }

// downloadBegin marks a download of c's person and network as running; false when one of them already has one.
func (s *Server) downloadBegin(c *conn) bool {
	o, w := "o:"+c.owner, "w:"+c.wide.String()
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.dlActive[o] || s.dlActive[w] {
		return false
	}
	s.dlActive[o], s.dlActive[w] = true, true
	return true
}

func (s *Server) downloadEnd(c *conn) {
	s.mu.Lock()
	delete(s.dlActive, "o:"+c.owner)
	delete(s.dlActive, "w:"+c.wide.String())
	s.mu.Unlock()
}

// reserveDownload checks and counts one download of c's person: the interval first (in memory), then the daily
// counts per person and per /24 or /48 (quota store). It returns a refusal reason ("store" and "busy" are not
// refusals of the person), or "" with the new daily counts.
func (s *Server) reserveDownload(c *conn, cfg *dir.Config, day int64) (string, int64, int64) {
	now := s.now().Unix()
	s.mu.Lock()
	prev, had := s.dlLast[c.owner]
	if had && now-prev < int64(cfg.DownloadIntervalMin)*60 {
		s.mu.Unlock()
		return DownloadInterval, 0, 0
	}
	if !had && len(s.dlLast) >= MaxDownloadStamps {
		s.pruneDownloadsLocked(s.now())
		if len(s.dlLast) >= MaxDownloadStamps {
			s.mu.Unlock()
			return "busy", 0, 0
		}
	}
	s.dlLast[c.owner] = now // before counting: a parallel download of the same person meets the interval
	s.mu.Unlock()
	undo := func() {
		s.mu.Lock()
		if s.dlLast[c.owner] == now {
			if had {
				s.dlLast[c.owner] = prev
			} else {
				delete(s.dlLast, c.owner)
			}
		}
		s.mu.Unlock()
	}
	accKey, netKey := "da:"+c.owner, "dw:"+c.wide.String()
	ta, errA := s.Quota.AddQuota(day, accKey, 1)
	tn, errN := s.Quota.AddQuota(day, netKey, 1)
	if errA != nil || errN != nil {
		if errA == nil {
			_, _ = s.Quota.AddQuota(day, accKey, -1)
		}
		if errN == nil {
			_, _ = s.Quota.AddQuota(day, netKey, -1)
		}
		undo()
		return "store", 0, 0
	}
	if ta > int64(cfg.DownloadPerAccount) || tn > int64(cfg.DownloadPerNet) {
		_, _ = s.Quota.AddQuota(day, accKey, -1)
		_, _ = s.Quota.AddQuota(day, netKey, -1)
		undo()
		if ta > int64(cfg.DownloadPerAccount) {
			return DownloadAccountLimit, 0, 0
		}
		return DownloadNetLimit, 0, 0
	}
	return "", ta, tn
}

// unreserveDownload hands back one counted download (and its interval) of c's person.
func (s *Server) unreserveDownload(c *conn, day int64) {
	_, _ = s.Quota.AddQuota(day, "da:"+c.owner, -1)
	_, _ = s.Quota.AddQuota(day, "dw:"+c.wide.String(), -1)
	s.mu.Lock()
	delete(s.dlLast, c.owner)
	s.mu.Unlock()
}

// pruneDownloadsLocked drops download times older than the longest interval (a day). Called with s.mu held.
func (s *Server) pruneDownloadsLocked(now time.Time) {
	cut := now.Unix() - 86400
	for k, t := range s.dlLast {
		if t <= cut {
			delete(s.dlLast, k)
		}
	}
}

// downloaded logs one download (also an incomplete one: end says why).
func (s *Server) downloaded(c *conn, f *filter.Node, n int64, el time.Duration, end string) {
	s.Stats.Inc("download", 1)
	s.Stats.Inc("download_entries", n)
	if s.budget(EventsPerCredMin, "dl:"+c.credID) && s.budget(FailLogAllPerMin, "dl:all") {
		kv := []string{"account", c.account, "cred", c.credID, "device", c.device, "ip", c.ip.String(),
			"filter", filter.Summary(f), "count", fmt.Sprint(n), "ms", fmt.Sprint(el.Milliseconds())}
		if end != "" {
			kv = append(kv, "reason", end)
		}
		s.Log.Emit(event.Notice, "directory_downloaded", kv...)
	} else {
		s.Agg.Add("directory_downloaded_aggregated", c.account)
	}
}

// downloadRefused logs a refused download; a flood of refusals is summarised like refused searches.
func (s *Server) downloadRefused(c *conn, reason string) {
	s.Stats.Inc("download_refused", 1)
	s.Stats.Inc("download_refused_"+reason, 1)
	if s.budget(FailLogPerMin, "dr:"+c.credID) && s.budget(FailLogAllPerMin, "dr:all") {
		s.Log.Emit(event.Notice, "directory_download_refused", "account", c.account, "cred", c.credID, "device", c.device,
			"ip", c.ip.String(), "reason", reason)
	} else {
		s.Agg.Add("directory_download_refused_aggregated", c.account)
	}
}

// downloadLimitReached is logged when a person (kind "account") or a /24 or /48 (kind "ip") uses its last download
// of the day: at most once per person or network a day (raises a warning in the administration console).
func (s *Server) downloadLimitReached(c *conn, kind string) {
	s.Stats.Inc("download_limit_reached", 1)
	s.Log.Emit(event.Warning, "download_limit_reached", "kind", kind, "account", c.account, "ip", c.ip.String(),
		"net", c.wide.String())
}
