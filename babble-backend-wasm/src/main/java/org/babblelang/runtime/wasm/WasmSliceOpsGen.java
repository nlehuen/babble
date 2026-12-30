package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmFuncEmitter;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;

/**
 * Generates WebAssembly 3.0 WasmGC runtime helpers and HIR lowering for {@code BIP078} {@code slice
 * of T} (zero-copy sub-views, bounds validation, byte-slice LE/BE binary ops, and bit-exact 4-way
 * IEEE-754 BLAS-1 {@code dot}/{@code scale}/{@code axpy}).
 */
public final class WasmSliceOpsGen {
    public static final int SLICE_BACKING_FIELD = 0;
    public static final int SLICE_OFFSET_FIELD = 1;
    public static final int SLICE_LENGTH_FIELD = 2;
    public static final int SLICE_STRIDE_FIELD = 3;

    private static final PrimitiveKind[] ARRAY_KINDS = {
        PrimitiveKind.BYTE,
        PrimitiveKind.SHORT,
        PrimitiveKind.INT,
        PrimitiveKind.LONG,
        PrimitiveKind.FLOAT16,
        PrimitiveKind.BFLOAT16,
        PrimitiveKind.FLOAT,
        PrimitiveKind.DOUBLE,
        PrimitiveKind.BOOL,
        PrimitiveKind.CHAR,
        PrimitiveKind.NONE
    };

    private final WasmModule mod;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmCollectionOpsGen cols;
    private final WasmTupleOpsGen tuples;

    public final int fnSliceOfArray;
    public final int fnSliceOfRange;
    public final int fnSliceOfLen;
    public final int fnSliceSubRange;
    public final int fnSliceSubLen;
    public final int fnSliceSplitAt;
    public final int fnSliceChunks;
    public final int fnSliceFillRange;
    public final int fnSliceCopyTo;
    public final int fnArrayCopyToAny;
    public final int fnSliceToArray;
    public final int fnSliceEq;
    public final int fnSliceHash;
    public final int fnSliceFmt;

    private int fnDotFloatRaw = -1;
    private int fnDotDoubleRaw = -1;
    private int fnScaleFloatRaw = -1;
    private int fnScaleDoubleRaw = -1;
    private int fnAxpyFloatRaw = -1;
    private int fnAxpyDoubleRaw = -1;
    private final WasmModule.FuncDef defSliceEq;
    private final WasmModule.FuncDef defSliceHash;
    private final WasmModule.FuncDef defSliceFmt;
    private WasmLinearMemoryGen lin;
    private WasmSimdKernelsGen simdKernels;
    private WasmNdSeqBlasGen ndBlas;

    public void setSimdKernels(WasmLinearMemoryGen lin, WasmSimdKernelsGen simdKernels) {
        this.lin = lin;
        this.simdKernels = simdKernels;
    }

    public void setNdBlas(WasmNdSeqBlasGen ndBlas) {
        this.ndBlas = ndBlas;
    }

    public void emitPolymorphicBodies(int fnNdEq, int fnNdHash, int fnNdFmt, int fnSameDomain) {
        emitEquals(defSliceEq, fnNdEq, fnSameDomain);
        emitHashCode(defSliceHash, fnNdHash);
        emitFormat(defSliceFmt, fnNdFmt);
    }

