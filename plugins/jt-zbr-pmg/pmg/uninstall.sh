#!/bin/bash
# jt-zbr-pmg — remove from the PMG host. PMG itself is untouched; open PMG sessions just expire.
set -uo pipefail
systemctl disable --now jt-zbr-pmg.socket 2>/dev/null
rm -f /etc/systemd/system/jt-zbr-pmg.socket /etc/systemd/system/jt-zbr-pmg@.service /usr/local/sbin/jt-zbr-pmg
systemctl daemon-reload
rm -rf /run/jt-zbr-pmg
echo "kept /etc/jt-zbr-pmg/ and /var/lib/jt-zbr-pmg/ (pinned keys); remove manually if wanted"
