#!/bin/bash
# Build the release assets of jt-zbr-dir into dist/release/:
#   jt-zbr-dir-<ver>.tar.gz      pre-built package: the contents of dist/pkg (gateway, Linux AD exporter, extension jar,
#                                zimlets, package installer, systemd units, Windows exporter script, SHA256SUMS) + LICENSE
#   jt-zbr-dir-install.sh        one-line installer (bootstrap/jt-zbr-dir-install.sh.in) with the package's SHA-256 built in:
#                                downloads the package, checks it and runs the package installer with the same options
#   jt-zbr-dir-adexport.ps1      the Windows AD exporter on its own (Windows Server 2016 has no tar to unpack the package)
#   SHA256SUMS
# Version: ./VERSION (x.y.z). Uses build.sh (Go, JDK 17 + extension/lib-compile/, Python 3).
set -euo pipefail
cd "$(dirname "$0")"
V=$(tr -d '[:space:]' < VERSION)
[[ "$V" =~ ^[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{1,2}$ ]] || { echo "bad VERSION $V" >&2; exit 1; }

./build.sh >/dev/null
P=dist/pkg
FILES=(jt-zbr-dir-gw jt-zbr-dir-adexport jt-zbr-dir.jar jt_zbr_dir.zip jt_zbr_dir_modern.zip jt_zbr_dir_admin.zip
       jt-zbr-dir-install.sh jt-zbr-dir-gw.service jt-zbr-dir-adexport.service jt-zbr-dir-adexport.timer VERSION
       jt-zbr-dir-adexport.ps1 README-windows_zh-TW.md README-linux_zh-TW.md SHA256SUMS)
for f in "${FILES[@]}"; do [ -s "$P/$f" ] || { echo "missing $P/$f" >&2; exit 1; }; done
(cd "$P" && sha256sum --quiet --strict -c SHA256SUMS) || { echo "dist/pkg does not match its SHA256SUMS" >&2; exit 1; }

# every place that carries the version agrees
[ "$(tr -d '[:space:]' < "$P/VERSION")" = "$V" ] || { echo "package VERSION is not $V" >&2; exit 1; }
unzip -p "$P/jt-zbr-dir.jar" META-INF/MANIFEST.MF | tr -d '\r' | grep -qx "Implementation-Version: $V" \
    || { echo "jar version is not $V" >&2; exit 1; }
for z in jt_zbr_dir jt_zbr_dir_modern jt_zbr_dir_admin; do
    zv=$(unzip -p "$P/$z.zip" "$z.xml" | sed -n 's/.*<zimlet [^>]*version="\([^"]*\)".*/\1/p' | head -1)
    [ "$zv" = "$V" ] || { echo "$z.zip: zimlet version '$zv' is not $V" >&2; exit 1; }
done
"$P/jt-zbr-dir-gw" version | grep -q "^jt-zbr-dir-gw $V " || { echo "gateway version is not $V" >&2; exit 1; }
grep -q "^\$Version = '$V'\$" "$P/jt-zbr-dir-adexport.ps1" || { echo "Windows exporter version is not $V" >&2; exit 1; }

OUT=dist/release; STAGE=$(mktemp -d); D="$STAGE/jt-zbr-dir-$V"
trap 'rm -rf "$STAGE"' EXIT
rm -rf "$OUT"; mkdir -p "$OUT" "$D"
for f in "${FILES[@]}"; do install -m 0644 "$P/$f" "$D/$f"; done
chmod 0755 "$D/jt-zbr-dir-gw" "$D/jt-zbr-dir-adexport" "$D/jt-zbr-dir-install.sh"
for l in ../_repo-root/LICENSE LICENSE; do
    if [ -f "$l" ]; then install -m 0644 "$l" "$D/LICENSE"; break; fi
done
[ -f "$D/LICENSE" ] || { echo "LICENSE not found" >&2; exit 1; }
cat > "$D/README.txt" <<TXT
jt-zbr-dir $V - LDAPS address book gateway for Zimbra: Outlook and Thunderbird search the company address book
outside the office network through a separate read-only gateway that Zimbra pushes to.
Install with jt-zbr-dir-install.sh (one installer for the Zimbra side, the gateway and the Linux AD exporter).
Documentation: https://github.com/jasoncheng7115/jt-zimbra-plugins/tree/main/plugins/jt-zbr-dir
TXT
chmod 0644 "$D/README.txt"
chmod 0755 "$D"
tar --sort=name --owner=0 --group=0 --numeric-owner --mtime="@$(git -C ../github log -1 --format=%ct 2>/dev/null || date +%s)" \
    -czf "$OUT/jt-zbr-dir-$V.tar.gz" -C "$STAGE" "jt-zbr-dir-$V"
SHA=$(sha256sum "$OUT/jt-zbr-dir-$V.tar.gz" | cut -d' ' -f1)
sed -e "s/@VERSION@/$V/g" -e "s/@SHA256@/$SHA/g" bootstrap/jt-zbr-dir-install.sh.in > "$OUT/jt-zbr-dir-install.sh"
chmod 755 "$OUT/jt-zbr-dir-install.sh"
bash -n "$OUT/jt-zbr-dir-install.sh"
install -m 0644 "$P/jt-zbr-dir-adexport.ps1" "$OUT/jt-zbr-dir-adexport.ps1"
(cd "$OUT" && sha256sum "jt-zbr-dir-$V.tar.gz" jt-zbr-dir-install.sh jt-zbr-dir-adexport.ps1 > SHA256SUMS)
ls -la "$OUT"; cat "$OUT/SHA256SUMS"
