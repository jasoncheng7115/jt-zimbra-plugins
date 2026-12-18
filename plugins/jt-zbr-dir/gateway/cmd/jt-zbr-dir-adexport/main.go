// Command jt-zbr-dir-adexport reads the AD OU tree and people (read-only,
// LDAPS) and sends a signed snapshot to the Zimbra side of jt-zbr-dir.
//
//	jt-zbr-dir-adexport enroll -c /etc/jt-zbr-dir-adexport/adexport.json --code <one-time code>
//	jt-zbr-dir-adexport enroll -c ... --new-key   (after a revocation: a new key, kept only when accepted)
//	jt-zbr-dir-adexport run    -c ...          (systemd timer)
//	jt-zbr-dir-adexport check  -c ...          read AD and print counts, send nothing
//	jt-zbr-dir-adexport version
package main

import (
	"flag"
	"fmt"
	"log/syslog"
	"net/http"
	"net/url"
	"os"
	"regexp"
	"strings"
	"time"
	"unicode"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/adexport"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/gw"
)

var logw *syslog.Writer

func logf(prio syslog.Priority, f string, a ...any) {
	msg := fmt.Sprintf(f, a...)
	fmt.Fprintln(os.Stderr, msg)
	if logw != nil {
		switch prio {
		case syslog.LOG_ERR:
			_ = logw.Err(msg)
		case syslog.LOG_WARNING:
			_ = logw.Warning(msg)
		default:
			_ = logw.Info(msg)
		}
	}
}

func die(f string, a ...any) {
	logf(syslog.LOG_ERR, "jt-zbr-dir-adexport: "+f, a...)
	os.Exit(1)
}

var codeRe = regexp.MustCompile(`^[A-Za-z0-9-]{16,64}$`)

