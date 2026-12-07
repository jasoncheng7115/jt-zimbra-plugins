#!/bin/bash
# jt-zbr-pmg — remove from the PMG host (manual way; jt-zbr-pmg-install.sh --uninstall [--purge] does the same).
# Kept: /etc/jt-zbr-pmg/ (settings), /var/lib/jt-zbr-pmg/ (pinned Zimbra keys, domain lists) and the header action
# X-PMG-Spam-Info - run "jt-zbr-pmg remove-header" BEFORE this script to remove that one, and delete the two folders
# if they are no longer wanted.
set -uo pipefail
systemctl disable --now jt-zbr-pmg-sso.socket jt-zbr-pmg-api.socket jt-zbr-pmg.socket 2>/dev/null
rm -f /etc/systemd/system/jt-zbr-pmg-sso.socket /etc/systemd/system/jt-zbr-pmg-api.socket /etc/systemd/system/jt-zbr-pmg.slice \
      /etc/systemd/system/jt-zbr-pmg-sso@.service /etc/systemd/system/jt-zbr-pmg-api@.service \
      /etc/systemd/system/jt-zbr-pmg.socket /etc/systemd/system/jt-zbr-pmg@.service /usr/local/sbin/jt-zbr-pmg
rm -rf /etc/systemd/system/jt-zbr-pmg-sso.socket.d /etc/systemd/system/jt-zbr-pmg-api.socket.d
systemctl daemon-reload
rm -rf /run/jt-zbr-pmg
echo "kept /etc/jt-zbr-pmg/ and /var/lib/jt-zbr-pmg/ (pinned keys, domain lists) and the X-PMG-Spam-Info header action"
