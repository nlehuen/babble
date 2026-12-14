#!/usr/bin/env bash
# Installs and normalizes the Cosmopolitan C/C++ toolchain (cosmocc 5.1.0 / GCC 16.2.0)
# into the target directory (default: ~/.local/cosmocc).
#
# Upstream cosmocc-5.1.0.zip archives APE binaries in bin/ and libexec/ with 0644 permissions
# and omits deduplicated hardlink aliases (*-linux-cosmo-{g++,cc,as,ld,ld.bfd}, libexec/.../ld.bfd);
# this script verifies the archive SHA-256 and restores executable bits and symlinks.
set -euo pipefail

COSMOCC_VERSION="5.1.0"
COSMOCC_SHA256="cae69b5f44f1252082c8a7800c7b525dc9770ce53be2759e05b24f9c88338f17"
DEST="${1:-${COSMOCC_HOME:-$HOME/.local/cosmocc}}"

TMP_ZIP="$(mktemp "${TMPDIR:-/tmp}/cosmocc-${COSMOCC_VERSION}.XXXXXX.zip")"
trap 'rm -f "$TMP_ZIP"' EXIT

if ! curl -fsSL "https://cosmo.zip/pub/cosmocc/cosmocc-${COSMOCC_VERSION}.zip" -o "$TMP_ZIP"; then
    curl -fsSL "https://github.com/jart/cosmopolitan/releases/download/${COSMOCC_VERSION}/cosmocc-${COSMOCC_VERSION}.zip" -o "$TMP_ZIP"
fi

echo "${COSMOCC_SHA256}  ${TMP_ZIP}" | sha256sum -c - >/dev/null

rm -rf "$DEST"
mkdir -p "$DEST"
unzip -q "$TMP_ZIP" -d "$DEST"

find "$DEST/bin" "$DEST/libexec" -type f ! -name '*.c' -exec chmod +x {} +

for arch in x86_64 aarch64; do
    ln -sf "${arch}-linux-cosmo-c++" "$DEST/bin/${arch}-linux-cosmo-g++"
    ln -sf "${arch}-linux-cosmo-gcc" "$DEST/bin/${arch}-linux-cosmo-cc"
    for gcc_dir in "$DEST/libexec/gcc/${arch}-linux-cosmo"/*; do
        if [ -d "$gcc_dir" ]; then
            gcc_ver="$(basename "$gcc_dir")"
            ln -sf "../libexec/gcc/${arch}-linux-cosmo/${gcc_ver}/as" "$DEST/bin/${arch}-linux-cosmo-as"
            ln -sf "../libexec/gcc/${arch}-linux-cosmo/${gcc_ver}/ld" "$DEST/bin/${arch}-linux-cosmo-ld"
            ln -sf "../libexec/gcc/${arch}-linux-cosmo/${gcc_ver}/ld" "$DEST/bin/${arch}-linux-cosmo-ld.bfd"
            ln -sf ld "$gcc_dir/ld.bfd"
        fi
    done
done
if [ -x "$DEST/bin/gmake" ] && [ ! -e "$DEST/bin/make" ]; then
    ln -sf gmake "$DEST/bin/make"
fi

"$DEST/bin/cosmoc++" --version | head -n 1
