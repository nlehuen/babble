package org.babblelang.runtime.wasm;

import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.backend.wasm.WasmCodeBuilder;
import org.babblelang.backend.wasm.WasmInstr.SimpleOp;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmTypeSystem;
import org.babblelang.backend.wasm.WasmValType;

/**
 * Generates WebAssembly 3.0 WasmGC runtime helpers for multi-dimensional {@code array} ({@code
 * $NdArray}) and strided {@code slice} ({@code $NdSlice} / {@code $Slice}) factories, metadata,
 * strict {@code .at} indexing, multi-axis {@code .slice[Mut]} &amp; structural views, and bulk
 * operations ({@code BIP108}).
 */
public final class WasmNdSeqOpsGen {
    public static final int ND_BACK = 0;
    public static final int ND_SH = 1;
    public static final int ND_ST = 2;

    public static final int NSL_BACK = 0;
    public static final int NSL_OFF = 1;
    public static final int NSL_SH = 2;
    public static final int NSL_ST = 3;
    public static final int NSL_CONTIG = 4;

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

    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrays;
    private final WasmTensorCoreGen tensorCore;
    private final WasmNdSeqBlasGen ndBlas;

    public final int fnSameBackingDomain;
    public final int fnCloneBackingEmpty;
    public final int fnCheckedProduct32;
    public final int fnContigStrides32;
    public final int fnIsContig32;
    public final int fnNormalizeAxis;
    public final int fnParseRange;
    public final int fnToNdSliceNorm;
    public final int fnCollapseRank1;

    public final int fnWrapArrayDims;
    public final int fnWrapArrayInitFn;
    public final int fnWrapArrayShapedOf;
    public final int fnAllocRows;

    public final int fnRank;
    public final int fnSize;
    public final int fnDim;
    public final int fnShape;
    public final int fnIsContiguous;
    public final int fnIter;
    public final int fnAt;
    public final int fnSet;

    public final int fnAsSlice;

    /** {@code fnAsSlice} for operands that must have one axis; throws for any other rank. */
    public final int fnAsSlice1D;

    public final int fnSliceMulti;
    public final int fnSliceAxis;
    public final int fnSelect;
    public final int fnTransposeLast2;
    public final int fnTransposeAxes;
    public final int fnPermute;
    public final int fnFlattenView;
    public final int fnReshapeView;
    public final int fnRawData;
    public final int fnRawOffset;
    public final int fnRawStride;
    public final int fnRaiseBounds;
    public final int fnSplitAt;
    public final int fnChunks;

    public final int fnFill;
    public final int fnCopyOf;
    public final int fnCopyOf1D;
    public final int fnCopyTo;
    public final int fnToArray;

