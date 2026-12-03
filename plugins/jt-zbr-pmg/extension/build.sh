#!/bin/bash
# Build dist/jt-zbr-pmg.jar against Zimbra jars copied from a Zimbra server into lib-compile/ (not shipped).
set -euo pipefail
cd "$(dirname "$0")"
rm -rf build && mkdir -p build/classes ../dist
javac --release 17 -Xlint:all -Xlint:-options -encoding UTF-8 -cp "lib-compile/*" -d build/classes $(find src -name '*.java')
jar cfm ../dist/jt-zbr-pmg.jar MANIFEST.MF -C build/classes .
echo "built ../dist/jt-zbr-pmg.jar"
