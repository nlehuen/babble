package org.babblelang.backend.wasm;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.ir.hir.HirArrayElementType;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.runtime.wasm.WasmArrayOpsGen;
import org.babblelang.runtime.wasm.WasmNdSeqBlasGen;
import org.babblelang.runtime.wasm.WasmNdSeqBridgeGen;
import org.babblelang.runtime.wasm.WasmNdSeqOpsGen;
import org.babblelang.runtime.wasm.WasmRuntimeGen;
import org.babblelang.runtime.wasm.WasmTensorCoreGen;

/**
 * Emits WebAssembly 3.0 WasmGC code for {@link HirIntrinsic.NdSeqOp} ({@code BIP108}): N-D {@code
 * array} factories, strided {@code slice} views, element access, 2-D BLAS kernels, {@code
 * withDims}, and zero-copy {@code array}/{@code slice -> tensor} coercions.
 */
final class WasmNdSeqEmitter {
    private final WasmFuncEmitter fn;
    private final WasmTypeSystem ts;
    private final WasmRuntimeGen rt;
    private final WasmArrayOpsGen arrOps;
    private final WasmNdSeqOpsGen ndOps;
    private final WasmNdSeqBlasGen ndBlas;
    private final WasmNdSeqBridgeGen ndBridge;

    WasmNdSeqEmitter(WasmProgramLinker linker, WasmFuncEmitter fn) {
        this.fn = fn;
        this.ts = linker.types();
        this.rt = linker.runtime();
        this.arrOps = linker.arrays();
        this.ndOps = linker.ndSeqOps();
        this.ndBlas = linker.ndSeqBlas();
        this.ndBridge = linker.ndSeqBridge();
    }

    void emit(HirExpr.Intrinsic in, HirIntrinsic.NdSeqOp op) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        SeqCallPlan plan = op.plan();
        HirExpr recv = in.receiver();
        List<HirExpr> dims = op.dims(in.args());
        List<HirExpr> args = op.callArgs(in.args());
        PrimitiveKind ek = op.elemKind();
        PrimitiveKind outKind = in.meta().kind();
        int line = in.meta().line();