    public WasmSliceOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmCollectionOpsGen cols,
            WasmTupleOpsGen tuples) {
        this.mod = mod;
        this.ts = ts;
        this.rt = rt;
        this.arrays = arrays;
        this.cols = cols;
        this.tuples = tuples;

        WasmValType refAnyNull = ts.anyRef();
        WasmValType refSlice = WasmValType.ref(ts.sliceType);
        WasmValType refArrBase = WasmValType.ref(ts.arrayBaseType);
        WasmValType refTuple = WasmValType.ref(ts.tupleType);
        WasmValType refList = WasmValType.ref(ts.listType);
        WasmValType refStr = WasmValType.ref(ts.stringType);

        var dOfArray =
                mod.addFunction(
                        "slice_of_array",
                        ts.internFuncType(List.of(refAnyNull, WasmValType.I32), List.of(refSlice)),
                        List.of("arr", "line"));
        var dOfRange =
                mod.addFunction(
                        "slice_of_range",
                        ts.internFuncType(
                                List.of(
                                        refAnyNull,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(refSlice)),
                        List.of("arr", "start", "end", "line"));
        var dOfLen =
                mod.addFunction(
                        "slice_of_len",
                        ts.internFuncType(
                                List.of(
                                        refAnyNull,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(refSlice)),
                        List.of("arr", "start", "len", "line"));
        var dSubRange =
                mod.addFunction(
                        "slice_sub_range",
                        ts.internFuncType(
                                List.of(
                                        refSlice,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(refSlice)),
                        List.of("sl", "start", "end", "line"));
        var dSubLen =
                mod.addFunction(
                        "slice_sub_len",
                        ts.internFuncType(
                                List.of(
                                        refSlice,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of(refSlice)),
                        List.of("sl", "start", "len", "line"));
        var dSplitAt =
                mod.addFunction(
                        "slice_split_at",
                        ts.internFuncType(
                                List.of(refSlice, WasmValType.I32, WasmValType.I32),
                                List.of(refTuple)),
                        List.of("sl", "mid", "line"));
        var dChunks =
                mod.addFunction(
                        "slice_chunks",
                        ts.internFuncType(
                                List.of(refSlice, WasmValType.I32, WasmValType.I32),
                                List.of(refList)),
                        List.of("sl", "chunkSize", "line"));
        var dFillRange =
                mod.addFunction(
                        "slice_fill_range",
                        ts.internFuncType(
                                List.of(
                                        refSlice,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        refAnyNull,
                                        WasmValType.I32),
                                List.of()),
                        List.of("sl", "start", "end", "val", "line"));
        var dCopyTo =
                mod.addFunction(
                        "slice_copy_to",
                        ts.internFuncType(
                                List.of(
                                        refSlice,
                                        refAnyNull,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("sl", "dst", "dstOff", "srcOff", "len", "line"));
        var dCopyFromArr =
                mod.addFunction(
                        "array_copy_to_any",
                        ts.internFuncType(
                                List.of(
                                        refAnyNull,
                                        refAnyNull,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("src", "dst", "dstOff", "srcOff", "len", "line"));
        var dToArray =
                mod.addFunction(
                        "slice_to_array",
                        ts.internFuncType(List.of(refSlice), List.of(refArrBase)),
                        List.of("sl"));
        var dEq =
                mod.addFunction(
                        "slice_equals",
                        ts.internFuncType(
                                List.of(refAnyNull, refAnyNull), List.of(WasmValType.I32)),
                        List.of("a", "b"));
        var dHash =
                mod.addFunction(
                        "slice_hash",
                        ts.internFuncType(List.of(refAnyNull), List.of(WasmValType.I32)),
                        List.of("a"));
        var dFmt =
                mod.addFunction(
                        "slice_format",
                        ts.internFuncType(List.of(refAnyNull), List.of(refStr)),
                        List.of("a"));

        this.fnSliceOfArray = dOfArray.funcIndex();
        this.fnSliceOfRange = dOfRange.funcIndex();
        this.fnSliceOfLen = dOfLen.funcIndex();
        this.fnSliceSubRange = dSubRange.funcIndex();
        this.fnSliceSubLen = dSubLen.funcIndex();
        this.fnSliceSplitAt = dSplitAt.funcIndex();
        this.fnSliceChunks = dChunks.funcIndex();
        this.fnSliceFillRange = dFillRange.funcIndex();
        this.fnSliceCopyTo = dCopyTo.funcIndex();
        this.fnArrayCopyToAny = dCopyFromArr.funcIndex();
        this.fnSliceToArray = dToArray.funcIndex();
        this.fnSliceEq = dEq.funcIndex();
        this.fnSliceHash = dHash.funcIndex();
        this.fnSliceFmt = dFmt.funcIndex();
        this.defSliceEq = dEq;
        this.defSliceHash = dHash;
        this.defSliceFmt = dFmt;

        emitOfArray(dOfArray);
        emitOfRange(dOfRange);
        emitOfLen(dOfLen);
        emitSubRange(dSubRange);
        emitSubLen(dSubLen);
        emitSplitAt(dSplitAt);
        emitChunks(dChunks);
        emitFillRange(dFillRange);
        emitCopyTo(dCopyTo);
        emitCopyFromArray(dCopyFromArr);
        emitToArray(dToArray);
    }

    // ---------------------------------------------------------------- runtime helpers

    private void emitRequireArray(WasmCodeBuilder c, int arrParam, int lineParam, int outLocal) {
        c.localGet(arrParam).refIsNull().if_();
        rt.emitStringLit(c, "Cannot slice null array");
        c.localGet(lineParam).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(arrParam).refCast(ts.arrayBaseType).localSet(outLocal);
    }

    private void emitCheckRange(WasmCodeBuilder c, int start, int end, int bound, int lineParam) {
        c.localGet(start)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(end)
                .localGet(start)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(end)
                .localGet(bound)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Slice range out of bounds");
        c.localGet(lineParam).call(rt.fnThrowMsg).unreachable().end();
    }

    private void emitCheckLen(WasmCodeBuilder c, int start, int len, int bound, int lineParam) {
        c.localGet(start)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(len)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(start)
                .localGet(bound)
                .localGet(len)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Slice range out of bounds");
        c.localGet(lineParam).call(rt.fnThrowMsg).unreachable().end();
    }

    private void emitOfArray(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("a", WasmValType.refNull(ts.arrayBaseType), 2);
        emitRequireArray(c, 0, 1, arr);
        c.localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(arr)
                .refAsNonNull()
                .call(arrays.fnArraySize)
                .i32Const(1)
                .structNew(ts.sliceType);
    }

    private void emitOfRange(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("a", WasmValType.refNull(ts.arrayBaseType), 4);
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        int newLen = fn.addLocal("newLen", WasmValType.I32, 4);
        emitRequireArray(c, 0, 3, arr);
        c.localGet(arr).refAsNonNull().call(arrays.fnArraySize).localSet(bound);
        emitCheckRange(c, 1, 2, bound, 3);
        c.localGet(2).localGet(1).op(SimpleOp.I32_SUB).localSet(newLen);
        c.localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(1)
                .localGet(newLen)
                .op(SimpleOp.I32_EQZ)
                .select()
                .localGet(newLen)
                .i32Const(1)
                .structNew(ts.sliceType);
    }

    private void emitOfLen(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int arr = fn.addLocal("a", WasmValType.refNull(ts.arrayBaseType), 4);
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        emitRequireArray(c, 0, 3, arr);
        c.localGet(arr).refAsNonNull().call(arrays.fnArraySize).localSet(bound);
        emitCheckLen(c, 1, 2, bound, 3);
        c.localGet(arr)
                .refAsNonNull()
                .i32Const(0)
                .localGet(1)
                .localGet(2)
                .op(SimpleOp.I32_EQZ)
                .select()
                .localGet(2)
                .i32Const(1)
                .structNew(ts.sliceType);
    }

    private void emitSubRange(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        int st = fn.addLocal("st", WasmValType.I32, 4);
        int newLen = fn.addLocal("newLen", WasmValType.I32, 4);
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(bound);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        emitCheckRange(c, 1, 2, bound, 3);
        c.localGet(2).localGet(1).op(SimpleOp.I32_SUB).localSet(newLen);
        c.localGet(0)
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .i32Const(0)
                .localGet(0)
                .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                .localGet(1)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(newLen)
                .op(SimpleOp.I32_EQZ)
                .select()
                .localGet(newLen)
                .localGet(st)
                .structNew(ts.sliceType);
    }

    private void emitSubLen(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        int st = fn.addLocal("st", WasmValType.I32, 4);
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(bound);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        emitCheckLen(c, 1, 2, bound, 3);
        c.localGet(0)
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .i32Const(0)
                .localGet(0)
                .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                .localGet(1)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(2)
                .op(SimpleOp.I32_EQZ)
                .select()
                .localGet(2)
                .localGet(st)
                .structNew(ts.sliceType);
    }

    private void emitSplitAt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int off = fn.addLocal("off", WasmValType.I32, 3);
        int st = fn.addLocal("st", WasmValType.I32, 3);
        int rLen = fn.addLocal("rLen", WasmValType.I32, 3);
        int backing = fn.addLocal("b", WasmValType.refNull(ts.arrayBaseType), 3);
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(len);
        c.localGet(1)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(1)
                .localGet(len)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        rt.emitStringLit(c, "Split index out of bounds");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(off);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        c.localGet(0).structGet(ts.sliceType, SLICE_BACKING_FIELD).localSet(backing);
        c.localGet(len).localGet(1).op(SimpleOp.I32_SUB).localSet(rLen);
        c.localGet(backing)
                .refAsNonNull()
                .i32Const(0)
                .localGet(off)
                .localGet(1)
                .op(SimpleOp.I32_EQZ)
                .select()
                .localGet(1)
                .localGet(st)
                .structNew(ts.sliceType)
                .localGet(backing)
                .refAsNonNull()
                .i32Const(0)
                .localGet(off)
                .localGet(1)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(rLen)
                .op(SimpleOp.I32_EQZ)
                .select()
                .localGet(rLen)
                .localGet(st)
                .structNew(ts.sliceType)
                .arrayNewFixed(ts.anyArrType, 2)
                .call(tuples.fnTupleFromArr);
    }

    private void emitChunks(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 3);
        int off = fn.addLocal("off", WasmValType.I32, 3);
        int st = fn.addLocal("st", WasmValType.I32, 3);
        int pos = fn.addLocal("pos", WasmValType.I32, 3);
        int end = fn.addLocal("end", WasmValType.I32, 3);
        int out = fn.addLocal("out", WasmValType.refNull(ts.listType), 3);
        c.localGet(1).i32Const(0).op(SimpleOp.I32_LE_S).if_();
        rt.emitStringLit(c, "chunkSize must be positive");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(len);
        c.localGet(0).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(off);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        c.i32Const(4).call(cols.fnListNew).localSet(out);
        c.i32Const(0).localSet(pos);
        c.block().loop();
        c.localGet(pos).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(pos).localGet(1).op(SimpleOp.I32_ADD).localTee(end);
        c.localGet(len).op(SimpleOp.I32_GT_S).if_().localGet(len).localSet(end).end();
        c.localGet(out)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localGet(off)
                .localGet(pos)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(end)
                .localGet(pos)
                .op(SimpleOp.I32_SUB)
                .localGet(st)
                .structNew(ts.sliceType)
                .call(cols.fnListAdd)
                .drop();
        c.localGet(end).localSet(pos);
        c.br(0).end().end();
        c.localGet(out).refAsNonNull();
    }

    private void emitFillRange(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int len = fn.addLocal("len", WasmValType.I32, 5);
        int off = fn.addLocal("off", WasmValType.I32, 5);
        int st = fn.addLocal("st", WasmValType.I32, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        int b = fn.addLocal("b", WasmValType.refNull(ts.arrayBaseType), 5);
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(len);
        emitCheckRange(c, 1, 2, len, 4);
        c.localGet(0).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(off);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        c.localGet(0).structGet(ts.sliceType, SLICE_BACKING_FIELD).localSet(b);
        c.localGet(1).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(b)
                .refAsNonNull()
                .localGet(off)
                .localGet(i)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(3)
                .localGet(4)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
    }

    private void emitStridedForwardLoop(
            WasmCodeBuilder c,
            int srcArr,
            int srcBase,
            int srcSt,
            int dstArr,
            int dstBase,
            int dstSt,
            int len,
            int line,
            int iLocal) {
        c.i32Const(0).localSet(iLocal);
        c.block().loop();
        c.localGet(iLocal).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dstArr).refAsNonNull().localGet(dstBase).localGet(iLocal);
        if (dstSt >= 0) c.localGet(dstSt).op(SimpleOp.I32_MUL);
        c.op(SimpleOp.I32_ADD).localGet(srcArr).refAsNonNull().localGet(srcBase).localGet(iLocal);
        if (srcSt >= 0) c.localGet(srcSt).op(SimpleOp.I32_MUL);
        c.op(SimpleOp.I32_ADD)
                .localGet(line)
                .call(arrays.fnArrayGetBoxed)
                .localGet(line)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(iLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(iLocal);
        c.br(0).end().end();
    }

    private void emitCopyLoop(
            WasmCodeBuilder c,
            int srcArr,
            int srcBase,
            int srcSt,
            int dstArr,
            int dstBase,
            int dstSt,
            int len,
            int line,
            int iLocal,
            int tmpLocal) {
        c.localGet(len).i32Const(0).op(SimpleOp.I32_EQ).if_().return_().end();
        c.localGet(srcSt)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .localGet(dstSt)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(srcArr)
                .localGet(dstArr)
                .op(SimpleOp.REF_EQ)
                .localGet(dstBase)
                .localGet(srcBase)
                .op(SimpleOp.I32_GT_S)
                .op(SimpleOp.I32_AND)
                .localGet(dstBase)
                .localGet(srcBase)
                .op(SimpleOp.I32_SUB)
                .localGet(len)
                .op(SimpleOp.I32_LT_S)
                .op(SimpleOp.I32_AND)
                .if_();
        c.localGet(len).i32Const(1).op(SimpleOp.I32_SUB).localSet(iLocal);
        c.block().loop();
        c.localGet(iLocal).i32Const(0).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(dstArr)
                .refAsNonNull()
                .localGet(dstBase)
                .localGet(iLocal)
                .op(SimpleOp.I32_ADD)
                .localGet(srcArr)
                .refAsNonNull()
                .localGet(srcBase)
                .localGet(iLocal)
                .op(SimpleOp.I32_ADD)
                .localGet(line)
                .call(arrays.fnArrayGetBoxed)
                .localGet(line)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(iLocal).i32Const(1).op(SimpleOp.I32_SUB).localSet(iLocal);
        c.br(0).end().end();
        c.else_();
        emitStridedForwardLoop(c, srcArr, srcBase, -1, dstArr, dstBase, -1, len, line, iLocal);
        c.end();
        c.return_().end();

        c.localGet(srcArr).localGet(dstArr).op(SimpleOp.REF_EQ).if_();
        c.localGet(len).arrayNewDefault(ts.anyArrType).localSet(tmpLocal);
        c.i32Const(0).localSet(iLocal);
        c.block().loop();
        c.localGet(iLocal).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(tmpLocal)
                .refAsNonNull()
                .localGet(iLocal)
                .localGet(srcArr)
                .refAsNonNull()
                .localGet(srcBase)
                .localGet(iLocal)
                .localGet(srcSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(line)
                .call(arrays.fnArrayGetBoxed)
                .arraySet(ts.anyArrType);
        c.localGet(iLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(iLocal);
        c.br(0).end().end();
        c.i32Const(0).localSet(iLocal);
        c.block().loop();
        c.localGet(iLocal).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(dstArr)
                .refAsNonNull()
                .localGet(dstBase)
                .localGet(iLocal)
                .localGet(dstSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(tmpLocal)
                .refAsNonNull()
                .localGet(iLocal)
                .arrayGet(ts.anyArrType)
                .localGet(line)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(iLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(iLocal);
        c.br(0).end().end();
        c.else_();
        emitStridedForwardLoop(
                c, srcArr, srcBase, srcSt, dstArr, dstBase, dstSt, len, line, iLocal);
        c.end();
    }

    private void emitResolveDst(
            WasmCodeBuilder c,
            int dstParam,
            int lineParam,
            int dstArr,
            int dstOff0,
            int dstLen,
            int dstSt) {
        c.localGet(dstParam).refTest(ts.sliceType).if_();
        c.localGet(dstParam)
                .refCast(ts.sliceType)
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localSet(dstArr);
        c.localGet(dstParam)
                .refCast(ts.sliceType)
                .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                .localSet(dstOff0);
        c.localGet(dstParam)
                .refCast(ts.sliceType)
                .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                .localSet(dstLen);
        c.localGet(dstParam)
                .refCast(ts.sliceType)
                .structGet(ts.sliceType, SLICE_STRIDE_FIELD)
                .localSet(dstSt);
        c.else_();
        c.localGet(dstParam).refIsNull().if_();
        rt.emitStringLit(c, "copyTo target cannot be null");
        c.localGet(lineParam).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(dstParam).refCast(ts.arrayBaseType).localSet(dstArr);
        c.i32Const(0).localSet(dstOff0);
        c.localGet(dstArr).refAsNonNull().call(arrays.fnArraySize).localSet(dstLen);
        c.i32Const(1).localSet(dstSt);
        c.end();
    }

    private void emitCopyTo(WasmModule.FuncDef fn) {
        // params: 0=sl, 1=dst, 2=dstOff, 3=srcOff, 4=len, 5=line
        WasmCodeBuilder c = fn.code();
        int srcArr = fn.addLocal("srcArr", WasmValType.refNull(ts.arrayBaseType), 6);
        int srcLen = fn.addLocal("srcLen", WasmValType.I32, 6);
        int srcSt = fn.addLocal("srcSt", WasmValType.I32, 6);
        int srcBase = fn.addLocal("srcBase", WasmValType.I32, 6);
        int dstArr = fn.addLocal("dstArr", WasmValType.refNull(ts.arrayBaseType), 6);
        int dstOff0 = fn.addLocal("dstOff0", WasmValType.I32, 6);
        int dstLen = fn.addLocal("dstLen", WasmValType.I32, 6);
        int dstSt = fn.addLocal("dstSt", WasmValType.I32, 6);
        int dstBase = fn.addLocal("dstBase", WasmValType.I32, 6);
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int tmp = fn.addLocal("tmp", WasmValType.refNull(ts.anyArrType), 6);

        c.localGet(0).structGet(ts.sliceType, SLICE_BACKING_FIELD).localSet(srcArr);
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(srcLen);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(srcSt);
        emitResolveDst(c, 1, 5, dstArr, dstOff0, dstLen, dstSt);
        emitCheckLen(c, 3, 4, srcLen, 5);
        emitCheckLen(c, 2, 4, dstLen, 5);
        c.localGet(0)
                .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                .localGet(3)
                .localGet(srcSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(srcBase);
        c.localGet(dstOff0)
                .localGet(2)
                .localGet(dstSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(dstBase);
        emitCopyLoop(c, srcArr, srcBase, srcSt, dstArr, dstBase, dstSt, 4, 5, i, tmp);
    }

    private void emitCopyFromArray(WasmModule.FuncDef fn) {
        // params: 0=srcArr, 1=dst, 2=dstOff, 3=srcOff, 4=len, 5=line
        WasmCodeBuilder c = fn.code();
        int srcArr = fn.addLocal("srcArr", WasmValType.refNull(ts.arrayBaseType), 6);
        int srcLen = fn.addLocal("srcLen", WasmValType.I32, 6);
        int oneSt = fn.addLocal("oneSt", WasmValType.I32, 6);
        int dstArr = fn.addLocal("dstArr", WasmValType.refNull(ts.arrayBaseType), 6);
        int dstOff0 = fn.addLocal("dstOff0", WasmValType.I32, 6);
        int dstLen = fn.addLocal("dstLen", WasmValType.I32, 6);
        int dstSt = fn.addLocal("dstSt", WasmValType.I32, 6);
        int dstBase = fn.addLocal("dstBase", WasmValType.I32, 6);
        int i = fn.addLocal("i", WasmValType.I32, 6);
        int tmp = fn.addLocal("tmp", WasmValType.refNull(ts.anyArrType), 6);

        emitRequireArray(c, 0, 5, srcArr);
        c.localGet(srcArr).refAsNonNull().call(arrays.fnArraySize).localSet(srcLen);
        c.i32Const(1).localSet(oneSt);
        emitResolveDst(c, 1, 5, dstArr, dstOff0, dstLen, dstSt);
        emitCheckLen(c, 3, 4, srcLen, 5);
        emitCheckLen(c, 2, 4, dstLen, 5);
        c.localGet(dstOff0)
                .localGet(2)
                .localGet(dstSt)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(dstBase);
        emitCopyLoop(c, srcArr, 3, oneSt, dstArr, dstBase, dstSt, 4, 5, i, tmp);
    }

    private void emitToArray(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int b = fn.addLocal("b", WasmValType.refNull(ts.arrayBaseType), 1);
        int off = fn.addLocal("off", WasmValType.I32, 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int st = fn.addLocal("st", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0).structGet(ts.sliceType, SLICE_BACKING_FIELD).localSet(b);
        c.localGet(0).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(off);
        c.localGet(0).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(len);
        c.localGet(0).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        for (PrimitiveKind k : ARRAY_KINDS) {
            int wt = arrays.wrapperTypeFor(k);
            int bt = arrays.backingArrTypeFor(k);
            int src = fn.addLocal("src_" + k.name(), WasmValType.ref(bt), 1);
            int dst = fn.addLocal("dst_" + k.name(), WasmValType.ref(bt), 1);
            c.block(WasmValType.ref(ts.arrayBaseType))
                    .localGet(b)
                    .refAsNonNull()
                    .brOnCastFail(0, false, false, ts.arrayBaseType, wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .localSet(src)
                    .localGet(len)
                    .arrayNewDefault(bt)
                    .localTee(dst)
                    .drop()
                    .localGet(len)
                    .if_()
                    .localGet(st)
                    .i32Const(1)
                    .op(SimpleOp.I32_EQ)
                    .if_()
                    .localGet(dst)
                    .i32Const(0)
                    .localGet(src)
                    .localGet(off)
                    .localGet(len)
                    .arrayCopy(bt, bt)
                    .else_()
                    .i32Const(0)
                    .localSet(i)
                    .block()
                    .loop()
                    .localGet(i)
                    .localGet(len)
                    .op(SimpleOp.I32_GE_S)
                    .brIf(1)
                    .localGet(dst)
                    .localGet(i)
                    .localGet(src)
                    .localGet(off)
                    .localGet(i)
                    .localGet(st)
                    .op(SimpleOp.I32_MUL)
                    .op(SimpleOp.I32_ADD);
            emitRawArrayGet(c, k, bt);
            c.arraySet(bt)
                    .localGet(i)
                    .i32Const(1)
                    .op(SimpleOp.I32_ADD)
                    .localSet(i)
                    .br(0)
                    .end()
                    .end()
                    .end()
                    .end()
                    .localGet(b)
                    .refAsNonNull()
                    .structGet(ts.arrayBaseType, 0)
                    .i32Const(0)
                    .localGet(dst)
                    .structNew(wt)
                    .return_()
                    .end()
                    .drop();
        }
        c.localGet(b).refAsNonNull();
    }

    private void emitEquals(WasmModule.FuncDef fn, int fnNdEq, int fnSameDomain) {
        WasmCodeBuilder c = fn.code();
        int sa = fn.addLocal("sa", WasmValType.refNull(ts.sliceType), 2);
        int sb = fn.addLocal("sb", WasmValType.refNull(ts.sliceType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int offA = fn.addLocal("offA", WasmValType.I32, 2);
        int offB = fn.addLocal("offB", WasmValType.I32, 2);
        int stA = fn.addLocal("stA", WasmValType.I32, 2);
        int stB = fn.addLocal("stB", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        c.localGet(0).localGet(1).op(SimpleOp.REF_EQ).if_().i32Const(1).return_().end();
        c.localGet(0)
                .refTest(ts.sliceType)
                .localGet(1)
                .refTest(ts.sliceType)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .localGet(1)
                .call(fnNdEq)
                .return_()
                .end();
        c.localGet(0).refCast(ts.sliceType).localSet(sa);
        c.localGet(1).refCast(ts.sliceType).localSet(sb);
        c.localGet(sa)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                .localTee(len)
                .localGet(sb)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                .op(SimpleOp.I32_NE)
                .localGet(sa)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localGet(sb)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .call(fnSameDomain)
                .op(SimpleOp.I32_EQZ)
                .op(SimpleOp.I32_OR)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(sa).refAsNonNull().structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(offA);
        c.localGet(sb).refAsNonNull().structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(offB);
        c.localGet(sa).refAsNonNull().structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(stA);
        c.localGet(sb).refAsNonNull().structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(stB);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sa)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localGet(offA)
                .localGet(i)
                .localGet(stA)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .localGet(sb)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localGet(offB)
                .localGet(i)
                .localGet(stB)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .call(rt.fnSame)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.i32Const(1);
    }

    private void emitHashCode(WasmModule.FuncDef fn, int fnNdHash) {
        WasmCodeBuilder c = fn.code();
        int sl = fn.addLocal("sl", WasmValType.refNull(ts.sliceType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int off = fn.addLocal("off", WasmValType.I32, 1);
        int st = fn.addLocal("st", WasmValType.I32, 1);
        int h = fn.addLocal("h", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        c.localGet(0)
                .refTest(ts.sliceType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .call(fnNdHash)
                .return_()
                .end();
        c.localGet(0).refCast(ts.sliceType).localSet(sl);
        c.localGet(sl).refAsNonNull().structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(len);
        c.localGet(sl).refAsNonNull().structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(off);
        c.localGet(sl).refAsNonNull().structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        c.i32Const(1).localSet(h);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(h)
                .i32Const(31)
                .op(SimpleOp.I32_MUL)
                .localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localGet(off)
                .localGet(i)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .call(rt.fnHashCode)
                .op(SimpleOp.I32_ADD)
                .localSet(h);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(h);
    }

    private void emitFormat(WasmModule.FuncDef fn, int fnNdFmt) {
        WasmCodeBuilder c = fn.code();
        int sl = fn.addLocal("sl", WasmValType.refNull(ts.sliceType), 1);
        int len = fn.addLocal("len", WasmValType.I32, 1);
        int off = fn.addLocal("off", WasmValType.I32, 1);
        int st = fn.addLocal("st", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int acc = fn.addLocal("acc", WasmValType.refNull(ts.stringType), 1);
        c.localGet(0)
                .refTest(ts.sliceType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .localGet(0)
                .call(fnNdFmt)
                .return_()
                .end();
        c.localGet(0).refCast(ts.sliceType).localSet(sl);
        c.localGet(sl).refAsNonNull().structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(len);
        c.localGet(sl).refAsNonNull().structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(off);
        c.localGet(sl).refAsNonNull().structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(st);
        rt.emitStringLit(c, "[");
        c.localSet(acc);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(acc);
        c.end();
        c.localGet(acc)
                .refAsNonNull()
                .localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .localGet(off)
                .localGet(i)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .call(rt.fnFormat)
                .call(rt.fnStrConcat)
                .localSet(acc);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, "]");
        c.call(rt.fnStrConcat);
    }

    // ---------------------------------------------------------------- lazy canonical 4-way BLAS-1

    public int ensureDotRaw(boolean dbl) {
        if (dbl && fnDotDoubleRaw >= 0) return fnDotDoubleRaw;
        if (!dbl && fnDotFloatRaw >= 0) return fnDotFloatRaw;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refArr = WasmValType.ref(bt);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_dot_f64" : "slice_dot_f32",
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
                        List.of("a", "aOff", "aLen", "b", "bOff", "bLen", "line"));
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

        c.localGet(2).localGet(5).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "Slice length mismatch in dot");
        c.localGet(6).call(rt.fnThrowMsg).unreachable().end();

        if (simdKernels != null && lin != null) {
            // Stage large contiguous slices into scratch linear memory for bit-exact 4-way v128
            // SIMD dot (BIP089-D5)
            int savedSp = fn.addLocal("savedSp", WasmValType.I32, 7);
            int halfBytes = fn.addLocal("halfBytes", WasmValType.I32, 7);
            int buf = fn.addLocal("buf", WasmValType.I32, 7);
            int bPtr = fn.addLocal("bPtr", WasmValType.I32, 7);
            int res = fn.addLocal("simdRes", ft, 7);
            int shift = dbl ? 3 : 2;
            c.localGet(2).i32Const(128).op(SimpleOp.I32_GE_S).if_();
            c.localGet(2)
                    .i32Const(shift)
                    .op(SimpleOp.I32_SHL)
                    .i32Const(15)
                    .op(SimpleOp.I32_ADD)
                    .i32Const(-16)
                    .op(SimpleOp.I32_AND)
                    .localSet(halfBytes);
            c.globalGet(lin.spGlobal()).localSet(savedSp);
            c.localGet(halfBytes)
                    .i32Const(1)
                    .op(SimpleOp.I32_SHL)
                    .call(lin.ensureScratchPush())
                    .localSet(buf);
            c.localGet(buf).localGet(halfBytes).op(SimpleOp.I32_ADD).localSet(bPtr);
            int fToMem = dbl ? lin.ensureF64CopyToMem() : lin.ensureF32CopyToMem();
            int fDot = dbl ? simdKernels.ensureLinDotF64() : simdKernels.ensureLinDotF32();
            c.localGet(0).localGet(1).localGet(buf).localGet(2).call(fToMem);
            c.localGet(3).localGet(4).localGet(bPtr).localGet(2).call(fToMem);
            c.localGet(buf).localGet(bPtr).localGet(2).call(fDot).localSet(res);
            c.localGet(savedSp).localGet(buf).call(lin.ensureScratchPop());
            c.localGet(res).return_();
            c.end();
        }

        c.localGet(2).i32Const(3).op(SimpleOp.I32_SUB).localSet(lim);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(lim).op(SimpleOp.I32_GE_S).brIf(1);
        for (int k = 0; k < 4; k++) {
            int sVar = k == 0 ? s0 : (k == 1 ? s1 : (k == 2 ? s2 : s3));
            c.localGet(sVar);
            c.localGet(0).localGet(1).localGet(i).op(SimpleOp.I32_ADD);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.arrayGet(bt);
            c.localGet(3).localGet(4).localGet(i).op(SimpleOp.I32_ADD);
            if (k > 0) c.i32Const(k).op(SimpleOp.I32_ADD);
            c.arrayGet(bt);
            c.op(mulOp).op(addOp).localSet(sVar);
        }
        c.localGet(i).i32Const(4).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        // ((s0 + s1) + (s2 + s3))
        c.localGet(s0)
                .localGet(s1)
                .op(addOp)
                .localGet(s2)
                .localGet(s3)
                .op(addOp)
                .op(addOp)
                .localSet(sum);
        // scalar tail
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(sum)
                .localGet(0)
                .localGet(1)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .localGet(3)
                .localGet(4)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(mulOp)
                .op(addOp)
                .localSet(sum);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(sum);

        if (dbl) {
            fnDotDoubleRaw = fn.funcIndex();
            return fnDotDoubleRaw;
        }
        fnDotFloatRaw = fn.funcIndex();
        return fnDotFloatRaw;
    }

    public int ensureScaleRaw(boolean dbl) {
        if (dbl && fnScaleDoubleRaw >= 0) return fnScaleDoubleRaw;
        if (!dbl && fnScaleFloatRaw >= 0) return fnScaleFloatRaw;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refArr = WasmValType.ref(bt);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_scale_f64" : "slice_scale_f32",
                        ts.internFuncType(
                                List.of(refArr, WasmValType.I32, WasmValType.I32, ft), List.of()),
                        List.of("dst", "off", "len", "alpha"));
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int idx = fn.addLocal("idx", WasmValType.I32, 4);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(idx);
        c.localGet(0)
                .localGet(idx)
                .localGet(0)
                .localGet(idx)
                .arrayGet(bt)
                .localGet(3)
                .op(dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL)
                .arraySet(bt);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        if (dbl) {
            fnScaleDoubleRaw = fn.funcIndex();
            return fnScaleDoubleRaw;
        }
        fnScaleFloatRaw = fn.funcIndex();
        return fnScaleFloatRaw;
    }

    public int ensureAxpyRaw(boolean dbl) {
        if (dbl && fnAxpyDoubleRaw >= 0) return fnAxpyDoubleRaw;
        if (!dbl && fnAxpyFloatRaw >= 0) return fnAxpyFloatRaw;
        int bt = dbl ? ts.f64ArrType : ts.f32ArrType;
        WasmValType refArr = WasmValType.ref(bt);
        WasmValType ft = dbl ? WasmValType.F64 : WasmValType.F32;
        var fn =
                mod.addFunction(
                        dbl ? "slice_axpy_f64" : "slice_axpy_f32",
                        ts.internFuncType(
                                List.of(
                                        refArr,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        ft,
                                        refArr,
                                        WasmValType.I32,
                                        WasmValType.I32,
                                        WasmValType.I32),
                                List.of()),
                        List.of("dst", "dstOff", "dstLen", "alpha", "x", "xOff", "xLen", "line"));
        WasmCodeBuilder c = fn.code();
        int i = fn.addLocal("i", WasmValType.I32, 8);
        int di = fn.addLocal("di", WasmValType.I32, 8);
        c.localGet(2).localGet(6).op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "Slice length mismatch in axpy");
        c.localGet(7).call(rt.fnThrowMsg).unreachable().end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(2).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(i).op(SimpleOp.I32_ADD).localSet(di);
        c.localGet(0)
                .localGet(di)
                .localGet(0)
                .localGet(di)
                .arrayGet(bt)
                .localGet(3)
                .localGet(4)
                .localGet(5)
                .localGet(i)
                .op(SimpleOp.I32_ADD)
                .arrayGet(bt)
                .op(dbl ? SimpleOp.F64_MUL : SimpleOp.F32_MUL)
                .op(dbl ? SimpleOp.F64_ADD : SimpleOp.F32_ADD)
                .arraySet(bt);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        if (dbl) {
            fnAxpyDoubleRaw = fn.funcIndex();
            return fnAxpyDoubleRaw;
        }
        fnAxpyFloatRaw = fn.funcIndex();
        return fnAxpyFloatRaw;
    }

    // ---------------------------------------------------------------- HIR lowering

    public void emitSliceOp(WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.SliceOp op) {
        if (WasmLinearArrayEmitter.tryEmitSliceOp(fe, in, op, this)) {
            return;
        }
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        PrimitiveKind ek = op.elemKind();
        switch (op.kind()) {
            case OF_ARRAY -> {
                fe.emitBoxed(in.receiver());
                c.i32Const(line).call(fnSliceOfArray);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OF_RANGE -> {
                fe.emitBoxed(in.receiver());
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceOfRange);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OF_LEN -> {
                fe.emitBoxed(in.receiver());
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceOfLen);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SPLIT_ARRAY_AT -> {
                fe.emitBoxed(in.receiver());
                c.i32Const(line).call(fnSliceOfArray);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceSplitAt);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case CHUNKS_ARRAY -> {
                fe.emitBoxed(in.receiver());
                c.i32Const(line).call(fnSliceOfArray);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceChunks);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SUB_RANGE -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceSubRange);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SUB_LEN -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceSubLen);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SPLIT_SLICE_AT -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceSplitAt);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case CHUNKS_SLICE -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceChunks);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case SIZE -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType).structGet(ts.sliceType, SLICE_LENGTH_FIELD);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET -> {
                int sl = ctx.newLocal("$sgSl", WasmValType.ref(ts.sliceType));
                int idx = ctx.newLocal("$sgIdx", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType).localSet(sl);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                if (!op.inBounds()) {
                    c.localTee(idx)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                            .i32Const(line)
                            .call(arrays.fnCheckBounds);
                } else {
                    c.localSet(idx);
                }
                if (ek.isPrimitive()) {
                    int wt = arrays.wrapperTypeFor(ek);
                    int bt = arrays.backingArrTypeFor(ek);
                    c.localGet(sl)
                            .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                            .refCast(wt)
                            .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                            .localGet(idx)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_STRIDE_FIELD)
                            .op(SimpleOp.I32_MUL)
                            .op(SimpleOp.I32_ADD);
                    emitRawArrayGet(c, ek, bt);
                    ctx.stackKind = ek;
                } else {
                    c.localGet(sl)
                            .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                            .localGet(idx)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_STRIDE_FIELD)
                            .op(SimpleOp.I32_MUL)
                            .op(SimpleOp.I32_ADD)
                            .i32Const(line)
                            .call(arrays.fnArrayGetBoxed);
                    ctx.stackKind = PrimitiveKind.NONE;
                }
            }
            case SET -> {
                int sl = ctx.newLocal("$ssSl", WasmValType.ref(ts.sliceType));
                int idx = ctx.newLocal("$ssIdx", WasmValType.I32);
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType).localSet(sl);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                c.localSet(idx);
                if (ek.isPrimitive()) {
                    int val = ctx.newLocal("$ssVal", ts.valTypeFor(ek));
                    fe.emitAs(in.args().get(1), ek);
                    c.localSet(val);
                    if (!op.inBounds()) {
                        c.localGet(idx)
                                .localGet(sl)
                                .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                                .i32Const(line)
                                .call(arrays.fnCheckBounds);
                    }
                    int wt = arrays.wrapperTypeFor(ek);
                    int bt = arrays.backingArrTypeFor(ek);
                    c.localGet(sl)
                            .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                            .refCast(wt)
                            .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                            .localGet(idx)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_STRIDE_FIELD)
                            .op(SimpleOp.I32_MUL)
                            .op(SimpleOp.I32_ADD)
                            .localGet(val)
                            .arraySet(bt);
                } else {
                    int val = ctx.newLocal("$ssVal", ts.anyRef());
                    fe.emitBoxed(in.args().get(1));
                    c.localSet(val);
                    if (!op.inBounds()) {
                        c.localGet(idx)
                                .localGet(sl)
                                .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                                .i32Const(line)
                                .call(arrays.fnCheckBounds);
                    }
                    c.localGet(sl)
                            .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_OFFSET_FIELD)
                            .localGet(idx)
                            .localGet(sl)
                            .structGet(ts.sliceType, SLICE_STRIDE_FIELD)
                            .op(SimpleOp.I32_MUL)
                            .op(SimpleOp.I32_ADD)
                            .localGet(val)
                            .i32Const(line)
                            .call(arrays.fnArraySetBoxed)
                            .drop();
                }
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FILL_ALL -> {
                int sl = ctx.newLocal("$sfaSl", WasmValType.ref(ts.sliceType));
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType).localTee(sl).i32Const(0);
                c.localGet(sl).structGet(ts.sliceType, SLICE_LENGTH_FIELD);
                fe.emitBoxed(in.args().get(0));
                c.i32Const(line).call(fnSliceFillRange);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FILL_RANGE -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitBoxed(in.args().get(2));
                c.i32Const(line).call(fnSliceFillRange);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY_TO -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitBoxed(in.args().get(0));
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitAs(in.args().get(2), PrimitiveKind.INT);
                fe.emitAs(in.args().get(3), PrimitiveKind.INT);
                c.i32Const(line).call(fnSliceCopyTo);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case COPY_FROM_ARRAY -> {
                fe.emitBoxed(in.receiver());
                fe.emitBoxed(in.args().get(0));
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitAs(in.args().get(2), PrimitiveKind.INT);
                fe.emitAs(in.args().get(3), PrimitiveKind.INT);
                c.i32Const(line).call(fnArrayCopyToAny);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case TO_ARRAY -> {
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType).call(fnSliceToArray);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case EQUALS -> {
                fe.emitBoxed(in.receiver());
                fe.emitBoxed(in.args().get(0));
                c.call(fnSliceEq);
                ctx.stackKind = PrimitiveKind.BOOL;
            }
            case MISMATCH -> {
                int wt = arrays.wrapperTypeFor(ek);
                int bt = arrays.backingArrTypeFor(ek);
                int sa = ctx.newLocal("$smA", WasmValType.ref(ts.sliceType));
                int sb = ctx.newLocal("$smB", WasmValType.ref(ts.sliceType));
                int aArr = ctx.newLocal("$smAArr", WasmValType.ref(bt));
                int bArr = ctx.newLocal("$smBArr", WasmValType.ref(bt));
                int aOff = ctx.newLocal("$smAOff", WasmValType.I32);
                int bOff = ctx.newLocal("$smBOff", WasmValType.I32);
                int aLen = ctx.newLocal("$smALen", WasmValType.I32);
                int bLen = ctx.newLocal("$smBLen", WasmValType.I32);
                int minLen = ctx.newLocal("$smMin", WasmValType.I32);
                int i = ctx.newLocal("$smI", WasmValType.I32);
                int aIdx = ctx.newLocal("$smAIdx", WasmValType.I32);
                int bIdx = ctx.newLocal("$smBIdx", WasmValType.I32);
                int res = ctx.newLocal("$smRes", WasmValType.I32);

                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType).localSet(sa);
                fe.emitBoxed(in.args().get(0));
                c.refCast(ts.sliceType).localSet(sb);

                c.i32Const(-1).localSet(res);
                c.localGet(sa).localGet(sb).refEq().op(SimpleOp.I32_EQZ).if_();
                c.localGet(sa)
                        .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                        .refCast(wt)
                        .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localSet(aArr);
                c.localGet(sb)
                        .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                        .refCast(wt)
                        .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                        .refAsNonNull()
                        .localSet(bArr);
                int aSt = ctx.newLocal("$smASt", WasmValType.I32);
                int bSt = ctx.newLocal("$smBSt", WasmValType.I32);
                c.localGet(sa).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(aOff);
                c.localGet(sb).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localSet(bOff);
                c.localGet(sa).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(aSt);
                c.localGet(sb).structGet(ts.sliceType, SLICE_STRIDE_FIELD).localSet(bSt);
                c.localGet(sa).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(aLen);
                c.localGet(sb).structGet(ts.sliceType, SLICE_LENGTH_FIELD).localSet(bLen);
                c.localGet(aLen)
                        .localGet(bLen)
                        .localGet(aLen)
                        .localGet(bLen)
                        .op(SimpleOp.I32_LT_S)
                        .select()
                        .localSet(minLen);
                c.i32Const(0).localSet(i);
                c.block().block().loop().localGet(i).localGet(minLen).op(SimpleOp.I32_GE_S).brIf(1);
                c.localGet(aOff)
                        .localGet(i)
                        .localGet(aSt)
                        .op(SimpleOp.I32_MUL)
                        .op(SimpleOp.I32_ADD)
                        .localSet(aIdx);
                c.localGet(bOff)
                        .localGet(i)
                        .localGet(bSt)
                        .op(SimpleOp.I32_MUL)
                        .op(SimpleOp.I32_ADD)
                        .localSet(bIdx);
                arrays.emitUnboxedElemNotEqualAt(c, ek, bt, aArr, aIdx, bArr, bIdx);
                c.if_()
                        .localGet(i)
                        .localSet(res)
                        .br(3)
                        .end()
                        .localGet(i)
                        .i32Const(1)
                        .op(SimpleOp.I32_ADD)
                        .localSet(i)
                        .br(0)
                        .end()
                        .end()
                        .localGet(aLen)
                        .localGet(bLen)
                        .op(SimpleOp.I32_NE)
                        .if_()
                        .localGet(minLen)
                        .localSet(res)
                        .end()
                        .end();
                c.end();
                c.localGet(res);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case HASH_CODE -> {
                fe.emitBoxed(in.receiver());
                c.call(fnSliceHash);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case TO_STRING -> {
                fe.emitBoxed(in.receiver());
                c.call(fnSliceFmt);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case GET_U8,
                    GET_I16_LE,
                    GET_I16_BE,
                    GET_U16_LE,
                    GET_U16_BE,
                    GET_I32_LE,
                    GET_I32_BE,
                    GET_I64_LE,
                    GET_I64_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    GET_F64_LE,
                    GET_F64_BE ->
                    emitByteSliceRead(fe, in, op);
            case SET_I16_LE,
                    SET_I16_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F32_LE,
                    SET_F32_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    emitByteSliceWrite(fe, in, op);
            case DOT -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitBoxed(in.args().get(0));
                c.refCast(ts.sliceType);
                c.i32Const(line).call(ndBlas.ensureDotSlice(dbl));
                ctx.stackKind = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
            }
            case SCALE -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.call(ndBlas.ensureScaleSlice(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case AXPY -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                fe.emitBoxed(in.receiver());
                c.refCast(ts.sliceType);
                fe.emitAs(in.args().get(0), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                fe.emitBoxed(in.args().get(1));
                c.refCast(ts.sliceType);
                c.i32Const(line).call(ndBlas.ensureAxpySlice(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case DOT_RAW -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
                fe.emitBoxed(in.receiver());
                c.refCast(wt).structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitBoxed(in.args().get(2));
                c.refCast(wt).structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD);
                fe.emitAs(in.args().get(3), PrimitiveKind.INT);
                fe.emitAs(in.args().get(4), PrimitiveKind.INT);
                c.i32Const(line).call(ensureDotRaw(dbl));
                ctx.stackKind = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
            }
            case SCALE_RAW -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
                fe.emitBoxed(in.receiver());
                c.refCast(wt).structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitAs(in.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.call(ensureScaleRaw(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case AXPY_RAW -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                int wt = dbl ? ts.doubleArrayType : ts.floatArrayType;
                fe.emitBoxed(in.receiver());
                c.refCast(wt).structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD);
                fe.emitAs(in.args().get(0), PrimitiveKind.INT);
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                fe.emitAs(in.args().get(2), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                fe.emitBoxed(in.args().get(3));
                c.refCast(wt).structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD);
                fe.emitAs(in.args().get(4), PrimitiveKind.INT);
                fe.emitAs(in.args().get(5), PrimitiveKind.INT);
                c.i32Const(line).call(ensureAxpyRaw(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
        }
    }

    private void emitByteSliceCheckAndAbs(
            WasmCodeBuilder c,
            int sl,
            int off,
            int width,
            int arr,
            int abs,
            int line,
            boolean inBounds) {
        if (width > 1) {
            c.localGet(sl)
                    .structGet(ts.sliceType, SLICE_STRIDE_FIELD)
                    .i32Const(1)
                    .op(SimpleOp.I32_NE)
                    .if_();
            rt.emitStringLit(
                    c,
                    "java.lang.IllegalArgumentException: requires a contiguous unit-stride byte slice");
            c.i32Const(line).call(rt.fnThrowJavaRuntime).unreachable().end();
        }
        if (!inBounds) {
            c.localGet(off)
                    .i32Const(0)
                    .op(SimpleOp.I32_LT_S)
                    .localGet(sl)
                    .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                    .i32Const(width)
                    .op(SimpleOp.I32_LT_S)
                    .op(SimpleOp.I32_OR)
                    .localGet(off)
                    .localGet(sl)
                    .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                    .i32Const(width)
                    .op(SimpleOp.I32_SUB)
                    .op(SimpleOp.I32_GT_S)
                    .op(SimpleOp.I32_OR)
                    .if_();
            rt.emitStringLit(c, "Slice index out of bounds");
            c.i32Const(line).call(rt.fnThrowMsg).unreachable().end();
        }
        c.localGet(sl)
                .structGet(ts.sliceType, SLICE_BACKING_FIELD)
                .refCast(ts.byteArrayType)
                .structGet(ts.byteArrayType, WasmTypeSystem.ARRAY_DATA_FIELD)
                .localSet(arr);
        c.localGet(sl).structGet(ts.sliceType, SLICE_OFFSET_FIELD).localGet(off);
        if (width == 1) {
            c.localGet(sl).structGet(ts.sliceType, SLICE_STRIDE_FIELD).op(SimpleOp.I32_MUL);
        }
        c.op(SimpleOp.I32_ADD).localSet(abs);
    }

    private void emitByteSliceRead(
            WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.SliceOp op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        int width = byteWidth(op.kind());
        int sl = ctx.newLocal("$bsSl", WasmValType.ref(ts.sliceType));
        int off = ctx.newLocal("$bsOff", WasmValType.I32);
        int arr = ctx.newLocal("$bsArr", WasmValType.ref(ts.i8ArrType));
        int abs = ctx.newLocal("$bsAbs", WasmValType.I32);
        fe.emitBoxed(in.receiver());
        c.refCast(ts.sliceType).localSet(sl);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        emitByteSliceCheckAndAbs(c, sl, off, width, arr, abs, line, op.inBounds());
        switch (op.kind()) {
            case GET_U8 -> {
                c.localGet(arr).localGet(abs).arrayGetU(ts.i8ArrType);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_U16_LE -> {
                emitReadI32Bytes(c, arr, abs, 2, true);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_U16_BE -> {
                emitReadI32Bytes(c, arr, abs, 2, false);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_LE -> {
                emitReadI32Bytes(c, arr, abs, 2, true);
                c.i32Const(16).op(SimpleOp.I32_SHL).i32Const(16).op(SimpleOp.I32_SHR_S);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I16_BE -> {
                emitReadI32Bytes(c, arr, abs, 2, false);
                c.i32Const(16).op(SimpleOp.I32_SHL).i32Const(16).op(SimpleOp.I32_SHR_S);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_LE -> {
                emitReadI32Bytes(c, arr, abs, 4, true);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_I32_BE -> {
                emitReadI32Bytes(c, arr, abs, 4, false);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case GET_F32_LE -> {
                emitReadI32Bytes(c, arr, abs, 4, true);
                c.op(SimpleOp.F32_REINTERPRET_I32);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_F32_BE -> {
                emitReadI32Bytes(c, arr, abs, 4, false);
                c.op(SimpleOp.F32_REINTERPRET_I32);
                ctx.stackKind = PrimitiveKind.FLOAT;
            }
            case GET_I64_LE -> {
                emitReadI64Bytes(c, arr, abs, true);
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_I64_BE -> {
                emitReadI64Bytes(c, arr, abs, false);
                ctx.stackKind = PrimitiveKind.LONG;
            }
            case GET_F64_LE -> {
                emitReadI64Bytes(c, arr, abs, true);
                c.op(SimpleOp.F64_REINTERPRET_I64);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            case GET_F64_BE -> {
                emitReadI64Bytes(c, arr, abs, false);
                c.op(SimpleOp.F64_REINTERPRET_I64);
                ctx.stackKind = PrimitiveKind.DOUBLE;
            }
            default -> throw new IllegalStateException("Unexpected read: " + op.kind());
        }
    }

    private void emitByteSliceWrite(
            WasmFuncEmitter fe, HirExpr.Intrinsic in, HirIntrinsic.SliceOp op) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        int line = in.meta().line();
        int width = byteWidth(op.kind());
        boolean is64 = width == 8;
        int sl = ctx.newLocal("$bswSl", WasmValType.ref(ts.sliceType));
        int off = ctx.newLocal("$bswOff", WasmValType.I32);
        int arr = ctx.newLocal("$bswArr", WasmValType.ref(ts.i8ArrType));
        int abs = ctx.newLocal("$bswAbs", WasmValType.I32);
        int val32 = is64 ? -1 : ctx.newLocal("$bswV32", WasmValType.I32);
        int val64 = is64 ? ctx.newLocal("$bswV64", WasmValType.I64) : -1;
        fe.emitBoxed(in.receiver());
        c.refCast(ts.sliceType).localSet(sl);
        fe.emitAs(in.args().get(0), PrimitiveKind.INT);
        c.localSet(off);
        switch (op.kind()) {
            case SET_F32_LE, SET_F32_BE -> {
                fe.emitAs(in.args().get(1), PrimitiveKind.FLOAT);
                c.op(SimpleOp.I32_REINTERPRET_F32).localSet(val32);
            }
            case SET_F64_LE, SET_F64_BE -> {
                fe.emitAs(in.args().get(1), PrimitiveKind.DOUBLE);
                c.op(SimpleOp.I64_REINTERPRET_F64).localSet(val64);
            }
            case SET_I64_LE, SET_I64_BE -> {
                fe.emitAs(in.args().get(1), PrimitiveKind.LONG);
                c.localSet(val64);
            }
            default -> {
                fe.emitAs(in.args().get(1), PrimitiveKind.INT);
                c.localSet(val32);
            }
        }
        emitByteSliceCheckAndAbs(c, sl, off, width, arr, abs, line, op.inBounds());
        boolean le =
                switch (op.kind()) {
                    case SET_I16_LE, SET_I32_LE, SET_I64_LE, SET_F32_LE, SET_F64_LE -> true;
                    default -> false;
                };
        for (int b = 0; b < width; b++) {
            int shift = le ? (b * 8) : ((width - 1 - b) * 8);
            c.localGet(arr).localGet(abs);
            if (b > 0) c.i32Const(b).op(SimpleOp.I32_ADD);
            if (is64) {
                c.localGet(val64);
                if (shift > 0) c.i64Const(shift).op(SimpleOp.I64_SHR_U);
                c.op(SimpleOp.I32_WRAP_I64);
            } else {
                c.localGet(val32);
                if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHR_U);
            }
            c.arraySet(ts.i8ArrType);
        }
        c.refNull(ts.anyType);
        ctx.stackKind = PrimitiveKind.NONE;
    }

    private void emitReadI32Bytes(WasmCodeBuilder c, int arr, int abs, int width, boolean le) {
        for (int b = 0; b < width; b++) {
            int shift = le ? (b * 8) : ((width - 1 - b) * 8);
            c.localGet(arr).localGet(abs);
            if (b > 0) c.i32Const(b).op(SimpleOp.I32_ADD);
            c.arrayGetU(ts.i8ArrType);
            if (shift > 0) c.i32Const(shift).op(SimpleOp.I32_SHL);
            if (b > 0) c.op(SimpleOp.I32_OR);
        }
    }

    private void emitReadI64Bytes(WasmCodeBuilder c, int arr, int abs, boolean le) {
        for (int b = 0; b < 8; b++) {
            int shift = le ? (b * 8) : ((7 - b) * 8);
            c.localGet(arr).localGet(abs);
            if (b > 0) c.i32Const(b).op(SimpleOp.I32_ADD);
            c.arrayGetU(ts.i8ArrType).op(SimpleOp.I64_EXTEND_I32_U);
            if (shift > 0) c.i64Const(shift).op(SimpleOp.I64_SHL);
            if (b > 0) c.op(SimpleOp.I64_OR);
        }
    }

    private static int byteWidth(LoweringTargets.SliceOpKind kind) {
        return switch (kind) {
            case GET_U8 -> 1;
            case GET_I16_LE, GET_I16_BE, GET_U16_LE, GET_U16_BE, SET_I16_LE, SET_I16_BE -> 2;
            case GET_I32_LE,
                    GET_I32_BE,
                    GET_F32_LE,
                    GET_F32_BE,
                    SET_I32_LE,
                    SET_I32_BE,
                    SET_F32_LE,
                    SET_F32_BE ->
                    4;
            case GET_I64_LE,
                    GET_I64_BE,
                    GET_F64_LE,
                    GET_F64_BE,
                    SET_I64_LE,
                    SET_I64_BE,
                    SET_F64_LE,
                    SET_F64_BE ->
                    8;
            default -> 1;
        };
    }

    /**
     * Emits WasmGC {@code ref.test}/{@code if ... else} arms for safe-null ({@code ?.}) slice
     * operations on arrays and slices, returning the number of open {@code if} blocks to close.
     */
    public int emitSafeCallArms(
            WasmFuncEmitter fe, int recv, HirExpr.Call sc, HirCallTarget.Safe safe, int line) {
        WasmFuncEmitter.EmitCtx ctx = fe.ctx();
        WasmCodeBuilder c = ctx.code;
        String m = safe.memberName();
        int argc = sc.args().size();
        if (sc.args().stream().anyMatch(a -> a.name() != null)) {
            return 0;
        }
        if (("asSlice".equals(m) || "asSliceMut".equals(m)) && argc == 0) {
            c.localGet(recv).refTest(ts.arrayBaseType).if_(ts.anyRef());
            ctx.pushBlock("sc_as_sl");
            c.localGet(recv).i32Const(line).call(fnSliceOfArray).else_();
            return 1;
        }
        if (("slice".equals(m) || "sliceMut".equals(m)) && argc == 2) {
            c.localGet(recv).refTest(ts.arrayBaseType).if_(ts.anyRef());
            ctx.pushBlock("sc_sl_arr");
            c.localGet(recv);
            fe.emitAs(sc.args().get(0).value(), PrimitiveKind.INT);
            fe.emitAs(sc.args().get(1).value(), PrimitiveKind.INT);
            c.i32Const(line).call(fnSliceOfRange).else_();
            c.localGet(recv).refTest(ts.sliceType).if_(ts.anyRef());
            ctx.pushBlock("sc_sl_sub");
            c.localGet(recv).refCast(ts.sliceType);
            fe.emitAs(sc.args().get(0).value(), PrimitiveKind.INT);
            fe.emitAs(sc.args().get(1).value(), PrimitiveKind.INT);
            c.i32Const(line).call(fnSliceSubRange).else_();
            return 2;
        }
        if (("sliceLen".equals(m) || "sliceLenMut".equals(m)) && argc == 2) {
            c.localGet(recv).refTest(ts.arrayBaseType).if_(ts.anyRef());
            ctx.pushBlock("sc_sll_arr");
            c.localGet(recv);
            fe.emitAs(sc.args().get(0).value(), PrimitiveKind.INT);
            fe.emitAs(sc.args().get(1).value(), PrimitiveKind.INT);
            c.i32Const(line).call(fnSliceOfLen).else_();
            c.localGet(recv).refTest(ts.sliceType).if_(ts.anyRef());
            ctx.pushBlock("sc_sll_sub");
            c.localGet(recv).refCast(ts.sliceType);
            fe.emitAs(sc.args().get(0).value(), PrimitiveKind.INT);
            fe.emitAs(sc.args().get(1).value(), PrimitiveKind.INT);
            c.i32Const(line).call(fnSliceSubLen).else_();
            return 2;
        }
        if ("size".equals(m) && argc == 0) {
            c.localGet(recv).refTest(ts.sliceType).if_(ts.anyRef());
            ctx.pushBlock("sc_sz_sl");
            c.localGet(recv)
                    .refCast(ts.sliceType)
                    .structGet(ts.sliceType, SLICE_LENGTH_FIELD)
                    .call(rt.fnBoxInt)
                    .else_();
            return 1;
        }
        return 0;
    }

    private static void emitRawArrayGet(WasmCodeBuilder c, PrimitiveKind ek, int bt) {
        switch (ek) {
            case BYTE, SHORT -> c.arrayGetS(bt);
            case BOOL, CHAR, FLOAT16, BFLOAT16 -> c.arrayGetU(bt);
            default -> c.arrayGet(bt);
        }
    }
}
