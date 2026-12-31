#!/bin/bash
# Package the Classic zimlet into ../dist/jt_zbr_pmg.zip (files at the zip root, as zmzimletctl expects).
# Uses `zip` if installed, otherwise Python's zipfile module.
set -euo pipefail
cd "$(dirname "$0")/jt_zbr_pmg"
mkdir -p ../../dist
OUT="$(cd ../../dist && pwd)/jt_zbr_pmg.zip"
rm -f "$OUT"
FILES="jt_zbr_pmg.xml jt_tabs.js jt_zbr_pmg.js jt_zbr_pmg_verdict.js jt_zbr_pmg_actions.js jt_zbr_pmg_path.js jt_zbr_pmg.css jt_zbr_pmg.properties jt_zbr_pmg_zh_TW.properties jt_zbr_pmg_ja.properties img/*.svg"
if command -v zip >/dev/null; then
    zip -q -X "$OUT" $FILES
else
    python3 -c 'import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as z:
    [z.write(f) for f in sys.argv[2:]]' "$OUT" $FILES
fi
echo "built $OUT"
