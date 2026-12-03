#!/bin/bash
# jt-zbr-pmg — install / upgrade on the PMG host (run as root ON the PMG host, from this directory).
# Installs exactly: /usr/local/sbin/jt-zbr-pmg, /etc/systemd/system/jt-zbr-pmg.socket,
# /etc/systemd/system/jt-zbr-pmg@.service, /etc/jt-zbr-pmg/jt-zbr-pmg.conf (kept if present).
# State: /var/lib/jt-zbr-pmg/clients (pinned client keys). No users, no resident daemon,
# no PMG configuration change. Then enroll the Zimbra client:  jt-zbr-pmg enroll <name> <cert.pem>
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
install -m 0755 -o root -g root "$HERE"/jt-zbr-pmg /usr/local/sbin/jt-zbr-pmg
install -m 0644 "$HERE"/jt-zbr-pmg.socket "$HERE"/jt-zbr-pmg@.service /etc/systemd/system/
install -d -m 0755 /etc/jt-zbr-pmg
[ -e /etc/jt-zbr-pmg/jt-zbr-pmg.conf ] || install -m 0644 "$HERE"/jt-zbr-pmg.conf /etc/jt-zbr-pmg/jt-zbr-pmg.conf
install -d -m 0700 /var/lib/jt-zbr-pmg
systemctl daemon-reload
systemctl enable jt-zbr-pmg.socket
systemctl restart jt-zbr-pmg.socket
systemctl --no-pager --lines=0 status jt-zbr-pmg.socket || true