    public WasmNdSeqOpsGen(
            WasmModule mod,
            WasmTypeSystem ts,
            WasmRuntimeGen rt,
            WasmArrayOpsGen arrays,
            WasmCollectionOpsGen cols,
            WasmSliceOpsGen slices,
            WasmTensorCoreGen tensorCore,
            WasmNdSeqBlasGen ndBlas) {
        this.ts = ts;
        this.rt = rt;
        this.arrays = arrays;
        this.tensorCore = tensorCore;
        this.ndBlas = ndBlas;
        WasmNdSeqViewsAndBulkGen vb =
                new WasmNdSeqViewsAndBulkGen(
                        this, ts, rt, arrays, cols, slices, tensorCore, ndBlas);

        WasmValType i32 = WasmValType.I32;
        WasmValType anyNull = ts.anyRef();
        WasmValType anyRef = ts.nonNullAnyRef();
        WasmValType refArrBase = WasmValType.ref(ts.arrayBaseType);
        WasmValType refI32 = WasmValType.ref(ts.i32ArrType);
        WasmValType refAnyArr = WasmValType.ref(ts.anyArrType);
        WasmValType refNdArr = WasmValType.ref(ts.ndArrayType);
        WasmValType refNdSl = WasmValType.ref(ts.ndSliceType);
        WasmValType refIntArr = WasmValType.ref(ts.intArrayType);
        WasmValType refColIter = WasmValType.ref(ts.collectionIterType);
        WasmValType refTuple = WasmValType.ref(ts.tupleType);
        WasmValType refList = WasmValType.ref(ts.listType);

        var dSameDom =
                mod.addFunction(
                        "nd_same_domain",
                        ts.internFuncType(List.of(refArrBase, refArrBase), List.of(i32)),
                        List.of("a", "b"));
        var dCloneEmpty =
                mod.addFunction(
                        "nd_clone_backing_empty",
                        ts.internFuncType(List.of(refArrBase, i32), List.of(refArrBase)),
                        List.of("src", "len"));
        var dProd =
                mod.addFunction(
                        "nd_checked_prod32",
                        ts.internFuncType(List.of(refI32, i32), List.of(i32)),
                        List.of("dims", "line"));
        var dStrides =
                mod.addFunction(
                        "nd_contig_strides32",
                        ts.internFuncType(List.of(refI32), List.of(refI32)),
                        List.of("dims"));
        var dIsContig32 =
                mod.addFunction(
                        "nd_is_contig32",
                        ts.internFuncType(List.of(refI32, refI32), List.of(i32)),
                        List.of("dims", "strides"));
        var dNormAx =
                mod.addFunction(
                        "nd_norm_axis",
                        ts.internFuncType(List.of(i32, i32, i32), List.of(i32)),
                        List.of("ax", "rank", "line"));
        var dParseRng =
                mod.addFunction(
                        "nd_parse_range",
                        ts.internFuncType(List.of(anyNull, i32, refI32, i32), List.of()),
                        List.of("sel", "bound", "out3", "line"));
        var dToNorm =
                mod.addFunction(
                        "nd_to_slice_norm",
                        ts.internFuncType(List.of(anyNull, i32), List.of(refNdSl)),
                        List.of("seq", "line"));
        var dCollapse =
                mod.addFunction(
                        "nd_collapse_rank1",
                        ts.internFuncType(List.of(refNdSl), List.of(anyRef)),
                        List.of("ns"));

        var dWrapDims =
                mod.addFunction(
                        "nd_wrap_array_dims",
                        ts.internFuncType(
                                List.of(refArrBase, refI32, i32, anyNull, i32), List.of(anyRef)),
                        List.of("back", "dims", "hasInit", "initVal", "line"));
        var dWrapInitFn =
                mod.addFunction(
                        "nd_wrap_array_init_fn",
                        ts.internFuncType(
                                List.of(refArrBase, refI32, anyNull, i32), List.of(anyRef)),
                        List.of("back", "dims", "fn", "line"));
        var dWrapOf =
                mod.addFunction(
                        "nd_wrap_array_of",
                        ts.internFuncType(
                                List.of(refArrBase, refI32, refAnyArr, i32), List.of(anyRef)),
                        List.of("back", "dims", "elems", "line"));
        var dRows =
                mod.addFunction(
                        "nd_alloc_rows",
                        ts.internFuncType(List.of(refArrBase, refAnyArr, i32), List.of(refNdArr)),
                        List.of("proto", "rows", "line"));

        var dRank =
                mod.addFunction(
                        "nd_rank",
                        ts.internFuncType(List.of(anyNull, i32), List.of(i32)),
                        List.of("seq", "line"));
        var dSize =
                mod.addFunction(
                        "nd_size",
                        ts.internFuncType(List.of(anyNull, i32), List.of(i32)),
                        List.of("seq", "line"));
        var dDim =
                mod.addFunction(
                        "nd_dim",
                        ts.internFuncType(List.of(anyNull, i32, i32), List.of(i32)),
                        List.of("seq", "axis", "line"));
        var dRawData =
                mod.addFunction(
                        "nd_raw_data",
                        ts.internFuncType(List.of(anyNull, i32), List.of(refArrBase)),
                        List.of("seq", "line"));
        var dRawOffset =
                mod.addFunction(
                        "nd_raw_offset",
                        ts.internFuncType(List.of(anyNull, i32), List.of(i32)),
                        List.of("seq", "line"));
        var dRawStride =
                mod.addFunction(
                        "nd_raw_stride",
                        ts.internFuncType(List.of(anyNull, i32, i32), List.of(i32)),
                        List.of("seq", "axis", "line"));
        var dRaiseBounds =
                mod.addFunction(
                        "nd_raise_bounds",
                        ts.internFuncType(List.of(i32, i32, i32, i32), List.of()),
                        List.of("what", "from", "bound", "line"));
        var dShape =
                mod.addFunction(
                        "nd_shape",
                        ts.internFuncType(List.of(anyNull, i32), List.of(refIntArr)),
                        List.of("seq", "line"));
        var dIsContig =
                mod.addFunction(
                        "nd_is_contiguous",
                        ts.internFuncType(List.of(anyNull), List.of(i32)),
                        List.of("seq"));
        var dIter =
                mod.addFunction(
                        "nd_iter",
                        ts.internFuncType(List.of(anyNull, i32), List.of(refColIter)),
                        List.of("seq", "line"));
        var dAt =
                mod.addFunction(
                        "nd_at",
                        ts.internFuncType(List.of(anyNull, refI32, i32), List.of(anyNull)),
                        List.of("seq", "indices", "line"));
        var dSet =
                mod.addFunction(
                        "nd_set",
                        ts.internFuncType(List.of(anyNull, refI32, anyNull, i32), List.of()),
                        List.of("seq", "indices", "val", "line"));

        var dAsSlice =
                mod.addFunction(
                        "nd_as_slice",
                        ts.internFuncType(List.of(anyNull, i32), List.of(anyRef)),
                        List.of("seq", "line"));
        var dAsSlice1D =
                mod.addFunction(
                        "nd_as_slice_1d",
                        ts.internFuncType(
                                List.of(anyNull, i32), List.of(WasmValType.ref(ts.sliceType))),
                        List.of("seq", "line"));
        var dSliceMulti =
                mod.addFunction(
                        "nd_slice_multi",
                        ts.internFuncType(List.of(anyNull, refAnyArr, i32), List.of(anyRef)),
                        List.of("seq", "sels", "line"));
        var dSliceAxis =
                mod.addFunction(
                        "nd_slice_axis",
                        ts.internFuncType(List.of(anyNull, i32, anyNull, i32), List.of(anyRef)),
                        List.of("seq", "axis", "sel", "line"));
        var dSelect =
                mod.addFunction(
                        "nd_select",
                        ts.internFuncType(List.of(anyNull, i32, i32, i32), List.of(anyRef)),
                        List.of("seq", "axis", "idx", "line"));
        var dTrans2D =
                mod.addFunction(
                        "nd_transpose_2d",
                        ts.internFuncType(List.of(anyNull, i32), List.of(anyRef)),
                        List.of("seq", "line"));
        var dTransAx =
                mod.addFunction(
                        "nd_transpose_axes",
                        ts.internFuncType(List.of(anyNull, i32, i32, i32), List.of(anyRef)),
                        List.of("seq", "ax0", "ax1", "line"));
        var dPermute =
                mod.addFunction(
                        "nd_permute",
                        ts.internFuncType(List.of(anyNull, refI32, i32), List.of(anyRef)),
                        List.of("seq", "perm", "line"));
        var dFlatten =
                mod.addFunction(
                        "nd_flatten_view",
                        ts.internFuncType(List.of(anyNull, i32, i32, i32), List.of(anyRef)),
                        List.of("seq", "sAx", "eAx", "line"));
        var dReshape =
                mod.addFunction(
                        "nd_reshape_view",
                        ts.internFuncType(List.of(anyNull, refI32, i32), List.of(anyRef)),
                        List.of("seq", "dims", "line"));
        var dSplitAt =
                mod.addFunction(
                        "nd_split_at",
                        ts.internFuncType(List.of(anyNull, i32, i32, i32), List.of(refTuple)),
                        List.of("seq", "axis", "mid", "line"));
        var dChunks =
                mod.addFunction(
                        "nd_chunks",
                        ts.internFuncType(List.of(anyNull, i32, i32, i32), List.of(refList)),
                        List.of("seq", "axis", "chunkSize", "line"));

        var dFill =
                mod.addFunction(
                        "nd_fill",
                        ts.internFuncType(List.of(anyNull, anyNull, i32), List.of()),
                        List.of("seq", "val", "line"));
        var dCopyOf =
                mod.addFunction(
                        "nd_copy_of",
                        ts.internFuncType(List.of(anyNull, i32), List.of(anyRef)),
                        List.of("seq", "line"));
        var dCopyOf1D =
                mod.addFunction(
                        "nd_copy_of_1d",
                        ts.internFuncType(List.of(anyNull, i32, i32), List.of(refArrBase)),
                        List.of("seq", "newLen", "line"));
        var dCopyTo =
                mod.addFunction(
                        "nd_copy_to",
                        ts.internFuncType(List.of(anyNull, anyNull, i32), List.of()),
                        List.of("seq", "dst", "line"));
        var dToArray =
                mod.addFunction(
                        "nd_to_array",
                        ts.internFuncType(List.of(anyNull, i32), List.of(anyRef)),
                        List.of("seq", "line"));

        this.fnSameBackingDomain = dSameDom.funcIndex();
        this.fnCloneBackingEmpty = dCloneEmpty.funcIndex();
        this.fnCheckedProduct32 = dProd.funcIndex();
        this.fnContigStrides32 = dStrides.funcIndex();
        this.fnIsContig32 = dIsContig32.funcIndex();
        this.fnNormalizeAxis = dNormAx.funcIndex();
        this.fnParseRange = dParseRng.funcIndex();
        this.fnToNdSliceNorm = dToNorm.funcIndex();
        this.fnCollapseRank1 = dCollapse.funcIndex();
        this.fnWrapArrayDims = dWrapDims.funcIndex();
        this.fnWrapArrayInitFn = dWrapInitFn.funcIndex();
        this.fnWrapArrayShapedOf = dWrapOf.funcIndex();
        this.fnAllocRows = dRows.funcIndex();
        this.fnRank = dRank.funcIndex();
        this.fnSize = dSize.funcIndex();
        this.fnDim = dDim.funcIndex();
        this.fnRawData = dRawData.funcIndex();
        this.fnRawOffset = dRawOffset.funcIndex();
        this.fnRawStride = dRawStride.funcIndex();
        this.fnRaiseBounds = dRaiseBounds.funcIndex();
        this.fnShape = dShape.funcIndex();
        this.fnIsContiguous = dIsContig.funcIndex();
        this.fnIter = dIter.funcIndex();
        this.fnAt = dAt.funcIndex();
        this.fnSet = dSet.funcIndex();
        this.fnAsSlice = dAsSlice.funcIndex();
        this.fnAsSlice1D = dAsSlice1D.funcIndex();
        this.fnSliceMulti = dSliceMulti.funcIndex();
        this.fnSliceAxis = dSliceAxis.funcIndex();
        this.fnSelect = dSelect.funcIndex();
        this.fnTransposeLast2 = dTrans2D.funcIndex();
        this.fnTransposeAxes = dTransAx.funcIndex();
        this.fnPermute = dPermute.funcIndex();
        this.fnFlattenView = dFlatten.funcIndex();
        this.fnReshapeView = dReshape.funcIndex();
        this.fnSplitAt = dSplitAt.funcIndex();
        this.fnChunks = dChunks.funcIndex();
        this.fnFill = dFill.funcIndex();
        this.fnCopyOf = dCopyOf.funcIndex();
        this.fnCopyOf1D = dCopyOf1D.funcIndex();
        this.fnCopyTo = dCopyTo.funcIndex();
        this.fnToArray = dToArray.funcIndex();

        emitSameBackingDomain(dSameDom);
        emitCloneBackingEmpty(dCloneEmpty);
        emitCheckedProduct32(dProd);
        emitContigStrides32(dStrides);
        emitIsContig32(dIsContig32);
        emitNormalizeAxis(dNormAx);
        emitParseRange(dParseRng);
        emitToNdSliceNorm(dToNorm);
        emitCollapseRank1(dCollapse);
        emitWrapArrayDims(dWrapDims);
        emitWrapArrayInitFn(dWrapInitFn);
        emitWrapArrayShapedOf(dWrapOf);
        emitAllocRows(dRows);
        emitRank(dRank);
        emitSize(dSize);
        emitDim(dDim);
        emitRawFields(dRawData, dRawOffset, dRawStride);
        emitRaiseBounds(dRaiseBounds);
        emitShape(dShape);
        emitIsContiguous(dIsContig);
        emitIter(dIter);
        emitAt(dAt);
        emitSet(dSet);
        emitAsSlice(dAsSlice);
        emitAsSlice1D(dAsSlice1D);
        vb.emitSliceMulti(dSliceMulti);
        vb.emitSliceAxis(dSliceAxis);
        vb.emitSelect(dSelect);
        vb.emitTransposeLast2(dTrans2D);
        vb.emitTransposeAxes(dTransAx);
        vb.emitPermute(dPermute);
        vb.emitFlattenView(dFlatten);
        vb.emitReshapeView(dReshape);
        vb.emitSplitAt(dSplitAt);
        vb.emitChunks(dChunks);
        vb.emitFill(dFill);
        vb.emitCopyOf(dCopyOf);
        vb.emitCopyOf1D(dCopyOf1D);
        vb.emitCopyTo(dCopyTo);
        vb.emitToArray(dToArray);
    }

