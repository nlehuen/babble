#!/usr/bin/env sh
# Builds an optional cooperative-matrix-enabled wgpu-native v29.0.1.1 shared library
# (unlocking VK_KHR_cooperative_matrix tensor-core prefill GEMM & FlashAttention in
# WgpuCoopKernels / WgpuCoopWideKernels / WgpuCoopFlashKernels with 16-byte aligned
# SPIR-V OpCooperativeMatrixLoadKHR / OpCooperativeMatrixStoreKHR) and caches it under
# ~/.cache/babble-wgpu/v29.0.1.1-coop/<os>-<arch>/ where fetch_wgpu.sh picks it up
# automatically. Stock wgpu-native v29.0.1.1 remains the zero-build default fallback.
set -eu

WGPU_VERSION="v29.0.1.1"
UNAME_S=$(uname -s 2>/dev/null || echo unknown)
UNAME_M=$(uname -m 2>/dev/null || echo unknown)

case "$UNAME_M" in
    x86_64|amd64|AMD64) ARCH="x86_64" ;;
    aarch64|arm64|ARM64) ARCH="aarch64" ;;
    *) echo "Unsupported architecture: $UNAME_M" >&2; exit 1 ;;
esac

case "$UNAME_S" in
    Linux*)  OS="linux";  LIB_NAME="libwgpu_native.so" ;;
    Darwin*) OS="macos";  LIB_NAME="libwgpu_native.dylib" ;;
    *) echo "Unsupported OS: $UNAME_S" >&2; exit 1 ;;
esac

if ! command -v cargo >/dev/null 2>&1 || ! command -v git >/dev/null 2>&1; then
    echo "cargo and git are required to build wgpu-native (${WGPU_VERSION}-coop)." >&2
    exit 1
fi

CACHE_DIR="${XDG_CACHE_HOME:-${HOME:-/tmp}/.cache}/babble-wgpu/${WGPU_VERSION}-coop/${OS}-${ARCH}"
OUT_LIB="$CACHE_DIR/$LIB_NAME"
WORK_DIR=$(mktemp -d "${TMPDIR:-/tmp}/babble-wgpu-coop.XXXXXX")
trap 'rm -rf "$WORK_DIR"' EXIT INT TERM

echo "[babble-gpu-wgpu] Cloning gfx-rs/wgpu-native ${WGPU_VERSION} into $WORK_DIR ..."
git clone --depth 1 --branch "$WGPU_VERSION" --recurse-submodules --shallow-submodules \
    https://github.com/gfx-rs/wgpu-native.git "$WORK_DIR/wgpu-native"

# 1. Opt map_device_descriptor into wgt::ExperimentalFeatures::enabled() when requestedFeatures
#    explicitly asks for EXPERIMENTAL_COOPERATIVE_MATRIX.
# 2. Vendor naga 29.0.3 and emit Aligned 16 operands on OpCooperativeMatrixLoadKHR /
#    OpCooperativeMatrixStoreKHR (all Babble coop shared-memory strides/offsets are 16B-aligned).
python3 - "$WORK_DIR/wgpu-native" <<'PY'
from pathlib import Path
import shutil, subprocess, sys

repo = Path(sys.argv[1])
subprocess.run(["cargo", "fetch"], cwd=repo, check=True)

conv = repo / "src" / "conv.rs"
conv_txt = conv.read_text()
old_exp = "experimental_features: wgt::ExperimentalFeatures::disabled(),"
new_exp = (
    "// Babble coop build: experimental features (e.g. EXPERIMENTAL_COOPERATIVE_MATRIX) are only\n"
    "            // active when explicitly requested through requiredFeatures.\n"
    "            experimental_features: unsafe { wgt::ExperimentalFeatures::enabled() },"
)
if old_exp not in conv_txt:
    raise SystemExit("Expected experimental_features field not found in src/conv.rs")
conv.write_text(conv_txt.replace(old_exp, new_exp, 1))

cargo_home = Path(
    subprocess.check_output(
        ["python3", "-c", "import os; print(os.environ.get('CARGO_HOME', os.path.expanduser('~/.cargo')))"],
        text=True,
    ).strip()
)
naga_dirs = sorted((cargo_home / "registry" / "src").rglob("naga-29.*"))
if not naga_dirs:
    raise SystemExit("Could not locate naga-29.* in cargo registry after cargo fetch")
vendor_naga = repo / "vendor-naga"
shutil.copytree(naga_dirs[-1], vendor_naga)

inst = vendor_naga / "src" / "back" / "spv" / "instructions.rs"
inst_txt = inst.read_text()
old_load = (
    "        let mut instruction = Self::new(Op::CooperativeMatrixLoadKHR);\n"
    "        instruction.set_type(result_type_id);\n"
    "        instruction.set_result(id);\n"
    "        instruction.add_operand(pointer_id);\n"
    "        instruction.add_operand(layout_id);\n"
    "        instruction.add_operand(stride_id);\n"
    "        instruction"
)
new_load = (
    "        let mut instruction = Self::new(Op::CooperativeMatrixLoadKHR);\n"
    "        instruction.set_type(result_type_id);\n"
    "        instruction.set_result(id);\n"
    "        instruction.add_operand(pointer_id);\n"
    "        instruction.add_operand(layout_id);\n"
    "        instruction.add_operand(stride_id);\n"
    "        instruction.add_operand(spirv::MemoryAccess::ALIGNED.bits());\n"
    "        instruction.add_operand(16);\n"
    "        instruction"
)
old_store = (
    "        let mut instruction = Self::new(Op::CooperativeMatrixStoreKHR);\n"
    "        instruction.add_operand(pointer_id);\n"
    "        instruction.add_operand(id);\n"
    "        instruction.add_operand(layout_id);\n"
    "        instruction.add_operand(stride_id);\n"
    "        instruction"
)
new_store = (
    "        let mut instruction = Self::new(Op::CooperativeMatrixStoreKHR);\n"
    "        instruction.add_operand(pointer_id);\n"
    "        instruction.add_operand(id);\n"
    "        instruction.add_operand(layout_id);\n"
    "        instruction.add_operand(stride_id);\n"
    "        instruction.add_operand(spirv::MemoryAccess::ALIGNED.bits());\n"
    "        instruction.add_operand(16);\n"
    "        instruction"
)
if old_load not in inst_txt or old_store not in inst_txt:
    raise SystemExit("Expected CooperativeMatrixLoadKHR / StoreKHR builders not found in naga")
inst.write_text(inst_txt.replace(old_load, new_load, 1).replace(old_store, new_store, 1))

cargo_toml = repo / "Cargo.toml"
cargo_toml.write_text(cargo_toml.read_text() + '\n[patch.crates-io]\nnaga = { path = "vendor-naga" }\n')
print("[babble-gpu-wgpu] Patched src/conv.rs and vendor-naga Aligned-16 cooperative matrix ops")
PY

echo "[babble-gpu-wgpu] Building release $LIB_NAME ..."
(cd "$WORK_DIR/wgpu-native" && cargo build --release)

mkdir -p "$CACHE_DIR"
cp -f "$WORK_DIR/wgpu-native/target/release/$LIB_NAME" "$OUT_LIB"
echo "[babble-gpu-wgpu] Installed $OUT_LIB"
