#!/bin/bash
# Build ../dist/jt-zbr-sso.jar. Needs JDK 17, the Zimbra jars (on a Zimbra server: /opt/zimbra/lib/jars, elsewhere copied
# into lib-compile/) and lib/nimbus-relocated.jar (made by lib-relocate.sh).
# The library goes into our jar under our own package name: Zimbra would prefer its own copy of a class of the same name.
set -euo pipefail
cd "$(dirname "$0")"
ZJDK=/opt/zimbra/common/lib/jvm/java/bin
if [ -x "$ZJDK/javac" ]; then JAVAC="$ZJDK/javac"; JAR="$ZJDK/jar"; else JAVAC=javac; JAR=jar; fi
if compgen -G "lib-compile/*.jar" >/dev/null; then CP="lib-compile/*"
elif [ -d /opt/zimbra/lib/jars ]; then CP="/opt/zimbra/lib/jars/*"
else echo "no Zimbra jars: run this on a Zimbra server, or copy them into $(pwd)/lib-compile/" >&2; exit 1; fi
[ -f lib/nimbus-relocated.jar ] || ./lib-relocate.sh
rm -rf build && mkdir -p build/classes ../dist
(cd build/classes && unzip -q ../../lib/nimbus-relocated.jar 'io/*' 'META-INF/licenses/*')
mapfile -t SRC < <(find src -name '*.java' | sort)
"$JAVAC" --release 17 -encoding UTF-8 -Xlint:all,-processing,-classfile,-serial -cp "$CP:lib/nimbus-relocated.jar" -d build/classes "${SRC[@]}"
cp -r res/. build/classes/
# when nothing but time stamps would differ, the jar already built is kept byte for byte: no mailboxd restart needed
if [ -f ../dist/jt-zbr-sso.jar ]; then
    mkdir -p build/old && (cd build/old && unzip -q ../../../dist/jt-zbr-sso.jar)
    if diff -rq -x MANIFEST.MF build/classes build/old >/dev/null 2>&1 \
        && ! grep -v '^$' MANIFEST.MF | grep -qvxFf <(tr -d '\r' < build/old/META-INF/MANIFEST.MF | sed -e ':a' -e 'N' -e '$!ba' -e 's/\n //g'); then
        rm -rf build; echo "unchanged classes: kept jt-zbr-sso.jar"; exit 0
    fi
fi
"$JAR" cfm ../dist/jt-zbr-sso.jar MANIFEST.MF -C build/classes .
rm -rf build
echo "built $(cd ../dist && pwd)/jt-zbr-sso.jar"