    void emitThrowJava(WasmCodeBuilder c, String msg, int lineLocal) {
        rt.emitStringLit(c, msg);
        c.localGet(lineLocal).call(rt.fnThrowJavaRuntime).unreachable();
    }

    private void emitSameBackingDomain(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        for (PrimitiveKind k : ARRAY_KINDS) {
            int wt = arrays.wrapperTypeFor(k);
            c.localGet(0).refTest(wt).if_().localGet(1).refTest(wt).return_().end();
        }
        c.i32Const(0);
    }

    private void emitCloneBackingEmpty(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        for (PrimitiveKind k : ARRAY_KINDS) {
            int wt = arrays.wrapperTypeFor(k);
            int bt = arrays.backingArrTypeFor(k);
            c.localGet(0)
                    .refTest(wt)
                    .if_()
                    .localGet(0)
                    .structGet(ts.arrayBaseType, 0)
                    .i32Const(0)
                    .localGet(1)
                    .arrayNewDefault(bt)
                    .structNew(wt)
                    .return_()
                    .end();
        }
        c.localGet(0);
    }

    private void emitCheckedProduct32(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int d = fn.addLocal("d", WasmValType.I32, 2);
        int prod = fn.addLocal("prod", WasmValType.I64, 2);
        c.localGet(0).arrayLen().localTee(n).i32Const(0).op(SimpleOp.I32_LE_S).if_();
        emitThrowJava(c, "java.lang.IllegalArgumentException: Array rank must be >= 1", 1);
        c.end();
        c.i64Const(1L).localSet(prod);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(0).op(SimpleOp.I32_LT_S).if_();
        rt.emitStringLit(c, "java.lang.NegativeArraySizeException: ");
        c.localGet(d)
                .call(rt.fnIntToStr)
                .call(rt.fnStrConcat)
                .localGet(1)
                .call(rt.fnThrowJavaRuntime)
                .unreachable()
                .end();
        c.localGet(d).op(SimpleOp.I32_EQZ).if_().i64Const(0L).localSet(prod).else_();
        c.localGet(prod)
                .i64Const(0L)
                .op(SimpleOp.I64_GT_S)
                .if_()
                .i64Const(Integer.MAX_VALUE)
                .localGet(d)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_DIV_S)
                .localGet(prod)
                .op(SimpleOp.I64_LT_S)
                .if_();
        emitThrowJava(
                c,
                "java.lang.IllegalArgumentException: Array element count exceeds Integer.MAX_VALUE",
                1);
        c.end();
        c.localGet(prod)
                .localGet(d)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_MUL)
                .localSet(prod);
        c.end().end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.localGet(prod).op(SimpleOp.I32_WRAP_I64);
    }

    private void emitContigStrides32(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 1);
        int st = fn.addLocal("st", WasmValType.refNull(ts.i32ArrType), 1);
        int i = fn.addLocal("i", WasmValType.I32, 1);
        int cur = fn.addLocal("cur", WasmValType.I32, 1);
        int d = fn.addLocal("d", WasmValType.I32, 1);
        c.localGet(0).arrayLen().localTee(n).arrayNewDefault(ts.i32ArrType).localSet(st);
        c.i32Const(1).localSet(cur);
        c.localGet(n).i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.block().loop();
        c.localGet(i).i32Const(0).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(st).refAsNonNull().localGet(i).localGet(cur).arraySet(ts.i32ArrType);
        c.localGet(0).localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(1).op(SimpleOp.I32_GT_S).if_();
        c.localGet(cur).localGet(d).op(SimpleOp.I32_MUL).localSet(cur);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.br(0).end().end();
        c.localGet(st).refAsNonNull();
    }

    private void emitIsContig32(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int n = fn.addLocal("n", WasmValType.I32, 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int cur = fn.addLocal("cur", WasmValType.I32, 2);
        int d = fn.addLocal("d", WasmValType.I32, 2);
        c.localGet(0).arrayLen().localSet(n);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(n).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_EQZ)
                .if_()
                .i32Const(1)
                .return_()
                .end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.i32Const(1).localSet(cur);
        c.localGet(n).i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.block().loop();
        c.localGet(i).i32Const(0).op(SimpleOp.I32_LT_S).brIf(1);
        c.localGet(0).localGet(i).arrayGet(ts.i32ArrType).localTee(d);
        c.i32Const(1).op(SimpleOp.I32_GT_S).if_();
        c.localGet(1)
                .localGet(i)
                .arrayGet(ts.i32ArrType)
                .localGet(cur)
                .op(SimpleOp.I32_NE)
                .if_()
                .i32Const(0)
                .return_()
                .end();
        c.localGet(cur).localGet(d).op(SimpleOp.I32_MUL).localSet(cur);
        c.end();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_SUB).localSet(i);
        c.br(0).end().end();
        c.i32Const(1);
    }

    private void emitNormalizeAxis(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ax = fn.addLocal("a", WasmValType.I32, 3);
        c.localGet(0).localTee(ax).i32Const(0).op(SimpleOp.I32_LT_S).if_();
        c.localGet(ax).localGet(1).op(SimpleOp.I32_ADD).localSet(ax);
        c.end();
        c.localGet(ax).localGet(1).op(SimpleOp.I32_GE_U).if_();
        emitThrowJava(c, "java.lang.IllegalArgumentException: Axis out of range", 2);
        c.end();
        c.localGet(ax);
    }

    private void emitParseRange(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ir = fn.addLocal("ir", WasmValType.refNull(ts.intRangeType), 4);
        int start = fn.addLocal("start", WasmValType.I32, 4);
        int endL = fn.addLocal("endL", WasmValType.I64, 4);
        int step = fn.addLocal("step", WasmValType.I32, 4);
        int span = fn.addLocal("span", WasmValType.I32, 4);

        c.localGet(0).refIsNull().if_();
        c.localGet(2).i32Const(0).i32Const(0).arraySet(ts.i32ArrType);
        c.localGet(2).i32Const(1).localGet(1).arraySet(ts.i32ArrType);
        c.localGet(2).i32Const(2).i32Const(1).arraySet(ts.i32ArrType);
        c.return_().end();

        c.localGet(0).refTest(ts.intRangeType).op(SimpleOp.I32_EQZ).if_();
        emitThrowJava(c, "java.lang.IllegalArgumentException: Expected int range in slice", 3);
        c.end();
        c.localGet(0).refCast(ts.intRangeType).localSet(ir);
        c.localGet(ir).refAsNonNull().structGet(ts.intRangeType, 5).if_();
        emitThrowJava(
                c, "java.lang.IllegalArgumentException: Reversed range is not allowed in slice", 3);
        c.end();
        c.localGet(ir)
                .refAsNonNull()
                .structGet(ts.intRangeType, 4)
                .localTee(step)
                .i32Const(0)
                .op(SimpleOp.I32_LE_S)
                .if_();
        emitThrowJava(c, "java.lang.IllegalArgumentException: Slice step must be positive", 3);
        c.end();
        c.localGet(ir).refAsNonNull().structGet(ts.intRangeType, 2).localSet(start);
        c.localGet(ir)
                .refAsNonNull()
                .structGet(ts.intRangeType, 3)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(ir)
                .refAsNonNull()
                .structGet(ts.intRangeType, 1)
                .if_(WasmValType.I64)
                .i64Const(1L)
                .else_()
                .i64Const(0L)
                .end()
                .op(SimpleOp.I64_ADD)
                .localSet(endL);

        c.localGet(start)
                .i32Const(0)
                .op(SimpleOp.I32_LT_S)
                .localGet(endL)
                .localGet(start)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_LT_S)
                .op(SimpleOp.I32_OR)
                .localGet(endL)
                .localGet(1)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_GT_S)
                .op(SimpleOp.I32_OR)
                .if_();
        emitThrowJava(c, "java.lang.IndexOutOfBoundsException: Slice range out of bounds", 3);
        c.end();

        c.localGet(endL)
                .op(SimpleOp.I32_WRAP_I64)
                .localGet(start)
                .op(SimpleOp.I32_SUB)
                .localSet(span);
        c.localGet(2).i32Const(0).localGet(start).arraySet(ts.i32ArrType);
        c.localGet(2).i32Const(1);
        c.localGet(span)
                .op(SimpleOp.I32_EQZ)
                .if_(WasmValType.I32)
                .i32Const(0)
                .else_()
                .localGet(span)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .localGet(step)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_ADD)
                .i64Const(1L)
                .op(SimpleOp.I64_SUB)
                .localGet(step)
                .op(SimpleOp.I64_EXTEND_I32_S)
                .op(SimpleOp.I64_DIV_S)
                .op(SimpleOp.I32_WRAP_I64)
                .end()
                .arraySet(ts.i32ArrType);
        c.localGet(2).i32Const(2).localGet(step).arraySet(ts.i32ArrType);
    }

    private void emitToNdSliceNorm(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int nd = fn.addLocal("nd", WasmValType.refNull(ts.ndArrayType), 2);
        int sl = fn.addLocal("sl", WasmValType.refNull(ts.sliceType), 2);
        int ab = fn.addLocal("ab", WasmValType.refNull(ts.arrayBaseType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int st = fn.addLocal("st", WasmValType.I32, 2);

        c.localGet(0).refTest(ts.ndSliceType).if_();
        c.localGet(0).refCast(ts.ndSliceType).return_().end();

        c.localGet(0).refTest(ts.ndArrayType).if_();
        c.localGet(0).refCast(ts.ndArrayType).localSet(nd);
        c.localGet(nd)
                .refAsNonNull()
                .structGet(ts.ndArrayType, ND_BACK)
                .i32Const(0)
                .localGet(nd)
                .refAsNonNull()
                .structGet(ts.ndArrayType, ND_SH)
                .localGet(nd)
                .refAsNonNull()
                .structGet(ts.ndArrayType, ND_ST)
                .i32Const(1)
                .structNew(ts.ndSliceType)
                .return_()
                .end();

        c.localGet(0).refTest(ts.sliceType).if_();
        c.localGet(0).refCast(ts.sliceType).localSet(sl);
        c.localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_LENGTH_FIELD)
                .localSet(len);
        c.localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_STRIDE_FIELD)
                .localSet(st);
        c.localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_BACKING_FIELD)
                .localGet(sl)
                .refAsNonNull()
                .structGet(ts.sliceType, WasmSliceOpsGen.SLICE_OFFSET_FIELD)
                .localGet(len)
                .arrayNewFixed(ts.i32ArrType, 1)
                .localGet(st)
                .arrayNewFixed(ts.i32ArrType, 1)
                .localGet(st)
                .i32Const(1)
                .op(SimpleOp.I32_EQ)
                .localGet(len)
                .i32Const(1)
                .op(SimpleOp.I32_LE_S)
                .op(SimpleOp.I32_OR)
                .structNew(ts.ndSliceType)
                .return_()
                .end();

        c.localGet(0).refIsNull().if_();
        rt.emitStringLit(c, "Null pointer");
        c.localGet(1).call(rt.fnThrowMsg).unreachable().end();

        c.localGet(0)
                .refCast(ts.arrayBaseType)
                .localTee(ab)
                .refAsNonNull()
                .call(arrays.fnArraySize)
                .localSet(len);
        c.localGet(ab)
                .refAsNonNull()
                .i32Const(0)
                .localGet(len)
                .arrayNewFixed(ts.i32ArrType, 1)
                .i32Const(1)
                .arrayNewFixed(ts.i32ArrType, 1)
                .i32Const(1)
                .structNew(ts.ndSliceType);
    }

    private void emitCollapseRank1(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 1);
        c.localGet(0).structGet(ts.ndSliceType, NSL_SH).localTee(sh).arrayLen();
        c.i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(0)
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(0)
                .structGet(ts.ndSliceType, NSL_OFF)
                .localGet(sh)
                .refAsNonNull()
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localGet(0)
                .structGet(ts.ndSliceType, NSL_ST)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .structNew(ts.sliceType)
                .return_()
                .end();
        c.localGet(0);
    }

    private void emitWrapArrayDims(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int total = fn.addLocal("total", WasmValType.I32, 5);
        int i = fn.addLocal("i", WasmValType.I32, 5);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 5);
        c.localGet(0).call(arrays.fnArraySize).localSet(total);
        c.localGet(2).if_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0).localGet(i).localGet(3).localGet(4).call(arrays.fnArraySetBoxed).drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.end();
        c.localGet(1).arrayLen().i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(0).return_().end();
        c.localGet(1).call(tensorCore.fnCloneI32Arr).localSet(sh);
        c.localGet(0)
                .localGet(sh)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(fnContigStrides32)
                .structNew(ts.ndArrayType);
    }

    private void emitWrapArrayInitFn(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int total = fn.addLocal("total", WasmValType.I32, 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int coords = fn.addLocal("coords", WasmValType.refNull(ts.i32ArrType), 4);
        int argsArr = fn.addLocal("args", WasmValType.refNull(ts.anyArrType), 4);
        int fnRef = fn.addLocal("fnRef", WasmValType.refNull(ts.fnBaseType), 4);
        int flat = fn.addLocal("flat", WasmValType.I32, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);

        c.localGet(0)
                .call(arrays.fnArraySize)
                .localTee(total)
                .i32Const(0)
                .op(SimpleOp.I32_GT_S)
                .if_();
        c.localGet(2).refCast(ts.fnBaseType).localSet(fnRef);
        c.localGet(1).arrayLen().localTee(rank).arrayNewDefault(ts.i32ArrType).localSet(coords);
        c.localGet(rank).arrayNewDefault(ts.anyArrType).localSet(argsArr);
        c.i32Const(0).localSet(flat);
        c.block().loop();
        c.localGet(flat).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        c.i32Const(0).localSet(k);
        c.block().loop();
        c.localGet(k).localGet(rank).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(argsArr)
                .refAsNonNull()
                .localGet(k)
                .localGet(coords)
                .refAsNonNull()
                .localGet(k)
                .arrayGet(ts.i32ArrType)
                .call(rt.fnBoxInt)
                .arraySet(ts.anyArrType);
        c.localGet(k).i32Const(1).op(SimpleOp.I32_ADD).localSet(k);
        c.br(0).end().end();

        c.localGet(0)
                .localGet(flat)
                .localGet(fnRef)
                .refAsNonNull()
                .localGet(argsArr)
                .refAsNonNull()
                .refNull(ts.anyArrType)
                .localGet(fnRef)
                .refAsNonNull()
                .structGet(ts.fnBaseType, 0)
                .callRef(ts.genericCallSigType)
                .localGet(3)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(coords).refAsNonNull().localGet(1).call(tensorCore.fnIncCoords).drop();
        c.localGet(flat).i32Const(1).op(SimpleOp.I32_ADD).localSet(flat);
        c.br(0).end().end();
        c.end();

        c.localGet(1).arrayLen().i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(0).return_().end();
        c.localGet(1).call(tensorCore.fnCloneI32Arr).localSet(sh);
        c.localGet(0)
                .localGet(sh)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(fnContigStrides32)
                .structNew(ts.ndArrayType);
    }

    private void emitWrapArrayShapedOf(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int total = fn.addLocal("total", WasmValType.I32, 4);
        int i = fn.addLocal("i", WasmValType.I32, 4);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 4);

        c.localGet(0).call(arrays.fnArraySize).localTee(total);
        c.localGet(2).arrayLen().op(SimpleOp.I32_NE).if_();
        emitThrowJava(c, "java.lang.IllegalArgumentException: Array.of element count mismatch", 3);
        c.end();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(total).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(0)
                .localGet(i)
                .localGet(2)
                .localGet(i)
                .arrayGet(ts.anyArrType)
                .localGet(3)
                .call(arrays.fnArraySetBoxed)
                .drop();
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();

        c.localGet(1).arrayLen().i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(0).return_().end();
        c.localGet(1).call(tensorCore.fnCloneI32Arr).localSet(sh);
        c.localGet(0)
                .localGet(sh)
                .refAsNonNull()
                .localGet(sh)
                .refAsNonNull()
                .call(fnContigStrides32)
                .structNew(ts.ndArrayType);
    }

    private void emitAllocRows(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int m = fn.addLocal("m", WasmValType.I32, 3);
        int ns0 = fn.addLocal("ns0", WasmValType.refNull(ts.ndSliceType), 3);
        int subSh = fn.addLocal("subSh", WasmValType.refNull(ts.i32ArrType), 3);
        int subRank = fn.addLocal("subRank", WasmValType.I32, 3);
        int outSh = fn.addLocal("outSh", WasmValType.refNull(ts.i32ArrType), 3);
        int total = fn.addLocal("total", WasmValType.I32, 3);
        int rowElems = fn.addLocal("rowElems", WasmValType.I32, 3);
        int back = fn.addLocal("back", WasmValType.refNull(ts.arrayBaseType), 3);
        int r = fn.addLocal("r", WasmValType.I32, 3);
        int rk = fn.addLocal("rk", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int nsr = fn.addLocal("nsr", WasmValType.refNull(ts.ndSliceType), 3);
        int rSh = fn.addLocal("rSh", WasmValType.refNull(ts.i32ArrType), 3);
        int dstSl = fn.addLocal("dstSl", WasmValType.refNull(ts.ndSliceType), 3);

        c.localGet(1).arrayLen().localTee(m).op(SimpleOp.I32_EQZ).if_();
        emitThrowJava(
                c, "java.lang.IllegalArgumentException: array.rows requires at least one row", 2);
        c.end();
        c.localGet(1)
                .i32Const(0)
                .arrayGet(ts.anyArrType)
                .localGet(2)
                .call(fnToNdSliceNorm)
                .localSet(ns0);
        c.localGet(ns0).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localTee(subSh);
        c.arrayLen().localSet(subRank);
        c.localGet(subRank)
                .i32Const(1)
                .op(SimpleOp.I32_ADD)
                .arrayNewDefault(ts.i32ArrType)
                .localSet(outSh);
        c.localGet(outSh).refAsNonNull().i32Const(0).localGet(m).arraySet(ts.i32ArrType);
        c.localGet(outSh)
                .refAsNonNull()
                .i32Const(1)
                .localGet(subSh)
                .refAsNonNull()
                .i32Const(0)
                .localGet(subRank)
                .arrayCopy(ts.i32ArrType, ts.i32ArrType);
        c.localGet(outSh).refAsNonNull().localGet(2).call(fnCheckedProduct32).localSet(total);
        c.localGet(subSh).refAsNonNull().localGet(2).call(fnCheckedProduct32).localSet(rowElems);
        c.localGet(0).localGet(total).call(fnCloneBackingEmpty).localSet(back);

        c.i32Const(0).localSet(r);
        c.block().loop();
        c.localGet(r).localGet(m).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(1)
                .localGet(r)
                .arrayGet(ts.anyArrType)
                .localGet(2)
                .call(fnToNdSliceNorm)
                .localSet(nsr);
        c.localGet(nsr).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(rSh);
        ndBlas.emitCheckShapesEqual(c, subSh, rSh, "array.rows shape mismatch", 2, rk, k);
        c.localGet(rowElems).i32Const(0).op(SimpleOp.I32_GT_S).if_();
        c.localGet(back)
                .refAsNonNull()
                .localGet(r)
                .localGet(rowElems)
                .op(SimpleOp.I32_MUL)
                .localGet(subSh)
                .refAsNonNull()
                .localGet(subSh)
                .refAsNonNull()
                .call(fnContigStrides32)
                .i32Const(1)
                .structNew(ts.ndSliceType)
                .localSet(dstSl);
        c.localGet(nsr).refAsNonNull().localGet(dstSl).refAsNonNull().localGet(2).call(fnCopyTo);
        c.end();
        c.localGet(r).i32Const(1).op(SimpleOp.I32_ADD).localSet(r);
        c.br(0).end().end();

        c.localGet(back)
                .refAsNonNull()
                .localGet(outSh)
                .refAsNonNull()
                .localGet(outSh)
                .refAsNonNull()
                .call(fnContigStrides32)
                .structNew(ts.ndArrayType);
    }

    private void emitRank(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_SH)
                .arrayLen();
    }

    private void emitSize(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0)
                .localGet(1)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnTotalSize);
    }

    private void emitDim(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 3);
        int ax = fn.addLocal("ax", WasmValType.I32, 3);
        c.localGet(0)
                .localGet(2)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_SH)
                .localSet(sh);
        c.localGet(1)
                .localGet(sh)
                .refAsNonNull()
                .arrayLen()
                .localGet(2)
                .call(fnNormalizeAxis)
                .localSet(ax);
        c.localGet(sh).refAsNonNull().localGet(ax).arrayGet(ts.i32ArrType);
    }

    /** The fields of an array or slice, which the optimizer keeps in locals. */
    private void emitRawFields(
            WasmModule.FuncDef data, WasmModule.FuncDef offset, WasmModule.FuncDef stride) {
        data.code()
                .localGet(0)
                .localGet(1)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_BACK);
        offset.code()
                .localGet(0)
                .localGet(1)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_OFF);
        stride.code()
                .localGet(0)
                .localGet(2)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_ST)
                .localGet(1)
                .arrayGet(ts.i32ArrType);
    }

    private void emitRaiseBounds(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(SeqCallPlan.RAISE_RANGE).op(SimpleOp.I32_LT_S).if_();
        c.localGet(1).localGet(2).localGet(3).call(arrays.fnCheckBounds);
        c.end();
        emitThrowJava(c, "java.lang.IndexOutOfBoundsException: Slice range out of bounds", 3);
    }

    private void emitShape(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 2);
        c.localGet(0)
                .localGet(1)
                .call(fnToNdSliceNorm)
                .structGet(ts.ndSliceType, NSL_SH)
                .call(tensorCore.fnCloneI32Arr)
                .localSet(sh);
        c.globalGet(arrays.gTdInt)
                .refAsNonNull()
                .i32Const(0)
                .localGet(sh)
                .refAsNonNull()
                .structNew(ts.intArrayType);
    }

    private void emitIsContiguous(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).i32Const(0).call(fnToNdSliceNorm).structGet(ts.ndSliceType, NSL_CONTIG);
    }

    private void emitIter(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 2);
        int sh = fn.addLocal("sh", WasmValType.refNull(ts.i32ArrType), 2);
        int len = fn.addLocal("len", WasmValType.I32, 2);
        int rank = fn.addLocal("rank", WasmValType.I32, 2);
        int out = fn.addLocal("out", WasmValType.refNull(ts.anyArrType), 2);
        int i = fn.addLocal("i", WasmValType.I32, 2);
        int b = fn.addLocal("b", WasmValType.refNull(ts.arrayBaseType), 2);
        int off = fn.addLocal("off", WasmValType.I32, 2);
        int st0 = fn.addLocal("st0", WasmValType.I32, 2);

        c.localGet(0).localGet(1).call(fnToNdSliceNorm).localSet(ns);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_SH).localSet(sh);
        c.localGet(sh).refAsNonNull().arrayLen().localSet(rank);
        c.localGet(sh).refAsNonNull().i32Const(0).arrayGet(ts.i32ArrType).localTee(len);
        c.arrayNewDefault(ts.anyArrType).localSet(out);
        c.localGet(rank).i32Const(1).op(SimpleOp.I32_EQ).if_();
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_BACK).localSet(b);
        c.localGet(ns).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(off);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_ST)
                .i32Const(0)
                .arrayGet(ts.i32ArrType)
                .localSet(st0);
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(out)
                .refAsNonNull()
                .localGet(i)
                .localGet(b)
                .refAsNonNull()
                .localGet(off)
                .localGet(i)
                .localGet(st0)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localGet(1)
                .call(arrays.fnArrayGetBoxed)
                .arraySet(ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.else_();
        c.i32Const(0).localSet(i);
        c.block().loop();
        c.localGet(i).localGet(len).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(out)
                .refAsNonNull()
                .localGet(i)
                .localGet(ns)
                .i32Const(0)
                .localGet(i)
                .localGet(1)
                .call(fnSelect)
                .arraySet(ts.anyArrType);
        c.localGet(i).i32Const(1).op(SimpleOp.I32_ADD).localSet(i);
        c.br(0).end().end();
        c.end();
        c.localGet(out).refAsNonNull().localGet(len).i32Const(0).structNew(ts.collectionIterType);
    }

    private void emitCheckedFlatIndex(
            WasmCodeBuilder c,
            int nsLocal,
            int indicesParam,
            int lineParam,
            int rankLocal,
            int kLocal,
            int idxLocal,
            int dimLocal,
            int flatLocal) {
        c.localGet(nsLocal)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .arrayLen()
                .localTee(rankLocal)
                .localGet(indicesParam)
                .arrayLen()
                .op(SimpleOp.I32_NE)
                .if_();
        emitThrowJava(c, "java.lang.IllegalArgumentException: Index count mismatch", lineParam);
        c.end();
        c.localGet(nsLocal).refAsNonNull().structGet(ts.ndSliceType, NSL_OFF).localSet(flatLocal);
        c.i32Const(0).localSet(kLocal);
        c.block().loop();
        c.localGet(kLocal).localGet(rankLocal).op(SimpleOp.I32_GE_S).brIf(1);
        c.localGet(indicesParam).localGet(kLocal).arrayGet(ts.i32ArrType).localSet(idxLocal);
        c.localGet(nsLocal)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_SH)
                .localGet(kLocal)
                .arrayGet(ts.i32ArrType)
                .localSet(dimLocal);
        c.localGet(idxLocal).localGet(dimLocal).op(SimpleOp.I32_GE_U).if_();
        c.localGet(idxLocal).localGet(dimLocal).localGet(lineParam).call(arrays.fnCheckBounds);
        c.end();
        c.localGet(flatLocal)
                .localGet(idxLocal)
                .localGet(nsLocal)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_ST)
                .localGet(kLocal)
                .arrayGet(ts.i32ArrType)
                .op(SimpleOp.I32_MUL)
                .op(SimpleOp.I32_ADD)
                .localSet(flatLocal);
        c.localGet(kLocal).i32Const(1).op(SimpleOp.I32_ADD).localSet(kLocal);
        c.br(0).end().end();
    }

    private void emitAt(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 3);
        int rank = fn.addLocal("rank", WasmValType.I32, 3);
        int k = fn.addLocal("k", WasmValType.I32, 3);
        int idx = fn.addLocal("idx", WasmValType.I32, 3);
        int dim = fn.addLocal("dim", WasmValType.I32, 3);
        int flat = fn.addLocal("flat", WasmValType.I32, 3);
        c.localGet(0).localGet(2).call(fnToNdSliceNorm).localSet(ns);
        emitCheckedFlatIndex(c, ns, 1, 2, rank, k, idx, dim, flat);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(flat)
                .localGet(2)
                .call(arrays.fnArrayGetBoxed);
    }

    private void emitSet(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int ns = fn.addLocal("ns", WasmValType.refNull(ts.ndSliceType), 4);
        int rank = fn.addLocal("rank", WasmValType.I32, 4);
        int k = fn.addLocal("k", WasmValType.I32, 4);
        int idx = fn.addLocal("idx", WasmValType.I32, 4);
        int dim = fn.addLocal("dim", WasmValType.I32, 4);
        int flat = fn.addLocal("flat", WasmValType.I32, 4);
        c.localGet(0).localGet(3).call(fnToNdSliceNorm).localSet(ns);
        emitCheckedFlatIndex(c, ns, 1, 3, rank, k, idx, dim, flat);
        c.localGet(ns)
                .refAsNonNull()
                .structGet(ts.ndSliceType, NSL_BACK)
                .localGet(flat)
                .localGet(2)
                .localGet(3)
                .call(arrays.fnArraySetBoxed)
                .drop();
    }

    private void emitAsSlice(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        c.localGet(0).localGet(1).call(fnToNdSliceNorm).call(fnCollapseRank1);
    }

    private void emitAsSlice1D(WasmModule.FuncDef fn) {
        WasmCodeBuilder c = fn.code();
        int sl = fn.addLocal("sl", ts.anyRef(), 2);
        c.localGet(0).localGet(1).call(fnAsSlice).localTee(sl);
        c.refTest(ts.sliceType).op(SimpleOp.I32_EQZ).if_();
        emitThrowJava(
                c,
                "java.lang.IllegalArgumentException: Expected 1-D slice or array, got N-D sequence",
                1);
        c.end();
        c.localGet(sl).refCast(ts.sliceType);
    }
}
