#!/bin/bash
# Package the Classic zimlet into ../dist/jt_zbr_pmg.zip (files at zip root, as zmzimletctl expects).
set -euo pipefail
cd "$(dirname "$0")/jt_zbr_pmg"
mkdir -p ../../dist
rm -f ../../dist/jt_zbr_pmg.zip
zip -q -X ../../dist/jt_zbr_pmg.zip jt_zbr_pmg.xml jt_zbr_pmg.js jt_zbr_pmg_verdict.js jt_zbr_pmg_actions.js jt_zbr_pmg.css jt_zbr_pmg.properties jt_zbr_pmg_zh_TW.properties jt_zbr_pmg_ja.properties img/*.svg
echo "built ../dist/jt_zbr_pmg.zip"
