#!/bin/bash
# Build everything into dist/pkg: gateway binary (static, version from VERSION), extension jar, installer, unit.
set -euo pipefail
cd "$(dirname "$0")"
V=$(tr -d ' \n' < VERSION)
[[ "$V" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "bad VERSION: $V" >&2; exit 1; }
export PATH=/usr/local/go/bin:$PATH GOTOOLCHAIN=local CGO_ENABLED=0
rm -rf dist/pkg && mkdir -p dist/pkg
(cd gateway && go build -trimpath -ldflags "-s -w -X github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/gw.Version=$V" \
    -o ../dist/pkg/jt-zbr-dir-gw ./cmd/jt-zbr-dir-gw && go build -trimpath -ldflags "-s -w -X github.com/jasoncheng7115/jt-zbr-dir/gateway/internal/gw.Version=$V" -o ../dist/pkg/jt-zbr-dir-adexport ./cmd/jt-zbr-dir-adexport)
sed -i "s/^Implementation-Version: .*/Implementation-Version: $V/" extension/MANIFEST.MF
extension/build.sh >/dev/null
python3 zimlet-classic/build.py >/dev/null
python3 zimlet-modern/build.py >/dev/null
python3 zimlet-admin/build.py >/dev/null
cp dist/jt-zbr-dir.jar dist/jt_zbr_dir.zip dist/jt_zbr_dir_modern.zip dist/jt_zbr_dir_admin.zip dist/pkg/
# The Windows exporter carries the same version (sync before anyone signs it: signing comes after the build).
sed -i "s/^\$Version = '[^']*'/\$Version = '$V'/" adexport/windows/jt-zbr-dir-adexport.ps1
grep -q "^\$Version = '$V'\$" adexport/windows/jt-zbr-dir-adexport.ps1 || { echo "ps1 version not synced" >&2; exit 1; }
cp adexport/windows/jt-zbr-dir-adexport.ps1 dist/pkg/
cp adexport/windows/README_zh-TW.md dist/pkg/README-windows_zh-TW.md
cp adexport/linux/README_zh-TW.md dist/pkg/README-linux_zh-TW.md
cp installer/jt-zbr-dir-install.sh installer/jt-zbr-dir-gw.service installer/jt-zbr-dir-adexport.service installer/jt-zbr-dir-adexport.timer VERSION dist/pkg/
(cd dist/pkg && sha256sum jt-zbr-dir-gw jt-zbr-dir-adexport jt-zbr-dir.jar jt_zbr_dir.zip jt_zbr_dir_modern.zip jt_zbr_dir_admin.zip jt-zbr-dir-install.sh \
    jt-zbr-dir-gw.service jt-zbr-dir-adexport.service jt-zbr-dir-adexport.timer VERSION jt-zbr-dir-adexport.ps1 README-windows_zh-TW.md README-linux_zh-TW.md > SHA256SUMS)
echo "built dist/pkg ($V)"; ls -la dist/pkg
