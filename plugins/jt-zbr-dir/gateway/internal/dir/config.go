package dir

import (
	"errors"
	"regexp"
	"strings"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/filter"
)

// Config is the runtime policy pushed from the Zimbra side (kind "config").
// Zero values mean "use the default"; every value is clamped to a safe range.
type Config struct {
	BaseDN               string     `json:"base_dn"`
	Fields               []string   `json:"fields"`
	Domains              []string   `json:"domains"`
	VisibilityGroups     [][]string `json:"visibility_groups"`
	PublishGroups        bool       `json:"publish_groups"`
	ExposeNamingContexts bool       `json:"expose_naming_contexts"`

	MaxResults        int `json:"max_results"`
	DailyQuotaAccount int `json:"daily_quota_account"`
	DailyQuotaIP      int `json:"daily_quota_ip"`
	MinAlnum          int `json:"min_alnum"`
	MinCJK            int `json:"min_cjk"`

	IPFailLimit     int `json:"ip_fail_limit"`
	IPFailWindowSec int `json:"ip_fail_window_sec"`
	IPBlockSec      int `json:"ip_block_sec"`
	IPBlockMaxSec   int `json:"ip_block_max_sec"`
	AccountDelayMax int `json:"account_delay_max_ms"`

	Emergency     bool `json:"emergency"`
	EmergencyDays int  `json:"emergency_days"`

	MultiLocNets      int  `json:"multi_location_nets"`
	MultiLocWindowSec int  `json:"multi_location_window_sec"`
	MultiLocSuspend   bool `json:"multi_location_suspend"`

	SnapshotDropPct int `json:"snapshot_drop_pct"`

	MaxConns        int `json:"max_conns"`
	MaxConnsPerIP   int `json:"max_conns_per_ip"`
	IdleTimeoutSec  int `json:"idle_timeout_sec"`
	MaxOpsPerConn   int `json:"max_ops_per_conn"`
	MaxSearchPerSec int `json:"max_search_per_sec"`

	FailRateAlertPerMin int `json:"fail_rate_alert_per_min"`
	Net48AlertPerHour   int `json:"net48_alert_per_hour"`

	// Whole address book downloads (0.1.1, PROTOCOL 3.1): a "list all" search by a signed-in person, for mail
	// programs that keep an offline copy (Thunderbird: Offline > Download Now). A config without the key (an older
	// extension) leaves downloads off. Since 0.8.0 the extension sends false unless the administrator turned
	// downloads on (0.1.1 and 0.1.2 sent true by default; the 0.8.0 upgrade turns them off once).
	AllowDownload bool `json:"allow_download"`
	// DownloadPolicy is sent by the 0.8.0 extension (2): only then is allow_download the administrator's choice.
	// Without it (a policy stored by a 0.1.x extension, where downloads were on by default) downloads stay off.
	DownloadPolicy      int `json:"download_policy"`
	DownloadPerAccount  int `json:"download_per_account"`  // downloads per person and day
	DownloadPerNet      int `json:"download_per_net"`      // downloads per /24 (IPv4) or /48 (IPv6) and day
	DownloadIntervalMin int `json:"download_interval_min"` // minutes between two downloads of one person
}

// Fields that may be published. mail and the name fields are always on.
var allFields = map[string]bool{
	"cn": true, "sn": true, "givenName": true, "displayName": true, "mail": true,
	"telephoneNumber": true, "mobile": true, "title": true, "department": true,
	"company": true, "physicalDeliveryOfficeName": true,
}

var requiredFields = []string{"cn", "sn", "givenName", "displayName", "mail"}

var domainRe = regexp.MustCompile(`^[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?)+$`)

func clamp(v, def, lo, hi int) int {
	if v == 0 {
		v = def
	}
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}

// DownloadPolicyAdmin is the download_policy of the 0.8.0 extension: allow_download is the administrator's choice.
const DownloadPolicyAdmin = 2

// DefaultConfig returns the policy used before the first config push.
func DefaultConfig() *Config {
	c := &Config{}
	_ = c.Normalize()
	return c
}

