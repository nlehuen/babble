package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.MemOpKind;
import org.babblelang.backend.wasm.WasmInstr.SimdLaneOp;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Lazily emitted, strictly bit-exact Fixed-Width 128-bit SIMD ({@code v128}, {@code 0xFD}) kernels
 * operating over {@link WasmLinearMemoryGen}'s {@code $mem_local} scratch stack and linear buffers
 * ({@code BIP089-D5}, {@code BIP089-D7}).
 *
 * <p>Every floating-point kernel preserves exact IEEE-754 rounding order across all eleven {@code
 * BIP067} engines:
 *
 * <ul>
 *   <li>{@code lin_simd_dot_f32} / {@code lin_simd_dot_f64}: exact 4-way lane accumulation matching
 *       {@code BIP078-D4} ({@code ((s0 + s1) + (s2 + s3)) + tail}).
 *   <li>{@code lin_simd_scale_*} / {@code lin_simd_axpy_*}: lane-independent {@code f32x4}/{@code
 *       f64x2} arithmetic (separate {@code mul} then {@code add}, never relaxed FMA).
 *   <li>{@code tensor_matmul_f32_simd} / {@code tensor_matmul_f64_simd} / {@code
 *       tensor_matmul_nt_f32_simd}: {@code i-k-j} loop order vectorizing across independent output
 *       columns {@code j..j+3} (or {@code j..j+1}) while accumulating {@code p = 0..k-1} in exact
 *       sequential order.
 *   <li>{@code lin_simd_dot_q8_0}: exact integer {@code i16x8.extend_*_i8x16_s} + {@code
 *       i32x4.dot_i16x8_s} quantized block dot product for {@code babble-llm}.
 * </ul>
 */
public final class WasmSimdKernelsGen {
    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmLinearMemoryGen lin;

    private int fnLinDotF32 = -1;
    private int fnLinDotF64 = -1;
    private int fnLinScaleF32 = -1;
    private int fnLinScaleF64 = -1;
    private int fnLinAxpyF32 = -1;
    private int fnLinAxpyF64 = -1;
    private int fnMatmulF32Simd = -1;
    private int fnMatmulF64Simd = -1;
    private int fnMatmulNtF32Simd = -1;
    private int fnSimdDotQ8_0 = -1;

    public WasmSimdKernelsGen(WasmModule mod, WasmTypeSystem ts, WasmLinearMemoryGen lin) {
        this.mod = mod;
        this.ts = ts;
        this.lin = lin;
    }

    // ---------------------------------------------------------------- BLAS-1 on linear memory

