#!/bin/bash
# Build the release assets of jt-zbr-pmg into dist/release/:
#   jt-zbr-pmg-<ver>.tar.gz   pre-built package (extension jar, zimlet zip, PMG component, templates)
#   jt-zbr-pmg-install.sh     one-line installer with the package's SHA-256 built in
#   SHA256SUMS
# Version: ./VERSION. Needs JDK 17 and the Zimbra jars in extension/lib-compile/ (or run on a Zimbra server).
set -euo pipefail
cd "$(dirname "$0")"
V=$(cat VERSION)
# semantic version MAJOR.MINOR.PATCH (0.8.3, 1.0.0, 1.2.10 ...)
[[ "$V" =~ ^(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$ ]] || { echo "bad VERSION $V" >&2; exit 1; }
grep -q "version=\"$V\"" zimlet-classic/jt_zbr_pmg/jt_zbr_pmg.xml || { echo "zimlet xml version != $V" >&2; exit 1; }
# The extension has its own version (extension/VERSION): bump it only when extension code changes,
# so upgrades that do not touch the extension never restart mailboxd.
EV=$(cat extension/VERSION)
[[ "$EV" =~ ^(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$ ]] || { echo "bad extension/VERSION $EV" >&2; exit 1; }
sed -i "s/^Implementation-Version: .*/Implementation-Version: $EV/" extension/MANIFEST.MF
VLINE="my \$VERSION   = '$V';   # set by release.sh"
sed -i "s|^my .VERSION   = .*|$VLINE|" pmg/jt-zbr-pmg
grep -qF "$VLINE" pmg/jt-zbr-pmg || { echo "could not stamp version into pmg/jt-zbr-pmg" >&2; exit 1; }
ZLINE="JtZbrPmg.VERSION = \"$V\";   // set by release.sh"
sed -i "s|^JtZbrPmg.VERSION = .*|$ZLINE|" zimlet-classic/jt_zbr_pmg/jt_zbr_pmg.js
grep -qF "$ZLINE" zimlet-classic/jt_zbr_pmg/jt_zbr_pmg.js || { echo "could not stamp version into the Classic zimlet" >&2; exit 1; }

extension/build.sh >/dev/null
if [ -x tests/run_unit.sh ]; then   # the unit tests are not part of the public tree
    tests/run_unit.sh >/dev/null || { echo "unit tests failed" >&2; exit 1; }
fi
zimlet-classic/build.sh >/dev/null
grep -q "version=\"$V\"" zimlet-modern/jt_zbr_pmg_modern/jt_zbr_pmg_modern.xml || { echo "modern zimlet xml version != $V" >&2; exit 1; }
python3 zimlet-modern/build.py >/dev/null
python3 zimlet-admin/build.py >/dev/null   # Administration Console page (version from ./VERSION)

OUT=dist/release; STAGE=$(mktemp -d); P="$STAGE/jt-zbr-pmg-$V"
rm -rf "$OUT"; mkdir -p "$OUT" "$P/zimbra" "$P/pmg"
echo "$V" > "$P/VERSION"
cp ../../LICENSE "$P/" 2>/dev/null || cp LICENSE "$P/" 2>/dev/null || true
cp dist/jt-zbr-pmg.jar dist/jt_zbr_pmg.zip dist/jt_zbr_pmg_modern.zip dist/jt_zbr_pmg_admin.zip extension/config.properties "$P/zimbra/"
cp pmg/jt-zbr-pmg pmg/jt-zbr-pmg-sso.socket pmg/jt-zbr-pmg-api.socket pmg/jt-zbr-pmg.slice 'pmg/jt-zbr-pmg@.service' pmg/jt-zbr-pmg.conf "$P/pmg/"
chmod 755 "$P/pmg/jt-zbr-pmg"
cat > "$P/README.txt" <<TXT
jt-zbr-pmg $V — Zimbra (Classic and Modern web client) integration for Proxmox Mail Gateway.
Install with jt-zbr-pmg-install.sh (see the project page):
https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-pmg
TXT
# reproducible-ish tarball: fixed owner, sorted, fixed mtime
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$(git -C ../.. log -1 --format=%ct 2>/dev/null || date +%s)" \
    -czf "$OUT/jt-zbr-pmg-$V.tar.gz" -C "$STAGE" "jt-zbr-pmg-$V"
rm -rf "$STAGE"
SHA=$(sha256sum "$OUT/jt-zbr-pmg-$V.tar.gz" | cut -d' ' -f1)
sed -e "s/@VERSION@/$V/g" -e "s/@SHA256@/$SHA/g" installer/jt-zbr-pmg-install.sh.in > "$OUT/jt-zbr-pmg-install.sh"
chmod 755 "$OUT/jt-zbr-pmg-install.sh"
bash -n "$OUT/jt-zbr-pmg-install.sh"
(cd "$OUT" && sha256sum jt-zbr-pmg-$V.tar.gz jt-zbr-pmg-install.sh > SHA256SUMS)
ls -la "$OUT"; cat "$OUT/SHA256SUMS"
