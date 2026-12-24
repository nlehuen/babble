package org.babblelang.runtime.wasm;

import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WasmTypeDef;
import org.babblelang.backend.wasm.WasmTypeSystem;

/**
 * Lowers {@code std/internal/linear_mem.wasm.ba} functions directly to WebAssembly 3.0 {@code
 * $mem_local} instructions on both {@code wasm-js} and {@code wasm-bare} with zero host imports
 * ({@code BIP089-D6}, {@code BIP089-D7}).
 */
public final class WasmLinearBufferIntrinsicGen {
    private WasmLinearBufferIntrinsicGen() {}

    /**
     * If {@code fi} belongs to {@code std/internal/linear_mem.wasm.ba}, emits its native {@code
     * $mem_local} body and returns {@code true}; otherwise returns {@code false}.
     */
    public static boolean tryEmitIntrinsic(
            WasmProgramLinker linker,
            WasmProgramLinker.ModuleLinkInfo info,
            WasmProgramLinker.FuncInfo fi) {
        String key = info.input.key();
        if (key == null
                || !(key.contains("internal/linear_mem") || key.contains("internal\\linear_mem"))) {
            return false;
        }
        String name = fi.hir.name();
        if (name == null || fi.hasEnvParam || fi.hasThisParam || fi.hasOptMaskParam) {
            return false;
        }
        WasmModule mod = linker.module();
        WasmTypeSystem ts = linker.types();
        WasmLinearMemoryGen lin = linker.linearMem();
        WasmCodeBuilder c = fi.directFuncDef.code();
        WasmTypeDef.FuncType ft =
                (WasmTypeDef.FuncType) mod.typeAt(fi.directFuncDef.typeIndex()).body();
        boolean returnsAny = !ft.results().isEmpty();

        switch (name) {
            case "isNativeLinear" -> {
                c.i32Const(1);
                return true;
            }
            case "alloc" -> {
                c.localGet(0).call(lin.ensureHeapAlloc());
                return true;
            }
            case "free" -> {
                c.localGet(0).call(lin.ensureHeapFree());
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "realloc" -> {
                c.localGet(0).localGet(1).call(lin.ensureHeapRealloc());
                return true;
            }
            case "getByte" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .memOp(MemOpKind.I32_LOAD8_S, 0, 0, m);
                return true;
            }
            case "setByte" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(2)
                        .memOp(MemOpKind.I32_STORE8, 0, 0, m);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "getI16LE" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .memOp(MemOpKind.I32_LOAD16_U, 0, 0, m);
                return true;
            }
            case "getI32LE" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0).localGet(1).op(SimpleOp.I32_ADD).memOp(MemOpKind.I32_LOAD, 0, 0, m);
                return true;
            }
            case "getI64LE" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0).localGet(1).op(SimpleOp.I32_ADD).memOp(MemOpKind.I64_LOAD, 0, 0, m);
                return true;
            }
            case "setI16LE" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(2)
                        .memOp(MemOpKind.I32_STORE16, 0, 0, m);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "setI32LE" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(2)
                        .memOp(MemOpKind.I32_STORE, 0, 0, m);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "setI64LE" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(2)
                        .memOp(MemOpKind.I64_STORE, 0, 0, m);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "fill" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(3)
                        .localGet(2)
                        .memoryFill(m);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "copyWithin" -> {
                int m = lin.ensureLocalMemory();
                c.localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(0)
                        .localGet(2)
                        .op(SimpleOp.I32_ADD)
                        .localGet(3)
                        .memoryCopy(m, m);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "copyTo" -> {
                // (ptr, srcOff, dst: ByteArray, dstOff, len) -> lin_bytes_copy_from_mem(dst.data,
                // dstOff, ptr + srcOff, len)
                int fnCopy = lin.ensureBytesCopyFromMem();
                c.localGet(2)
                        .refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, 2)
                        .localGet(3)
                        .localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(4)
                        .call(fnCopy);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            case "copyFrom" -> {
                // (ptr, dstOff, src: ByteArray, srcOff, len) -> lin_bytes_copy_to_mem(src.data,
                // srcOff, ptr + dstOff, len)
                int fnCopy = lin.ensureBytesCopyToMem();
                c.localGet(2)
                        .refCast(ts.byteArrayType)
                        .structGet(ts.byteArrayType, 2)
                        .localGet(3)
                        .localGet(0)
                        .localGet(1)
                        .op(SimpleOp.I32_ADD)
                        .localGet(4)
                        .call(fnCopy);
                if (returnsAny) c.refNull(ts.anyType);
                return true;
            }
            default -> {
                return false;
            }
        }
    }
}