    /** Exact 4-way {@code f32x4} dot product: {@code (aPtr, bPtr, len) -> f32}. */
    public int ensureLinDotF32() {
        if (fnLinDotF32 >= 0) return fnLinDotF32;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        var fn =
                mod.addFunction(
                        "lin_simd_dot_f32",
                        ts.internFuncType(List.of(i32, i32, i32), List.of(f32)),
                        List.of("aPtr", "bPtr", "len"));
        fnLinDotF32 = fn.funcIndex();
        int acc = fn.addLocal("acc", WasmValType.V128, 3);
        int i = fn.addLocal("i", i32, 3);
        int lim = fn.addLocal("lim", i32, 3);
        int off = fn.addLocal("off", i32, 3);
        int sum = fn.addLocal("sum", f32, 3);
        WasmCodeBuilder c = fn.code();

        c.f32Const(0.0f).op(SimpleOp.F32X4_SPLAT).localSet(acc);
        c.localGet(2).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(acc)
                .localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .op(SimpleOp.F32X4_MUL)
                .op(SimpleOp.F32X4_ADD)
                .localSet(acc);
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        // ((s0 + s1) + (s2 + s3))
        c.localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 0)
                .localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 1)
                .op(SimpleOp.F32_ADD)
                .localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 2)
                .localGet(acc)
                .simdLane(SimdLaneOp.F32X4_EXTRACT_LANE, 3)
                .op(SimpleOp.F32_ADD)
                .op(SimpleOp.F32_ADD)
                .localSet(sum);

        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(sum)
                .localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localSet(sum);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(sum);
        return fnLinDotF32;
    }

    /** Exact 4-way {@code f64x2} dot product: {@code (aPtr, bPtr, len) -> f64}. */
    public int ensureLinDotF64() {
        if (fnLinDotF64 >= 0) return fnLinDotF64;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f64 = WasmValType.F64;
        var fn =
                mod.addFunction(
                        "lin_simd_dot_f64",
                        ts.internFuncType(List.of(i32, i32, i32), List.of(f64)),
                        List.of("aPtr", "bPtr", "len"));
        fnLinDotF64 = fn.funcIndex();
        int acc01 = fn.addLocal("acc01", WasmValType.V128, 3);
        int acc23 = fn.addLocal("acc23", WasmValType.V128, 3);
        int i = fn.addLocal("i", i32, 3);
        int lim = fn.addLocal("lim", i32, 3);
        int off = fn.addLocal("off", i32, 3);
        int sum = fn.addLocal("sum", f64, 3);
        WasmCodeBuilder c = fn.code();

        c.f64Const(0.0).op(SimpleOp.F64X2_SPLAT).localSet(acc01);
        c.f64Const(0.0).op(SimpleOp.F64X2_SPLAT).localSet(acc23);
        c.localGet(2).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(3).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(acc01)
                .localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .op(SimpleOp.F64X2_MUL)
                .op(SimpleOp.F64X2_ADD)
                .localSet(acc01);
        c.localGet(acc23)
                .localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 3, 16, m)
                .localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 3, 16, m)
                .op(SimpleOp.F64X2_MUL)
                .op(SimpleOp.F64X2_ADD)
                .localSet(acc23);
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(acc01)
                .simdLane(SimdLaneOp.F64X2_EXTRACT_LANE, 0)
                .localGet(acc01)
                .simdLane(SimdLaneOp.F64X2_EXTRACT_LANE, 1)
                .op(SimpleOp.F64_ADD)
                .localGet(acc23)
                .simdLane(SimdLaneOp.F64X2_EXTRACT_LANE, 0)
                .localGet(acc23)
                .simdLane(SimdLaneOp.F64X2_EXTRACT_LANE, 1)
                .op(SimpleOp.F64_ADD)
                .op(SimpleOp.F64_ADD)
                .localSet(sum);

        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(3).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(sum)
                .localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .op(SimpleOp.F64_MUL)
                .op(SimpleOp.F64_ADD)
                .localSet(sum);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(sum);
        return fnLinDotF64;
    }

    /** Exact {@code f32x4} in-place scale: {@code (dstPtr, len, alpha)}. */
    public int ensureLinScaleF32() {
        if (fnLinScaleF32 >= 0) return fnLinScaleF32;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        var fn =
                mod.addFunction(
                        "lin_simd_scale_f32",
                        ts.internFuncType(List.of(i32, i32, f32), List.of()),
                        List.of("dstPtr", "len", "alpha"));
        fnLinScaleF32 = fn.funcIndex();
        int va = fn.addLocal("va", WasmValType.V128, 3);
        int i = fn.addLocal("i", i32, 3);
        int lim = fn.addLocal("lim", i32, 3);
        int p = fn.addLocal("p", i32, 3);
        WasmCodeBuilder c = fn.code();

        c.localGet(2).op(SimpleOp.F32X4_SPLAT).localSet(va);
        c.localGet(1).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).i32Const(2).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localTee(p);
        c.localGet(p)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .localGet(va)
                .op(SimpleOp.F32X4_MUL)
                .memOp(MemOpKind.V128_STORE, 2, 0, m);
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(1).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).i32Const(2).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localTee(p);
        c.localGet(p)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localGet(2)
                .op(SimpleOp.F32_MUL)
                .memOp(MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnLinScaleF32;
    }

    /** Exact {@code f64x2} in-place scale: {@code (dstPtr, len, alpha)}. */
    public int ensureLinScaleF64() {
        if (fnLinScaleF64 >= 0) return fnLinScaleF64;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f64 = WasmValType.F64;
        var fn =
                mod.addFunction(
                        "lin_simd_scale_f64",
                        ts.internFuncType(List.of(i32, i32, f64), List.of()),
                        List.of("dstPtr", "len", "alpha"));
        fnLinScaleF64 = fn.funcIndex();
        int va = fn.addLocal("va", WasmValType.V128, 3);
        int i = fn.addLocal("i", i32, 3);
        int lim = fn.addLocal("lim", i32, 3);
        int p = fn.addLocal("p", i32, 3);
        WasmCodeBuilder c = fn.code();

        c.localGet(2).op(SimpleOp.F64X2_SPLAT).localSet(va);
        c.localGet(1).i32Const(1).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).i32Const(3).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localTee(p);
        c.localGet(p)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .localGet(va)
                .op(SimpleOp.F64X2_MUL)
                .memOp(MemOpKind.V128_STORE, 3, 0, m);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(1).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).i32Const(3).op(SimpleOp.I32_SHL).op(SimpleOp.I32_ADD).localTee(p);
        c.localGet(p)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .localGet(2)
                .op(SimpleOp.F64_MUL)
                .memOp(MemOpKind.F64_STORE, 3, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnLinScaleF64;
    }

    /** Exact {@code f32x4} axpy: {@code dst[i] += alpha * x[i]} over linear memory. */
    public int ensureLinAxpyF32() {
        if (fnLinAxpyF32 >= 0) return fnLinAxpyF32;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        var fn =
                mod.addFunction(
                        "lin_simd_axpy_f32",
                        ts.internFuncType(List.of(i32, i32, f32, i32), List.of()),
                        List.of("dstPtr", "len", "alpha", "xPtr"));
        fnLinAxpyF32 = fn.funcIndex();
        int va = fn.addLocal("va", WasmValType.V128, 4);
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int off = fn.addLocal("off", i32, 4);
        int dp = fn.addLocal("dp", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(2).op(SimpleOp.F32X4_SPLAT).localSet(va);
        c.localGet(1).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(0).localGet(off).op(SimpleOp.I32_ADD).localTee(dp);
        c.localGet(dp)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .localGet(va)
                .localGet(3)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .op(SimpleOp.F32X4_MUL)
                .op(SimpleOp.F32X4_ADD)
                .memOp(MemOpKind.V128_STORE, 2, 0, m);
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(1).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(0).localGet(off).op(SimpleOp.I32_ADD).localTee(dp);
        c.localGet(dp)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localGet(2)
                .localGet(3)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .memOp(MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnLinAxpyF32;
    }

    /** Exact {@code f64x2} axpy: {@code dst[i] += alpha * x[i]} over linear memory. */
    public int ensureLinAxpyF64() {
        if (fnLinAxpyF64 >= 0) return fnLinAxpyF64;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f64 = WasmValType.F64;
        var fn =
                mod.addFunction(
                        "lin_simd_axpy_f64",
                        ts.internFuncType(List.of(i32, i32, f64, i32), List.of()),
                        List.of("dstPtr", "len", "alpha", "xPtr"));
        fnLinAxpyF64 = fn.funcIndex();
        int va = fn.addLocal("va", WasmValType.V128, 4);
        int i = fn.addLocal("i", i32, 4);
        int lim = fn.addLocal("lim", i32, 4);
        int off = fn.addLocal("off", i32, 4);
        int dp = fn.addLocal("dp", i32, 4);
        WasmCodeBuilder c = fn.code();

        c.localGet(2).op(SimpleOp.F64X2_SPLAT).localSet(va);
        c.localGet(1).i32Const(1).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(3).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(0).localGet(off).op(SimpleOp.I32_ADD).localTee(dp);
        c.localGet(dp)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .localGet(va)
                .localGet(3)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .op(SimpleOp.F64X2_MUL)
                .op(SimpleOp.F64X2_ADD)
                .memOp(MemOpKind.V128_STORE, 3, 0, m);
        c.localGet(i).i32Const(2).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(i).localGet(1).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(3).op(SimpleOp.I32_SHL).localSet(off);
        c.localGet(0).localGet(off).op(SimpleOp.I32_ADD).localTee(dp);
        c.localGet(dp)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .localGet(2)
                .localGet(3)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .op(SimpleOp.F64_MUL)
                .op(SimpleOp.F64_ADD)
                .memOp(MemOpKind.F64_STORE, 3, 0, m);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        return fnLinAxpyF64;
    }

    // ---------------------------------------------------------------- bit-exact i-k-j SIMD matmul

    /**
     * Bit-exact {@code i-k-j} {@code f32x4} matrix multiply over contiguous {@code $F32Arr} slices
     * staged into the scratch stack ({@code BIP089-D5}).
     */
    public int ensureMatmulF32Simd() {
        if (fnMatmulF32Simd >= 0) return fnMatmulF32Simd;
        int m = lin.ensureLocalMemory();
        int fPush = lin.ensureScratchPush();
        int fPop = lin.ensureScratchPop();
        int fToMem = lin.ensureF32CopyToMem();
        int fFromMem = lin.ensureF32CopyFromMem();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF32 = WasmValType.ref(ts.f32ArrType);
        var fn =
                mod.addFunction(
                        "tensor_matmul_f32_simd",
                        ts.internFuncType(
                                List.of(refF32, i32, refF32, i32, refF32, i32, i32, i32, i32),
                                List.of()),
                        List.of("a", "aOff", "b", "bOff", "out", "outOff", "M", "K", "N"));
        fnMatmulF32Simd = fn.funcIndex();
        int savedSp = fn.addLocal("savedSp", i32, 9);
        int aBytes = fn.addLocal("aBytes", i32, 9);
        int bBytes = fn.addLocal("bBytes", i32, 9);
        int cBytes = fn.addLocal("cBytes", i32, 9);
        int buf = fn.addLocal("buf", i32, 9);
        int bPtr = fn.addLocal("bPtr", i32, 9);
        int cPtr = fn.addLocal("cPtr", i32, 9);
        int i = fn.addLocal("i", i32, 9);
        int p = fn.addLocal("p", i32, 9);
        int j = fn.addLocal("j", i32, 9);
        int nLim = fn.addLocal("nLim", i32, 9);
        int aRow = fn.addLocal("aRow", i32, 9);
        int bRow = fn.addLocal("bRow", i32, 9);
        int cRow = fn.addLocal("cRow", i32, 9);
        int jOff = fn.addLocal("jOff", i32, 9);
        int aVal = fn.addLocal("aVal", WasmValType.F32, 9);
        int aVec = fn.addLocal("aVec", WasmValType.V128, 9);
        int cp = fn.addLocal("cp", i32, 9);
        WasmCodeBuilder c = fn.code();

        // Align each sub-buffer to 16 bytes for aligned v128 access
        c.localGet(6)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(aBytes);
        c.localGet(7)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(bBytes);
        c.localGet(6)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(cBytes);

        c.globalGet(lin.spGlobal()).localSet(savedSp);
        c.localGet(aBytes)
                .localGet(bBytes)
                .op(SimpleOp.I32_ADD)
                .localGet(cBytes)
                .op(SimpleOp.I32_ADD)
                .call(fPush)
                .localSet(buf);
        c.localGet(buf).localGet(aBytes).op(SimpleOp.I32_ADD).localSet(bPtr);
        c.localGet(bPtr).localGet(bBytes).op(SimpleOp.I32_ADD).localSet(cPtr);

        // Stage A, B into scratch and zero C
        c.localGet(0)
                .localGet(1)
                .localGet(buf)
                .localGet(6)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .call(fToMem);
        c.localGet(2)
                .localGet(3)
                .localGet(bPtr)
                .localGet(7)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .call(fToMem);
        c.localGet(cPtr).i32Const(0).localGet(cBytes).memoryFill(m);

        // Exact i-k-j SIMD matmul: c[i, j..j+3] += a[i, p] * b[p, j..j+3]
        c.localGet(8).i32Const(3).op(SimpleOp.I32_SUB).localSet(nLim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(6).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(buf)
                .localGet(i)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(aRow);
        c.localGet(cPtr)
                .localGet(i)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(cRow);

        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(7).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aRow)
                .localGet(p)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localTee(aVal)
                .op(SimpleOp.F32X4_SPLAT)
                .localSet(aVec);
        c.localGet(bPtr)
                .localGet(p)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(bRow);

        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(nLim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(j).i32Const(2).op(SimpleOp.I32_SHL).localSet(jOff);
        c.localGet(cRow).localGet(jOff).op(SimpleOp.I32_ADD).localTee(cp);
        c.localGet(cp)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .localGet(aVec)
                .localGet(bRow)
                .localGet(jOff)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .op(SimpleOp.F32X4_MUL)
                .op(SimpleOp.F32X4_ADD)
                .memOp(MemOpKind.V128_STORE, 2, 0, m);
        c.localGet(j).i32Const(4).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(j).localGet(8).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(j).i32Const(2).op(SimpleOp.I32_SHL).localSet(jOff);
        c.localGet(cRow).localGet(jOff).op(SimpleOp.I32_ADD).localTee(cp);
        c.localGet(cp)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localGet(aVal)
                .localGet(bRow)
                .localGet(jOff)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .memOp(MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();

        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p);
        c.br(0).end().end();

        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        // Copy C back and restore scratch stack
        c.localGet(4)
                .localGet(5)
                .localGet(cPtr)
                .localGet(6)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .call(fFromMem);
        c.localGet(savedSp).localGet(buf).call(fPop);
        return fnMatmulF32Simd;
    }

    /**
     * Bit-exact {@code i-k-j} {@code f64x2} matrix multiply over contiguous {@code $F64Arr} slices
     * staged into the scratch stack ({@code BIP089-D5}).
     */
    public int ensureMatmulF64Simd() {
        if (fnMatmulF64Simd >= 0) return fnMatmulF64Simd;
        int m = lin.ensureLocalMemory();
        int fPush = lin.ensureScratchPush();
        int fPop = lin.ensureScratchPop();
        int fToMem = lin.ensureF64CopyToMem();
        int fFromMem = lin.ensureF64CopyFromMem();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF64 = WasmValType.ref(ts.f64ArrType);
        var fn =
                mod.addFunction(
                        "tensor_matmul_f64_simd",
                        ts.internFuncType(
                                List.of(refF64, i32, refF64, i32, refF64, i32, i32, i32, i32),
                                List.of()),
                        List.of("a", "aOff", "b", "bOff", "out", "outOff", "M", "K", "N"));
        fnMatmulF64Simd = fn.funcIndex();
        int savedSp = fn.addLocal("savedSp", i32, 9);
        int aBytes = fn.addLocal("aBytes", i32, 9);
        int bBytes = fn.addLocal("bBytes", i32, 9);
        int cBytes = fn.addLocal("cBytes", i32, 9);
        int buf = fn.addLocal("buf", i32, 9);
        int bPtr = fn.addLocal("bPtr", i32, 9);
        int cPtr = fn.addLocal("cPtr", i32, 9);
        int i = fn.addLocal("i", i32, 9);
        int p = fn.addLocal("p", i32, 9);
        int j = fn.addLocal("j", i32, 9);
        int nLim = fn.addLocal("nLim", i32, 9);
        int aRow = fn.addLocal("aRow", i32, 9);
        int bRow = fn.addLocal("bRow", i32, 9);
        int cRow = fn.addLocal("cRow", i32, 9);
        int jOff = fn.addLocal("jOff", i32, 9);
        int aVal = fn.addLocal("aVal", WasmValType.F64, 9);
        int aVec = fn.addLocal("aVec", WasmValType.V128, 9);
        int cp = fn.addLocal("cp", i32, 9);
        WasmCodeBuilder c = fn.code();

        c.localGet(6)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(aBytes);
        c.localGet(7)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(bBytes);
        c.localGet(6)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(cBytes);

        c.globalGet(lin.spGlobal()).localSet(savedSp);
        c.localGet(aBytes)
                .localGet(bBytes)
                .op(SimpleOp.I32_ADD)
                .localGet(cBytes)
                .op(SimpleOp.I32_ADD)
                .call(fPush)
                .localSet(buf);
        c.localGet(buf).localGet(aBytes).op(SimpleOp.I32_ADD).localSet(bPtr);
        c.localGet(bPtr).localGet(bBytes).op(SimpleOp.I32_ADD).localSet(cPtr);

        c.localGet(0)
                .localGet(1)
                .localGet(buf)
                .localGet(6)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .call(fToMem);
        c.localGet(2)
                .localGet(3)
                .localGet(bPtr)
                .localGet(7)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .call(fToMem);
        c.localGet(cPtr).i32Const(0).localGet(cBytes).memoryFill(m);

        c.localGet(8).i32Const(1).op(SimpleOp.I32_SUB).localSet(nLim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(6).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(buf)
                .localGet(i)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(aRow);
        c.localGet(cPtr)
                .localGet(i)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(cRow);

        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(7).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aRow)
                .localGet(p)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .localTee(aVal)
                .op(SimpleOp.F64X2_SPLAT)
                .localSet(aVec);
        c.localGet(bPtr)
                .localGet(p)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(3)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(bRow);

        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(nLim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(j).i32Const(3).op(SimpleOp.I32_SHL).localSet(jOff);
        c.localGet(cRow).localGet(jOff).op(SimpleOp.I32_ADD).localTee(cp);
        c.localGet(cp)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .localGet(aVec)
                .localGet(bRow)
                .localGet(jOff)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 3, 0, m)
                .op(SimpleOp.F64X2_MUL)
                .op(SimpleOp.F64X2_ADD)
                .memOp(MemOpKind.V128_STORE, 3, 0, m);
        c.localGet(j).i32Const(2).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(j).localGet(8).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(j).i32Const(3).op(SimpleOp.I32_SHL).localSet(jOff);
        c.localGet(cRow).localGet(jOff).op(SimpleOp.I32_ADD).localTee(cp);
        c.localGet(cp)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .localGet(aVal)
                .localGet(bRow)
                .localGet(jOff)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F64_LOAD, 3, 0, m)
                .op(SimpleOp.F64_MUL)
                .op(SimpleOp.F64_ADD)
                .memOp(MemOpKind.F64_STORE, 3, 0, m);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();

        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p);
        c.br(0).end().end();

        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(4)
                .localGet(5)
                .localGet(cPtr)
                .localGet(6)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .call(fFromMem);
        c.localGet(savedSp).localGet(buf).call(fPop);
        return fnMatmulF64Simd;
    }

    /**
     * Bit-exact {@code f32x4} {@code A @ B^T} kernel: stages transposed {@code B[n, k] -> B_T[k,
     * n]} into scratch once, then runs the exact {@code i-k-j} {@code f32x4} SIMD loop ({@code
     * BIP089-D5}).
     */
    public int ensureMatmulNtF32Simd() {
        if (fnMatmulNtF32Simd >= 0) return fnMatmulNtF32Simd;
        int m = lin.ensureLocalMemory();
        int fPush = lin.ensureScratchPush();
        int fPop = lin.ensureScratchPop();
        int fToMem = lin.ensureF32CopyToMem();
        int fFromMem = lin.ensureF32CopyFromMem();
        WasmValType i32 = WasmValType.I32;
        WasmValType refF32 = WasmValType.ref(ts.f32ArrType);
        var fn =
                mod.addFunction(
                        "tensor_matmul_nt_f32_simd",
                        ts.internFuncType(
                                List.of(refF32, i32, refF32, i32, refF32, i32, i32, i32, i32),
                                List.of()),
                        List.of("a", "aOff", "b", "bOff", "out", "outOff", "M", "K", "N"));
        fnMatmulNtF32Simd = fn.funcIndex();
        int savedSp = fn.addLocal("savedSp", i32, 9);
        int aBytes = fn.addLocal("aBytes", i32, 9);
        int bBytes = fn.addLocal("bBytes", i32, 9);
        int cBytes = fn.addLocal("cBytes", i32, 9);
        int buf = fn.addLocal("buf", i32, 9);
        int bPtr = fn.addLocal("bPtr", i32, 9);
        int cPtr = fn.addLocal("cPtr", i32, 9);
        int i = fn.addLocal("i", i32, 9);
        int p = fn.addLocal("p", i32, 9);
        int j = fn.addLocal("j", i32, 9);
        int nLim = fn.addLocal("nLim", i32, 9);
        int aRow = fn.addLocal("aRow", i32, 9);
        int bRow = fn.addLocal("bRow", i32, 9);
        int cRow = fn.addLocal("cRow", i32, 9);
        int jOff = fn.addLocal("jOff", i32, 9);
        int aVal = fn.addLocal("aVal", WasmValType.F32, 9);
        int aVec = fn.addLocal("aVec", WasmValType.V128, 9);
        int cp = fn.addLocal("cp", i32, 9);
        WasmCodeBuilder c = fn.code();

        c.localGet(6)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(aBytes);
        c.localGet(7)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(bBytes);
        c.localGet(6)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .i32Const(15)
                .op(SimpleOp.I32_ADD)
                .i32Const(-16)
                .op(SimpleOp.I32_AND)
                .localSet(cBytes);

        c.globalGet(lin.spGlobal()).localSet(savedSp);
        c.localGet(aBytes)
                .localGet(bBytes)
                .op(SimpleOp.I32_ADD)
                .localGet(cBytes)
                .op(SimpleOp.I32_ADD)
                .call(fPush)
                .localSet(buf);
        c.localGet(buf).localGet(aBytes).op(SimpleOp.I32_ADD).localSet(bPtr);
        c.localGet(bPtr).localGet(bBytes).op(SimpleOp.I32_ADD).localSet(cPtr);

        // Stage A directly; transpose B[N, K] into bPtr[K, N] once; zero C
        c.localGet(0)
                .localGet(1)
                .localGet(buf)
                .localGet(6)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .call(fToMem);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(8).op(SimpleOp.I32_GE_S).brIf(1);
        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(7).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(bPtr)
                .localGet(p)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .localGet(j)
                .op(SimpleOp.I32_ADD)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .localGet(3)
                .localGet(j)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(p)
                .op(SimpleOp.I32_ADD)
                .arrayGet(ts.f32ArrType)
                .memOp(MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p);
        c.br(0).end().end();
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();
        c.localGet(cPtr).i32Const(0).localGet(cBytes).memoryFill(m);

        // Identical exact i-k-j SIMD loop
        c.localGet(8).i32Const(3).op(SimpleOp.I32_SUB).localSet(nLim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(6).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(buf)
                .localGet(i)
                .localGet(7)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(aRow);
        c.localGet(cPtr)
                .localGet(i)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(cRow);

        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(7).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aRow)
                .localGet(p)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localTee(aVal)
                .op(SimpleOp.F32X4_SPLAT)
                .localSet(aVec);
        c.localGet(bPtr)
                .localGet(p)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .localSet(bRow);

        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(nLim).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(j).i32Const(2).op(SimpleOp.I32_SHL).localSet(jOff);
        c.localGet(cRow).localGet(jOff).op(SimpleOp.I32_ADD).localTee(cp);
        c.localGet(cp)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .localGet(aVec)
                .localGet(bRow)
                .localGet(jOff)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 2, 0, m)
                .op(SimpleOp.F32X4_MUL)
                .op(SimpleOp.F32X4_ADD)
                .memOp(MemOpKind.V128_STORE, 2, 0, m);
        c.localGet(j).i32Const(4).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();

        c.block().loop();
        c.localGet(j).localGet(8).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(j).i32Const(2).op(SimpleOp.I32_SHL).localSet(jOff);
        c.localGet(cRow).localGet(jOff).op(SimpleOp.I32_ADD).localTee(cp);
        c.localGet(cp)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localGet(aVal)
                .localGet(bRow)
                .localGet(jOff)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .memOp(MemOpKind.F32_STORE, 2, 0, m);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();

        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p);
        c.br(0).end().end();

        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(4)
                .localGet(5)
                .localGet(cPtr)
                .localGet(6)
                .localGet(8)
                .op(SimpleOp.I32_MUL)
                .call(fFromMem);
        c.localGet(savedSp).localGet(buf).call(fPop);
        return fnMatmulNtF32Simd;
    }

    /**
     * Emits the {@code simdMode} check inside {@link WasmTensorOpsGen}'s {@code tensor_matmul}
     * ({@code 1 = f32x4}, {@code 2 = f64x2}, {@code 0 = scalar fallback}).
     */
    public void emitMatmulSimdCheck(
            WasmCodeBuilder c,
            WasmTensorCoreGen core,
            int a2,
            int b2,
            int dt,
            int accumDtParam,
            int m,
            int kDim,
            int n,
            int simdMode) {
        c.localGet(a2)
                .call(core.fnIsContig)
                .localGet(b2)
                .call(core.fnIsContig)
                .op(SimpleOp.I32_AND)
                .localGet(m)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .localGet(kDim)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .localGet(n)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .localGet(accumDtParam)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(accumDtParam)
                .i32Const(WasmTensorCoreGen.DT_FLOAT)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .localGet(m)
                .localGet(kDim)
                .op(SimpleOp.I32_MUL)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .i32Const(64)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.i32Const(1).localSet(simdMode);
        c.else_();
        c.localGet(dt)
                .i32Const(WasmTensorCoreGen.DT_DOUBLE)
                .op(SimpleOp.I32_EQ)
                .localGet(accumDtParam)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(accumDtParam)
                .i32Const(WasmTensorCoreGen.DT_DOUBLE)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_AND)
                .localGet(m)
                .localGet(kDim)
                .op(SimpleOp.I32_MUL)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .i32Const(32)
                .op(SimpleOp.I32_GE_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.i32Const(2).localSet(simdMode);
        c.end();
        c.end();
        c.end();
    }

    /** Emits one contiguous batch slice dispatch into {@code tensor_matmul_{f32,f64}_simd}. */
    public void emitMatmulSimdBatchDispatch(
            WasmCodeBuilder c,
            WasmTensorCoreGen core,
            int simdMode,
            int a2,
            int b2,
            int aCoords,
            int bbCoords,
            int aBr,
            int bBr,
            int aSliceOff,
            int bSliceOff,
            int outData,
            int pos,
            int m,
            int kDim,
            int n) {
        c.localGet(aCoords).localGet(aBr).i32Const(0).arraySet(ts.i32ArrType);
        c.localGet(aCoords)
                .localGet(aBr)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .arraySet(ts.i32ArrType);
        c.localGet(bbCoords).localGet(bBr).i32Const(0).arraySet(ts.i32ArrType);
        c.localGet(bbCoords)
                .localGet(bBr)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .arraySet(ts.i32ArrType);
        c.localGet(aCoords)
                .localGet(a2)
                .structGet(ts.tensorType, 2)
                .localGet(a2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .localSet(aSliceOff);
        c.localGet(bbCoords)
                .localGet(b2)
                .structGet(ts.tensorType, 2)
                .localGet(b2)
                .structGet(ts.tensorType, 3)
                .call(core.fnFlatOffset)
                .localSet(bSliceOff);
        c.localGet(simdMode).i32Const(1).op(SimpleOp.I32_EQ).if_();
        if (core.gpuRuntime() != null) {
            int fnHost = core.gpuRuntime().ensureHostDataHelper();
            c.i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(a2)
                    .structGet(ts.tensorType, 5)
                    .call(fnHost)
                    .refCast(ts.f32ArrType)
                    .localGet(aSliceOff)
                    .i32Const(WasmTensorCoreGen.DT_FLOAT)
                    .localGet(b2)
                    .structGet(ts.tensorType, 5)
                    .call(fnHost)
                    .refCast(ts.f32ArrType);
        } else {
            c.localGet(a2)
                    .structGet(ts.tensorType, 5)
                    .refCast(ts.f32ArrType)
                    .localGet(aSliceOff)
                    .localGet(b2)
                    .structGet(ts.tensorType, 5)
                    .refCast(ts.f32ArrType);
        }
        c.localGet(bSliceOff)
                .localGet(outData)
                .refCast(ts.f32ArrType)
                .localGet(pos)
                .localGet(m)
                .localGet(kDim)
                .localGet(n)
                .call(ensureMatmulF32Simd());
        c.else_();
        c.localGet(a2)
                .structGet(ts.tensorType, 5)
                .refCast(ts.f64ArrType)
                .localGet(aSliceOff)
                .localGet(b2)
                .structGet(ts.tensorType, 5)
                .refCast(ts.f64ArrType)
                .localGet(bSliceOff)
                .localGet(outData)
                .refCast(ts.f64ArrType)
                .localGet(pos)
                .localGet(m)
                .localGet(kDim)
                .localGet(n)
                .call(ensureMatmulF64Simd());
        c.end();
        c.localGet(pos)
                .localGet(m)
                .localGet(n)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(pos);
    }

    /**
     * Exact integer {@code i32x4.dot_i16x8_s} dot product for quantized {@code Q8_0} blocks ({@code
     * 32} signed {@code i8} weights × {@code 32} signed {@code i8} activations per block) in linear
     * memory: {@code (wPtr, xPtr, numBlocks, wScalesPtr, xScalesPtr) -> f32} ({@code BIP089-D5}).
     */
    public int ensureSimdDotQ8_0() {
        if (fnSimdDotQ8_0 >= 0) return fnSimdDotQ8_0;
        int m = lin.ensureLocalMemory();
        WasmValType i32 = WasmValType.I32;
        WasmValType f32 = WasmValType.F32;
        var fn =
                mod.addFunction(
                        "lin_simd_dot_q8_0",
                        ts.internFuncType(List.of(i32, i32, i32, i32, i32), List.of(f32)),
                        List.of("wPtr", "xPtr", "numBlocks", "wScalesPtr", "xScalesPtr"));
        fnSimdDotQ8_0 = fn.funcIndex();
        int b = fn.addLocal("b", i32, 5);
        int off = fn.addLocal("off", i32, 5);
        int vw0 = fn.addLocal("vw0", WasmValType.V128, 5);
        int vx0 = fn.addLocal("vx0", WasmValType.V128, 5);
        int vw1 = fn.addLocal("vw1", WasmValType.V128, 5);
        int vx1 = fn.addLocal("vx1", WasmValType.V128, 5);
        int isum = fn.addLocal("isum", WasmValType.V128, 5);
        int acc = fn.addLocal("acc", f32, 5);
        WasmCodeBuilder c = fn.code();

        c.f32Const(0.0f).localSet(acc);
        c.i32Const(0).localSet(b);
        c.block().loop();
        c.localGet(b).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(b).i32Const(5).op(SimpleOp.I32_SHL).localSet(off); // b * 32
        c.localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 0, 0, m)
                .localSet(vw0);
        c.localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 0, 0, m)
                .localSet(vx0);
        c.localGet(0)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 0, 16, m)
                .localSet(vw1);
        c.localGet(1)
                .localGet(off)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.V128_LOAD, 0, 16, m)
                .localSet(vx1);

        // Low 8 + High 8 of first 16 bytes, plus Low 8 + High 8 of second 16 bytes
        c.localGet(vw0)
                .op(SimpleOp.I16X8_EXTEND_LOW_I8X16_S)
                .localGet(vx0)
                .op(SimpleOp.I16X8_EXTEND_LOW_I8X16_S)
                .op(SimpleOp.I32X4_DOT_I16X8_S);
        c.localGet(vw0)
                .op(SimpleOp.I16X8_EXTEND_HIGH_I8X16_S)
                .localGet(vx0)
                .op(SimpleOp.I16X8_EXTEND_HIGH_I8X16_S)
                .op(SimpleOp.I32X4_DOT_I16X8_S)
                .op(SimpleOp.I32X4_ADD);
        c.localGet(vw1)
                .op(SimpleOp.I16X8_EXTEND_LOW_I8X16_S)
                .localGet(vx1)
                .op(SimpleOp.I16X8_EXTEND_LOW_I8X16_S)
                .op(SimpleOp.I32X4_DOT_I16X8_S)
                .op(SimpleOp.I32X4_ADD);
        c.localGet(vw1)
                .op(SimpleOp.I16X8_EXTEND_HIGH_I8X16_S)
                .localGet(vx1)
                .op(SimpleOp.I16X8_EXTEND_HIGH_I8X16_S)
                .op(SimpleOp.I32X4_DOT_I16X8_S)
                .op(SimpleOp.I32X4_ADD)
                .localSet(isum);

        // Horizontal sum of 4 i32 lanes -> f32 * wScale * xScale
        c.localGet(acc);
        c.localGet(isum)
                .simdLane(SimdLaneOp.I32X4_EXTRACT_LANE, 0)
                .localGet(isum)
                .simdLane(SimdLaneOp.I32X4_EXTRACT_LANE, 1)
                .op(SimpleOp.I32_ADD)
                .localGet(isum)
                .simdLane(SimdLaneOp.I32X4_EXTRACT_LANE, 2)
                .localGet(isum)
                .simdLane(SimdLaneOp.I32X4_EXTRACT_LANE, 3)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.I32_ADD)
                .op(SimpleOp.F32_CONVERT_I32_S);
        c.localGet(3)
                .localGet(b)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .localGet(4)
                .localGet(b)
                .i32Const(2)
                .op(SimpleOp.I32_SHL)
                .op(SimpleOp.I32_ADD)
                .memOp(MemOpKind.F32_LOAD, 2, 0, m)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_MUL)
                .op(SimpleOp.F32_ADD)
                .localSet(acc);

        c.localGet(b).i32Const(1).op(SimpleOp.I32_ADD).localSet(b);
        c.br(0).end().end();
        c.localGet(acc);
        return fnSimdDotQ8_0;
    }
}
