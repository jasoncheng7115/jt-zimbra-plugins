#!/bin/bash
# Make lib/nimbus-relocated.jar: Nimbus JOSE+JWT (Apache-2.0) under our own package name. Both downloads are checked.
set -euo pipefail
cd "$(dirname "$0")"
M=https://repo1.maven.org/maven2
NV=10.11.1; NSUM=ffd6a3d4652ef4bc0bc3b688d63124e97a5e67f9ddd24a64f236e3c98f64d7c4
JV=1.18.1;  JSUM=0315ca7f439f23b9e099170407c89fd4e06c1a1785669c4125bf501cc5d87fb0
mkdir -p lib-src lib
get() { [ -f "lib-src/$2" ] || curl -fsS -o "lib-src/$2" "$M/$1/$2"; echo "$3  lib-src/$2" | sha256sum -c --quiet -; }
get "com/nimbusds/nimbus-jose-jwt/$NV" "nimbus-jose-jwt-$NV.jar" "$NSUM"
get "com/eed3si9n/jarjar/jarjar-assembly/$JV" "jarjar-assembly-$JV.jar" "$JSUM"
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
echo 'rule com.nimbusds.** io.github.jasoncheng7115.zbrsso.lib.nimbus.@1' > "$W/rules"
java -jar "lib-src/jarjar-assembly-$JV.jar" process "$W/rules" "lib-src/nimbus-jose-jwt-$NV.jar" "$W/r.jar"
mkdir "$W/x"; (cd "$W/x" && unzip -q ../r.jar 'io/*')
mkdir -p "$W/x/META-INF/licenses"
cp licenses/* "$W/x/META-INF/licenses/"
(cd "$W/x" && find . -type f | LC_ALL=C sort | TZ=UTC zip -q -X -@ ../out.jar)
mv "$W/out.jar" lib/nimbus-relocated.jar
echo "made lib/nimbus-relocated.jar"
