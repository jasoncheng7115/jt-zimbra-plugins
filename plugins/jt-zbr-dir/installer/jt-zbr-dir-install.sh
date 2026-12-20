#!/bin/bash
# jt-zbr-dir installer (one script for every part; run as root).
#
#   bash jt-zbr-dir-install.sh                     Zimbra side: extension, keys, zimlets, restart mailboxd
#        [--cos NAME ...] [--all-cos] [--no-modern]  which COS get the user zimlet (default: those that had it;
#                                                  none on a first install: the feature is off until enabled)
#   bash jt-zbr-dir-install.sh --gateway --cn NAME Gateway on a separate host (mode A, recommended)
#        [--push-listen ADDR:PORT] --push-allow IP   the internal address it listens on and the Zimbra push server IP
#        [--ldaps-port 50636]                      LDAPS port for the mail programs (default 50636)
#   bash jt-zbr-dir-install.sh --gateway --local --cn NAME
#                                                  Gateway on this Zimbra host (mode B): push channel on 127.0.0.1 only
#   bash jt-zbr-dir-install.sh --pair-local        Mode B: pair the local gateway with this Zimbra host's keys and
#                                                  write the gateway address and pin into the settings
#   bash jt-zbr-dir-install.sh --pairing-info      Zimbra side: print the "jt-zbr-dir-gw pair" command for mode A
#   bash jt-zbr-dir-install.sh --uninstall-gateway Stop and remove the gateway (program, data, keys, service, user)
#   bash jt-zbr-dir-install.sh --adexport          Linux AD export tool: program, user, config template, systemd timer
#   bash jt-zbr-dir-install.sh --set-push-server NAME  Set the push server: on every other mailbox server (they forward
#                                                  the zimlet calls to it), or as recovery; NAME must be a mailbox server
#   bash jt-zbr-dir-install.sh --no-restart        Do not restart mailboxd (print the command instead)
#   bash jt-zbr-dir-install.sh --yes               Do not ask before restarting mailboxd
#
# The gateway runs as the systemd service jt-zbr-dir-gw.service under its own user jtzbrdir (never zimbra), starts
# at boot and restarts on failure. It never reads anything under /opt/zimbra.
set -euo pipefail
umask 077

HERE=$(cd "$(dirname "$0")" && pwd)
VERSION=$(tr -d ' \n' < "$HERE/VERSION")
ZB=/opt/zimbra
ZCONF=$ZB/conf/jt-zbr-dir
EXT=$ZB/lib/ext/jt-zbr-dir
GW_HOME=/opt/jt-zbr-dir-gw
GW_ETC=/etc/jt-zbr-dir-gw
GW_DATA=/var/lib/jt-zbr-dir-gw
GW_USER=jtzbrdir
UNIT=/etc/systemd/system/jt-zbr-dir-gw.service

say() { printf '\033[1m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[33mWARNING:\033[0m %s\n' "$*" >&2; }
die() { printf '\033[31mERROR:\033[0m %s\n' "$*" >&2; exit 1; }
usage() { sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

MODE=zimbra
PUSH_SERVER=""
LOCAL=0
CN=""
PUSH_LISTEN=""
PUSH_ALLOW=""
LDAPS_PORT=50636   # 0.1.1: was 636. 50636 does not clash with an LDAPS port 636 of Zimbra's own LDAP server and
                   # needs no CAP_NET_BIND_SERVICE (dropped below for ports >= 1024). An existing gw.json keeps its port.
RESTART=ask
COS_LIST=()
ALL_COS=0
NO_MODERN=0
# Options that take a value: a missing value is an error with a message (not a silent exit from set -e).
need() { if [ "$2" -lt 2 ]; then printf '\033[31mERROR:\033[0m %s needs a value\n' "$1" >&2; exit 1; fi; }
while [ $# -gt 0 ]; do
    case "$1" in
        --cn|--push-listen|--push-allow|--ldaps-port|--set-push-server|--cos) need "$1" $# ;;
    esac
    case "$1" in
        --gateway) MODE=gateway ;;
        --local) LOCAL=1 ;;
        --cn) CN=${2:-}; shift ;;
        --push-listen) PUSH_LISTEN=${2:-}; shift ;;
        --push-allow) PUSH_ALLOW=${2:-}; shift ;;
        --ldaps-port) LDAPS_PORT=${2:-}; shift ;;
        --pair-local) MODE=pair-local ;;
        --pairing-info) MODE=pairing-info ;;
        --uninstall-gateway) MODE=uninstall-gateway ;;
        --adexport) MODE=adexport ;;
        --set-push-server) MODE=set-push-server; PUSH_SERVER=${2-}; shift ;;
        --no-restart) RESTART=no ;;
        --cos) COS_LIST+=("${2:-}"); shift ;;
        --all-cos) ALL_COS=1 ;;
        --no-modern) NO_MODERN=1 ;;
        --yes) RESTART=yes ;;
        -h|--help) usage 0 ;;
        *) die "unknown option $1 (see --help)" ;;
    esac
    shift
