#!/usr/bin/python3 -I
"""jt-zbr-sso-undo: puts back the login a mail domain had before jt-zbr-sso (installed by jt-zbr-sso-install.sh).

For the case that nobody can log in and the Administration Console cannot help. It works without the extension: it only
reads /opt/zimbra/conf/jt-zbr-sso/settings.json, writes the domain's own settings in LDAP, and marks the domain as off.

    jt-zbr-sso-undo                  show the domains that log in through the identity provider
    jt-zbr-sso-undo <domain> ...     put these back
    jt-zbr-sso-undo --all            put all back
"""
import json
import re
import shlex
import subprocess
import sys

CONF = "/opt/zimbra/conf/jt-zbr-sso/settings.json"
KEYS = ("zimbraAuthMech", "zimbraAuthMechAdmin", "zimbraAuthFallbackToLocal", "zimbraWebClientLoginURL", "zimbraWebClientLogoutURL")
OURS = "custom:jt-zbr-sso"


def zimbra(*words, text=None):
    try:
        p = subprocess.run(["su", "-", "zimbra", "-c", " ".join(shlex.quote(w) for w in words)],
                           input=text, capture_output=True, encoding="utf-8", errors="replace", timeout=300)
    except subprocess.TimeoutExpired:
        return 124, "", "no answer within 5 minutes"
    return p.returncode, p.stdout, p.stderr


def zmprov(*words):
    """-l: straight to LDAP, also when mailboxd is down"""
    code, out, err = zimbra("/opt/zimbra/bin/zmprov", "-l", *words)
    if code:
        raise SystemExit("zmprov %s: %s" % (words[0], err.strip()))
    return out


def stored():
    code, out, _ = zimbra("head", "-c", "4194304", CONF)
    if code:
        return {}
    try:
        known = json.loads(out)["domains"]
        good = {d: x for d, x in known.items() if isinstance(x, dict)}
    except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
        known, good = None, {}
    if known is None or len(good) < len(known):
        print("WARNING: settings.json is damaged: the old login has to be guessed", file=sys.stderr)
    return good


def ours(names):
    """-> the domains of these that use jt-zbr-sso, and those that could not be read"""
    found, unread = [], []
    for d in names:
        if not re.fullmatch(r"[A-Za-z0-9._-]{1,253}", d):
            continue
        try:
            if re.search(r"^zimbraAuthMech: %s$" % OURS, zmprov("gd", d, "zimbraAuthMech"), re.M):
                found.append(d)
        except SystemExit as e:   # the others must not wait for this one
            if "NO_SUCH_DOMAIN" not in str(e):
                print("ERROR: %s: %s" % (d, e), file=sys.stderr)
                unread.append(d)
    return found, unread


def undo(domain, before):
    now = zmprov("gd", domain, *KEYS)
    change = []
    for k in KEYS:
        v = before.get(k, "")
        if not isinstance(v, str) or len(v) > 2000 or k == "zimbraAuthFallbackToLocal" and v not in ("", "TRUE", "FALSE"):
            v = ""
        if k == "zimbraAuthMechAdmin" and v not in ("", "zimbra", "ldap", "ad"):
            continue   # of another kind: jt-zbr-sso has not changed it
        if k == "zimbraAuthMech":
            admins = re.search(r"^zimbraAuthMechAdmin: (zimbra|ldap|ad)$", now, re.M)
            if not before:   # not known here: the check of the administrators is the one the domain had
                print("WARNING: %s: the old settings are not on this server, using the login of the administrators (%s)"
                      % (domain, admins.group(1) if admins else "none set: zimbra"), file=sys.stderr)
                v = admins.group(1) if admins else "zimbra"
            v = v if v in ("zimbra", "ldap", "ad") else "zimbra"
        elif not before and k in ("zimbraAuthMechAdmin", "zimbraAuthFallbackToLocal"):
            continue   # not known: leave it
        if v or re.search("^%s: " % k, now, re.M):
            change += [k, v]
    zmprov("md", domain, *change)
    print("%s: %s" % (domain, ", ".join("%s=%s" % (k, v or "(none)") for k, v in zip(change[::2], change[1::2]))))


def hosts(domain, added):
    """the hosts of SAML providers that jt-zbr-sso allowed to send forms"""
    if zimbra("/opt/zimbra/bin/zmprov", "-l", "gd", domain, "zimbraDomainName")[0]:
        raise SystemExit("this domain cannot be read, nothing changed there")   # deleted, a new name, or LDAP does not answer
    there = re.findall(r"^zimbraCsrfAllowedRefererHosts: (.*)$", zmprov("gd", domain, "zimbraCsrfAllowedRefererHosts"), re.M)
    gone = [h for h in added if isinstance(h, str) and h in there]
    for h in gone:
        zmprov("md", domain, "-zimbraCsrfAllowedRefererHosts", h)
    if gone:
        print("%s: no longer allowed to send forms: %s" % (domain, ", ".join(gone)))


def main(args):
    if args and args[0] in ("-h", "--help"):
        print(__doc__.strip())
        return 0
    everything = args == ["--all"]
    found, failed = ours(sorted(set(args)) if args and not everything else zmprov("gad").split())
    if not args:
        print("\n".join(found) if found else "No domain logs in through jt-zbr-sso.")
        return 1 if failed else 0
    if not everything:
        other = sorted(set(args) - set(found) - set(failed))
        if other:
            raise SystemExit("not a domain that logs in through jt-zbr-sso: " + ", ".join(repr(x) for x in other))
    known = stored()
    more = [d for d in known if everything and isinstance(known[d].get("referers"), list) and known[d]["referers"]
            and re.fullmatch(r"[a-z0-9._-]{1,253}", d)]
    for d in found:
        before = (known.get(d) or {}).get("before")
        try:
            undo(d, before if isinstance(before, dict) else {})
        except SystemExit as e:   # the others must not wait for this one
            print("ERROR: %s: %s" % (d, e), file=sys.stderr)
            failed.append(d)
            continue
        if d in known:
            known[d].update(mode="off", before={})
    for d in (set(found) | set(more)) - set(failed):
        if isinstance((known.get(d) or {}).get("referers"), list) and known[d]["referers"]:
            try:
                hosts(d, known[d]["referers"])
                known[d]["referers"] = []
            except SystemExit as e:
                print("WARNING: %s: %s" % (d, e), file=sys.stderr)
    if (found or more) and known:
        code, _, err = zimbra("sh", "-c", 'umask 077; cat > "$1.new" && mv -f "$1.new" "$1"', "sh", CONF,
                              text=json.dumps({"domains": known}, indent=1, ensure_ascii=False) + "\n")
        if code:
            print("WARNING: settings.json not updated: " + err.strip(), file=sys.stderr)
    if found or more or failed:
        # a running mailboxd remembers domains; when it is down there is nothing to flush
        zimbra("/opt/zimbra/bin/zmprov", "fc", "-a", "domain")
        if failed:
            print("NOT put back: " + ", ".join(failed), file=sys.stderr)
            return 1
        print("Done. Zimbra's login page can keep the old address for up to an hour; a restart of mailboxd ends that.")
        print("A mailboxd that is running shows these domains as switched on until it restarts, or until they are set to Off there.")
    else:
        print("Nothing to do.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
