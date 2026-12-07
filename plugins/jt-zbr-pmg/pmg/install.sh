#!/bin/bash
# jt-zbr-pmg — install / upgrade on the PMG host (run as root ON the PMG host, from this directory).
# Normally jt-zbr-pmg-install.sh does this (and prints the enrolment command); this script is the manual way.
# Installs exactly: /usr/local/sbin/jt-zbr-pmg, /etc/systemd/system/jt-zbr-pmg-{sso,api}.socket,
# /etc/systemd/system/jt-zbr-pmg-{sso,api}@.service, /etc/systemd/system/jt-zbr-pmg.slice,
# /etc/jt-zbr-pmg/jt-zbr-pmg.conf (kept if present) and the address filters of the sockets (jt-zbr-pmg apply-allow).
# State: /var/lib/jt-zbr-pmg (pinned client keys, domain lists). No users, no resident daemon.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
install -m 0755 -o root -g root "$HERE"/jt-zbr-pmg /usr/local/sbin/jt-zbr-pmg
if [ -f /etc/systemd/system/jt-zbr-pmg.socket ]; then   # before 1.0: one socket for both ports
    systemctl disable --now jt-zbr-pmg.socket 2>/dev/null || true
    rm -f /etc/systemd/system/jt-zbr-pmg.socket /etc/systemd/system/jt-zbr-pmg@.service
fi
install -m 0644 "$HERE"/jt-zbr-pmg-sso.socket "$HERE"/jt-zbr-pmg-api.socket "$HERE"/jt-zbr-pmg.slice /etc/systemd/system/
install -m 0644 "$HERE"/jt-zbr-pmg@.service /etc/systemd/system/jt-zbr-pmg-sso@.service
install -m 0644 "$HERE"/jt-zbr-pmg@.service /etc/systemd/system/jt-zbr-pmg-api@.service
install -d -m 0755 /etc/jt-zbr-pmg
[ -e /etc/jt-zbr-pmg/jt-zbr-pmg.conf ] || install -m 0644 "$HERE"/jt-zbr-pmg.conf /etc/jt-zbr-pmg/jt-zbr-pmg.conf
install -d -m 0700 /var/lib/jt-zbr-pmg
/usr/local/sbin/jt-zbr-pmg apply-allow --no-restart
systemctl daemon-reload
systemctl enable jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
systemctl restart jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket
systemctl --no-pager --lines=0 status jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket || true