done
[ "$(id -u)" = 0 ] || die "run as root"

HOST_RE='^[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?$'
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "bad VERSION file"

# Commands as another user run in a new session without root's terminal (setsid): code that user controls (login
# profile, zm* scripts) cannot push keystrokes into root's terminal (TIOCSTI) after the installer exits.
zm() { setsid -w su - zimbra -c "$*"; }
# Everything under /opt/zimbra/conf is written by the zimbra user itself, never by root: the directory is writable
# by zimbra, and root following a planted symlink there could overwrite any file on the host.
asz() { setsid -w runuser -u zimbra -- "$@"; }
asgw() { setsid -w runuser -u "$GW_USER" -- "$@"; }
nolink() { local p; for p in "$@"; do if [ -L "$p" ]; then die "refusing to use $p: it is a symbolic link"; fi; done; }
# Program files and the extension jar: put_file copies to a temporary file in the same directory with the final mode
# and owner and renames it over the old one in one step, so the final path holds either the complete old file or the
# complete new one (never a missing or half-written file, also when the installer is interrupted). TMPF is removed when
# the installer stops before the rename.
TMPF=""
cleanup_tmp() { if [ -n "$TMPF" ]; then rm -f -- "$TMPF"; TMPF=""; fi; }
trap cleanup_tmp EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
trap 'exit 129' HUP
put_file() {  # put_file MODE OWNER GROUP SRC DEST
    local dst=$5
    nolink "$dst"
    [ ! -d "$dst" ] || die "refusing to replace $dst: it is a directory"
    TMPF=$(mktemp "$(dirname -- "$dst")/.$(basename -- "$dst").XXXXXXXX") || die "cannot create a temporary file next to $dst"
    install -m "$1" -o "$2" -g "$3" "$4" "$TMPF" || die "cannot copy $4 to $TMPF"
    mv -fT -- "$TMPF" "$dst" || die "cannot rename $TMPF to $dst"
    TMPF=""
}
IP4_RE='^([0-9]{1,3}\.){3}[0-9]{1,3}$'
IP6_RE='^[0-9A-Fa-f:]+$'
valid_ip() { local a=$1; [[ "$a" =~ $IP4_RE ]] && return 0; [[ "$a" =~ $IP6_RE && "$a" == *:* ]] && return 0; return 1; }

# ---------------------------------------------------------------- gateway --

