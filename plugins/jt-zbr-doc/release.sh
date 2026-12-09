#!/bin/bash
# Build the release assets of jt-zbr-doc into dist/release/:
#   jt-zbr-doc-<ver>.tar.gz   pre-built package (extension jar, settings page, Classic and Modern zimlets)
#   jt-zbr-doc-install.sh     one-line installer with the package's SHA-256 built in
#   SHA256SUMS
# Version: ./VERSION (x.y.z, or x.y.z-dev for local test builds). Needs JDK 17 and extension/lib-compile/.
set -euo pipefail
cd "$(dirname "$0")"
V=$(tr -d '[:space:]' < VERSION)
[[ "$V" =~ ^[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,2}(-dev)?$ ]] || { echo "bad VERSION $V" >&2; exit 1; }

extension/build.sh >/dev/null   # writes VERSION into the jar's MANIFEST (Implementation-Version)
if [ -x tests/run_unit.sh ]; then   # the unit tests are not part of the public tree
    tests/run_unit.sh >/dev/null || { echo "unit tests failed" >&2; exit 1; }
fi
python3 zimlet-admin/build.py >/dev/null
python3 zimlet/build.py >/dev/null
for f in dist/jt-zbr-doc.jar dist/jt_zbr_doc_admin.zip dist/jt_zbr_doc.zip dist/jt_zbr_doc_modern.zip; do
    [ -s "$f" ] || { echo "missing $f" >&2; exit 1; }
done
unzip -p dist/jt-zbr-doc.jar META-INF/MANIFEST.MF | grep -q "^Implementation-Version: $V" \
    || { echo "jar version is not $V" >&2; exit 1; }

OUT=dist/release; STAGE=$(mktemp -d); P="$STAGE/jt-zbr-doc-$V"
trap 'rm -rf "$STAGE"' EXIT
rm -rf "$OUT"; mkdir -p "$OUT" "$P/zimbra"
echo "$V" > "$P/VERSION"
for l in ../LICENSE LICENSE ../jt-zbr-ai/LICENSE ../jt-zbr-pmg/LICENSE; do
    if [ -f "$l" ]; then cp "$l" "$P/LICENSE"; break; fi
done
cp dist/jt-zbr-doc.jar dist/jt_zbr_doc_admin.zip dist/jt_zbr_doc.zip dist/jt_zbr_doc_modern.zip "$P/zimbra/"
cat > "$P/README.txt" <<TXT
jt-zbr-doc $V - view and edit Office files from Zimbra (Classic and Modern web client) on a document server
the administrator sets up (version 1: OxOOL through WOPI).
Install with jt-zbr-doc-install.sh (see the project page):
https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-doc
TXT
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$(git -C .. log -1 --format=%ct 2>/dev/null || date +%s)" \
    -czf "$OUT/jt-zbr-doc-$V.tar.gz" -C "$STAGE" "jt-zbr-doc-$V"
SHA=$(sha256sum "$OUT/jt-zbr-doc-$V.tar.gz" | cut -d' ' -f1)
sed -e "s/@VERSION@/$V/g" -e "s/@SHA256@/$SHA/g" installer/jt-zbr-doc-install.sh.in > "$OUT/jt-zbr-doc-install.sh"
chmod 755 "$OUT/jt-zbr-doc-install.sh"
bash -n "$OUT/jt-zbr-doc-install.sh"
(cd "$OUT" && sha256sum "jt-zbr-doc-$V.tar.gz" jt-zbr-doc-install.sh > SHA256SUMS)
ls -la "$OUT"
