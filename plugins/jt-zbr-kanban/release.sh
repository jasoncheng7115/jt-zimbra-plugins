#!/bin/bash
# Build the release assets of jt-zbr-kanban into dist/release/:
#   jt-zbr-kanban-<ver>.tar.gz   pre-built package (Classic zimlet, and the Modern zimlet once it exists)
#   jt-zbr-kanban-install.sh     one-line installer with the package's SHA-256 built in
#   SHA256SUMS
# Version: ./VERSION (0.x.y, or 0.x.y-dev for local test builds). Needs Python 3; node for the core unit tests.
set -euo pipefail
cd "$(dirname "$0")"
V=$(cat VERSION)
[[ "$V" =~ ^[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,2}(-dev)?$ ]] || { echo "bad VERSION $V" >&2; exit 1; }
NUM=${V%-dev}

[ -f zimlet/build.py ] || { echo "zimlet/build.py is missing: the zimlet build is not there yet, nothing to package" >&2; exit 1; }
if [ -f zimlet/core/tests/run.js ]; then   # the unit tests are not part of the public tree
    node zimlet/core/tests/run.js >/dev/null || { echo "core unit tests failed" >&2; exit 1; }
fi
python3 zimlet/build.py >/dev/null
[ -f dist/jt_zbr_kanban.zip ] || { echo "zimlet/build.py did not create dist/jt_zbr_kanban.zip" >&2; exit 1; }
zipver() {  # zipver <zip> <xml name>: version attribute of the zimlet xml inside the zip
    python3 - "$1" "$2" <<'PY'
import re, sys, zipfile
m = re.search(r'<zimlet [^>]*version="([^"]+)"', zipfile.ZipFile(sys.argv[1]).read(sys.argv[2]).decode('utf-8'))
print(m.group(1) if m else '?')
PY
}
[ "$(zipver dist/jt_zbr_kanban.zip jt_zbr_kanban.xml)" = "$NUM" ] || { echo "Classic zimlet xml version != $NUM" >&2; exit 1; }
ZIPS=(dist/jt_zbr_kanban.zip)
if [ -d zimlet/modern ] && [ "${JT_KANBAN_MODERN:-1}" != 0 ]; then   # Modern: in every release (JT_KANBAN_MODERN=0: Classic only, local tests)
    [ -f dist/jt_zbr_kanban_modern.zip ] || { echo "zimlet/modern exists but dist/jt_zbr_kanban_modern.zip was not built" >&2; exit 1; }
    [ "$(zipver dist/jt_zbr_kanban_modern.zip jt_zbr_kanban_modern.xml)" = "$NUM" ] || { echo "Modern zimlet xml version != $NUM" >&2; exit 1; }
    ZIPS+=(dist/jt_zbr_kanban_modern.zip)
else
    echo "note: no Modern zimlet yet (zimlet/modern/) - the package has the Classic zimlet only" >&2
fi

OUT=dist/release; STAGE=$(mktemp -d); P="$STAGE/jt-zbr-kanban-$V"
trap 'rm -rf "$STAGE"' EXIT
rm -rf "$OUT"; mkdir -p "$OUT" "$P/zimbra"
echo "$V" > "$P/VERSION"
cp ../_repo-root/LICENSE "$P/" 2>/dev/null || cp LICENSE "$P/" 2>/dev/null || { echo "LICENSE not found" >&2; exit 1; }
cp "${ZIPS[@]}" "$P/zimbra/"
cat > "$P/README.txt" <<TXT
jt-zbr-kanban $V - Kanban board and Gantt chart over Zimbra Tasks (Classic and Modern web client), zimlets only.
Install with jt-zbr-kanban-install.sh (see the project page):
https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-kanban
TXT
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$(git -C ../github log -1 --format=%ct 2>/dev/null || date +%s)" \
    -czf "$OUT/jt-zbr-kanban-$V.tar.gz" -C "$STAGE" "jt-zbr-kanban-$V"
SHA=$(sha256sum "$OUT/jt-zbr-kanban-$V.tar.gz" | cut -d' ' -f1)
sed -e "s/@VERSION@/$V/g" -e "s/@SHA256@/$SHA/g" installer/jt-zbr-kanban-install.sh.in > "$OUT/jt-zbr-kanban-install.sh"
chmod 755 "$OUT/jt-zbr-kanban-install.sh"
bash -n "$OUT/jt-zbr-kanban-install.sh"
(cd "$OUT" && sha256sum "jt-zbr-kanban-$V.tar.gz" jt-zbr-kanban-install.sh > SHA256SUMS)
ls -la "$OUT"; cat "$OUT/SHA256SUMS"