install_gateway() {
    [[ "$CN" =~ $HOST_RE ]] || die "--cn NAME is required: the host name clients use for LDAPS (for example ldap.example.com)"
    if ! [[ "$LDAPS_PORT" =~ ^[0-9]{1,5}$ ]] || [ "$LDAPS_PORT" -lt 1 ] || [ "$LDAPS_PORT" -gt 65535 ]; then die "bad --ldaps-port"; fi
    command -v systemctl >/dev/null || die "systemd is required"
    [ -x "$HERE/jt-zbr-dir-gw" ] || die "jt-zbr-dir-gw binary missing next to the installer"
    if [ "$LOCAL" = 1 ]; then
        PUSH_LISTEN=127.0.0.1:8636
        PUSH_ALLOW=127.0.0.1
        warn "mode B: the gateway shares this host with Zimbra. If it is ever compromised, the attacker is on the Zimbra host."
        warn "mode A (a separate VM in a DMZ) is recommended; see the documentation."
        if [ -f /proc/1/environ ] && grep -qa 'container=lxc' /proc/1/environ 2>/dev/null; then
            warn "this host is an LXC container: systemd IPAddressAllow/IPAddressDeny are ignored here; rely on the 127.0.0.1"
            warn "binding and a host firewall."
        fi
    fi
    [ -n "$PUSH_LISTEN" ] || die "--push-listen ADDR:PORT is required (the internal address only; never 0.0.0.0)"
    [ -n "$PUSH_ALLOW" ] || die "--push-allow IP is required (the Zimbra push server)"
    local lhost lport
    lport=${PUSH_LISTEN##*:}
    lhost=${PUSH_LISTEN%:*}
    lhost=${lhost#[}
    lhost=${lhost%]}
    if ! valid_ip "$lhost" || ! [[ "$lport" =~ ^[0-9]{1,5}$ ]] || [ "$lport" -lt 1 ] || [ "$lport" -gt 65535 ]; then
        die "--push-listen must be IP:PORT (an address literal of the internal interface)"
    fi
    # Any spelling of "all addresses" ([0::], [::0:0], ...) is refused (the gateway checks it again).
    # 0 = all addresses, 1 = one address, anything else = not an address Python accepts: refused too
    local unspec=0
    python3 -I -c '
import ipaddress, sys
try:
    a = ipaddress.ip_address(sys.argv[1])
except ValueError:
    sys.exit(2)
sys.exit(0 if (getattr(a, "ipv4_mapped", None) or a).is_unspecified else 1)' "$lhost" 2>/dev/null || unspec=$?
    [ "$unspec" = 1 ] || die "--push-listen must name one internal address (not all addresses)"
    local aip=${PUSH_ALLOW%/*}
    if [ "$aip" != "$PUSH_ALLOW" ] && ! [[ "${PUSH_ALLOW#*/}" =~ ^[0-9]{1,3}$ ]]; then die "bad --push-allow"; fi
    valid_ip "$aip" || die "bad --push-allow (an IP address, optionally /prefix)"
    # An existing gateway keeps its port: read it before the port check (that is the port the gateway will use). A
    # gw.json without ldaps_listen (written by hand) listened on 636 before 0.1.1: that port is written in explicitly,
    # so the new default (50636) does not move it silently.
    if [ -f "$GW_ETC/gw.json" ]; then
        local gp
        gp=$(python3 -I - "$GW_ETC/gw.json" <<'PY'
import json, os, sys
p = sys.argv[1]
try:
    c = json.load(open(p))
except (OSError, ValueError) as e:
    sys.stderr.write("cannot read %s: %s\n" % (p, e))
    sys.exit(2)
l = c.get("ldaps_listen") if isinstance(c, dict) else None
if not l:
    c["ldaps_listen"] = [":636"]
    tmp = p + ".tmp"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o640)
    with os.fdopen(fd, "w") as f:
        json.dump(c, f, indent=2)
        f.write("\n")
    st = os.stat(p)
    os.chown(tmp, st.st_uid, st.st_gid)
    os.replace(tmp, p)
    sys.stderr.write("NOTE: %s had no ldaps_listen; the port it used so far (636) is now written in\n" % p)
    l = [":636"]
print(min(int(str(x).rsplit(":", 1)[1]) for x in l))
PY
) || die "$GW_ETC/gw.json cannot be read (see above): fix or remove it, nothing was changed"
        [[ "$gp" =~ ^[0-9]{1,5}$ ]] || die "cannot tell the LDAPS port of $GW_ETC/gw.json"
        [ "$gp" = "$LDAPS_PORT" ] || say "Existing gateway configuration: LDAPS port $gp kept (--ldaps-port applies to new installations only)"
        LDAPS_PORT=$gp
    fi
    if ss -ltn "( sport = :$LDAPS_PORT )" 2>/dev/null | grep -q LISTEN && ! systemctl is-active -q jt-zbr-dir-gw; then
        die "port $LDAPS_PORT is in use: choose another free port with --ldaps-port (for example 50637)."
    fi

    say "Gateway user and directories"
    id "$GW_USER" >/dev/null 2>&1 || useradd --system --home-dir "$GW_DATA" --no-create-home --shell /usr/sbin/nologin "$GW_USER"
    if id -nG "$GW_USER" | tr ' ' '\n' | grep -qx zimbra; then die "$GW_USER must not be in the zimbra group"; fi
    install -d -m 0755 -o root -g root "$GW_HOME" "$GW_HOME/bin"
    install -d -m 0750 -o root -g "$GW_USER" "$GW_ETC"
    install -d -m 0700 -o "$GW_USER" -g "$GW_USER" "$GW_DATA"
    # Upgrade: the new program must accept the existing configuration before the running gateway is stopped.
    nolink "$GW_HOME/bin/jt-zbr-dir-gw" "$GW_HOME/bin/jt-zbr-dir-gw.new"
    [ ! -d "$GW_HOME/bin/jt-zbr-dir-gw" ] && [ ! -d "$GW_HOME/bin/jt-zbr-dir-gw.new" ] || die "refusing to replace the gateway program: a directory is in the way"
    TMPF="$GW_HOME/bin/jt-zbr-dir-gw.new"   # (removed on any failure before the rename below)
    install -m 0755 -o root -g root "$HERE/jt-zbr-dir-gw" "$TMPF" || die "cannot copy the gateway program to $TMPF"
    if [ -f "$GW_ETC/gw.json" ] && ! asgw "$TMPF" check -c "$GW_ETC/gw.json" >/dev/null; then
        die "the new gateway program does not accept $GW_ETC/gw.json: nothing changed, the running gateway stays as it is"
    fi
    systemctl stop jt-zbr-dir-gw 2>/dev/null || true
    mv -fT -- "$TMPF" "$GW_HOME/bin/jt-zbr-dir-gw" || { systemctl start jt-zbr-dir-gw 2>/dev/null || true
        die "cannot rename $TMPF to $GW_HOME/bin/jt-zbr-dir-gw (the old gateway program was started again)"; }
    TMPF=""
    printf '%s\n' "$VERSION" > "$GW_HOME/VERSION"
    chmod 0644 "$GW_HOME/VERSION"

    if [ ! -f "$GW_ETC/gw.json" ]; then
        cat > "$GW_ETC/gw.json" <<EOF
{
  "ldaps_listen": [":$LDAPS_PORT"],
  "push_listen": "$PUSH_LISTEN",
  "push_allow": ["$PUSH_ALLOW"],
  "data_dir": "$GW_DATA"
}
EOF
    else
        warn "$GW_ETC/gw.json exists: kept as it is"
        # the port that file really uses decides the capability setting below (not --ldaps-port)
        p=$(python3 -I -c 'import json,sys
l=json.load(open(sys.argv[1])).get("ldaps_listen") or [":50636"]
print(min(int(str(x).rsplit(":",1)[1]) for x in l))' "$GW_ETC/gw.json" 2>/dev/null) && [[ "$p" =~ ^[0-9]{1,5}$ ]] && LDAPS_PORT=$p
    fi
    chown root:"$GW_USER" "$GW_ETC/gw.json"
    chmod 0640 "$GW_ETC/gw.json"
    asgw "$GW_HOME/bin/jt-zbr-dir-gw" check -c "$GW_ETC/gw.json" >/dev/null || die "configuration check failed"

    say "Gateway keys (created here; private keys never leave this host)"
    asgw "$GW_HOME/bin/jt-zbr-dir-gw" init -c "$GW_ETC/gw.json" --cn "$CN" | tail -1  # (umask 077 from the top is inherited)

    say "systemd service"
    install -m 0644 -o root -g root "$HERE/jt-zbr-dir-gw.service" "$UNIT"
    if [ "$LDAPS_PORT" -ge 1024 ]; then
        mkdir -p "$UNIT.d"
        printf '[Service]\nAmbientCapabilities=\nCapabilityBoundingSet=\n' > "$UNIT.d/no-bind-cap.conf"
        chmod 0644 "$UNIT.d/no-bind-cap.conf"
    else
        rm -f "$UNIT.d/no-bind-cap.conf"  # (only ours: other overrides of the administrator stay)
    fi
    systemctl daemon-reload
    systemctl enable jt-zbr-dir-gw >/dev/null 2>&1
    systemctl restart jt-zbr-dir-gw
    sleep 2
    systemctl is-active -q jt-zbr-dir-gw || { journalctl -u jt-zbr-dir-gw -n 20 --no-pager >&2; die "the service did not start"; }
    say "jt-zbr-dir-gw $VERSION is running (systemctl status jt-zbr-dir-gw; journalctl -u jt-zbr-dir-gw)"
    if command -v ufw >/dev/null 2>&1 || command -v firewall-cmd >/dev/null 2>&1; then
        say "Suggested firewall rules (not applied):"
        echo "    allow TCP $LDAPS_PORT from the internet (or the allowed countries / addresses)"
        echo "    allow TCP ${PUSH_LISTEN##*:} from $PUSH_ALLOW only"
    fi
    if [ "$LOCAL" = 0 ]; then
        say "Next: on the Zimbra push server run  bash jt-zbr-dir-install.sh --pairing-info  and run the printed"
        echo "    'jt-zbr-dir-gw pair ...' command here (the service is stopped for it and started again):"
        echo "    systemctl stop jt-zbr-dir-gw && su -s /bin/sh $GW_USER -c '$GW_HOME/bin/jt-zbr-dir-gw pair -c $GW_ETC/gw.json ...' && systemctl start jt-zbr-dir-gw"
        echo "    then enter the gateway address and this pin in the Administration Console:"
        asgw "$GW_HOME/bin/jt-zbr-dir-gw" pin -c "$GW_ETC/gw.json" | sed 's/^/    /'
    fi
}

uninstall_gateway() {
    say "Removing the gateway"
    systemctl disable --now jt-zbr-dir-gw 2>/dev/null || true
    rm -rf "$UNIT" "$UNIT.d"
    systemctl daemon-reload
    rm -rf "$GW_HOME" "$GW_ETC" "$GW_DATA"
    if id "$GW_USER" >/dev/null 2>&1; then userdel "$GW_USER" 2>/dev/null || true; fi
    say "Done. Remove the DNS record and firewall rules for the LDAPS port yourself."
}

# ------------------------------------------------------------ zimbra side --

zimbra_keys() {
    nolink "$ZB/conf" "$ZCONF" "$ZCONF/keys" "$ZCONF/events"
    asz install -d -m 0700 "$ZCONF" "$ZCONF/keys" "$ZCONF/events"
    local k=$ZCONF/keys
    if [ ! -f "$k/sign.key" ]; then
        say "Signing key (Ed25519) and push client certificate (ECDSA P-256)"
        local cn
        cn="jt-zbr-dir push $(hostname -f 2>/dev/null | tr -cd 'A-Za-z0-9.-' || true)"
        # shellcheck disable=SC2016 # expanded by the inner shell
        asz sh -c 'umask 077; set -e; cd "$1"
            openssl genpkey -algorithm ed25519 -out sign.key 2>/dev/null
            openssl pkey -in sign.key -pubout -out sign.pub 2>/dev/null
            openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-256 -nodes -days 730 -subj "/CN=$2" \
                -keyout client.key.tmp -out client.crt 2>/dev/null
            openssl pkcs8 -topk8 -nocrypt -in client.key.tmp -out client.key 2>/dev/null
            rm -f client.key.tmp' sh "$k" "$cn"
    fi
    # shellcheck disable=SC2016
    [ -f "$k/id.key" ] || asz sh -c 'umask 077; head -c 32 /dev/urandom > "$1"' sh "$k/id.key"
    asz chmod 0600 "$k/sign.key" "$k/sign.pub" "$k/client.key" "$k/client.crt" "$k/id.key"
}

pairing_values() {  # prints: <sign key base64> <client pin hex>
    local k=$ZCONF/keys
    local pub pin
    pub=$(asz openssl pkey -pubin -in "$k/sign.pub" -outform DER 2>/dev/null | tail -c 32 | base64 -w0)
    pin=$(asz openssl x509 -in "$k/client.crt" -outform DER | sha256sum | cut -d' ' -f1)
    printf '%s %s\n' "$pub" "$pin"
}

# 0.1.1 changed the default LDAPS port from 636 to 50636. On an upgrade from 0.1.0 whose config.json has no port
# (it was never saved), the old default is written in, so the values users see in the zimlet keep matching the
# gateway, which keeps its own gw.json. New installations (and later upgrades) use the stored value or the new default.
keep_ldaps_port() {
    local cfg=$ZCONF/config.json old=""
    nolink "$ZCONF" "$cfg"
    [ -f "$ZCONF/VERSION" ] && old=$(tr -d ' \n' < "$ZCONF/VERSION")
    [ "$old" = "0.1.0" ] && [ -f "$cfg" ] || return 0
    asz python3 -I - "$cfg" <<'PY' || die "$cfg cannot be read (see above): fix it or restore config.json.good, nothing was changed"
import json, os, sys
p = sys.argv[1]
try:
    c = json.load(open(p))
except (OSError, ValueError) as e:
    sys.stderr.write("cannot read %s: %s\n" % (p, e))
    sys.exit(2)
if isinstance(c, dict) and "ldaps_port" not in c:
    c["ldaps_port"] = 636
    c["rev"] = int(c.get("rev", 0)) + 1
    tmp = p + ".tmp"
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, "w") as f:
        json.dump(c, f)
    os.replace(tmp, p)
    print("==> LDAPS port 636 kept in the settings (the default of new installations is now 50636)")
PY
}

