package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates WebAssembly 3.0 WasmGC structural helpers ({@code ==}, {@code hashCode}, {@code
 * toString}, {@code describe}, {@code is}/{@code as} shape checks) for {@code $NdArray}/{@code
 * $NdSlice} and zero-copy two-way {@code tensor <-> array/slice} bridge &amp; strict multi-axis
 * {@code tensor} indexing/slicing ({@code BIP108-D2}, {@code BIP108-D3}, {@code BIP108-D6}, {@code
 * BIP108-D7}).
 */
public final class WasmNdSeqBridgeGen {
    private static final int ND_BACK = WasmNdSeqOpsGen.ND_BACK;
    private static final int ND_SH = WasmNdSeqOpsGen.ND_SH;
    private static final int NSL_BACK = WasmNdSeqOpsGen.NSL_BACK;
    private static final int NSL_OFF = WasmNdSeqOpsGen.NSL_OFF;
    private static final int NSL_SH = WasmNdSeqOpsGen.NSL_SH;
    private static final int NSL_ST = WasmNdSeqOpsGen.NSL_ST;

    private static final int[][] DTYPE_SPECS = {
        {WasmTensorCoreGen.DT_FLOAT, 0},
        {WasmTensorCoreGen.DT_DOUBLE, 1},
        {WasmTensorCoreGen.DT_FLOAT16, 2},
        {WasmTensorCoreGen.DT_BFLOAT16, 3},
        {WasmTensorCoreGen.DT_BYTE, 4},
        {WasmTensorCoreGen.DT_SHORT, 5},
        {WasmTensorCoreGen.DT_INT, 6},
        {WasmTensorCoreGen.DT_LONG, 7},
        {WasmTensorCoreGen.DT_BOOL, 8}
    };

    private static final PrimitiveKind[] DTYPE_PRIM_KINDS = {
        PrimitiveKind.FLOAT,
        PrimitiveKind.DOUBLE,
        PrimitiveKind.FLOAT16,
        PrimitiveKind.BFLOAT16,
        PrimitiveKind.BYTE,
        PrimitiveKind.SHORT,
        PrimitiveKind.INT,
        PrimitiveKind.LONG,
        PrimitiveKind.BOOL
    };

    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmTensorCoreGen tensorCore;
    private final WasmTensorViewGen tensorViews;
    private final WasmNdSeqOpsGen ndOps;
    private final WasmNdSeqBlasGen ndBlas;

    private final int fnFmtAxis;
    private final int fnElemDisplay;
    private final int fnExtractRawDense;
    private final int fnWrapRawDense;

    public final int fnNdEq;
    public final int fnNdHash;
    public final int fnNdFmt;
    public final int fnDescribeSeqType;
    public final int fnSeqTypeCheck;

    public final int fnCoerceToTensor;
    public final int fnTensorAsSlice;
    public final int fnTensorCopyToSlice;
    public final int fnTensorToArrayShaped;
    public final int fnTensorAt;
    public final int fnTensorSliceMulti;
    public final int fnTensorSliceAxis;
    public final int fnTensorSelect;

    public WasmNdSeqBridgeGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmTensorCoreGen tensorCore,
            WasmTensorViewGen tensorViews,
            WasmNdSeqOpsGen ndOps,
            WasmNdSeqBlasGen ndBlas) {
        this.ts = ts;
        this.rt = rt;
        this.arrays = arrays;
        this.tensorCore = tensorCore;
        this.tensorViews = tensorViews;
        this.ndOps = ndOps;
        this.ndBlas = ndBlas;

        WasmValType i32 = WasmValType.I32;
        WasmValType anyNull = ts.anyRef();
        WasmValType anyRef = ts.nonNullAnyRef();
        WasmValType rawAnyNonNull = new WasmValType.Ref(WasmValType.HeapType.Abstract.ANY, false);
        WasmValType refArrBase = WasmValType.ref(ts.arrayBaseType);
        WasmValType refArrBaseNull = WasmValType.refNull(ts.arrayBaseType);
        WasmValType refI32 = WasmValType.ref(ts.i32ArrType);
        WasmValType refAnyArr = WasmValType.ref(ts.anyArrType);
        WasmValType refStr = WasmValType.ref(ts.stringType);
        WasmValType refT = WasmValType.ref(ts.tensorType);

        var dFmtAx =
                mod.addFunction(
                        "nd_fmt_axis",
                        ts.internFuncType(
                                List.of(refArrBase, refI32, refI32, i32, i32), List.of(refStr)),
                        List.of("back", "sh", "st", "ax", "off"));
        var dElemDisp =
                mod.addFunction(
                        "nd_elem_display",
                        ts.internFuncType(List.of(refArrBase), List.of(refStr)),
                        List.of("back"));
        var dExtRaw =
                mod.addFunction(
                        "nd_extract_raw_dense",
                        ts.internFuncType(List.of(i32, refArrBase), List.of(rawAnyNonNull)),
                        List.of("dt", "back"));
        var dWrapRaw =
                mod.addFunction(
                        "nd_wrap_raw_dense",
                        ts.internFuncType(List.of(i32, rawAnyNonNull), List.of(refArrBaseNull)),
                        List.of("dt", "raw"));

        var dEq =
                mod.addFunction(
                        "nd_equals",
                        ts.internFuncType(List.of(anyNull, anyNull), List.of(i32)),
                        List.of("a", "b"));
        var dHash =
                mod.addFunction(
                        "nd_hash", ts.internFuncType(List.of(anyNull), List.of(i32)), List.of("a"));
        var dFmt =
                mod.addFunction(
                        "nd_format",
                        ts.internFuncType(List.of(anyNull), List.of(refStr)),
                        List.of("a"));
        var dDesc =
                mod.addFunction(
                        "nd_describe_type",
                        ts.internFuncType(List.of(anyNull), List.of(refStr)),
                        List.of("v"));
        var dTypeCheck =
                mod.addFunction(
                        "nd_seq_type_check",
                        ts.internFuncType(List.of(anyNull, i32, i32, refI32), List.of(i32)),
                        List.of("v", "isSl", "expRank", "expDims"));

        var dCoerce =
                mod.addFunction(
                        "tensor_coerce_from_seq",
                        ts.internFuncType(List.of(i32, anyNull, i32), List.of(refT)),
                        List.of("dt", "seq", "line"));
        var dAsSlice =
                mod.addFunction(
                        "tensor_as_slice",
                        ts.internFuncType(List.of(refT), List.of(anyNull)),
                        List.of("t"));
        var dCopyToSl =
                mod.addFunction(
                        "tensor_copy_to_slice",
                        ts.internFuncType(List.of(refT, anyNull, i32), List.of()),
                        List.of("t", "dst", "line"));
        var dToArrShaped =
                mod.addFunction(
                        "tensor_to_array_shaped",
                        ts.internFuncType(List.of(refT, i32), List.of(anyRef)),
                        List.of("t", "dt"));
        var dTAt =
                mod.addFunction(
                        "tensor_at_strict",
                        ts.internFuncType(List.of(refT, refI32, i32), List.of(anyNull)),
                        List.of("t", "indices", "line"));
        var dTSlMulti =
                mod.addFunction(
                        "tensor_slice_multi",
                        ts.internFuncType(List.of(refT, refAnyArr, i32), List.of(refT)),
                        List.of("t", "sels", "line"));
        var dTSlAxis =
                mod.addFunction(
                        "tensor_slice_axis",
                        ts.internFuncType(List.of(refT, i32, anyNull, i32), List.of(refT)),
                        List.of("t", "ax", "sel", "line"));
        var dTSel =
                mod.addFunction(
                        "tensor_select_strict",
                        ts.internFuncType(List.of(refT, i32, i32, i32), List.of(refT)),
                        List.of("t", "ax", "idx", "line"));

        this.fnFmtAxis = dFmtAx.funcIndex();
        this.fnElemDisplay = dElemDisp.funcIndex();
        this.fnExtractRawDense = dExtRaw.funcIndex();
        this.fnWrapRawDense = dWrapRaw.funcIndex();
        this.fnNdEq = dEq.funcIndex();
        this.fnNdHash = dHash.funcIndex();
        this.fnNdFmt = dFmt.funcIndex();
        this.fnDescribeSeqType = dDesc.funcIndex();
        this.fnSeqTypeCheck = dTypeCheck.funcIndex();
        this.fnCoerceToTensor = dCoerce.funcIndex();
        this.fnTensorAsSlice = dAsSlice.funcIndex();
        this.fnTensorCopyToSlice = dCopyToSl.funcIndex();
        this.fnTensorToArrayShaped = dToArrShaped.funcIndex();
        this.fnTensorAt = dTAt.funcIndex();
        this.fnTensorSliceMulti = dTSlMulti.funcIndex();
        this.fnTensorSliceAxis = dTSlAxis.funcIndex();
        this.fnTensorSelect = dTSel.funcIndex();

        emitFmtAxis(dFmtAx);
        emitElemDisplay(dElemDisp);
        emitExtractRawDense(dExtRaw);
        emitWrapRawDense(dWrapRaw);
        emitNdEq(dEq);
        emitNdHash(dHash);
        emitNdFmt(dFmt);
        emitDescribeSeqType(dDesc);
        emitSeqTypeCheck(dTypeCheck);
        emitCoerceToTensor(dCoerce);
        emitTensorAsSlice(dAsSlice);
        emitTensorCopyToSlice(dCopyToSl);
        emitTensorToArrayShaped(dToArrShaped);
        emitTensorAt(dTAt);
        emitTensorSliceMulti(dTSlMulti);
        emitTensorSliceAxis(dTSlAxis);
        emitTensorSelect(dTSel);
    }

    private void emitFmtAxis(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 5);
        int st = fn.addLocal("st", WasmValType.I32, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        int nextOff = fn.addLocal("nextOff", WasmValType.I32, 5);
        int isLeaf = fn.addLocal("leaf", WasmValType.I32, 5);
        int acc = fn.addLocal("acc", WasmValType.refNull(ts.stringType), 5);

        c.localGet(1).localGet(3).arrayGet(ts.i32ArrType).localSet(n);
        c.localGet(2).localGet(3).arrayGet(ts.i32ArrType).localSet(st);
        c.localGet(3)
                .localGet(1)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .op(SimpleOp.I32_EQ)
                .localSet(isLeaf);
        rt.emitStringLit(c, "[");
        c.localSet(acc);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(i).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat).localSet(acc);
        c.end();
        c.localGet(4)
                .localGet(i)
                .localGet(st)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(nextOff);
        c.localGet(acc).refAsNonNull();
        c.localGet(isLeaf).if_(WasmValType.ref(ts.stringType));
        c.localGet(0).localGet(nextOff).i32Const(0).call(arrays.fnArrayGetBoxed).call(rt.fnFormat);
        c.else_();
        c.localGet(0)
                .localGet(1)
                .localGet(2)
                .localGet(3)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .localGet(nextOff)
                .call(fnFmtAxis);
        c.end();
        c.call(rt.fnStrConcat).localSet(acc);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, "]");
        c.call(rt.fnStrConcat);
    }

    private void emitElemDisplay(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int srcChars = fn.addLocal("sc", WasmValType.refNull(ts.charArrType), 1);
        int dstChars = fn.addLocal("dc", WasmValType.refNull(ts.charArrType), 1);
        int outLen = fn.addLocal("ol", WasmValType.I32, 1);
        // Strip 9-char "array of " prefix from backing.typeDesc.name
        c.localGet(0)
                .structGet(ts.arrayBaseType, 0)
                .structGet(ts.typeDescType, 3)
                .structGet(ts.stringType, 0)
                .localTee(srcChars)
                .arrayLen()
                .i32Const(9)
                .op(SimpleOp.I32_SUB)
                .localTee(outLen)
                .arrayNewDefault(ts.charArrType)
                .localSet(dstChars);
        c.localGet(outLen).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(dstChars)
                .refAsNonNull()
                .i32Const(0)
                .localGet(srcChars)
                .refAsNonNull()
                .i32Const(9)
                .localGet(outLen)
                .arrayCopy(ts.charArrType, ts.charArrType);
        c.end();
        c.localGet(dstChars).refAsNonNull().i32Const(0).i32Const(0).structNew(ts.stringType);
    }

    private void emitDescribeSeqType(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sl = fn.addLocal("sl", WasmValType.refNull(ts.sliceType), 1);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 1);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 1);
        int acc = fn.addLocal("acc", WasmValType.refNull(ts.stringType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int rank = fn.addLocal("rank", WasmValType.I32, 1);

        c.localGet(0).refTest(ts.sliceType).if_();
        c.localGet(0).refCast(ts.sliceType).localSet(sl);
        rt.emitStringLit(c, "slice of ");
        c.localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_BACKING_FIELD)
                .call(fnElemDisplay)
                .call(rt.fnStrConcat)
                .return_()
                .end();

        c.localGet(0).refTest(ts.ndSliceType).if_();
        c.localGet(0).refCast(ts.ndSliceType).structGet(ts.ndSliceType, NSL_BACK).localSet(back);
        c.localGet(0).refCast(ts.ndSliceType).structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        rt.emitStringLit(c, "slice of (");
        c.localSet(acc);
        c.else_();
        c.localGet(0).refCast(ts.ndArrayType).structGet(ts.ndArrayType, ND_BACK).localSet(back);
        c.localGet(0).refCast(ts.ndArrayType).structGet(ts.ndArrayType, ND_SH).localSet(sh);
        rt.emitStringLit(c, "array of (");
        c.localSet(acc);
        c.end();

        c.localGet(acc)
                .refAsNonNull()
                .localGet(back)
                .refAsNonNull()
                .call(fnElemDisplay)
                .call(rt.fnStrConcat)
                .localSet(acc);
        c.localGet(sh).refAsNonNull().arrayLen().localSet(rank);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, ", ");
        c.call(rt.fnStrConcat)
                .localGet(sh)
                .refAsNonNull()
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localSet(acc);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(acc).refAsNonNull();
        rt.emitStringLit(c, ")");
        c.call(rt.fnStrConcat);
    }

    private void emitSeqTypeCheck(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int exp = fn.addLocal("exp", WasmValType.I32, 4);

        c.localGet(1).if_();
        // Slice check
        c.localGet(0).refTest(ts.sliceType).if_();
        c.localGet(0)
                .refCast(ts.sliceType)
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_LENGTH_FIELD)
                .arrayNewFixed(ts.i32ArrType, 1)
                .localSet(sh);
        c.else_();
        c.localGet(0)
                .refTest(ts.ndSliceType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).refCast(ts.ndSliceType).structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.end();
        c.else_();
        // Array check
        c.localGet(0).refTest(ts.arrayBaseType).if_();
        c.localGet(0)
                .refCast(ts.arrayBaseType)
                .call(arrays.fnArraySize)
                .arrayNewFixed(ts.i32ArrType, 1)
                .localSet(sh);
        c.else_();
        c.localGet(0)
                .refTest(ts.ndArrayType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(0).refCast(ts.ndArrayType).structGet(ts.ndArrayType, ND_SH).localSet(sh);
        c.end();
        c.end();

        c.localGet(2).i32Const(0).op(SimpleOp.I32_LT_S).if_().i32Const(1).return_().end();
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .localGet(2)
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(3).localGet(k).arrayGet(ts.i32ArrType).localTee(exp);
        c.i32Const(0).op(SimpleOp.I32_GE_S).if_();
        c.localGet(sh)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .localGet(exp)
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();
        c.i32Const(1);
    }

    private void emitNdEq(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int nsA = fn.addLocal("nsA", WasmValType.refNull(ts.ndSliceType), 2);
        int nsB = fn.addLocal("nsB", WasmValType.refNull(ts.ndSliceType), 2);
        int shA = fn.addLocal("shA", WasmValType.refNull(ts.i32ArrType), 2);
        int shB = fn.addLocal("shB", WasmValType.refNull(ts.i32ArrType), 2);
        int stA = fn.addLocal("stA", WasmValType.refNull(ts.i32ArrType), 2);
        int stB = fn.addLocal("stB", WasmValType.refNull(ts.i32ArrType), 2);
        int bA = fn.addLocal("bA", WasmValType.refNull(ts.arrayBaseType), 2);
        int bB = fn.addLocal("bB", WasmValType.refNull(ts.arrayBaseType), 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int total = fn.addLocal("total", WasmValType.I32, 2);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int k = fn.addLocal("k", WasmValType.I32, 2);
        int offA = fn.addLocal("offA", WasmValType.I32, 2);
        int offB = fn.addLocal("offB", WasmValType.I32, 2);
        int fA = fn.addLocal("fA", WasmValType.I32, 2);
        int fB = fn.addLocal("fB", WasmValType.I32, 2);

        c.localGet(0).localGet(1).op(SimpleOp.REF_EQ).if_().i32Const(1).return_().end();
        c.localGet(0)
                .refTest(ts.ndArrayType)
                .localGet(1)
                .refTest(ts.ndArrayType)
                .op(SimpleOp.I32_AND)
                .localGet(0)
                .refTest(ts.ndSliceType)
                .localGet(1)
                .refTest(ts.ndSliceType)
                .op(SimpleOp.I32_AND)
                .op(SimpleOp.I32_OR)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();

        c.localGet(0).i32Const(0).call(ndOps.fnToNdSliceNorm).localSet(nsA);
        c.localGet(1).i32Const(0).call(ndOps.fnToNdSliceNorm).localSet(nsB);
        c.localGet(nsA).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(bA);
        c.localGet(nsB).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(bB);
        c.localGet(bA).refAsNonNull().localGet(bB).refAsNonNull().call(ndOps.fnSameBackingDomain);
        c.op(SimpleOp.I32_EQZ).if_().i32Const(0).return_().end();

        c.localGet(nsA).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(shA);
        c.localGet(nsB).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(shB);
        c.localGet(shA)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .localGet(shB)
                .refAsNonNull()
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(shA)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .localGet(shB)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(shA).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().i32Const(1).return_().end();

        c.localGet(nsA).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(stA);
        c.localGet(nsB).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(stB);
        c.localGet(nsA).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(offA);
        c.localGet(nsB).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(offB);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, offA, coords, stA, rank, k, fA);
        ndBlas.emitComputeFlat32(c, offB, coords, stB, rank, k, fB);
        c.localGet(bA)
                .refAsNonNull()
                .localGet(fA)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .localGet(bB)
                .refAsNonNull()
                .localGet(fB)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .call(rt.fnSame)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(coords)
                .refAsNonNull()
                .localGet(shA)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.i32Const(1);
    }

    private void emitNdHash(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 1);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 1);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 1);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 1);
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        int total = fn.addLocal("total", WasmValType.I32, 1);
        int h = fn.addLocal("h", WasmValType.I32, 1);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 1);
        int baseOff = fn.addLocal("off", WasmValType.I32, 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int k = fn.addLocal("k", WasmValType.I32, 1);
        int flat = fn.addLocal("flat", WasmValType.I32, 1);

        c.localGet(0).i32Const(0).call(ndOps.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(sh).refAsNonNull().arrayLen().localSet(rank);
        c.i32Const(1).localSet(h);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(h)
                .i32Const(31)
                .op(SimpleOp.I32_MUL)
                .localGet(sh)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_ADD)
                .localSet(h);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(sh).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().localGet(h).return_().end();

        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(back);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(baseOff);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, baseOff, coords, st, rank, k, flat);
        c.localGet(h)
                .i32Const(31)
                .op(SimpleOp.I32_MUL)
                .localGet(back)
                .refAsNonNull()
                .localGet(flat)
                .i32Const(0)
                .call(arrays.fnArrayGetBoxed)
                .call(rt.fnHashCode)
                .op(SimpleOp.I32_ADD)
                .localSet(h);
        c.localGet(coords)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(h);
    }

    private void emitNdFmt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 1);
        c.localGet(0).i32Const(0).call(ndOps.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_ST)
                .i32Const(0)
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .call(fnFmtAxis);
    }

    private void emitExtractRawDense(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        for (int[] spec : DTYPE_SPECS) {
            int dt = spec[0];
            PrimitiveKind pk = DTYPE_PRIM_KINDS[spec[1]];
            int wt = arrays.wrapperTypeFor(pk);
            c.localGet(0)
                    .i32Const(dt)
                    .op(SimpleOp.I32_EQ)
                    .if_()
                    .localGet(1)
                    .refCast(wt)
                    .structGet(wt, WasmTypeSystem.ARRAY_DATA_FIELD)
                    .return_()
                    .end();
        }
        c.localGet(1)
                .refCast(ts.floatArrayType)
                .structGet(ts.floatArrayType, WasmTypeSystem.ARRAY_DATA_FIELD);
    }

    private void emitWrapRawDense(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        for (int[] spec : DTYPE_SPECS) {
            int dt = spec[0];
            PrimitiveKind pk = DTYPE_PRIM_KINDS[spec[1]];
            int wt = arrays.wrapperTypeFor(pk);
            int bt = arrays.backingArrTypeFor(pk);
            int tdGlob = arrays.primTypeDescGlobal(pk);
            c.localGet(0).i32Const(dt).op(SimpleOp.I32_EQ).if_();
            c.localGet(1).refTest(bt).op(SimpleOp.I32_EQZ).if_();
            c.refNull(ts.arrayBaseType).return_().end();
            c.globalGet(tdGlob)
                    .refAsNonNull()
                    .i32Const(0)
                    .localGet(1)
                    .refCast(bt)
                    .structNew(wt)
                    .return_()
                    .end();
        }
        c.refNull(ts.arrayBaseType);
    }

    private void emitCoerceToTensor(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int isView = fn.addLocal("isView", WasmValType.I32, 3);
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 3);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int st32 = fn.addLocal("st32", WasmValType.refNull(ts.i32ArrType), 3);
        int st64 = fn.addLocal("st64", WasmValType.refNull(ts.i64ArrType), 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);

        c.localGet(1)
                .refTest(ts.sliceType)
                .localGet(1)
                .refTest(ts.ndSliceType)
                .op(SimpleOp.I32_OR)
                .localSet(isView);
        c.localGet(1).localGet(2).call(ndOps.fnToNdSliceNorm).localSet(ns);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(sh);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(st32);
        c.localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .arrayNewDefault(ts.i64ArrType)
                .localSet(st64);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(st64)
                .refAsNonNull()
                .localGet(k)
                .localGet(st32)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .arraySet(ts.i64ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(0)
                .localGet(sh)
                .refAsNonNull()
                .localGet(st64)
                .refAsNonNull()
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_OFF)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(isView)
                .localGet(0)
                .localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .call(fnExtractRawDense)
                .structNew(ts.tensorType);
    }

    private void emitTensorAsSlice(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 1);
        int st64 = fn.addLocal("st64", WasmValType.refNull(ts.i64ArrType), 1);
        int st32 = fn.addLocal("st32", WasmValType.refNull(ts.i32ArrType), 1);
        int rank = fn.addLocal("rank", WasmValType.I32, 1);
        int off64 = fn.addLocal("off64", WasmValType.I64, 1);
        int s64 = fn.addLocal("s64", WasmValType.I64, 1);
        int k = fn.addLocal("k", WasmValType.I32, 1);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 1);

        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localTee(rank);
        c.op(SimpleOp.I32_EQZ).if_().refNull(ts.anyType).return_().end();
        c.localGet(0).structGet(ts.tensorType, 3).localTee(off64);
        c.i64Const(0L)
                .op(SimpleOp.I64_LT_S)
                .localGet(off64)
                .i64Const(Integer.MAX_VALUE)
                .op(SimpleOp.I64_GT_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.anyType)
                .return_()
                .end();

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .call(fnWrapRawDense)
                .localTee(back)
                .refIsNull()
                .if_()
                .refNull(ts.anyType)
                .return_()
                .end();

        c.localGet(0).structGet(ts.tensorType, 2).localSet(st64);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(st32);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(st64).refAsNonNull().localGet(k).arrayGet(ts.i64ArrType).localTee(s64);
        c.i64Const(0L)
                .op(SimpleOp.I64_LE_S)
                .localGet(s64)
                .i64Const(Integer.MAX_VALUE)
                .op(SimpleOp.I64_GT_S)
                .op(SimpleOp.I32_OR)
                .if_()
                .refNull(ts.anyType)
                .return_()
                .end();
        c.localGet(st32)
                .refAsNonNull()
                .localGet(k)
                .localGet(s64)
                .op(SimpleOp.I32_WRAP_I64)
                .arraySet(ts.i32ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(sh).refAsNonNull().call(tensorCore.fnCloneI32Arr).localSet(sh);
        c.localGet(back)
                .refAsNonNull()
                .localGet(off64)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(sh)
                .refAsNonNull()
                .localGet(st32)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .localGet(st32)
                .refAsNonNull()
                .call(ndOps.fnIsContig32)
                .structNew(ts.ndSliceType)
                .call(ndOps.fnCollapseRank1);
    }

    private void emitTensorCopyToSlice(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int dst = fn.addLocal("dst", WasmValType.refNull(ts.ndSliceType), 3);
        int tSh = fn.addLocal("tSh", WasmValType.refNull(ts.i32ArrType), 3);
        int dSh = fn.addLocal("dSh", WasmValType.refNull(ts.i32ArrType), 3);
        int dSt = fn.addLocal("dSt", WasmValType.refNull(ts.i32ArrType), 3);
        int dBack = fn.addLocal("dBack", WasmValType.refNull(ts.arrayBaseType), 3);
        int dOff = fn.addLocal("dOff", WasmValType.I32, 3);
        int dt = fn.addLocal("dt", WasmValType.I32, 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int total = fn.addLocal("total", WasmValType.I32, 3);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 3);
        int i = fn.addLocal("i", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int dFlat = fn.addLocal("dFlat", WasmValType.I32, 3);

        c.localGet(1).localGet(2).call(ndOps.fnToNdSliceNorm).localSet(dst);
        c.localGet(0).structGet(ts.tensorType, 1).localSet(tSh);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(dSh);
        c.localGet(tSh)
                .refAsNonNull()
                .arrayLen()
                .localTee(rank)
                .localGet(dSh)
                .refAsNonNull()
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "Tensor.copyTo rank mismatch");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(tSh)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .localGet(dSh)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_NE)
                .if_();
        rt.emitStringLit(c, "Tensor.copyTo shape mismatch");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(tSh).refAsNonNull().call(tensorCore.fnTotalSize).localTee(total);
        c.op(SimpleOp.I32_EQZ).if_().return_().end();

        c.localGet(0).structGet(ts.tensorType, 0).localSet(dt);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_ST).localSet(dSt);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(dBack);
        c.localGet(dst).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(dOff);
        c.localGet(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);

        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        ndBlas.emitComputeFlat32(c, dOff, coords, dSt, rank, k, dFlat);
        c.localGet(dBack)
                .refAsNonNull()
                .localGet(dFlat)
                .localGet(dt)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(coords)
                .refAsNonNull()
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(tensorCore.fnFlatOffset)
                .call(tensorCore.fnReadBoxed)
                .localGet(2)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(coords)
                .refAsNonNull()
                .localGet(tSh)
                .refAsNonNull()
                .call(tensorCore.fnIncCoords)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
    }

    private void emitTensorToArrayShaped(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ct = fn.addLocal("ct", WasmValType.refNull(ts.tensorType), 2);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 2);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 2);

        int fnContig =
                tensorCore.gpuRuntime() != null ? fnContigCpuFallback() : tensorViews.fnContiguous;
        c.localGet(0).call(fnContig).localSet(ct);
        c.localGet(1)
                .localGet(ct)
                .refAsNonNull()
                .structGet(ts.tensorType, 5)
                .call(fnWrapRawDense)
                .localSet(back);
        c.localGet(ct)
                .refAsNonNull()
                .structGet(ts.tensorType, 1)
                .call(tensorCore.fnCloneI32Arr)
                .localTee(sh)
                .arrayLen()
                .i32Const(1)
                .op(SimpleOp.I32_LE_S)
                .if_();
        c.localGet(back).refAsNonNull().return_().end();
        c.localGet(back)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(ndOps.fnContigStrides32)
                .structNew(ts.ndArrayType);
    }

    private int fnContigCpuFallback() {
        return tensorViews.fnContiguous;
    }

    private void emitTensorAt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int dim = fn.addLocal("dim", WasmValType.I32, 3);

        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localTee(rank);
        c.localGet(1).arrayLen().op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "at index count mismatch");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(k).arrayGet(ts.i32ArrType).localSet(idx);
        c.localGet(sh).refAsNonNull().localGet(k).arrayGet(ts.i32ArrType).localSet(dim);
        c.localGet(idx).localGet(dim).op(SimpleOp.I32_GE_U).if_();
        tensorCore.emitThrowIndexOutOfBounds(c, idx, k, dim);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .localGet(1)
                .localGet(0)
                .structGet(ts.tensorType, 2)
                .localGet(0)
                .structGet(ts.tensorType, 3)
                .call(tensorCore.fnFlatOffset)
                .call(tensorCore.fnReadBoxed);
    }

    private void emitTensorSliceMulti(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i64ArrType), 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int kept = fn.addLocal("kept", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int outAx = fn.addLocal("outAx", WasmValType.I32, 3);
        int sel = fn.addLocal("sel", ts.anyRef(), 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int bound = fn.addLocal("bound", WasmValType.I32, 3);
        int newOff = fn.addLocal("newOff", WasmValType.I64, 3);
        int newSh = fn.addLocal("newSh", WasmValType.refNull(ts.i32ArrType), 3);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i64ArrType), 3);
        int rng3 = fn.addLocal("rng3", WasmValType.refNull(ts.i32ArrType), 3);

        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localTee(rank);
        c.localGet(1).arrayLen().op(SimpleOp.I32_NE).if_();
        rt.emitStringLit(c, "slice selector count mismatch");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.i32Const(0).localSet(kept);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(k).arrayGet(ts.anyArrType).localTee(sel);
        c.refIsNull().localGet(sel).refTest(ts.rangeBaseType).op(SimpleOp.I32_OR).if_();
        c.localGet(kept).i32Const(1).op(SimpleOp.I32_ADD).localSet(kept);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(kept).op(SimpleOp.I32_EQZ).if_();
        rt.emitStringLit(c, "slice must keep at least one axis");
        c.localGet(2).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(0).structGet(ts.tensorType, 3).localSet(newOff);
        c.localGet(kept).arrayNewDefault(ts.i32ArrType).localSet(newSh);
        c.localGet(kept).arrayNewDefault(ts.i64ArrType).localSet(newSt);
        c.i32Const(3).arrayNewDefault(ts.i32ArrType).localSet(rng3);
        c.i32Const(0).localSet(outAx);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1).localGet(k).arrayGet(ts.anyArrType).localSet(sel);
        c.localGet(sh).refAsNonNull().localGet(k).arrayGet(ts.i32ArrType).localSet(bound);
        c.localGet(sel)
                .refIsNull()
                .localGet(sel)
                .refTest(ts.rangeBaseType)
                .op(SimpleOp.I32_OR)
                .if_();
        c.localGet(sel)
                .localGet(bound)
                .localGet(rng3)
                .refAsNonNull()
                .localGet(2)
                .call(ndOps.fnParseRange);
        c.localGet(newOff)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(newOff);
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(outAx)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(outAx)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i64ArrType)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .arraySet(ts.i64ArrType);
        c.localGet(outAx).i32Const(1).op(SimpleOp.I32_ADD).localSet(outAx);
        c.else_();
        c.localGet(sel).localGet(2).call(rt.unboxFuncFor(PrimitiveKind.INT)).localSet(idx);
        c.localGet(idx).localGet(bound).op(SimpleOp.I32_GE_U).if_();
        tensorCore.emitThrowIndexOutOfBounds(c, idx, k, bound);
        c.end();
        c.localGet(newOff)
                .localGet(idx)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(newOff);
        c.end();
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newOff)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitTensorSliceAxis(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i64ArrType), 4);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i64ArrType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int rng3 = fn.addLocal("rng3", WasmValType.refNull(ts.i32ArrType), 4);
        int newOff = fn.addLocal("newOff", WasmValType.I64, 4);

        c.localGet(0)
                .structGet(ts.tensorType, 1)
                .call(tensorCore.fnCloneI32Arr)
                .localTee(sh)
                .arrayLen()
                .localSet(rank);
        c.localGet(1).localGet(rank).localGet(3).call(ndOps.fnNormalizeAxis).localSet(ax);
        c.localGet(2).refIsNull().if_().localGet(0).return_().end();

        c.i32Const(3).arrayNewDefault(ts.i32ArrType).localSet(rng3);
        c.localGet(2)
                .localGet(sh)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i32ArrType)
                .localGet(rng3)
                .refAsNonNull()
                .localGet(3)
                .call(ndOps.fnParseRange);

        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(rank).arrayNewDefault(ts.i64ArrType).localSet(newSt);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(k)
                .localGet(st)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(0)
                .structGet(ts.tensorType, 3)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(newOff);
        c.localGet(sh)
                .refAsNonNull()
                .localGet(ax)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(1)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(ax)
                .localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .localGet(rng3)
                .refAsNonNull()
                .i32Const(2)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .arraySet(ts.i64ArrType);

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(sh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newOff)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }

    private void emitTensorSelect(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i64ArrType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int ax = fn.addLocal("ax", WasmValType.I32, 4);
        int bound = fn.addLocal("bound", WasmValType.I32, 4);
        int newSh = fn.addLocal("newSh", WasmValType.refNull(ts.i32ArrType), 4);
        int newSt = fn.addLocal("newSt", WasmValType.refNull(ts.i64ArrType), 4);
        int d = fn.addLocal("d", WasmValType.I32, 4);
        int j = fn.addLocal("j", WasmValType.I32, 4);
        int newOff = fn.addLocal("newOff", WasmValType.I64, 4);

        c.localGet(0).structGet(ts.tensorType, 1).localTee(sh).arrayLen().localTee(rank);
        c.i32Const(2).op(SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "select requires rank >= 2");
        c.localGet(3).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(1).localGet(rank).localGet(3).call(ndOps.fnNormalizeAxis).localSet(ax);
        c.localGet(sh).refAsNonNull().localGet(ax).arrayGet(ts.i32ArrType).localSet(bound);
        c.localGet(2).localGet(bound).op(SimpleOp.I32_GE_U).if_();
        tensorCore.emitThrowIndexOutOfBounds(c, 2, ax, bound);
        c.end();

        c.localGet(0).structGet(ts.tensorType, 2).localSet(st);
        c.localGet(0)
                .structGet(ts.tensorType, 3)
                .localGet(2)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(st)
                .refAsNonNull()
                .localGet(ax)
                .arrayGet(ts.i64ArrType)
                .op(SimpleOp.I64_MUL)
                .op(SimpleOp.I64_ADD)
                .localSet(newOff);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(newSh);
        c.localGet(rank)
                .i32Const(1)
                .op(SimpleOp.I32_SUB)
                .arrayNewDefault(ts.i64ArrType)
                .localSet(newSt);
        c.i32Const(0).localSet(d);
        c.i32Const(0).localSet(j);
        c.block().loop();
        c.localGet(d).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(d).localGet(ax).op(SimpleOp.I32_NE).if_();
        c.localGet(newSh)
                .refAsNonNull()
                .localGet(j)
                .localGet(sh)
                .refAsNonNull()
                .localGet(d)
                .arrayGet(ts.i32ArrType)
                .arraySet(ts.i32ArrType);
        c.localGet(newSt)
                .refAsNonNull()
                .localGet(j)
                .localGet(st)
                .refAsNonNull()
                .localGet(d)
                .arrayGet(ts.i64ArrType)
                .arraySet(ts.i64ArrType);
        c.localGet(j).i32Const(1).op(SimpleOp.I32_ADD).localSet(j);
        c.end();
        c.localGet(d).i32Const(1).op(SimpleOp.I32_ADD).localSet(d);
        c.br(0).end().end();

        c.localGet(0)
                .structGet(ts.tensorType, 0)
                .localGet(newSh)
                .refAsNonNull()
                .localGet(newSt)
                .refAsNonNull()
                .localGet(newOff)
                .i32Const(1)
                .localGet(0)
                .structGet(ts.tensorType, 5)
                .structNew(ts.tensorType);
    }
}
