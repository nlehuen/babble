#!/usr/bin/env sh
# Optional fetch/cache script for wgpu-native v29.0.1.1 (BIP092-I5).
# Stages libwgpu_native.{so,dylib,dll} into
# target/classes/META-INF/native/<os>-<arch>/ from BABBLE_WGPU_LIB or a shared
# user cache (~/.cache/babble-wgpu/v29.0.1.1/). Exits 0 cleanly when skipped or
# unavailable so TensorBackend falls back gracefully to CPU.
set -eu

if [ "${BABBLE_WGPU_SKIP_NATIVE:-0}" = "1" ] || [ "${BABBLE_WGPU_SKIP_NATIVE:-false}" = "true" ]; then
    echo "[babble-gpu-wgpu] Native wgpu fetch skipped (babble.wgpu.skipNative=true); CPU fallback active."
    exit 0
fi

WGPU_VERSION="v29.0.1.1"
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
PROJECT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/../../.." && pwd)

UNAME_S=$(uname -s 2>/dev/null || echo unknown)
UNAME_M=$(uname -m 2>/dev/null || echo unknown)

case "$UNAME_M" in
    x86_64|amd64|AMD64) ARCH="x86_64"; WGPU_ARCH="x86_64" ;;
    aarch64|arm64|ARM64) ARCH="aarch64"; WGPU_ARCH="aarch64" ;;
    *)
        echo "[babble-gpu-wgpu] Unsupported architecture '$UNAME_M'; skipping wgpu-native bundle."
        exit 0
        ;;
esac

case "$UNAME_S" in
    Linux*)
        OS="linux"
        LIB_NAME="libwgpu_native.so"
        ARCHIVE_NAME="wgpu-linux-${WGPU_ARCH}-release.zip"
        ;;
    Darwin*)
        OS="macos"
        LIB_NAME="libwgpu_native.dylib"
        ARCHIVE_NAME="wgpu-macos-${WGPU_ARCH}-release.zip"
        ;;
    *)
        echo "[babble-gpu-wgpu] Unsupported OS '$UNAME_S'; set BABBLE_WGPU_LIB at runtime."
        exit 0
        ;;
esac

OUT_DIR="$PROJECT_DIR/target/classes/META-INF/native/${OS}-${ARCH}"
OUT_LIB="$OUT_DIR/$LIB_NAME"
mkdir -p "$OUT_DIR"

if [ -n "${BABBLE_WGPU_LIB:-}" ] && [ -f "${BABBLE_WGPU_LIB}" ]; then
    cp -f "${BABBLE_WGPU_LIB}" "$OUT_LIB"
    echo "[babble-gpu-wgpu] Staged BABBLE_WGPU_LIB -> $OUT_LIB"
    exit 0
fi

if [ -f "$OUT_LIB" ] && [ -s "$OUT_LIB" ]; then
    echo "[babble-gpu-wgpu] Bundled wgpu-native up to date: $OUT_LIB"
    exit 0
fi

CACHE_ROOT="${XDG_CACHE_HOME:-${HOME:-/tmp}/.cache}/babble-wgpu"
COOP_LIB="$CACHE_ROOT/${WGPU_VERSION}-coop/${OS}-${ARCH}/$LIB_NAME"
if [ -f "$COOP_LIB" ] && [ -s "$COOP_LIB" ]; then
    cp -f "$COOP_LIB" "$OUT_LIB"
    echo "[babble-gpu-wgpu] Staged cooperative-matrix wgpu-native (${WGPU_VERSION}-coop) -> $OUT_LIB"
    exit 0
fi

CACHE_DIR="$CACHE_ROOT/${WGPU_VERSION}/${OS}-${ARCH}"
CACHE_LIB="$CACHE_DIR/$LIB_NAME"
mkdir -p "$CACHE_DIR"

if [ ! -s "$CACHE_LIB" ]; then
    if ! command -v curl >/dev/null 2>&1 || ! command -v python3 >/dev/null 2>&1; then
        echo "[babble-gpu-wgpu] curl/python3 unavailable and $CACHE_LIB not cached; skipping bundle."
        exit 0
    fi
    URL="https://github.com/gfx-rs/wgpu-native/releases/download/${WGPU_VERSION}/${ARCHIVE_NAME}"
    TMP_ZIP="$CACHE_DIR/${ARCHIVE_NAME}.tmp.$$"
    echo "[babble-gpu-wgpu] Downloading ${URL} -> $CACHE_LIB"
    if curl -fsSL --retry 3 "$URL" -o "$TMP_ZIP"; then
        python3 - "$TMP_ZIP" "$LIB_NAME" "$CACHE_LIB.tmp.$$" <<'PY'
import shutil, sys, zipfile
zip_path, lib_name, dst_path = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(zip_path, "r") as zf:
    for entry in zf.namelist():
        if entry.endswith("/" + lib_name) or entry == lib_name:
            with zf.open(entry) as src, open(dst_path, "wb") as dst:
                shutil.copyfileobj(src, dst)
            sys.exit(0)
sys.exit(1)
PY
        mv -f "$CACHE_LIB.tmp.$$" "$CACHE_LIB"
        rm -f "$TMP_ZIP"
    else
        rm -f "$TMP_ZIP"
        echo "[babble-gpu-wgpu] Warning: failed to download $URL; runtime will search BABBLE_WGPU_LIB / java.library.path."
        exit 0
    fi
fi

cp -f "$CACHE_LIB" "$OUT_LIB"
echo "[babble-gpu-wgpu] Staged cached wgpu-native (${WGPU_VERSION}) -> $OUT_LIB"