install_zimbra() {
    [ -d "$ZB" ] || die "Zimbra not found in $ZB (for the gateway on another host use --gateway)"
    [ -f "$HERE/jt-zbr-dir.jar" ] || die "jt-zbr-dir.jar missing next to the installer"
    zimbra_keys
    nolink "$ZCONF/VERSION"
    keep_ldaps_port   # (reads the VERSION of the installed copy: before it is replaced below)
    # shellcheck disable=SC2016
    printf '%s\n' "$VERSION" | asz sh -c 'umask 022; cat > "$1.tmp" && mv -f "$1.tmp" "$1"' sh "$ZCONF/VERSION"
    local changed=0
    if ! cmp -s "$HERE/jt-zbr-dir.jar" "$EXT/jt-zbr-dir.jar" 2>/dev/null; then
        say "Extension"
        nolink "$EXT" "$EXT/jt-zbr-dir.jar"
        # lib/ext is root's: the extension is installed root-owned and read-only for zimbra.
        install -d -m 0755 -o root -g root "$EXT"
        put_file 0644 root root "$HERE/jt-zbr-dir.jar" "$EXT/jt-zbr-dir.jar"
        changed=1
    fi
    install_zimlets
    if [ "$changed" = 1 ]; then
        case "$RESTART" in
            no) warn "restart mailboxd later: su - zimbra -c 'zmmailboxdctl restart'" ;;
            yes) say "Restarting mailboxd"; zm "zmmailboxdctl restart" >/dev/null ;;
            ask)
                ans=""
                read -r -p "Restart mailboxd now (about 1-2 minutes without mail service)? [y/N] " ans || ans=""
                if [[ "$ans" =~ ^[Yy] ]]; then say "Restarting mailboxd"; zm "zmmailboxdctl restart" >/dev/null
                else warn "restart mailboxd later: su - zimbra -c 'zmmailboxdctl restart'"; fi ;;
        esac
    fi
    say "jt-zbr-dir $VERSION installed on the Zimbra side"
}

