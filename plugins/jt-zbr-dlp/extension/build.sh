#!/bin/bash
# Build ../dist/jt-zbr-dlp.jar.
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
mapfile -t SRC < <(find src -name '*.java' | sort)
"$JAVAC" --release 17 -encoding UTF-8 -nowarn -cp "$CP" -d build/classes "${SRC[@]}"
R=build/classes/io/github/jasoncheng7115/zbrdlp   # style, script and texts of the own page: the same files as in the zimlets
cat ../zimlet/core/dlp_ui.js ../zimlet/core/own_page.js > $R/page.js
cat ../zimlet/core/dlp.css ../zimlet/core/own_page.css > $R/page.css
for l in en zh_TW ja; do cp ../zimlet/i18n/$l.properties $R/texts_$l.properties; done
cp sample.png $R/
# Reproducible: when the classes and the manifest lines are the same as in the jar already built, that jar is kept
# byte for byte (a jar made again differs only in its time stamps; a server then needs no mailboxd restart).
same=0
if [ -f ../dist/jt-zbr-dlp.jar ] && command -v unzip >/dev/null; then
    mkdir -p build/old && (cd build/old && unzip -q ../../../dist/jt-zbr-dlp.jar)
    if diff -rq -x META-INF build/classes build/old >/dev/null 2>&1; then
        missing=$(tr -d '\r' < build/old/META-INF/MANIFEST.MF | sed -e ':a' -e 'N' -e '$!ba' -e 's/\n //g' | grep -vxFf - <(grep -v '^$' MANIFEST.MF) || true)
        if [ -z "$missing" ]; then
            same=1
        fi
    fi
fi
if [ "$same" = 1 ]; then
    echo "unchanged classes: kept $(cd ../dist && pwd)/jt-zbr-dlp.jar"
    rm -rf build
    exit 0
fi
"$JAR" cfm ../dist/jt-zbr-dlp.jar MANIFEST.MF -C build/classes .
rm -rf build
echo "built $(cd ../dist && pwd)/jt-zbr-dlp.jar"
