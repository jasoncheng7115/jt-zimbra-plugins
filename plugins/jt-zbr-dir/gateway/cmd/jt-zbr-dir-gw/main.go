// Command jt-zbr-dir-gw is the read-only LDAPS address-book gateway of
// jt-zbr-dir.
//
//	jt-zbr-dir-gw [run] [-c /etc/jt-zbr-dir-gw/gw.json]
//	jt-zbr-dir-gw init  -c ... --cn ldap.example.com [--dns a,b]
//	jt-zbr-dir-gw csr   -c ... --cn ldap.example.com [--dns a,b]
//	jt-zbr-dir-gw pair  -c ... --sign-key <base64> --client-pin <sha256 hex>
//	jt-zbr-dir-gw pin   -c ...
//	jt-zbr-dir-gw check -c ...
//	jt-zbr-dir-gw version
package main

import (
	"context"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"runtime/debug"
	"strings"
	"syscall"

	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/config"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/gw"
	"github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/push"
)

func die(f string, a ...any) {
	fmt.Fprintf(os.Stderr, "jt-zbr-dir-gw: "+f+"\n", a...)
	os.Exit(1)
}

func splitList(s string) []string {
	var out []string
	for _, x := range strings.Split(s, ",") {
		if x = strings.TrimSpace(x); x != "" {
			out = append(out, x)
		}
	}
	return out
}

func main() {
	cmd := "run"
	args := os.Args[1:]
	if len(args) > 0 && !strings.HasPrefix(args[0], "-") {
		cmd, args = args[0], args[1:]
	}
	fs := flag.NewFlagSet(cmd, flag.ExitOnError)
	cfgPath := fs.String("c", config.DefaultPath, "bootstrap config file")
	cn := fs.String("cn", "", "certificate common name (init, csr)")
	dns := fs.String("dns", "", "extra DNS names, comma separated (init, csr)")
	signKey := fs.String("sign-key", "", "Ed25519 public key of the Zimbra side, base64 (pair)")
	clientPin := fs.String("client-pin", "", "SHA-256 of the Zimbra client certificate, hex (pair)")
	_ = fs.Parse(args)

	if cmd == "version" {
		fmt.Printf("jt-zbr-dir-gw %s (protocol %d)\n", gw.Version, push.Proto)
		return
	}
	boot, err := config.Load(*cfgPath)
	if err != nil {
		die("%v", err)
	}
	dd := boot.DataDir
	switch cmd {
	case "init":
		if *cn == "" {
			die("init needs --cn")
		}
		if err := os.MkdirAll(dd, 0o700); err != nil {
			die("%v", err)
		}
		_ = os.Chmod(dd, 0o700)
		names := append([]string{*cn}, splitList(*dns)...)
		if _, err := os.Stat(filepath.Join(dd, gw.PushKey)); os.IsNotExist(err) {
			k, err := gw.GenKey(filepath.Join(dd, gw.PushKey))
			if err != nil {
				die("%v", err)
			}
			crt, err := gw.SelfSigned(k, "jt-zbr-dir-gw push", nil, nil, 2*365)
			if err != nil {
				die("%v", err)
			}
			if err := gw.WriteFileAtomic(filepath.Join(dd, gw.PushCert), crt); err != nil {
				die("%v", err)
			}
		}
		if _, err := os.Stat(filepath.Join(dd, gw.LDAPSKey)); os.IsNotExist(err) {
			k, err := gw.GenKey(filepath.Join(dd, gw.LDAPSKey))
			if err != nil {
				die("%v", err)
			}
			// A temporary self-signed certificate until the CA-signed one is
			// pushed (SPEC 4.2).
			crt, err := gw.SelfSigned(k, *cn, names, nil, 30)
			if err != nil {
				die("%v", err)
			}
			if err := gw.WriteFileAtomic(filepath.Join(dd, gw.LDAPSCrt), crt); err != nil {
				die("%v", err)
			}
			csr, err := gw.CSR(k, *cn, names)
			if err != nil {
				die("%v", err)
			}
			if err := gw.WriteFileAtomic(filepath.Join(dd, gw.LDAPSCSR), csr); err != nil {
				die("%v", err)
			}
		}
		printPin(dd)
	case "csr":
		if *cn == "" {
			die("csr needs --cn")
		}
		k, err := gw.LoadKey(filepath.Join(dd, gw.LDAPSKey))
		if err != nil {
			die("%v", err)
		}
		csr, err := gw.CSR(k, *cn, append([]string{*cn}, splitList(*dns)...))
		if err != nil {
			die("%v", err)
		}
		if err := gw.WriteFileAtomic(filepath.Join(dd, gw.LDAPSCSR), csr); err != nil {
			die("%v", err)
		}
		os.Stdout.Write(csr)
	case "pin":
		printPin(dd)
	case "pair":
		if *signKey == "" || *clientPin == "" {
			die("pair needs --sign-key and --client-pin")
		}
		// The running service reads the pairing only at start: pairing beside it would change nothing until a
		// restart (a leaked old key would keep working). So it is refused while the service runs.
		if lk, err := lockData(dd); err != nil {
			die("%v", err)
		} else {
			defer lk.Close()
		}
		a, err := gw.New(boot, os.Stdout)
		if err != nil {
			die("%v", err)
		}
		if err := a.SetPairing(&push.Pairing{SignKeys: []string{*signKey}, ClientPins: []string{*clientPin}}); err != nil {
			die("%v", err)
		}
		a.Log.Emit("notice", "pairing_changed", "by", "cli")
		a.Log.Close()
		a.Store.Close()
		fmt.Println("paired")
	case "check":
		fmt.Printf("config ok: ldaps=%v push=%s data=%s\n", boot.LDAPSListen, boot.PushListen, dd)
	case "run":
		debug.SetMemoryLimit(1400 << 20) // the unit's MemoryMax is 2 GiB: collect earlier rather than be killed
		lk, err := lockData(dd)
		if err != nil {
			die("%v", err)
		}
		defer lk.Close()
		a, err := gw.New(boot, os.Stdout)
		if err != nil {
			die("%v", err)
		}
		ctx, stop := signal.NotifyContext(context.Background(), syscall.SIGTERM, syscall.SIGINT)
		defer stop()
		hup := make(chan os.Signal, 1)
		signal.Notify(hup, syscall.SIGHUP)
		go func() {
			for range hup {
				a.ReloadCerts()
			}
		}()
		if err := a.Run(ctx); err != nil {
			die("%v", err)
		}
	default:
		die("unknown command %q", cmd)
	}
}