// Normalize applies defaults and bounds, and validates names. It returns an
// error for input that must be refused rather than clamped.
func (c *Config) Normalize() error {
	if c.BaseDN == "" {
		c.BaseDN = "ou=people,dc=directory"
	}
	if _, err := ParseDN(c.BaseDN); err != nil || len(c.BaseDN) > 256 {
		return errors.New("bad base_dn")
	}
	seen := map[string]bool{}
	var fields []string
	for _, f := range append(append([]string{}, requiredFields...), c.Fields...) {
		if !allFields[f] {
			return errors.New("unknown field " + sanitizeShort(f))
		}
		if !seen[f] {
			seen[f] = true
			fields = append(fields, f)
		}
	}
	c.Fields = fields
	if len(c.Domains) > 1000 {
		return errors.New("too many domains")
	}
	for i, d := range c.Domains {
		d = strings.ToLower(d)
		if !domainRe.MatchString(d) || len(d) > 253 {
			return errors.New("bad domain")
		}
		c.Domains[i] = d
	}
	if len(c.VisibilityGroups) > 1000 {
		return errors.New("too many visibility groups")
	}
	for _, g := range c.VisibilityGroups {
		if len(g) > 1000 {
			return errors.New("visibility group too large")
		}
		for i, d := range g {
			d = strings.ToLower(d)
			if !domainRe.MatchString(d) {
				return errors.New("bad domain in visibility group")
			}
			g[i] = d
		}
	}
	c.MaxResults = clamp(c.MaxResults, 50, 1, 500)
	c.DailyQuotaAccount = clamp(c.DailyQuotaAccount, 500, 1, 1000000)
	c.DailyQuotaIP = clamp(c.DailyQuotaIP, 1000, 1, 1000000)
	c.MinAlnum = clamp(c.MinAlnum, 2, 1, 10)
	c.MinCJK = clamp(c.MinCJK, 1, 1, 10)
	c.IPFailLimit = clamp(c.IPFailLimit, 10, 3, 1000)
	c.IPFailWindowSec = clamp(c.IPFailWindowSec, 600, 60, 86400)
	c.IPBlockSec = clamp(c.IPBlockSec, 1800, 60, 86400)
	c.IPBlockMaxSec = clamp(c.IPBlockMaxSec, 86400, c.IPBlockSec, 30*86400)
	c.AccountDelayMax = clamp(c.AccountDelayMax, 5000, 0, 10000)
	c.EmergencyDays = clamp(c.EmergencyDays, 30, 1, 90) // the store keeps known networks 90 days
	c.MultiLocNets = clamp(c.MultiLocNets, 3, 2, 100)
	c.MultiLocWindowSec = clamp(c.MultiLocWindowSec, 3600, 300, 86400)
	c.SnapshotDropPct = clamp(c.SnapshotDropPct, 20, 1, 100)
	c.MaxConns = clamp(c.MaxConns, 500, 10, 2000) // each pending message may take 64 KB before its body: memory
	c.MaxConnsPerIP = clamp(c.MaxConnsPerIP, 20, 1, 1000)
	c.IdleTimeoutSec = clamp(c.IdleTimeoutSec, 300, 10, 3600)
	c.MaxOpsPerConn = clamp(c.MaxOpsPerConn, 1000, 10, 100000)
	c.MaxSearchPerSec = clamp(c.MaxSearchPerSec, 5, 1, 100)
	c.FailRateAlertPerMin = clamp(c.FailRateAlertPerMin, 60, 1, 100000)
	c.Net48AlertPerHour = clamp(c.Net48AlertPerHour, 50, 1, 100000)
	if c.DownloadPolicy < DownloadPolicyAdmin {
		c.AllowDownload = false // a 0.1.x policy: its allow_download was the old default, not a choice
	}
	c.DownloadPolicy = clamp(c.DownloadPolicy, 0, 0, 1000)
	c.DownloadPerAccount = clamp(c.DownloadPerAccount, 4, 1, 100)
	c.DownloadPerNet = clamp(c.DownloadPerNet, 100, 1, 10000)
	c.DownloadIntervalMin = clamp(c.DownloadIntervalMin, 5, 1, 1440)
	return nil
}

// Published reports whether a canonical field is published.
func (c *Config) Published(field string) bool {
	for _, f := range c.Fields {
		if f == field {
			return true
		}
	}
	return false
}

// MinLen returns the search minimum-length rule.
func (c *Config) MinLen() filter.MinLen { return filter.MinLen{Alnum: c.MinAlnum, CJK: c.MinCJK} }

// Visible returns the set of domains a user of the given domain may see.
func (c *Config) Visible(domain string) map[string]bool {
	v := map[string]bool{domain: true}
	for _, g := range c.VisibilityGroups {
		in := false
		for _, d := range g {
			if d == domain {
				in = true
				break
			}
		}
		if in {
			for _, d := range g {
				v[d] = true
			}
		}
	}
	return v
}

func sanitizeShort(s string) string {
	if len(s) > 32 {
		s = s[:32]
	}
	var b strings.Builder
	for _, r := range s {
		if r < 0x20 || r == 0x7f {
			continue
		}
		b.WriteRune(r)
	}
	return b.String()
}
