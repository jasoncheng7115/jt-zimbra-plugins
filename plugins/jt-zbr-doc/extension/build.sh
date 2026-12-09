#!/bin/bash
# Build ../dist/jt-zbr-doc.jar.
# On a Zimbra server this needs nothing else: it uses Zimbra's own JDK and /opt/zimbra/lib/jars.
# Elsewhere: JDK 17 + the Zimbra jars copied into lib-compile/.
set -euo pipefail
cd "$(dirname "$0")"
ZJDK=/opt/zimbra/common/lib/jvm/java/bin
if [ -x "$ZJDK/javac" ]; then JAVAC="$ZJDK/javac"; JAR="$ZJDK/jar"; else JAVAC=javac; JAR=jar; fi
if compgen -G "lib-compile/*.jar" >/dev/null; then CP="lib-compile/*"
elif [ -d /opt/zimbra/lib/jars ]; then CP="/opt/zimbra/lib/jars/*"
else echo "no Zimbra jars: run this on a Zimbra server, or copy them into $(pwd)/lib-compile/" >&2; exit 1; fi
VER=$(tr -d '[:space:]' < ../VERSION 2>/dev/null || echo dev)
rm -rf build && mkdir -p build/classes ../dist
mapfile -t SRC < <(find src -name '*.java' | sort)
"$JAVAC" --release 17 -encoding UTF-8 -Xlint:all -Xlint:-serial -Xlint:-processing -cp "$CP" -d build/classes "${SRC[@]}"
sed "s/^Implementation-Version: .*/Implementation-Version: $VER/" MANIFEST.MF > build/MANIFEST.MF
# fixed entry dates: the same sources give the same jar, so the installer (which compares the jar byte for byte)
# restarts mailboxd only when something really changed
"$JAR" --create --file ../dist/jt-zbr-doc.jar --manifest build/MANIFEST.MF --date "${JT_BUILD_DATE:-2026-01-01T00:00:00Z}" \
    -C build/classes .
rm -rf build
echo "built $(cd ../dist && pwd)/jt-zbr-doc.jar ($VER)"
