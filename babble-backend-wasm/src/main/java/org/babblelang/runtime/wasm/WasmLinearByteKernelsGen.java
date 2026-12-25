package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Lazily emitted Fixed-Width 128-bit SIMD ({@code v128}) byte-array comparison kernels operating
 * over {@link WasmLinearMemoryGen}'s {@code $mem_local} ({@code BIP089-D11}).
 *
 * <p>Accelerates {@code array.mismatch}, {@code array.equals}, {@code slice.mismatch}, and {@code
 * slice.equals} on linear-backed byte buffers with 16-byte {@code i8x16.eq} + {@code i8x16.bitmask}
 * + {@code i32.ctz} vector loops.
 */
public final class WasmLinearByteKernelsGen {
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmLinearMemoryGen lin;

    private int fnBytesMismatch = -1;
    private int fnBytesMismatchMixed = -1;
    private int fnBytesEquals = -1;

    public WasmLinearByteKernelsGen(WasmModule mod, WasmTypeSystem ts, WasmLinearMemoryGen lin) {
        this.mod = mod;
        this.ts = ts;
        this.lin = lin;
    }

    /**
     * Exact first-mismatch index in {@code [0, len)} between two {@code $mem_local} byte ranges
     * {@code (aPtr, bPtr, len) -> i32}, or {@code -1} if all {@code len} bytes are equal.
     */
    public int ensureBytesMismatch() {
        if (fnBytesMismatch >= 0) return fnBytesMismatch;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_simd_bytes_mismatch",
                        ts.internFuncType(List.of(i32, i32, i32), List.of(i32)),
                        List.of("aPtr", "bPtr", "len"));
        fnBytesMismatch = fn.funcIndex();
        int i = fn.addLocal("i", i32, 3);
        int lim = fn.addLocal("lim", i32, 3);
        int diff = fn.addLocal("diff", i32, 3);
        WasmCodeBuilder c = fn.code();

        // Fast path: identical base pointers cannot mismatch within len.
        c.localGet(0).localGet(1).op(SimpleOp.I32_EQ).if_().i32Const(-1).return_().end();

        // 16-byte SIMD loop: v128.load + i8x16.eq + i8x16.bitmask + xor 0xFFFF + i32.ctz
        c.localGet(2).i32Const(15).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 0, 0, m)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 0, 0, m)
                .op(SimpleOp.I8X16_EQ)
                .op(SimpleOp.I8X16_BITMASK)
                .i32Const(0xFFFF)
                .op(SimpleOp.I32_XOR)
                .localTee(diff)
                .if_()
                .localGet(i)
                .localGet(diff)
                .op(SimpleOp.I32_CTZ)
                .op(SimpleOp.I32_ADD)
                .return_()
                .end();
        c.localGet(i).i32Const(16).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        // Scalar tail loop (0..15 bytes)
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, m)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, m)
                .op(SimpleOp.I32_NE)
                .if_()
                .localGet(i)
                .return_()
                .end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.i32Const(-1);
        return fnBytesMismatch;
    }

    /**
     * First-mismatch index in {@code [0, len)} between a {@code $mem_local} byte range and a WasmGC
     * {@code $I8Arr} slice: {@code (linPtr, gcArr, gcOff, len) -> i32}, or {@code -1} if equal.
     */
    public int ensureBytesMismatchMixed() {
        if (fnBytesMismatchMixed >= 0) return fnBytesMismatchMixed;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType refI8 = WasmValType.ref(ts.i8ArrType);
        var fn =
                mod.addFunction(
                        "lin_bytes_mismatch_mixed",
                        ts.internFuncType(List.of(i32, refI8, i32, i32), List.of(i32)),
                        List.of("linPtr", "gcArr", "gcOff", "len"));
        fnBytesMismatchMixed = fn.funcIndex();
        int i = fn.addLocal("i", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(3).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.I32_LOAD8_U, 0, 0, m)
                .localGet(1)
                .localGet(2)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGetU(ts.i8ArrType)
                .op(SimpleOp.I32_NE)
                .if_()
                .localGet(i)
                .return_()
                .end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.i32Const(-1);
        return fnBytesMismatchMixed;
    }

    /**
     * Exact byte equality between two {@code $mem_local} ranges: {@code (aPtr, aLen, bPtr, bLen) ->
     * i32} ({@code 1} if equal, {@code 0} otherwise).
     */
    public int ensureBytesEquals() {
        if (fnBytesEquals >= 0) return fnBytesEquals;
        int fMis = ensureBytesMismatch();
        WasmValType i32 = WasmValType.I32;
        var fn =
                mod.addFunction(
                        "lin_simd_bytes_equals",
                        ts.internFuncType(List.of(i32, i32, i32, i32), List.of(i32)),
                        List.of("aPtr", "aLen", "bPtr", "bLen"));
        fnBytesEquals = fn.funcIndex();
        WasmCodeBuilder c = fn.code();
        c.localGet(1).localGet(3).op(SimpleOp.I32_NE).if_().i32Const(0).return_().end();
        c.localGet(0).localGet(2).localGet(1).call(fMis).i32Const(0).op(SimpleOp.I32_LT_S);
        return fnBytesEquals;
    }
}
