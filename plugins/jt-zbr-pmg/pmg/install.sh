#!/bin/bash
# jt-zbr-pmg — install / upgrade on the PMG host (run as root ON the PMG host, from this directory).
# Normally jt-zbr-pmg-install.sh does this (and prints the enrolment command); this script is the manual way.
# Installs exactly: /usr/local/sbin/jt-zbr-pmg, /etc/systemd/system/jt-zbr-pmg-{sso,api}.socket,
# /etc/systemd/system/jt-zbr-pmg-{sso,api}@.service, /etc/systemd/system/jt-zbr-pmg.slice,
# /etc/jt-zbr-pmg/jt-zbr-pmg.conf (kept if present) and the address filters of the sockets (jt-zbr-pmg apply-allow).
# State: /var/lib/jt-zbr-pmg (pinned client keys, domain lists). No users, no resident daemon.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
die() { echo "ERROR: $*" >&2; exit 1; }
# Files a running process may have open or start at any moment (the PMG program that every PMG connection starts, the systemd units) are never written in place: put_file copies
# to a temporary file in the same directory (a name without .jar, so it is never loaded) with the final mode and
# owner and renames it over the old one (one atomic step, a new inode; a running process keeps the old file until it
# ends). TMPF is removed when the installer stops before the rename.
TMPF=""
cleanup_tmp() { if [ -n "$TMPF" ]; then rm -f -- "$TMPF"; TMPF=""; fi; }
trap cleanup_tmp EXIT
trap 'exit 130' INT TERM HUP
put_file() {  # put_file MODE OWNER GROUP SRC DEST  (every step checked: also safe inside if / || where set -e is off)
    local dst=$5
    if [ -L "$dst" ]; then die "refusing to replace $dst: it is a symbolic link"; fi
    if [ -d "$dst" ]; then die "refusing to replace $dst: it is a directory"; fi
    TMPF=$(mktemp "$(dirname -- "$dst")/.$(basename -- "$dst").XXXXXXXX") || die "could not create a temporary file next to $dst"
    install -m "$1" -o "$2" -g "$3" -- "$4" "$TMPF" || die "could not write $dst"
    mv -fT -- "$TMPF" "$dst" || die "could not replace $dst"
    TMPF=""
}
# socket-activated: a connection during the upgrade starts either the old or the new program, never a half-written one
put_file 0755 root root "$HERE"/jt-zbr-pmg /usr/local/sbin/jt-zbr-pmg
if [ -f /etc/systemd/system/jt-zbr-pmg.socket ]; then   # before 1.0: one socket for both ports
    systemctl disable --now jt-zbr-pmg.socket 2>/dev/null || true
    rm -f /etc/systemd/system/jt-zbr-pmg.socket /etc/systemd/system/jt-zbr-pmg@.service
fi
for u in jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket jt-zbr-pmg.slice; do
    put_file 0644 root root "$HERE/$u" "/etc/systemd/system/$u"
done
put_file 0644 root root "$HERE"/jt-zbr-pmg@.service /etc/systemd/system/jt-zbr-pmg-sso@.service
put_file 0644 root root "$HERE"/jt-zbr-pmg@.service /etc/systemd/system/jt-zbr-pmg-api@.service
install -d -m 0755 /etc/jt-zbr-pmg
[ -e /etc/jt-zbr-pmg/jt-zbr-pmg.conf ] || install -m 0644 "$HERE"/jt-zbr-pmg.conf /etc/jt-zbr-pmg/jt-zbr-pmg.conf
install -d -m 0700 /var/lib/jt-zbr-pmg
/usr/local/sbin/jt-zbr-pmg apply-allow --no-restart
systemctl daemon-reload
systemctl enable jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
systemctl restart jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
echo "Domain lists of the enrolled Zimbra servers (a server without one that was enrolled before 1.0 is marked as legacy now):"
/usr/local/sbin/jt-zbr-pmg domains
systemctl --no-pager --lines=0 status jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket || true