func printPin(dd string) {
	b, err := os.ReadFile(filepath.Join(dd, gw.PushCert))
	if err != nil {
		die("%v", err)
	}
	pin, err := gw.Pin(b)
	if err != nil {
		die("%v", err)
	}
	fmt.Printf("push certificate pin (enter it in the Zimbra admin console): %s\n", pin)
}

// lockData takes the data directory's lock: one running gateway at a time, and no pairing beside a running one.
func lockData(dd string) (*os.File, error) {
	if os.Geteuid() == 0 {
		// Files made by root here would keep the service user out (and root would follow planted links).
		return nil, fmt.Errorf("run this as the service user: su -s /bin/sh jtzbrdir -c '...'")
	}
	f, err := os.OpenFile(filepath.Join(dd, ".lock"), os.O_CREATE|os.O_RDWR|syscall.O_NOFOLLOW|syscall.O_CLOEXEC, 0o600)
	if err != nil {
		return nil, fmt.Errorf("lock file: %w", err)
	}
	var st, dst syscall.Stat_t
	if syscall.Fstat(int(f.Fd()), &st) != nil || syscall.Stat(dd, &dst) != nil || st.Mode&syscall.S_IFMT != syscall.S_IFREG || st.Uid != dst.Uid {
		f.Close()
		return nil, fmt.Errorf("lock file %s is not a regular file owned by the data directory's owner", filepath.Join(dd, ".lock"))
	}
	if err := syscall.Flock(int(f.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		f.Close()
		if err == syscall.EWOULDBLOCK {
			return nil, fmt.Errorf("the gateway service is running (stop it first: systemctl stop jt-zbr-dir-gw, then start it again after this command)")
		}
		return nil, fmt.Errorf("lock file: %w", err)
	}
	return f, nil
}
