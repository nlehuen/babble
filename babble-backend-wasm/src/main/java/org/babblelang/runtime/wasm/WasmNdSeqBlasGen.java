package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates deterministic IEEE-754 BLAS-1/2/3 WasmGC helpers ({@code dot}, {@code scale}, {@code
 * axpy}, {@code gemv}, {@code ger}, {@code gemm}) on strided {@code $Slice} and {@code $NdSlice}
 * views ({@code BIP108-D8}), matching {@link org.babblelang.runtime.jvm.SliceBlas} bit-for-bit.
 */
public final class WasmNdSeqBlasGen {
    private static final int SL_BACK = WasmSliceOpsGen.SLICE_BACKING_FIELD;
    private static final int SL_OFF = WasmSliceOpsGen.SLICE_OFFSET_FIELD;
    private static final int SL_LEN = WasmSliceOpsGen.SLICE_LENGTH_FIELD;
    private static final int SL_ST = WasmSliceOpsGen.SLICE_STRIDE_FIELD;

    private static final int NSL_BACK = 0;
    private static final int NSL_OFF = 1;
    private static final int NSL_SH = 2;
    private static final int NSL_ST = 3;

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmSliceOpsGen slices;
    private final WasmTensorCoreGen tensorCore;

    private int fnDotSliceF32 = -1;
    private int fnDotSliceF64 = -1;
    private int fnDotStridedF32 = -1;
    private int fnDotStridedF64 = -1;
    private int fnScaleSliceF32 = -1;
    private int fnScaleSliceF64 = -1;
    private int fnAxpySliceF32 = -1;
    private int fnAxpySliceF64 = -1;
    private int fnScaleAnyF32 = -1;
    private int fnScaleAnyF64 = -1;
    private int fnAxpyAnyF32 = -1;
    private int fnAxpyAnyF64 = -1;
    private int fnGemvF32 = -1;
    private int fnGemvF64 = -1;
    private int fnGerF32 = -1;
    private int fnGerF64 = -1;
    private int fnGemmF32 = -1;
    private int fnGemmF64 = -1;