# Zimlets: the user zimlet (Classic, plus Modern where the Modern web client exists) is enabled only for the COS
# chosen (SPEC 8.1: off by default); the Administration Console page is removed from every COS list (it is for
# global administrators only and needs no COS).
install_zimlets() {
    local zd=$ZCONF/zimlets c on w
    nolink "$zd"
    asz install -d -m 0700 "$zd"
    local -a all=() before=() want=()
    local cosout
    cosout=$(zm "zmprov -l gac") || die "cannot list the COS (zmprov -l gac failed)" # never treated as "no COS"
    while IFS= read -r c; do
        [ -z "$c" ] && continue
        if [[ "$c" =~ ^[A-Za-z0-9._-]{1,64}$ ]]; then all+=("$c"); else warn "skipping a COS with an unusual name"; fi
    done <<< "$cosout"
    for w in "${COS_LIST[@]}"; do [[ "$w" =~ ^[A-Za-z0-9._-]{1,64}$ ]] || die "bad COS name"; done
    # enabled = "z", "+z" or "!z" (as the extension counts it); "-z" is disabled
    had_cos() { zm "zmprov -l gc $1 zimbraZimletAvailableZimlets" | grep -qE "^zimbraZimletAvailableZimlets: [+!]?$2\$"; }
    for c in "${all[@]}"; do had_cos "$c" jt_zbr_dir && before+=("$c"); done
    if [ "$ALL_COS" = 1 ]; then want=("${all[@]}")
    elif [ ${#COS_LIST[@]} -gt 0 ]; then
        want=()
        for w in "${COS_LIST[@]}"; do  # matched to an existing COS (case does not matter); a typo stops here
            m=""; for c in "${all[@]}"; do [ "${c,,}" = "${w,,}" ] && m=$c; done
            [ -n "$m" ] || die "no COS named '$w' (existing: ${all[*]})"
            want+=("$m")
        done
    else want=("${before[@]}"); fi
    deploy() {  # deploy <zip name>
        [ -f "$HERE/$1" ] || return 1
        # shellcheck disable=SC2016
        asz sh -c 'umask 022; cat > "$1"' sh "$zd/$1" < "$HERE/$1"
        zm "zmzimletctl deploy $zd/$1" >/dev/null 2>&1
    }
    set_cos() {  # set_cos <zimlet>: enabled exactly for the wanted COS
        local z=$1
        for c in "${all[@]}"; do
            on=0; for w in "${want[@]}"; do [ "$w" = "$c" ] && on=1; done
            if [ $on = 1 ]; then had_cos "$c" "$z" || zm "zmprov mc $c +zimbraZimletAvailableZimlets +$z"
            else
                for v in $(zm "zmprov -l gc $c zimbraZimletAvailableZimlets" | sed -n -E "s/^zimbraZimletAvailableZimlets: ([+!]?$z)\$/\\1/p"); do
                    zm "zmprov mc $c -zimbraZimletAvailableZimlets '$v'" >/dev/null 2>&1 || true
                done
            fi
        done
        return 0
    }
    say "Zimlets"
    deploy jt_zbr_dir.zip || die "user zimlet deployment failed"
    set_cos jt_zbr_dir
    if [ ${#want[@]} -gt 0 ]; then say "Address-book password zimlet enabled for COS: ${want[*]}"
    else warn "zimlet deployed but enabled for no COS (re-run with --cos <name> or --all-cos to offer it to users)"; fi
    if [ "$NO_MODERN" = 1 ]; then
        say "Modern web client zimlet skipped (--no-modern)"
    elif [ -d "$ZB/jetty_base/webapps/zimbra/modern" ]; then
        if deploy jt_zbr_dir_modern.zip; then set_cos jt_zbr_dir_modern; say "Modern web client zimlet enabled for the same COS"
        else warn "Modern web client zimlet could not be deployed; the Classic web client is not affected"; fi
    else
        say "No Modern web client on this server: Classic web client only"
    fi
    if deploy jt_zbr_dir_admin.zip; then
        for c in "${all[@]}"; do
            for v in $(zm "zmprov -l gc $c zimbraZimletAvailableZimlets" | sed -n -E 's/^zimbraZimletAvailableZimlets: ([+!-]?jt_zbr_dir_admin)$/\1/p'); do
                zm "zmprov mc $c -zimbraZimletAvailableZimlets '$v'" >/dev/null 2>&1 || warn "could not remove the console page from COS $c"
            done
        done
        say "Administration Console page installed (Home > Configure > jt-zbr-dir; reload the console)"
    else
        warn "Administration Console page could not be deployed"
    fi
    zm "zmprov fc zimlet" >/dev/null 2>&1 || true
}

pair_local() {
    [ -x "$GW_HOME/bin/jt-zbr-dir-gw" ] || die "no local gateway: run --gateway --local first"
    [ -f "$ZCONF/keys/sign.pub" ] || die "no Zimbra-side keys: run the installer without options first"
    local vals pub pin gpin
    vals=$(pairing_values)
    pub=${vals% *}
    pin=${vals#* }
    systemctl stop jt-zbr-dir-gw
    trap 'systemctl start jt-zbr-dir-gw; cleanup_tmp' EXIT # the gateway is started again whatever happens below
    asgw "$GW_HOME/bin/jt-zbr-dir-gw" pair -c "$GW_ETC/gw.json" --sign-key "$pub" --client-pin "$pin" >/dev/null
    systemctl start jt-zbr-dir-gw
    trap cleanup_tmp EXIT
    gpin=$(asgw "$GW_HOME/bin/jt-zbr-dir-gw" pin -c "$GW_ETC/gw.json" | awk '{print $NF}')
    [[ "$gpin" =~ ^[0-9a-f]{64}$ ]] || die "could not read the gateway pin"
    local cfg=$ZCONF/config.json gport
    nolink "$ZCONF" "$cfg"
    # the local gateway's LDAPS port (the lowest one it listens on) for the settings, when they have none yet
    gport=$(python3 -I -c 'import json,sys
l=json.load(open(sys.argv[1])).get("ldaps_listen") or [":50636"]
print(min(int(str(x).rsplit(":",1)[1]) for x in l))' "$GW_ETC/gw.json" 2>/dev/null) || gport=""
    [[ "$gport" =~ ^[0-9]{1,5}$ ]] || gport=0
    asz python3 -I - "$cfg" "$gpin" "$gport" <<'PY'
import json, os, sys
p, pin, port = sys.argv[1], sys.argv[2], int(sys.argv[3])
c = {}
if os.path.isfile(p) and not os.path.islink(p):
    c = json.load(open(p))
c["gateway_url"] = "https://127.0.0.1:8636"
c["gateway_pin"] = pin
if "ldaps_port" not in c and 1 <= port <= 65535:
    c["ldaps_port"] = port
c["rev"] = int(c.get("rev", 0)) + 1  # an admin page opened before cannot save the old values back
tmp = p + ".tmp"
fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
with os.fdopen(fd, "w") as f:
    json.dump(c, f)
os.replace(tmp, p)
PY
    say "Paired: the Zimbra side pushes to https://127.0.0.1:8636 (pin $gpin)"
}

install_adexport() {
    command -v systemctl >/dev/null || die "systemd is required"
    [ -x "$HERE/jt-zbr-dir-adexport" ] || die "jt-zbr-dir-adexport binary missing next to the installer"
    local AX_HOME=/opt/jt-zbr-dir-adexport AX_ETC=/etc/jt-zbr-dir-adexport AX_USER=jtzbrdirad
    id "$AX_USER" >/dev/null 2>&1 || useradd --system --home-dir /var/lib/jt-zbr-dir-adexport --no-create-home --shell /usr/sbin/nologin "$AX_USER"
    install -d -m 0755 -o root -g root "$AX_HOME" "$AX_HOME/bin"
    install -d -m 0750 -o root -g "$AX_USER" "$AX_ETC"
    install -d -m 0700 -o "$AX_USER" -g "$AX_USER" /var/lib/jt-zbr-dir-adexport
    put_file 0755 root root "$HERE/jt-zbr-dir-adexport" "$AX_HOME/bin/jt-zbr-dir-adexport"
    if [ ! -f "$AX_ETC/adexport.json" ]; then
        local hn
        hn=$(hostname -s | tr -cd 'A-Za-z0-9._-' | cut -c1-40)
        cat > "$AX_ETC/adexport.json" <<CFG
{
  "name": "$hn-adexport",
  "directory": "ad",
  "ldap_url": "ldaps://dc1.example.com:636",
  "ldap_ca_file": "",
  "ldap_pin": "",
  "bind_dn": "svc-jtzbrdir@example.com",
  "password_file": "$AX_ETC/bind.pw",
  "base_ous": ["OU=Staff,DC=example,DC=com"],
  "exclude_ous": [],
  "zimbra_url": "https://mail.example.com:8443",
  "zimbra_ca_file": "",
  "zimbra_pin": "",
  "data_dir": "/var/lib/jt-zbr-dir-adexport"
}
CFG
        say "Edit $AX_ETC/adexport.json (directory: \"ad\" for Windows AD and Samba AD, \"ucs\" for Univention; LDAPS address, base OUs, Zimbra address and certificate pin)"
    fi
    chown root:"$AX_USER" "$AX_ETC/adexport.json"
    chmod 0640 "$AX_ETC/adexport.json"
    if [ ! -f "$AX_ETC/bind.pw" ]; then
        install -m 0600 -o "$AX_USER" -g "$AX_USER" /dev/null "$AX_ETC/bind.pw"
        say "Put the read-only AD service account's password into $AX_ETC/bind.pw (mode 600)"
    fi
    install -m 0644 -o root -g root "$HERE/jt-zbr-dir-adexport.service" /etc/systemd/system/jt-zbr-dir-adexport.service
    install -m 0644 -o root -g root "$HERE/jt-zbr-dir-adexport.timer" /etc/systemd/system/jt-zbr-dir-adexport.timer
    systemctl daemon-reload
    say "Then: 1) in the Administration Console add this host's address to the import allow list and create an"
    echo "    enrolment code; 2) run: runuser -u $AX_USER -- $AX_HOME/bin/jt-zbr-dir-adexport enroll -c $AX_ETC/adexport.json  (paste the code, Enter)"
    echo "    3) test: runuser -u $AX_USER -- $AX_HOME/bin/jt-zbr-dir-adexport check -c $AX_ETC/adexport.json"
    echo "    4) start the schedule: systemctl enable --now jt-zbr-dir-adexport.timer"
}

set_push_server() {
    local cfg=$ZCONF/config.json
    nolink "$ZCONF" "$cfg"
    [[ -z "$PUSH_SERVER" || "$PUSH_SERVER" =~ $HOST_RE ]] || die "bad server name"
    [ -n "$PUSH_SERVER" ] || PUSH_SERVER=$(zm zmhostname 2>/dev/null | tail -1)
    [[ "$PUSH_SERVER" =~ $HOST_RE ]] || die "cannot tell this server's name"
    if ! zm "zmprov -l gas mailbox" | grep -Fxqi "$PUSH_SERVER"; then
        die "$PUSH_SERVER is not a mailbox server (zmprov -l gas mailbox)"
    fi
    if [ "${PUSH_SERVER,,}" != "$(zm zmhostname 2>/dev/null | tail -1 | tr '[:upper:]' '[:lower:]')" ]; then
        say "this server now forwards the zimlet calls to $PUSH_SERVER (other mailbox servers need only this setting)"
        warn "if $PUSH_SERVER is to take over as the new push server: it keeps the keys, passwords and pairing, so copy $ZCONF there and re-pair the gateway there"
    fi
    asz python3 -I - "$cfg" "$PUSH_SERVER" <<'PY'
import json, os, sys
p, name = sys.argv[1], sys.argv[2]
c = json.load(open(p)) if os.path.isfile(p) and not os.path.islink(p) else {}
c["push_server"] = name.lower()
c["rev"] = int(c.get("rev", 0)) + 1
tmp = p + ".tmp"
fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW, 0o600)
with os.fdopen(fd, "w") as f:
    json.dump(c, f)
os.replace(tmp, p)
PY
    say "push_server set to '${PUSH_SERVER:-(this server)}'"
}

# The package directory must be root's: root installs units and programs from it, so a user who could write there
# (or swap a file between the check and the copy) would get root. Parents may be sticky world-writable (/tmp).
root_only() {  # path, "dir" or "file"
    local p=$1 st
    [ -e "$p" ] || die "package file $p missing"
    [ ! -L "$p" ] || die "refusing to install from $p: it is a symbolic link"
    st=$(stat -c '%u %a' -- "$p") || die "cannot read $p"
    [ "${st% *}" = 0 ] || die "refusing to install from $p: not owned by root (copy the package to a directory only root can write)"
    local m=$((8#${st#* }))
    if [ $((m & 8#022)) -ne 0 ] && { [ "$2" = file ] || [ $((m & 8#1000)) -eq 0 ]; }; then
        die "refusing to install from $p: writable by group or others"
    fi
}

# Check the files this mode installs against SHA256SUMS (catches a damaged or partly replaced copy; it is not a
# signature: whoever can change the files can change SHA256SUMS too, so the download source must be trusted).
verify_pkg() {
    local sums="$HERE/SHA256SUMS" f d need=(jt-zbr-dir-install.sh VERSION) lines=""
    case "$MODE" in
        zimbra) need+=(jt-zbr-dir.jar jt_zbr_dir.zip jt_zbr_dir_modern.zip jt_zbr_dir_admin.zip) ;;
        gateway) need+=(jt-zbr-dir-gw jt-zbr-dir-gw.service) ;;
        adexport) need+=(jt-zbr-dir-adexport jt-zbr-dir-adexport.service jt-zbr-dir-adexport.timer) ;;
    esac
    command -v sha256sum >/dev/null || die "sha256sum is required"
    root_only "$HERE" dir
    d=$(dirname "$HERE")
    while :; do root_only "$d" dir; [ "$d" = / ] && break; d=$(dirname "$d"); done
    root_only "$sums" file
    for f in "${need[@]}"; do
        root_only "$HERE/$f" file
        local l
        l=$(grep -E "^[0-9a-f]{64} [ *]${f//./\\.}\$" "$sums") || die "SHA256SUMS does not list $f"
        [ "$(printf '%s\n' "$l" | wc -l)" = 1 ] || die "SHA256SUMS lists $f more than once"
        lines+="$l"$'\n'
    done
    (cd "$HERE" && printf '%s' "$lines" | sha256sum --quiet --strict -c -) >/dev/null \
        || die "package files do not match SHA256SUMS: download the package again"
    say "package files match SHA256SUMS (${#need[@]} files, version $VERSION)"
}

case "$MODE" in
    adexport|gateway|zimbra) verify_pkg ;;
esac

case "$MODE" in
    set-push-server) set_push_server ;;
    adexport) install_adexport ;;
    gateway) install_gateway ;;
    uninstall-gateway) uninstall_gateway ;;
    pair-local) pair_local ;;
    pairing-info)
        vals=$(pairing_values)
        echo "On the gateway host run:"
        echo "  systemctl stop jt-zbr-dir-gw && su -s /bin/sh $GW_USER -c '$GW_HOME/bin/jt-zbr-dir-gw pair -c $GW_ETC/gw.json --sign-key ${vals% *} --client-pin ${vals#* }' && systemctl start jt-zbr-dir-gw" ;;
    zimbra) install_zimbra ;;
esac