        switch (plan.kind()) {
            case FACTORY_DIMS -> {
                int dimsLoc = emitIntArrayLocal(dims.isEmpty() ? args : dims);
                emitAllocBackingFromDims(ek, op.creationTarget(), dimsLoc, line);
                c.localGet(dimsLoc)
                        .i32Const(0)
                        .refNull(ts.anyType)
                        .i32Const(line)
                        .call(ndOps.fnWrapArrayDims);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_DIMS_INIT -> {
                int dimsLoc = emitIntArrayLocal(args.subList(0, args.size() - 1));
                int initLoc = ctx.newLocal("$ndiVal", ts.anyRef());
                fn.emitBoxed(args.get(args.size() - 1));
                c.localSet(initLoc);
                emitAllocBackingFromDims(ek, op.creationTarget(), dimsLoc, line);
                c.localGet(dimsLoc)
                        .i32Const(1)
                        .localGet(initLoc)
                        .i32Const(line)
                        .call(ndOps.fnWrapArrayDims);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_STATIC_SHAPE -> {
                int dimsLoc = emitIntArrayLocal(dims);
                if (args.size() == 1) {
                    int initLoc = ctx.newLocal("$ndsVal", ts.anyRef());
                    fn.emitBoxed(args.get(0));
                    c.localSet(initLoc);
                    emitAllocBackingFromDims(ek, op.creationTarget(), dimsLoc, line);
                    c.localGet(dimsLoc)
                            .i32Const(1)
                            .localGet(initLoc)
                            .i32Const(line)
                            .call(ndOps.fnWrapArrayDims);
                } else {
                    emitAllocBackingFromDims(ek, op.creationTarget(), dimsLoc, line);
                    c.localGet(dimsLoc)
                            .i32Const(0)
                            .refNull(ts.anyType)
                            .i32Const(line)
                            .call(ndOps.fnWrapArrayDims);
                }
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_INIT_FN -> {
                int dimsLoc =
                        emitIntArrayLocal(
                                args.size() == 1 ? dims : args.subList(0, args.size() - 1));
                int fnLoc = ctx.newLocal("$ndfFn", ts.anyRef());
                fn.emitBoxed(args.get(args.size() - 1));
                c.localSet(fnLoc);
                emitAllocBackingFromDims(ek, op.creationTarget(), dimsLoc, line);
                c.localGet(dimsLoc).localGet(fnLoc).i32Const(line).call(ndOps.fnWrapArrayInitFn);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_SHAPED_OF -> {
                int dimsLoc = emitIntArrayLocal(dims);
                int elemsLoc = ctx.newLocal("$ndoEl", WasmValType.ref(ts.anyArrType));
                emitBoxedArray(args);
                c.localSet(elemsLoc);
                emitAllocBackingFromDims(ek, op.creationTarget(), dimsLoc, line);
                c.localGet(dimsLoc)
                        .localGet(elemsLoc)
                        .i32Const(line)
                        .call(ndOps.fnWrapArrayShapedOf);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case FACTORY_ROWS -> {
                int rowsLoc = ctx.newLocal("$ndrRows", WasmValType.ref(ts.anyArrType));
                emitBoxedArray(args);
                c.localSet(rowsLoc);
                emitAllocProtoBacking(ek, op.creationTarget());
                c.localGet(rowsLoc).i32Const(line).call(ndOps.fnAllocRows);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case META_RANK -> {
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnRank);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case META_SIZE -> {
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnSize);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case META_SHAPE -> {
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnShape);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case META_IS_CONTIGUOUS -> {
                fn.emitBoxed(recv);
                c.call(ndOps.fnIsContiguous);
                ctx.stackKind = PrimitiveKind.BOOL;
            }
            case META_DIM -> {
                fn.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    if (!args.isEmpty()) fn.emitVoid(args.get(0));
                    c.i32Const(plan.resolvedAxes()[0]);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                c.i32Const(line).call(ndOps.fnDim);
                ctx.stackKind = PrimitiveKind.INT;
            }
            case META_ITERATOR -> {
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnIter);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OP_AT -> {
                fn.emitBoxed(recv);
                emitIntArray(args);
                c.i32Const(line).call(ndOps.fnAt);
                if (outKind.isPrimitive()) {
                    c.i32Const(line).call(rt.unboxFuncFor(outKind));
                    ctx.stackKind = outKind;
                } else {
                    ctx.stackKind = PrimitiveKind.NONE;
                }
            }
            case OP_SET -> {
                fn.emitBoxed(recv);
                emitIntArray(args.subList(0, args.size() - 1));
                fn.emitBoxed(args.get(args.size() - 1));
                c.i32Const(line).call(ndOps.fnSet);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_AS_SLICE, VIEW_AS_SLICE_MUT -> {
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnAsSlice);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_LEGACY_SLICE_1D, VIEW_LEGACY_SLICE_1D_MUT -> {
                fn.emitBoxed(recv);
                fn.emitAs(args.get(0), PrimitiveKind.INT);
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ndOps.fnLegacySlice1D);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SLICE, VIEW_SLICE_MUT -> {
                fn.emitBoxed(recv);
                emitBoxedArray(args);
                c.i32Const(line).call(ndOps.fnSliceMulti);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SLICE_AXIS, VIEW_SLICE_AXIS_MUT -> {
                fn.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    fn.emitVoid(args.get(0));
                    c.i32Const(plan.resolvedAxes()[0]);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                fn.emitBoxed(args.get(1));
                c.i32Const(line).call(ndOps.fnSliceAxis);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SELECT, VIEW_SELECT_MUT -> {
                fn.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    fn.emitVoid(args.get(0));
                    c.i32Const(plan.resolvedAxes()[0]);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                fn.emitAs(args.get(1), PrimitiveKind.INT);
                c.i32Const(line).call(ndOps.fnSelect);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_TRANSPOSE, VIEW_TRANSPOSE_MUT -> {
                fn.emitBoxed(recv);
                int[] axes = plan.resolvedAxes();
                if (args.isEmpty() && (axes == null || axes[0] < 0)) {
                    c.i32Const(line).call(ndOps.fnTranspose2D);
                } else {
                    if (axes != null) {
                        for (HirExpr a : args) fn.emitVoid(a);
                        c.i32Const(axes[0]).i32Const(axes[1]);
                    } else {
                        fn.emitAs(args.get(0), PrimitiveKind.INT);
                        fn.emitAs(args.get(1), PrimitiveKind.INT);
                    }
                    c.i32Const(line).call(ndOps.fnTransposeAxes);
                }
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_PERMUTE, VIEW_PERMUTE_MUT -> {
                fn.emitBoxed(recv);
                if (plan.resolvedAxes() != null) {
                    for (HirExpr a : args) fn.emitVoid(a);
                    emitConstIntArray(plan.resolvedAxes());
                } else {
                    emitIntArray(args);
                }
                c.i32Const(line).call(ndOps.fnPermute);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_FLATTEN, VIEW_FLATTEN_MUT -> {
                fn.emitBoxed(recv);
                int[] axes = plan.resolvedAxes();
                if (axes != null) {
                    for (HirExpr a : args) fn.emitVoid(a);
                    c.i32Const(axes[0]).i32Const(axes[1]);
                } else {
                    if (!args.isEmpty()) fn.emitAs(args.get(0), PrimitiveKind.INT);
                    else c.i32Const(0);
                    if (args.size() >= 2) fn.emitAs(args.get(1), PrimitiveKind.INT);
                    else c.i32Const(-1);
                }
                c.i32Const(line).call(ndOps.fnFlattenView);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_RESHAPE, VIEW_RESHAPE_MUT -> {
                fn.emitBoxed(recv);
                emitIntArray(dims);
                c.i32Const(line).call(ndOps.fnReshapeView);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_SPLIT_AT, VIEW_SPLIT_AT_MUT -> {
                fn.emitBoxed(recv);
                if (args.size() == 2) {
                    if (plan.resolvedAxes() != null) {
                        fn.emitVoid(args.get(0));
                        c.i32Const(plan.resolvedAxes()[0]);
                    } else {
                        fn.emitAs(args.get(0), PrimitiveKind.INT);
                    }
                    fn.emitAs(args.get(1), PrimitiveKind.INT);
                } else {
                    c.i32Const(0);
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                c.i32Const(line).call(ndOps.fnSplitAt);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case VIEW_CHUNKS, VIEW_CHUNKS_MUT -> {
                fn.emitBoxed(recv);
                if (args.size() == 2) {
                    if (plan.resolvedAxes() != null) {
                        fn.emitVoid(args.get(0));
                        c.i32Const(plan.resolvedAxes()[0]);
                    } else {
                        fn.emitAs(args.get(0), PrimitiveKind.INT);
                    }
                    fn.emitAs(args.get(1), PrimitiveKind.INT);
                } else {
                    c.i32Const(0);
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                }
                c.i32Const(line).call(ndOps.fnChunks);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OP_FILL -> {
                fn.emitBoxed(recv);
                fn.emitBoxed(args.get(0));
                c.i32Const(line).call(ndOps.fnFill);
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OP_COPY_OF -> {
                fn.emitBoxed(recv);
                if (args.isEmpty()) {
                    c.i32Const(line).call(ndOps.fnCopyOf);
                } else {
                    fn.emitAs(args.get(0), PrimitiveKind.INT);
                    c.i32Const(line).call(ndOps.fnCopyOf1D);
                }
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OP_COPY_TO -> {
                if (args.size() == 1) {
                    fn.emitBoxed(recv);
                    fn.emitBoxed(args.get(0));
                    c.i32Const(line).call(ndOps.fnCopyTo);
                } else {
                    int slLoc = ctx.newLocal("$ndctSl", WasmValType.ref(ts.sliceType));
                    int srcOffLoc = ctx.newLocal("$ndctSOff", WasmValType.I32);
                    fn.emitBoxed(recv);
                    c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType).localTee(slLoc);
                    fn.emitBoxed(args.get(0));
                    fn.emitAs(args.get(1), PrimitiveKind.INT);
                    if (args.size() >= 3) {
                        fn.emitAs(args.get(2), PrimitiveKind.INT);
                    } else {
                        c.i32Const(0);
                    }
                    c.localTee(srcOffLoc);
                    if (args.size() >= 4) {
                        fn.emitAs(args.get(3), PrimitiveKind.INT);
                    } else {
                        c.localGet(slLoc)
                                .structGet(
                                        ts.sliceType,
                                        org.babblelang.runtime.wasm.WasmSliceOpsGen
                                                .SLICE_LENGTH_FIELD)
                                .localGet(srcOffLoc)
                                .op(WasmInstr.SimpleOp.I32_SUB);
                    }
                    c.i32Const(line).call(fn.linker().slices().fnSliceCopyTo);
                }
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OP_TO_ARRAY -> {
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnToArray);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_DOT -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType);
                fn.emitBoxed(args.get(0));
                c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType);
                c.i32Const(line).call(ndBlas.ensureDotSlice(dbl));
                ctx.stackKind = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
            }
            case BLAS_SCALE -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                fn.emitBoxed(recv);
                fn.emitAs(args.get(0), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                c.call(ndBlas.ensureScaleAny(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_AXPY -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                fn.emitBoxed(recv);
                fn.emitAs(args.get(0), dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT);
                fn.emitBoxed(args.get(1));
                c.i32Const(line).call(ndOps.fnAsSlice);
                c.i32Const(line).call(ndBlas.ensureAxpyAny(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_GEMV -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                PrimitiveKind sk = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType);
                fn.emitAs(args.get(0), sk);
                fn.emitBoxed(args.get(1));
                c.i32Const(line).call(ndOps.fnToNdSliceNorm);
                fn.emitBoxed(args.get(2));
                c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType);
                fn.emitAs(args.get(3), sk);
                c.i32Const(line).call(ndBlas.ensureGemv(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_GER -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                PrimitiveKind sk = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnToNdSliceNorm);
                fn.emitAs(args.get(0), sk);
                fn.emitBoxed(args.get(1));
                c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType);
                fn.emitBoxed(args.get(2));
                c.i32Const(line).call(ndOps.fnAsSlice).refCast(ts.sliceType);
                c.i32Const(line).call(ndBlas.ensureGer(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case BLAS_GEMM -> {
                boolean dbl = ek == PrimitiveKind.DOUBLE;
                PrimitiveKind sk = dbl ? PrimitiveKind.DOUBLE : PrimitiveKind.FLOAT;
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndOps.fnToNdSliceNorm);
                fn.emitAs(args.get(0), sk);
                fn.emitBoxed(args.get(1));
                c.i32Const(line).call(ndOps.fnToNdSliceNorm);
                fn.emitBoxed(args.get(2));
                c.i32Const(line).call(ndOps.fnToNdSliceNorm);
                fn.emitAs(args.get(3), sk);
                c.i32Const(line).call(ndBlas.ensureGemm(dbl));
                c.refNull(ts.anyType);
                ctx.stackKind = PrimitiveKind.NONE;
            }
            case OP_WITH_DIMS -> {
                int argLoc = ctx.newLocal("$ndwdArg", ts.anyRef());
                int fnLoc = ctx.newLocal("$ndwdFn", WasmValType.ref(ts.fnBaseType));
                fn.emitBoxed(recv);
                c.localSet(argLoc);
                fn.emitBoxed(args.get(0));
                c.refCast(ts.fnBaseType).localTee(fnLoc);
                c.localGet(argLoc)
                        .arrayNewFixed(ts.anyArrType, 1)
                        .refNull(ts.anyArrType)
                        .localGet(fnLoc)
                        .structGet(ts.fnBaseType, 0)
                        .callRef(ts.genericCallSigType);
                if (outKind.isPrimitive()) {
                    c.i32Const(line).call(rt.unboxFuncFor(outKind));
                    ctx.stackKind = outKind;
                } else {
                    ctx.stackKind = PrimitiveKind.NONE;
                }
            }
            case COERCE_TO_TENSOR -> {
                c.i32Const(
                        WasmTensorCoreGen.dtypeCode(
                                TensorTypeAlgebra.dtypeNameOf(plan.elemType())));
                fn.emitBoxed(recv);
                c.i32Const(line).call(ndBridge.fnCoerceToTensor);
                ctx.stackKind = PrimitiveKind.NONE;
            }
        }
    }

    private void emitAllocBackingFromDims(
            PrimitiveKind ek, LoweringTargets.ArrayCreationTarget target, int dimsLoc, int line) {
        WasmFuncEmitter.EmitCtx ctx = fn.ctx();
        WasmCodeBuilder c = ctx.code;
        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);
        int dataLoc = ctx.newLocal("$ndbData", WasmValType.ref(bt));
        c.localGet(dimsLoc)
                .i32Const(line)
                .call(ndOps.fnCheckedProduct32)
                .arrayNewDefault(bt)
                .localSet(dataLoc);
        arrOps.emitTypeDesc(fn, c, ek, toElemType(ek, target));
        c.i32Const(0).localGet(dataLoc).structNew(wt);
    }

    private void emitAllocProtoBacking(
            PrimitiveKind ek, LoweringTargets.ArrayCreationTarget target) {
        WasmCodeBuilder c = fn.ctx().code;
        int wt = arrOps.wrapperTypeFor(ek);
        int bt = arrOps.backingArrTypeFor(ek);
        arrOps.emitTypeDesc(fn, c, ek, toElemType(ek, target));
        c.i32Const(0).i32Const(0).arrayNewDefault(bt).structNew(wt);
    }

    private HirArrayElementType toElemType(
            PrimitiveKind ek, LoweringTargets.ArrayCreationTarget target) {
        if (target == null) {
            return HirArrayElementType.from(ek, null, false, 0, null);
        }
        boolean isIface =
                target.babbleTypeId() != null
                        && fn.linker().objects().ifaceByTypeId(target.babbleTypeId()) != null;
        return HirArrayElementType.from(
                ek, target.babbleTypeId(), isIface, target.nestedDims(), target.componentClass());
    }

    private int emitIntArrayLocal(List<HirExpr> exprs) {
        int loc = fn.ctx().newLocal("$ndDims", WasmValType.ref(ts.i32ArrType));
        emitIntArray(exprs);
        fn.ctx().code.localSet(loc);
        return loc;
    }

    private void emitIntArray(List<HirExpr> exprs) {
        WasmCodeBuilder c = fn.ctx().code;
        for (HirExpr e : exprs) {
            fn.emitAs(e, PrimitiveKind.INT);
        }
        c.arrayNewFixed(ts.i32ArrType, exprs.size());
    }

    private void emitConstIntArray(int[] vals) {
        WasmCodeBuilder c = fn.ctx().code;
        for (int v : vals) {
            c.i32Const(v);
        }
        c.arrayNewFixed(ts.i32ArrType, vals.length);
    }

    private void emitBoxedArray(List<HirExpr> exprs) {
        WasmCodeBuilder c = fn.ctx().code;
        for (HirExpr e : exprs) {
            fn.emitBoxed(e);
        }
        c.arrayNewFixed(ts.anyArrType, exprs.size());
    }
}
