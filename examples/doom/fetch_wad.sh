#!/usr/bin/env bash
# Downloads and SHA-256-verifies Freedoom: Phase 1 (freedoom1.wad, BSD-3-Clause)
# into examples/doom/target/ (or a custom output directory passed as $1).
# Never committed to git; compatible with Babble's Apache-2.0 WITH LLVM-exception license.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${1:-${SCRIPT_DIR}/target}"

FREEDOOM_VERSION="0.13.0"
FREEDOOM_URL="https://github.com/freedoom/freedoom/releases/download/v${FREEDOOM_VERSION}/freedoom-${FREEDOOM_VERSION}.zip"
EXPECTED_WAD_SHA256="7323bcc168c5a45ff10749b339960e98314740a734c30d4b9f3337001f9e703d"
EXPECTED_ZIP_SHA256="3f9b264f3e3ce503b4fb7f6bdcb1f419d93c7b546f4df3e874dd878db9688f59"

mkdir -p "${OUT_DIR}"
OUT_WAD="${OUT_DIR}/freedoom1.wad"
OUT_COPYING="${OUT_DIR}/COPYING-FREEDOOM.txt"

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

if [[ -f "${OUT_WAD}" ]]; then
    actual="$(sha256_of "${OUT_WAD}")"
    if [[ "${actual}" == "${EXPECTED_WAD_SHA256}" ]]; then
        echo "freedoom1.wad already present and verified at ${OUT_WAD}"
        exit 0
    fi
    echo "Existing ${OUT_WAD} checksum mismatch (${actual}); re-downloading..."
fi

TMP_ZIP="$(mktemp "${OUT_DIR}/freedoom-XXXX.zip")"
trap 'rm -f "${TMP_ZIP}"' EXIT

echo "Downloading Freedoom v${FREEDOOM_VERSION} (BSD-3-Clause) from ${FREEDOOM_URL}..."
curl -fL --retry 3 --retry-delay 2 "${FREEDOOM_URL}" -o "${TMP_ZIP}"

actual_zip="$(sha256_of "${TMP_ZIP}")"
if [[ "${actual_zip}" != "${EXPECTED_ZIP_SHA256}" ]]; then
    echo "ERROR: Freedoom zip SHA-256 mismatch: expected ${EXPECTED_ZIP_SHA256}, got ${actual_zip}" >&2
    exit 1
fi

python3 - "${TMP_ZIP}" "${OUT_WAD}" "${OUT_COPYING}" "${FREEDOOM_VERSION}" <<'PY'
import pathlib, sys, zipfile
zip_path, out_wad, out_copying, ver = sys.argv[1:5]
with zipfile.ZipFile(zip_path) as z:
    pathlib.Path(out_wad).write_bytes(z.read(f"freedoom-{ver}/freedoom1.wad"))
    pathlib.Path(out_copying).write_bytes(z.read(f"freedoom-{ver}/COPYING.txt"))
PY

actual_wad="$(sha256_of "${OUT_WAD}")"
if [[ "${actual_wad}" != "${EXPECTED_WAD_SHA256}" ]]; then
    echo "ERROR: freedoom1.wad SHA-256 mismatch: expected ${EXPECTED_WAD_SHA256}, got ${actual_wad}" >&2
    rm -f "${OUT_WAD}"
    exit 1
fi

echo "Verified freedoom1.wad (${actual_wad}) -> ${OUT_WAD}"