func main() {
	cmd := "run"
	args := os.Args[1:]
	if len(args) > 0 && !strings.HasPrefix(args[0], "-") {
		cmd, args = args[0], args[1:]
	}
	fs := flag.NewFlagSet(cmd, flag.ExitOnError)
	cfgPath := fs.String("c", "/etc/jt-zbr-dir-adexport/adexport.json", "config file")
	code := fs.String("code", "-", "one-time enrolment code; \"-\" (default) reads it from standard input (enroll)")
	newKey := fs.Bool("new-key", false, "enroll: a new exporter key, kept only when Zimbra accepts it (after the exporter was revoked)")
	_ = fs.Parse(args)
	if *newKey && cmd != "enroll" {
		die("--new-key is used with enroll")
	}
	if cmd == "version" {
		fmt.Printf("jt-zbr-dir-adexport %s\n", gw.Version)
		return
	}
	if os.Getenv("JOURNAL_STREAM") == "" { // under systemd stderr already goes to the journal
		logw, _ = syslog.New(syslog.LOG_INFO|syslog.LOG_DAEMON, "jt-zbr-dir-adexport")
	}
	cfg, err := adexport.LoadConfig(*cfgPath)
	if err != nil {
		die("%v", err)
	}
	key, idKey, err := adexport.EnsureKeys(cfg.DataDir)
	if err != nil {
		die("keys: %v", err)
	}
	zu, err := url.Parse(cfg.ZimbraURL)
	if err != nil {
		die("bad zimbra_url")
	}
	var zca []byte
	if cfg.ZimbraCAFile != "" {
		if zca, err = os.ReadFile(cfg.ZimbraCAFile); err != nil {
			die("%v", err)
		}
	}
	ztls, err := adexport.TLSConfig(zu.Hostname(), cfg.ZimbraCAFile, cfg.ZimbraPin, zca)
	if err != nil {
		die("%v", err)
	}
	client := &http.Client{Timeout: 5 * time.Minute, Transport: &http.Transport{TLSClientConfig: ztls},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}

	switch cmd {
	case "enroll":
		if *code == "-" { // from stdin, so the code is not visible in ps or shell history
			b := make([]byte, 128)
			n, _ := os.Stdin.Read(b)
			*code = strings.TrimSpace(string(b[:n]))
		}
		if !codeRe.MatchString(*code) {
			die("enroll needs --code (the one-time code shown in the admin console)")
		}
		ek := key
		if *newKey {
			if ek, err = adexport.NewKey(); err != nil {
				die("new key: %v", err)
			}
		}
		m, status, err := adexport.Send(client, cfg, ek, "enroll", adexport.EnrollPayload(cfg, ek, *code))
		if err != nil || status != 200 {
			hint := ""
			if fmt.Sprint(m["error"]) == "key_revoked" {
				hint = " (this key was revoked in Zimbra: enrol again with --new-key)"
			}
			die("enrolment failed: status %d %s %s%s", status, clean(fmt.Sprint(m["error"])), clean(fmt.Sprint(err)), hint)
		}
		if *newKey {
			if err := adexport.SaveKey(cfg.DataDir, ek); err != nil {
				die("enrolled, but the new key could not be saved (revoke it in Zimbra and enrol again): %v", err)
			}
			logf(syslog.LOG_INFO, "enrolled as %s with a new key (revoke the old entry in Zimbra if it is still listed)", cfg.Name)
			break
		}
		logf(syslog.LOG_INFO, "enrolled as %s", cfg.Name)
	case "run", "check":
		start := time.Now()
		lu, err := url.Parse(cfg.LDAPURL)
		if err != nil {
			die("bad ldap_url")
		}
		var lca []byte
		if cfg.LDAPCAFile != "" {
			if lca, err = os.ReadFile(cfg.LDAPCAFile); err != nil {
				die("%v", err)
			}
		}
		ltls, err := adexport.TLSConfig(lu.Hostname(), cfg.LDAPCAFile, cfg.LDAPPin, lca)
		if err != nil {
			die("%v", err)
		}
		pw, err := readPassword(cfg.PasswordFile)
		if err != nil {
			die("password file: %v", err)
		}
		conn, err := adexport.Dial(cfg.LDAPURL, ltls)
		if err != nil {
			die("AD connection failed: %s", clean(err.Error()))
		}
		if err := conn.Bind(cfg.BindDN, pw); err != nil {
			conn.Close()
			die("AD %s", clean(err.Error()))
		}
		snap, sum, err := adexport.Read(conn, cfg, idKey)
		conn.Close()
		if err != nil {
			die("reading the directory failed: %s", clean(err.Error()))
		}
		logf(syslog.LOG_INFO, "read %s: %d OUs, %d people, %d excluded %v (%.1fs)", strings.ToUpper(cfg.Directory), sum.OUs, sum.People, sum.Excluded, sum.Reasons,
			time.Since(start).Seconds())
		if cmd == "check" {
			return
		}
		m, status, err := adexport.Send(client, cfg, key, "ad_snapshot", snap)
		if err != nil {
			die("sending to Zimbra failed: %s", clean(err.Error()))
		}
		if status != 200 {
			die("Zimbra refused the import: status %d %s %s", status, clean(fmt.Sprint(m["error"])), clean(fmt.Sprint(m["detail"])))
		}
		logf(syslog.LOG_INFO, "import accepted: %s people, %s OUs (%.1fs)", clean(fmt.Sprint(m["people"])), clean(fmt.Sprint(m["ous"])),
			time.Since(start).Seconds())
	default:
		die("unknown command %q", cmd)
	}
}

// clean makes a value from the Zimbra reply safe for the logs.
func clean(s string) string {
	var b strings.Builder
	for _, r := range s {
		if r < 0x20 || (r >= 0x7f && r <= 0x9f) || unicode.In(r, unicode.Cf, unicode.Zl, unicode.Zp) || b.Len() > 200 {
			continue
		}
		b.WriteRune(r)
	}
	return b.String()
}

func readPassword(path string) (string, error) {
	st, err := os.Stat(path)
	if err != nil {
		return "", err
	}
	if st.Mode().Perm()&0o077 != 0 {
		return "", fmt.Errorf("%s must be mode 600", path)
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return "", err
	}
	return strings.TrimRight(string(b), "\r\n"), nil
}
