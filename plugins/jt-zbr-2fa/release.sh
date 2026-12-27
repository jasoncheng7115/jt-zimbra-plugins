#!/bin/bash
# Build the release assets of jt-zbr-2fa into dist/release/:
#   jt-zbr-2fa-<ver>.tar.gz   pre-built package (extension jar, zimlets, check script)
#   jt-zbr-2fa-install.sh     one-line installer with the package's SHA-256 built in
#   SHA256SUMS
# Version: ./VERSION (x.y.z, or x.y.z-dev for local test builds). Needs JDK 17 and extension/lib-compile/.
set -euo pipefail
cd "$(dirname "$0")"
V=$(cat VERSION)
[[ "$V" =~ ^[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,2}(-dev)?$ ]] || { echo "bad VERSION $V" >&2; exit 1; }
sed -i "s/^Implementation-Version: .*/Implementation-Version: $V/" extension/MANIFEST.MF

extension/build.sh >/dev/null
if [ -x tests/run_unit.sh ]; then   # the unit tests are not part of the public tree
    tests/run_unit.sh >/dev/null || { echo "unit tests failed" >&2; exit 1; }
fi
python3 build_zimlets.py >/dev/null

OUT=dist/release; STAGE=$(mktemp -d); P="$STAGE/jt-zbr-2fa-$V"
rm -rf "$OUT"; mkdir -p "$OUT" "$P/zimbra"
echo "$V" > "$P/VERSION"
cp ../LICENSE "$P/" 2>/dev/null || cp LICENSE "$P/" 2>/dev/null || cp ../jt-zbr-pmg/LICENSE "$P/"
cp dist/jt-zbr-2fa.jar dist/jt_zbr_2fa_admin.zip dist/jt_zbr_2fa.zip installer/jt-zbr-2fa-check.sh "$P/zimbra/"
cat > "$P/README.txt" <<TXT
jt-zbr-2fa $V - two-factor login for Zimbra Open Source Edition.
Install with jt-zbr-2fa-install.sh (see the project page):
https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-2fa
TXT
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$(git -C .. log -1 --format=%ct 2>/dev/null || date +%s)" \
    -czf "$OUT/jt-zbr-2fa-$V.tar.gz" -C "$STAGE" "jt-zbr-2fa-$V"
rm -rf "$STAGE"
SHA=$(sha256sum "$OUT/jt-zbr-2fa-$V.tar.gz" | cut -d' ' -f1)
sed -e "s/@VERSION@/$V/g" -e "s/@SHA256@/$SHA/g" installer/jt-zbr-2fa-install.sh.in > "$OUT/jt-zbr-2fa-install.sh"
chmod 755 "$OUT/jt-zbr-2fa-install.sh"
bash -n "$OUT/jt-zbr-2fa-install.sh"
(cd "$OUT" && sha256sum "jt-zbr-2fa-$V.tar.gz" jt-zbr-2fa-install.sh > SHA256SUMS)
ls -la "$OUT"
