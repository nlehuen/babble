#!/usr/bin/env sh
# Optional portable build script for libbabble_vnni (BIP075).
# Compiles a single multi-ISA shared library for the host OS/arch into
# target/classes/META-INF/native/<os>-<arch>/libbabble_vnni.<ext> when a C11
# compiler is available. Exits 0 cleanly if no C compiler is present or if
# BABBLE_LLM_SKIP_NATIVE=1, letting babble-llm fall back to pure Java.
set -eu

if [ "${BABBLE_LLM_SKIP_NATIVE:-0}" = "1" ] || [ "${BABBLE_LLM_SKIP_NATIVE:-false}" = "true" ]; then
    echo "[babble-llm] Native VNNI build skipped (babble.llm.skipNative=true); pure-Java fallback active."
    exit 0
fi

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
PROJECT_DIR=$(CDPATH= cd -- "$SCRIPT_DIR/../../.." && pwd)
SRC="$SCRIPT_DIR/babble_vnni.c"
HDR="$SCRIPT_DIR/babble_vnni.h"

UNAME_S=$(uname -s 2>/dev/null || echo unknown)
UNAME_M=$(uname -m 2>/dev/null || echo unknown)

case "$UNAME_S" in
    Linux*)  OS="linux";   LIB_NAME="libbabble_vnni.so";    SHARED_FLAG="-shared" ;;
    Darwin*) OS="macos";   LIB_NAME="libbabble_vnni.dylib"; SHARED_FLAG="-dynamiclib" ;;
    MINGW*|MSYS*|CYGWIN*) OS="windows"; LIB_NAME="babble_vnni.dll"; SHARED_FLAG="-shared" ;;
    *)
        echo "[babble-llm] Unsupported OS '$UNAME_S' for native VNNI build; pure-Java fallback active."
        exit 0
        ;;
esac

case "$UNAME_M" in
    x86_64|amd64|AMD64) ARCH="x86_64" ;;
    aarch64|arm64|ARM64) ARCH="aarch64" ;;
    *) ARCH="$UNAME_M" ;;
esac

CC_BIN=""
for candidate in "${CC:-}" cc gcc clang; do
    if [ -n "$candidate" ] && command -v "$candidate" >/dev/null 2>&1; then
        CC_BIN="$candidate"
        break
    fi
done

if [ -z "$CC_BIN" ]; then
    echo "[babble-llm] No C compiler (cc/gcc/clang) found; skipping native VNNI library (pure-Java fallback active)."
    exit 0
fi

OUT_DIR="$PROJECT_DIR/target/classes/META-INF/native/${OS}-${ARCH}"
OUT_LIB="$OUT_DIR/$LIB_NAME"
mkdir -p "$OUT_DIR"

if [ -f "$OUT_LIB" ] && [ "$OUT_LIB" -nt "$SRC" ] && [ "$OUT_LIB" -nt "$HDR" ]; then
    echo "[babble-llm] Native VNNI library up to date: $OUT_LIB"
    exit 0
fi

echo "[babble-llm] Compiling multi-ISA native VNNI library ($OS-$ARCH) with $CC_BIN -> $OUT_LIB"
"$CC_BIN" -O3 -fPIC $SHARED_FLAG -std=c11 -Wall -Wextra -Werror -fvisibility=hidden \
    "$SRC" -o "$OUT_LIB" -lm