    public WasmNdSeqBlasGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmSliceOpsGen slices,
            WasmTensorCoreGen tensorCore) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.slices = slices;
        this.tensorCore = tensorCore;
    }

    public int ensureDotStridedRaw(boolean dbl) {
        if (dbl && fnDotStridedF64 >= 0) return fnDotStridedF64;
        if (!dbl && fnDotStridedF32 >= 0) return fnDotStridedF32;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refArr = WasmValType.ref(bt);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_dot_strided_f64" : "slice_dot_strided_f32",
                        ts.internFuncType(
                                List.of(
                                        refArr,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        refArr,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(ft)),
                        List.of("a", "aOff", "aSt", "b", "bOff", "bSt", "len"));
        WasmCodeBuilder c = fn.code();
        int s0 = fn.addLocal("s0", ft, 7);
        int s1 = fn.addLocal("s1", ft, 7);
        int s2 = fn.addLocal("s2", ft, 7);
        int s3 = fn.addLocal("s3", ft, 7);
        int sum = fn.addLocal("sum", ft, 7);
        int i = fn.addLocal("i", WasmValType.I32, 7);
        int lim = fn.addLocal("lim", WasmValType.I32, 7);
        SimpleOp addOp = dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD;
        SimpleOp mulOp = dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL;

        c.localGet(6).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        for (int k = 0; k < 4; k++) {
            int sVar = k == 0 ? s0 : (k == 1 ? s1 : (k == 2 ? s2 : s3));
            c.localGet(sVar);
            c.localGet(0).localGet(1).localGet(i);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.localGet(2).op(SimpleOp.I32_MUL).op(SimpleOp.I32_ADD).arrayGet(bt);
            c.localGet(3).localGet(4).localGet(i);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.localGet(5).op(SimpleOp.I32_MUL).op(SimpleOp.I32_ADD).arrayGet(bt);
            c.op(mulOp).op(addOp).localSet(sVar);
        }
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(s0)
                .localGet(s1)
                .op(addOp)
                .localGet(s2)
                .localGet(s3)
                .op(addOp)
                .op(addOp)
                .localSet(sum);
        c.block().loop();
        c.localGet(i).localGet(6).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sum)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .localGet(2)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .localGet(3)
                .localGet(4)
                .localGet(i)
                .localGet(5)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(mulOp)
                .op(addOp)
                .localSet(sum);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(sum);

        if (dbl) {
            fnDotStridedF64 = fn.funcIndex();
            return fnDotStridedF64;
        }
        fnDotStridedF32 = fn.funcIndex();
        return fnDotStridedF32;
    }

    public int ensureDotSlice(boolean dbl) {
        if (dbl && fnDotSliceF64 >= 0) return fnDotSliceF64;
        if (!dbl && fnDotSliceF32 >= 0) return fnDotSliceF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refSlice = WasmValType.ref(ts.sliceType);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_dot_view_f64" : "slice_dot_view_f32",
                        ts.internFuncType(
                                List.of(refSlice, refSlice, WasmValType.I32), List.of(ft)),
                        List.of("a", "b", "line"));
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int aSt = fn.addLocal("aSt", WasmValType.I32, 3);
        int bSt = fn.addLocal("bSt", WasmValType.I32, 3);
        int aData = fn.addLocal("aData", WasmValType.refNull(bt), 3);
        int bData = fn.addLocal("bData", WasmValType.refNull(bt), 3);

        c.localGet(0)
                .structGet(ts.sliceType, SL_LEN)
                .localTee(len)
                .localGet(1)
                .structGet(ts.sliceType, SL_LEN)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "Slice length mismatch in dot");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(aData);
        c.localGet(1)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(bData);
        c.localGet(0).structGet(ts.sliceType, SL_ST).localSet(aSt);
        c.localGet(1).structGet(ts.sliceType, SL_ST).localSet(bSt);

        c.localGet(aSt)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .localGet(bSt)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_(ft);
        c.localGet(aData)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.sliceType, SL_OFF)
                .localGet(len)
                .localGet(bData)
                .refAsNonNull()
                .localGet(1)
                .structGet(ts.sliceType, SL_OFF)
                .localGet(len)
                .localGet(2)
                .call(slices.ensureDotRaw(dbl));
        c.else_();
        c.localGet(aData)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.sliceType, SL_OFF)
                .localGet(aSt)
                .localGet(bData)
                .refAsNonNull()
                .localGet(1)
                .structGet(ts.sliceType, SL_OFF)
                .localGet(bSt)
                .localGet(len)
                .call(ensureDotStridedRaw(dbl));
        c.end();

        if (dbl) {
            fnDotSliceF64 = fn.funcIndex();
            return fnDotSliceF64;
        }
        fnDotSliceF32 = fn.funcIndex();
        return fnDotSliceF32;
    }

    public int ensureScaleSlice(boolean dbl) {
        if (dbl && fnScaleSliceF64 >= 0) return fnScaleSliceF64;
        if (!dbl && fnScaleSliceF32 >= 0) return fnScaleSliceF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refSlice = WasmValType.ref(ts.sliceType);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_scale_view_f64" : "slice_scale_view_f32",
                        ts.internFuncType(List.of(refSlice, ft), List.of()),
                        List.of("dst", "alpha"));
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("arr", WasmValType.refNull(bt), 2);
        int off = fn.addLocal("off", WasmValType.I32, 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int st = fn.addLocal("st", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int idx = fn.addLocal("idx", WasmValType.I32, 2);
        c.localGet(0)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(arr);
        c.localGet(0).structGet(ts.sliceType, SL_OFF).localSet(off);
        c.localGet(0).structGet(ts.sliceType, SL_LEN).localSet(len);
        c.localGet(0).structGet(ts.sliceType, SL_ST).localSet(st);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(off)
                .localGet(i)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(idx);
        c.localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(arr)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(bt)
                .localGet(1)
                .op(dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL)
                .arraySet(bt);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        if (dbl) {
            fnScaleSliceF64 = fn.funcIndex();
            return fnScaleSliceF64;
        }
        fnScaleSliceF32 = fn.funcIndex();
        return fnScaleSliceF32;
    }

    public int ensureAxpySlice(boolean dbl) {
        if (dbl && fnAxpySliceF64 >= 0) return fnAxpySliceF64;
        if (!dbl && fnAxpySliceF32 >= 0) return fnAxpySliceF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refSlice = WasmValType.ref(ts.sliceType);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_axpy_view_f64" : "slice_axpy_view_f32",
                        ts.internFuncType(
                                List.of(refSlice, ft, refSlice, WasmValType.I32), List.of()),
                        List.of("dst", "alpha", "x", "line"));
        WasmCodeBuilder c = fn.code();
        int dArr = fn.addLocal("dArr", WasmValType.refNull(bt), 4);
        int xArr = fn.addLocal("xArr", WasmValType.refNull(bt), 4);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 4);
        int xOff = fn.addLocal("xOff", WasmValType.I32, 4);
        int dSt = fn.addLocal("dSt", WasmValType.I32, 4);
        int xSt = fn.addLocal("xSt", WasmValType.I32, 4);
        int len = fn.addLocal("len", WasmValType.I32, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int di = fn.addLocal("di", WasmValType.I32, 4);

        c.localGet(0)
                .structGet(ts.sliceType, SL_LEN)
                .localTee(len)
                .localGet(2)
                .structGet(ts.sliceType, SL_LEN)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "Slice length mismatch in axpy");
        c.localGet(3).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(dArr);
        c.localGet(2)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(xArr);
        c.localGet(0).structGet(ts.sliceType, SL_OFF).localSet(dOff);
        c.localGet(2).structGet(ts.sliceType, SL_OFF).localSet(xOff);
        c.localGet(0).structGet(ts.sliceType, SL_ST).localSet(dSt);
        c.localGet(2).structGet(ts.sliceType, SL_ST).localSet(xSt);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dOff)
                .localGet(i)
                .localGet(dSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(di);
        c.localGet(dArr)
                .refAsNonNull()
                .localGet(di)
                .localGet(dArr)
                .refAsNonNull()
                .localGet(di)
                .arrayGet(bt)
                .localGet(1)
                .localGet(xArr)
                .refAsNonNull()
                .localGet(xOff)
                .localGet(i)
                .localGet(xSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL)
                .op(dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD)
                .arraySet(bt);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        if (dbl) {
            fnAxpySliceF64 = fn.funcIndex();
            return fnAxpySliceF64;
        }
        fnAxpySliceF32 = fn.funcIndex();
        return fnAxpySliceF32;
    }

    public int ensureScaleAny(boolean dbl) {
        if (dbl && fnScaleAnyF64 >= 0) return fnScaleAnyF64;
        if (!dbl && fnScaleAnyF32 >= 0) return fnScaleAnyF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "nd_scale_f64" : "nd_scale_f32",
                        ts.internFuncType(List.of(ts.anyRef(), ft), List.of()),
                        List.of("seq", "alpha"));
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 2);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 2);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 2);
        int arr = fn.addLocal("arr", WasmValType.refNull(bt), 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int total = fn.addLocal("total", WasmValType.I32, 2);
        int baseOff = fn.addLocal("baseOff", WasmValType.I32, 2);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int k = fn.addLocal("k", WasmValType.I32, 2);
        int flat = fn.addLocal("flat", WasmValType.I32, 2);

        c.localGet(0).refTest(ts.sliceType).if_();
        c.localGet(0).refCast(ts.sliceType).localGet(1).call(ensureScaleSlice(dbl)).return_().end();

        c.localGet(0).refCast(ts.ndSliceType).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(sh).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().return_().end();
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(baseOff);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(arr);
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(coords);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        emitComputeFlat32(c, baseOff, coords, st, rank, k, flat);
        c.localGet(arr)
                .refAsNonNull()
                .localGet(flat)
                .localGet(arr)
                .refAsNonNull()
                .localGet(flat)
                .arrayGet(bt)
                .localGet(1)
                .op(dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL)
                .arraySet(bt);
        c.localGet(coords)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        if (dbl) {
            fnScaleAnyF64 = fn.funcIndex();
            return fnScaleAnyF64;
        }
        fnScaleAnyF32 = fn.funcIndex();
        return fnScaleAnyF32;
    }

    public int ensureAxpyAny(boolean dbl) {
        if (dbl && fnAxpyAnyF64 >= 0) return fnAxpyAnyF64;
        if (!dbl && fnAxpyAnyF32 >= 0) return fnAxpyAnyF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "nd_axpy_f64" : "nd_axpy_f32",
                        ts.internFuncType(
                                List.of(ts.anyRef(), ft, ts.anyRef(), WasmValType.I32), List.of()),
                        List.of("dst", "alpha", "x", "line"));
        WasmCodeBuilder c = fn.code();
        int nd = fn.addLocal("nd", WasmValType.refNull(ts.ndSliceType), 4);
        int nx = fn.addLocal("nx", WasmValType.refNull(ts.ndSliceType), 4);
        int dSh = fn.addLocal("dSh", WasmValType.refNull(ts.i32ArrType), 4);
        int xSh = fn.addLocal("xSh", WasmValType.refNull(ts.i32ArrType), 4);
        int dSt = fn.addLocal("dSt", WasmValType.refNull(ts.i32ArrType), 4);
        int xSt = fn.addLocal("xSt", WasmValType.refNull(ts.i32ArrType), 4);
        int dArr = fn.addLocal("dArr", WasmValType.refNull(bt), 4);
        int xArr = fn.addLocal("xArr", WasmValType.refNull(bt), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int total = fn.addLocal("total", WasmValType.I32, 4);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 4);
        int xOff = fn.addLocal("xOff", WasmValType.I32, 4);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int dFlat = fn.addLocal("dFlat", WasmValType.I32, 4);
        int xFlat = fn.addLocal("xFlat", WasmValType.I32, 4);

        c.localGet(0).refTest(ts.sliceType).if_();
        c.localGet(2).refTest(ts.sliceType).op(SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: Slice rank mismatch in axpy");
        c.localGet(3).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(0)
                .refCast(ts.sliceType)
                .localGet(1)
                .localGet(2)
                .refCast(ts.sliceType)
                .localGet(3)
                .call(ensureAxpySlice(dbl))
                .return_()
                .end();

        c.localGet(2).refTest(ts.ndSliceType).op(SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: Slice rank mismatch in axpy");
        c.localGet(3).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(0).refCast(ts.ndSliceType).localSet(nd);
        c.localGet(2).refCast(ts.ndSliceType).localSet(nx);
        c.localGet(nd).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(dSh);
        c.localGet(nx).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(xSh);
        emitCheckShapesEqual(c, dSh, xSh, "Slice shape mismatch in axpy", 3, rank, k);

        c.localGet(dSh).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().return_().end();
        c.localGet(nd).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(dSt);
        c.localGet(nx).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(xSt);
        c.localGet(nd).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(dOff);
        c.localGet(nx).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(xOff);
        c.localGet(nd)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(dArr);
        c.localGet(nx)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(xArr);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        emitComputeFlat32(c, dOff, coords, dSt, rank, k, dFlat);
        emitComputeFlat32(c, xOff, coords, xSt, rank, k, xFlat);
        c.localGet(dArr)
                .refAsNonNull()
                .localGet(dFlat)
                .localGet(dArr)
                .refAsNonNull()
                .localGet(dFlat)
                .arrayGet(bt)
                .localGet(1)
                .localGet(xArr)
                .refAsNonNull()
                .localGet(xFlat)
                .arrayGet(bt)
                .op(dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL)
                .op(dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD)
                .arraySet(bt);
        c.localGet(coords)
                .refAsNonNull()
                .localGet(dSh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        if (dbl) {
            fnAxpyAnyF64 = fn.funcIndex();
            return fnAxpyAnyF64;
        }
        fnAxpyAnyF32 = fn.funcIndex();
        return fnAxpyAnyF32;
    }

    public int ensureGemv(boolean dbl) {
        if (dbl && fnGemvF64 >= 0) return fnGemvF64;
        if (!dbl && fnGemvF32 >= 0) return fnGemvF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refSlice = WasmValType.ref(ts.sliceType);
        WasmValType refNdSlice = WasmValType.ref(ts.ndSliceType);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_gemv_f64" : "slice_gemv_f32",
                        ts.internFuncType(
                                List.of(refSlice, ft, refNdSlice, refSlice, ft, WasmValType.I32),
                                List.of()),
                        List.of("dst", "alpha", "a", "x", "beta", "line"));
        WasmCodeBuilder c = fn.code();
        int aSh = fn.addLocal("aSh", WasmValType.refNull(ts.i32ArrType), 6);
        int aSt = fn.addLocal("aSt", WasmValType.refNull(ts.i32ArrType), 6);
        int m = fn.addLocal("m", WasmValType.I32, 6);
        int k = fn.addLocal("k", WasmValType.I32, 6);
        int dArr = fn.addLocal("dArr", WasmValType.refNull(bt), 6);
        int aArr = fn.addLocal("aArr", WasmValType.refNull(bt), 6);
        int xArr = fn.addLocal("xArr", WasmValType.refNull(bt), 6);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 6);
        int dSt = fn.addLocal("dSt", WasmValType.I32, 6);
        int aOff = fn.addLocal("aOff", WasmValType.I32, 6);
        int aS0 = fn.addLocal("aS0", WasmValType.I32, 6);
        int aS1 = fn.addLocal("aS1", WasmValType.I32, 6);
        int xOff = fn.addLocal("xOff", WasmValType.I32, 6);
        int xSt = fn.addLocal("xSt", WasmValType.I32, 6);
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int idx = fn.addLocal("idx", WasmValType.I32, 6);
        int dot = fn.addLocal("dot", ft, 6);

        c.localGet(2).structGet(ts.ndSliceType, NSL_SH).localTee(aSh).arrayLen();
        c.i32Const(2).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: gemv matrix A must have rank 2");
        c.localGet(5).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(aSh).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(aSh).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(k);
        c.localGet(0)
                .structGet(ts.sliceType, SL_LEN)
                .localGet(m)
                .op(SimpleOp.I32_NE)
                .localGet(3)
                .structGet(ts.sliceType, SL_LEN)
                .localGet(k)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: gemv shape mismatch");
        c.localGet(5).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(m).op(SimpleOp.I32_EQZ).if_().return_().end();

        c.localGet(0)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(dArr);
        c.localGet(2)
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(aArr);
        c.localGet(3)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(xArr);
        c.localGet(0).structGet(ts.sliceType, SL_OFF).localSet(dOff);
        c.localGet(0).structGet(ts.sliceType, SL_ST).localSet(dSt);
        c.localGet(2).structGet(ts.ndSliceType, NSL_OFF).localSet(aOff);
        c.localGet(2).structGet(ts.ndSliceType, NSL_ST).localSet(aSt);
        c.localGet(aSt).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(aS0);
        c.localGet(aSt).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(aS1);
        c.localGet(3).structGet(ts.sliceType, SL_OFF).localSet(xOff);
        c.localGet(3).structGet(ts.sliceType, SL_ST).localSet(xSt);

        SimpleOp addOp = dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD;
        SimpleOp mulOp = dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL;
        SimpleOp eqOp = dbl ? SimpleOp.F64_EQ : SimpleOp.F32_EQ;

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(aArr)
                .refAsNonNull()
                .localGet(aOff)
                .localGet(i)
                .localGet(aS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(aS1)
                .localGet(xArr)
                .refAsNonNull()
                .localGet(xOff)
                .localGet(xSt)
                .localGet(k)
                .call(ensureDotStridedRaw(dbl))
                .localSet(dot);
        c.localGet(dOff)
                .localGet(i)
                .localGet(dSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(idx);
        c.localGet(dArr).refAsNonNull().localGet(idx);
        c.localGet(4);
        if (dbl) c.f64Const(0.0);
        else c.f32Const(0.0f);
        c.op(eqOp).if_(ft);
        c.localGet(1).localGet(dot).op(mulOp);
        c.else_();
        c.localGet(1)
                .localGet(dot)
                .op(mulOp)
                .localGet(4)
                .localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(bt)
                .op(mulOp)
                .op(addOp);
        c.end();
        c.arraySet(bt);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        if (dbl) {
            fnGemvF64 = fn.funcIndex();
            return fnGemvF64;
        }
        fnGemvF32 = fn.funcIndex();
        return fnGemvF32;
    }

    public int ensureGer(boolean dbl) {
        if (dbl && fnGerF64 >= 0) return fnGerF64;
        if (!dbl && fnGerF32 >= 0) return fnGerF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refSlice = WasmValType.ref(ts.sliceType);
        WasmValType refNdSlice = WasmValType.ref(ts.ndSliceType);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_ger_f64" : "slice_ger_f32",
                        ts.internFuncType(
                                List.of(refNdSlice, ft, refSlice, refSlice, WasmValType.I32),
                                List.of()),
                        List.of("dst", "alpha", "x", "y", "line"));
        WasmCodeBuilder c = fn.code();
        int dSh = fn.addLocal("dSh", WasmValType.refNull(ts.i32ArrType), 5);
        int dSt = fn.addLocal("dSt", WasmValType.refNull(ts.i32ArrType), 5);
        int m = fn.addLocal("m", WasmValType.I32, 5);
        int n = fn.addLocal("n", WasmValType.I32, 5);
        int dArr = fn.addLocal("dArr", WasmValType.refNull(bt), 5);
        int xArr = fn.addLocal("xArr", WasmValType.refNull(bt), 5);
        int yArr = fn.addLocal("yArr", WasmValType.refNull(bt), 5);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 5);
        int dS0 = fn.addLocal("dS0", WasmValType.I32, 5);
        int dS1 = fn.addLocal("dS1", WasmValType.I32, 5);
        int xOff = fn.addLocal("xOff", WasmValType.I32, 5);
        int xSt = fn.addLocal("xSt", WasmValType.I32, 5);
        int yOff = fn.addLocal("yOff", WasmValType.I32, 5);
        int ySt = fn.addLocal("ySt", WasmValType.I32, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        int j = fn.addLocal("j", WasmValType.I32, 5);
        int rowOff = fn.addLocal("rowOff", WasmValType.I32, 5);
        int idx = fn.addLocal("idx", WasmValType.I32, 5);
        int ax = fn.addLocal("ax", ft, 5);

        c.localGet(0).structGet(ts.ndSliceType, NSL_SH).localTee(dSh).arrayLen();
        c.i32Const(2).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: ger target must have rank 2");
        c.localGet(4).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(dSh).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(dSh).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(n);
        c.localGet(2)
                .structGet(ts.sliceType, SL_LEN)
                .localGet(m)
                .op(SimpleOp.I32_NE)
                .localGet(3)
                .structGet(ts.sliceType, SL_LEN)
                .localGet(n)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: ger shape mismatch");
        c.localGet(4).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(m)
                .op(SimpleOp.I32_EQZ)
                .localGet(n)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(dArr);
        c.localGet(2)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(xArr);
        c.localGet(3)
                .structGet(ts.sliceType, SL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(yArr);
        c.localGet(0).structGet(ts.ndSliceType, NSL_OFF).localSet(dOff);
        c.localGet(0).structGet(ts.ndSliceType, NSL_ST).localSet(dSt);
        c.localGet(dSt).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(dS0);
        c.localGet(dSt).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(dS1);
        c.localGet(2).structGet(ts.sliceType, SL_OFF).localSet(xOff);
        c.localGet(2).structGet(ts.sliceType, SL_ST).localSet(xSt);
        c.localGet(3).structGet(ts.sliceType, SL_OFF).localSet(yOff);
        c.localGet(3).structGet(ts.sliceType, SL_ST).localSet(ySt);

        SimpleOp addOp = dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD;
        SimpleOp mulOp = dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL;

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1)
                .localGet(xArr)
                .refAsNonNull()
                .localGet(xOff)
                .localGet(i)
                .localGet(xSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(mulOp)
                .localSet(ax);
        c.localGet(dOff)
                .localGet(i)
                .localGet(dS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(rowOff);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(rowOff)
                .localGet(j)
                .localGet(dS1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(idx);
        c.localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(bt)
                .localGet(ax)
                .localGet(yArr)
                .refAsNonNull()
                .localGet(yOff)
                .localGet(j)
                .localGet(ySt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(mulOp)
                .op(addOp)
                .arraySet(bt);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        if (dbl) {
            fnGerF64 = fn.funcIndex();
            return fnGerF64;
        }
        fnGerF32 = fn.funcIndex();
        return fnGerF32;
    }

    public int ensureGemm(boolean dbl) {
        if (dbl && fnGemmF64 >= 0) return fnGemmF64;
        if (!dbl && fnGemmF32 >= 0) return fnGemmF32;
        int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refNdSlice = WasmValType.ref(ts.ndSliceType);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_gemm_f64" : "slice_gemm_f32",
                        ts.internFuncType(
                                List.of(
                                        refNdSlice,
                                        ft,
                                        refNdSlice,
                                        refNdSlice,
                                        ft,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "alpha", "a", "b", "beta", "line"));
        WasmCodeBuilder c = fn.code();
        int dSh = fn.addLocal("dSh", WasmValType.refNull(ts.i32ArrType), 6);
        int aSh = fn.addLocal("aSh", WasmValType.refNull(ts.i32ArrType), 6);
        int bSh = fn.addLocal("bSh", WasmValType.refNull(ts.i32ArrType), 6);
        int dSt = fn.addLocal("dSt", WasmValType.refNull(ts.i32ArrType), 6);
        int aSt = fn.addLocal("aSt", WasmValType.refNull(ts.i32ArrType), 6);
        int bSt = fn.addLocal("bSt", WasmValType.refNull(ts.i32ArrType), 6);
        int m = fn.addLocal("m", WasmValType.I32, 6);
        int n = fn.addLocal("n", WasmValType.I32, 6);
        int k = fn.addLocal("k", WasmValType.I32, 6);
        int dArr = fn.addLocal("dArr", WasmValType.refNull(bt), 6);
        int aArr = fn.addLocal("aArr", WasmValType.refNull(bt), 6);
        int bArr = fn.addLocal("bArr", WasmValType.refNull(bt), 6);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 6);
        int dS0 = fn.addLocal("dS0", WasmValType.I32, 6);
        int dS1 = fn.addLocal("dS1", WasmValType.I32, 6);
        int aOff = fn.addLocal("aOff", WasmValType.I32, 6);
        int aS0 = fn.addLocal("aS0", WasmValType.I32, 6);
        int aS1 = fn.addLocal("aS1", WasmValType.I32, 6);
        int bOff = fn.addLocal("bOff", WasmValType.I32, 6);
        int bS0 = fn.addLocal("bS0", WasmValType.I32, 6);
        int bS1 = fn.addLocal("bS1", WasmValType.I32, 6);
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int p = fn.addLocal("p", WasmValType.I32, 6);
        int j = fn.addLocal("j", WasmValType.I32, 6);
        int dr = fn.addLocal("dr", WasmValType.I32, 6);
        int ar = fn.addLocal("ar", WasmValType.I32, 6);
        int br = fn.addLocal("br", WasmValType.I32, 6);
        int idx = fn.addLocal("idx", WasmValType.I32, 6);
        int av = fn.addLocal("av", ft, 6);

        c.localGet(0).structGet(ts.ndSliceType, NSL_SH).localSet(dSh);
        c.localGet(2).structGet(ts.ndSliceType, NSL_SH).localSet(aSh);
        c.localGet(3).structGet(ts.ndSliceType, NSL_SH).localSet(bSh);
        c.localGet(dSh)
                .refAsNonNull()
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .localGet(aSh)
                .refAsNonNull()
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(bSh)
                .refAsNonNull()
                .arrayLen()
                .i32Const(2)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: gemm requires rank-2 slices");
        c.localGet(5).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(dSh).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(m);
        c.localGet(dSh).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(n);
        c.localGet(aSh).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(k);
        c.localGet(aSh)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(m)
                .op(SimpleOp.I32_NE)
                .localGet(bSh)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(k)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .localGet(bSh)
                .refAsNonNull()
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .localGet(n)
                .op(SimpleOp.I32_NE)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: gemm shape mismatch");
        c.localGet(5).call(rt.fnThrowJavaRuntime).unreachable().end();

        c.localGet(m)
                .op(SimpleOp.I32_EQZ)
                .localGet(n)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(dArr);
        c.localGet(2)
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(aArr);
        c.localGet(3)
                .structGet(ts.ndSliceType, NSL_BACK)
                .refCast(wt)
                .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(bArr);
        c.localGet(0).structGet(ts.ndSliceType, NSL_OFF).localSet(dOff);
        c.localGet(0).structGet(ts.ndSliceType, NSL_ST).localSet(dSt);
        c.localGet(dSt).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(dS0);
        c.localGet(dSt).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(dS1);
        c.localGet(2).structGet(ts.ndSliceType, NSL_OFF).localSet(aOff);
        c.localGet(2).structGet(ts.ndSliceType, NSL_ST).localSet(aSt);
        c.localGet(aSt).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(aS0);
        c.localGet(aSt).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(aS1);
        c.localGet(3).structGet(ts.ndSliceType, NSL_OFF).localSet(bOff);
        c.localGet(3).structGet(ts.ndSliceType, NSL_ST).localSet(bSt);
        c.localGet(bSt).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localSet(bS0);
        c.localGet(bSt).refAsNonNull().i32Const(1).arrayGet(ts.i32ArrType).localSet(bS1);

        SimpleOp addOp = dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD;
        SimpleOp mulOp = dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL;
        SimpleOp eqOp = dbl ? SimpleOp.F64_EQ : SimpleOp.F32_EQ;
        SimpleOp neOp = dbl ? SimpleOp.F64_NE : SimpleOp.F32_NE;

        // Pre-scale / zero dst by beta (beta == 0 overwrites with 0 without reading prior NaNs)
        c.localGet(4);
        if (dbl) c.f64Const(0.0);
        else c.f32Const(0.0f);
        c.op(eqOp).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dOff)
                .localGet(i)
                .localGet(dS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(dr);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dArr)
                .refAsNonNull()
                .localGet(dr)
                .localGet(j)
                .localGet(dS1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD);
        if (dbl) c.f64Const(0.0);
        else c.f32Const(0.0f);
        c.arraySet(bt);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.else_();
        c.localGet(4);
        if (dbl) c.f64Const(1.0);
        else c.f32Const(1.0f);
        c.op(neOp).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dOff)
                .localGet(i)
                .localGet(dS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(dr);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dr)
                .localGet(j)
                .localGet(dS1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(idx);
        c.localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(bt)
                .localGet(4)
                .op(mulOp)
                .arraySet(bt);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.end();
        c.end();

        c.localGet(k).op(SimpleOp.I32_EQZ).if_().return_().end();

        // Sequential k = 0..<K accumulation: dst[i, j] += (alpha * A[i, p]) * B[p, j]
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dOff)
                .localGet(i)
                .localGet(dS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(dr);
        c.localGet(aOff)
                .localGet(i)
                .localGet(aS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(ar);
        c.i32Const(0).localSet(p);
        c.block().loop();
        c.localGet(p).localGet(k).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1)
                .localGet(aArr)
                .refAsNonNull()
                .localGet(ar)
                .localGet(p)
                .localGet(aS1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(mulOp)
                .localSet(av);
        c.localGet(bOff)
                .localGet(p)
                .localGet(bS0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(br);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(j).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dr)
                .localGet(j)
                .localGet(dS1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(idx);
        c.localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .localGet(dArr)
                .refAsNonNull()
                .localGet(idx)
                .arrayGet(bt)
                .localGet(av)
                .localGet(bArr)
                .refAsNonNull()
                .localGet(br)
                .localGet(j)
                .localGet(bS1)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(mulOp)
                .op(addOp)
                .arraySet(bt);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.br(0).end().end();
        c.localGet(p).i32Const(1).op(SimpleOp.I32_ADD).localSet(p);
        c.br(0).end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        if (dbl) {
            fnGemmF64 = fn.funcIndex();
            return fnGemmF64;
        }
        fnGemmF32 = fn.funcIndex();
        return fnGemmF32;
    }

    void emitComputeFlat32(
            WasmCodeBuilder c,
            int baseOffLocal,
            int coordsLocal,
            int stridesLocal,
            int rankLocal,
            int kLocal,
            int outFlatLocal) {
        c.localGet(baseOffLocal).localSet(outFlatLocal);
        c.i32Const(0).localSet(kLocal);
        c.block().loop();
        c.localGet(kLocal).localGet(rankLocal).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(outFlatLocal)
                .localGet(coordsLocal)
                .refAsNonNull()
                .localGet(kLocal)
                .arrayGet(ts.i32ArrType)
                .localGet(stridesLocal)
                .refAsNonNull()
                .localGet(kLocal)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(outFlatLocal);
        c.localGet(kLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(kLocal);
        c.br(0).end().end();
    }

    void emitCheckShapesEqual(
            WasmCodeBuilder c,
            int shALocal,
            int shBLocal,
            String errMsg,
            int lineParam,
            int rankLocal,
            int kLocal) {
        c.localGet(shALocal)
                .refAsNonNull()
                .arrayLen()
                .localTee(rankLocal)
                .localGet(shBLocal)
                .refAsNonNull()
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: " + errMsg);
        c.localGet(lineParam).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.i32Const(0).localSet(kLocal);
        c.block().loop();
        c.localGet(kLocal).localGet(rankLocal).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(shALocal)
                .refAsNonNull()
                .localGet(kLocal)
                .arrayGet(ts.i32ArrType)
                .localGet(shBLocal)
                .refAsNonNull()
                .localGet(kLocal)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "java.lang.IllegalArgumentException: " + errMsg);
        c.localGet(lineParam).call(rt.fnThrowJavaRuntime).unreachable().end();
        c.localGet(kLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(kLocal);
        c.br(0).end().end();
    }
}
