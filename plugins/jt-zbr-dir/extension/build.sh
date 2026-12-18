#!/bin/bash
# Build ../dist/jt-zbr-dir.jar.
# On a Zimbra server this needs nothing else: it uses Zimbra's own JDK and /opt/zimbra/lib/jars.
# Elsewhere: JDK 17 + the Zimbra jars copied into lib-compile/ (see the plugin README).
set -euo pipefail
cd "$(dirname "$0")"
ZJDK=/opt/zimbra/common/lib/jvm/java/bin
if [ -x "$ZJDK/javac" ]; then JAVAC="$ZJDK/javac"; JAR="$ZJDK/jar"; else JAVAC=javac; JAR=jar; fi
if compgen -G "lib-compile/*.jar" >/dev/null; then CP="lib-compile/*"
elif [ -d /opt/zimbra/lib/jars ]; then CP="/opt/zimbra/lib/jars/*"
else echo "no Zimbra jars: run this on a Zimbra server, or copy them into $(pwd)/lib-compile/" >&2; exit 1; fi
rm -rf build && mkdir -p build/classes ../dist
"$JAVAC" --release 17 -encoding UTF-8 -nowarn -cp "$CP" -d build/classes $(find src -name '*.java')
# texts (mail notices) next to the classes
(cd src && find . -name '*.properties' -exec cp --parents {} ../build/classes/ \;)
"$JAR" cfm ../dist/jt-zbr-dir.jar MANIFEST.MF -C build/classes .
rm -rf build
echo "built $(cd ../dist && pwd)/jt-zbr-dir.jar"
