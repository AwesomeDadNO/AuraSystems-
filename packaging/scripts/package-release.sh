#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERSION="${1:-0.1.0-rc2}"
OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
ARCH="$(uname -m)"
OUT_DIR="${ROOT_DIR}/dist/auraserver-${VERSION}-${OS}-${ARCH}"

cd "${ROOT_DIR}"
cargo build --workspace --release
(cd "${ROOT_DIR}/tsnet-helper" && go build -trimpath -ldflags="-s -w" -o aura-tsnet-helper .)

rm -rf "${OUT_DIR}"
mkdir -p "${OUT_DIR}/bin" "${OUT_DIR}/packaging" "${OUT_DIR}/docs"
cp "${ROOT_DIR}/target/release/aura-core" "${OUT_DIR}/bin/aura-core"
cp "${ROOT_DIR}/tsnet-helper/aura-tsnet-helper" "${OUT_DIR}/bin/aura-tsnet-helper"
cp -R "${ROOT_DIR}/packaging/macos" "${OUT_DIR}/packaging/"
cp -R "${ROOT_DIR}/packaging/linux" "${OUT_DIR}/packaging/"
cp -R "${ROOT_DIR}/packaging/windows" "${OUT_DIR}/packaging/"
cp -R "${ROOT_DIR}/docs/"*.md "${OUT_DIR}/docs/" 2>/dev/null || true

(cd "${OUT_DIR}" && shasum -a 256 bin/aura-core bin/aura-tsnet-helper > SHA256SUMS.txt)
echo "Packaged AuraServer release into ${OUT_DIR}"
