package org.babblelang.engine.impl;

import java.util.List;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.SeqCallPlan;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.types.TensorTypeAlgebra;
import org.babblelang.ast.AstExpr;
import org.babblelang.runtime.jvm.Namespace;
import org.babblelang.runtime.jvm.NdArray;
import org.babblelang.runtime.jvm.NdSeqRuntime;
import org.babblelang.runtime.jvm.NdSlice;
import org.babblelang.runtime.jvm.Slice;
import org.babblelang.runtime.jvm.SliceBlas;
import org.babblelang.runtime.tensor.TensorRuntimeBridge;

/**
 * Parse-tree interpreter execution for multi-dimensional {@code array} and strided {@code slice}
 * operations and zero-copy {@code array}/{@code slice -> tensor} coercions ({@code BIP108}).
 */
final class InterpreterNdSeqOps {
    private InterpreterNdSeqOps() {}

    static byte halfKindFor(PrimitiveKind pk) {
        if (pk == PrimitiveKind.FLOAT16) return Slice.HALF_F16;
        if (pk == PrimitiveKind.BFLOAT16) return Slice.HALF_BF16;
        return Slice.HALF_NONE;
    }

    static Object coerceToTensor(Type.Tensor targetTensor, Object value) {
        if (targetTensor == null || value == null) {
            return value;
        }
        String dt = TensorTypeAlgebra.dtypeNameOf(targetTensor.element());
        return TensorRuntimeBridge.coerceSeqToTensor(dt, value);
    }

    static Object executeCall(Interpreter interp, AstExpr.Call ctx, SeqCallPlan plan) {
        Object recv = evalReceiver(interp, ctx, plan);
        if (recv == null && isSafeCall(ctx)) {
            return null;
        }
        Object[] args = evalArgs(interp, ctx, plan);
        LoweringTargets.ArrayCreationTarget act =
                interp.scopes().lowering().arrayCreationTarget(ctx);
        interp.setLast(ctx);
        return dispatch(interp.namespace(), plan, act, recv, args);
    }

    private static Object evalReceiver(Interpreter interp, AstExpr.Call ctx, SeqCallPlan plan) {
        if (plan.isFactory()) {
            return null;
        }
        return interp.eval(((AstExpr.Select) calleeSelector(ctx)).target());
    }

    private static boolean isSafeCall(AstExpr.Call ctx) {
        return calleeSelector(ctx) instanceof AstExpr.Select sel && sel.safe();
    }

    private static AstExpr calleeSelector(AstExpr.Call ctx) {
        return ctx.callee() instanceof AstExpr.TypeApply ta ? ta.target() : ctx.callee();
    }

    private static Object[] evalArgs(Interpreter interp, AstExpr.Call ctx, SeqCallPlan plan) {
        List<AstExpr.CallArg> callArgs = ctx.args();
        Object[] out = new Object[callArgs.size()];
        byte[] selKinds = plan.selectorKinds();
        for (int i = 0; i < callArgs.size(); i++) {
            AstExpr expr = callArgs.get(i).value();
            if ((selKinds != null && i < selKinds.length && selKinds[i] == SeqCallPlan.SEL_ALL)
                    || isWildcardUnderscore(interp.namespace(), expr)) {
                out[i] = null;
            } else {
                out[i] = interp.widen(expr, interp.eval(expr));
            }
        }
        return out;
    }

    static boolean isWildcardUnderscore(Namespace ns, AstExpr expr) {
        return expr instanceof AstExpr.Ident id
                && "_".equals(id.name())
                && (ns == null || !ns.isDeclared("_"));
    }

    private static Object dispatch(
            Namespace ns,
            SeqCallPlan plan,
            LoweringTargets.ArrayCreationTarget act,
            Object recv,
            Object[] args) {
        PrimitiveKind pk = PrimitiveKind.of(plan.elemType());
        byte hk = halfKindFor(pk);
        Class<?> compCls = act != null ? act.componentClass() : Object.class;
        String bId = act != null ? act.babbleTypeId() : null;
        String bDisp = act != null ? act.babbleDisplayName() : null;
        java.util.Set<String> bConf = act != null ? act.babbleConformIds() : null;
        int bDims = act != null ? act.nestedDims() : 0;

        return switch (plan.kind()) {
            case FACTORY_DIMS -> {
                int[] dims = toIntArray(args, args.length);
                yield NdSeqRuntime.allocStaticOrInit(
                        compCls, hk, bId, bDisp, bConf, bDims, dims, false, null);
            }
            case FACTORY_DIMS_INIT -> {
                int[] dims = toIntArray(args, args.length - 1);
                yield NdSeqRuntime.allocStaticOrInit(
                        compCls, hk, bId, bDisp, bConf, bDims, dims, true, args[args.length - 1]);
            }
            case FACTORY_STATIC_SHAPE -> {
                int[] dims = resolveShape(ns, plan.targetShape());
                yield NdSeqRuntime.allocStaticOrInit(
                        compCls,
                        hk,
                        bId,
                        bDisp,
                        bConf,
                        bDims,
                        dims,
                        args.length == 1,
                        args.length == 1 ? args[0] : null);
            }
            case FACTORY_INIT_FN -> {
                int[] dims =
                        args.length == 1
                                ? resolveShape(ns, plan.targetShape())
                                : toIntArray(args, args.length - 1);
                Object fn = args[args.length - 1];
                yield NdSeqRuntime.allocInitFn(compCls, hk, bId, bDisp, bConf, bDims, dims, fn);
            }
            case FACTORY_SHAPED_OF -> {
                int[] dims = resolveShape(ns, plan.targetShape());
                yield NdSeqRuntime.allocShapedOf(compCls, hk, bId, bDisp, bConf, bDims, dims, args);
            }
            case FACTORY_ROWS -> NdArray.ofRows(compCls, hk, bId, bDisp, bConf, bDims, args);
            case META_RANK -> NdSeqRuntime.rank(recv);
            case META_SIZE -> NdSeqRuntime.size(recv);
            case META_SHAPE -> NdSeqRuntime.shape(recv);
            case META_IS_CONTIGUOUS -> NdSeqRuntime.isContiguous(recv);
            case META_DIM -> {
                int ax =
                        plan.resolvedAxes() != null
                                ? plan.resolvedAxes()[0]
                                : ((Number) args[0]).intValue();
                yield NdSeqRuntime.dim(recv, ax);
            }
            case META_ITERATOR -> NdSeqRuntime.iterator(recv);
            case OP_AT -> NdSeqRuntime.at(recv, toIntArray(args, args.length));
            case OP_SET ->
                    NdSeqRuntime.set(
                            recv, toIntArray(args, args.length - 1), args[args.length - 1]);
            case VIEW_AS_SLICE, VIEW_AS_SLICE_MUT -> NdSeqRuntime.asSlice(recv);
            case VIEW_LEGACY_SLICE_1D, VIEW_LEGACY_SLICE_1D_MUT ->
                    NdSeqRuntime.legacySlice1D(
                            recv, ((Number) args[0]).intValue(), ((Number) args[1]).intValue());
            case VIEW_SLICE, VIEW_SLICE_MUT -> NdSeqRuntime.sliceMulti(recv, args);
            case VIEW_SLICE_AXIS, VIEW_SLICE_AXIS_MUT -> {
                int ax =
                        plan.resolvedAxes() != null
                                ? plan.resolvedAxes()[0]
                                : ((Number) args[0]).intValue();
                yield NdSeqRuntime.sliceAxis(recv, ax, args[1]);
            }
            case VIEW_SELECT, VIEW_SELECT_MUT -> {
                int ax =
                        plan.resolvedAxes() != null
                                ? plan.resolvedAxes()[0]
                                : ((Number) args[0]).intValue();
                yield NdSeqRuntime.select(recv, ax, ((Number) args[1]).intValue());
            }
            case VIEW_TRANSPOSE, VIEW_TRANSPOSE_MUT -> {
                int[] axes = plan.resolvedAxes();
                if (args.length == 0 && (axes == null || axes[0] < 0)) {
                    yield NdSeqRuntime.transpose(recv);
                }
                int a0 = axes != null ? axes[0] : ((Number) args[0]).intValue();
                int a1 = axes != null ? axes[1] : ((Number) args[1]).intValue();
                yield NdSeqRuntime.transpose(recv, a0, a1);
            }
            case VIEW_PERMUTE, VIEW_PERMUTE_MUT ->
                    NdSeqRuntime.permute(
                            recv,
                            plan.resolvedAxes() != null
                                    ? plan.resolvedAxes()
                                    : toIntArray(args, args.length));
            case VIEW_FLATTEN, VIEW_FLATTEN_MUT -> {
                int[] axes = plan.resolvedAxes();
                int s =
                        axes != null
                                ? axes[0]
                                : (args.length >= 1 ? ((Number) args[0]).intValue() : 0);
                int e =
                        axes != null
                                ? axes[1]
                                : (args.length >= 2 ? ((Number) args[1]).intValue() : -1);
                yield NdSeqRuntime.flattenView(recv, s, e);
            }
            case VIEW_RESHAPE, VIEW_RESHAPE_MUT ->
                    NdSeqRuntime.reshapeView(recv, resolveShape(ns, plan.targetShape()));
            case VIEW_SPLIT_AT, VIEW_SPLIT_AT_MUT -> {
                int ax =
                        args.length == 2
                                ? (plan.resolvedAxes() != null
                                        ? plan.resolvedAxes()[0]
                                        : ((Number) args[0]).intValue())
                                : 0;
                int mid = ((Number) args[args.length - 1]).intValue();
                yield NdSeqRuntime.splitAt(recv, ax, mid);
            }
            case VIEW_CHUNKS, VIEW_CHUNKS_MUT -> {
                int ax =
                        args.length == 2
                                ? (plan.resolvedAxes() != null
                                        ? plan.resolvedAxes()[0]
                                        : ((Number) args[0]).intValue())
                                : 0;
                int cs = ((Number) args[args.length - 1]).intValue();
                yield NdSeqRuntime.chunks(recv, ax, cs);
            }
            case OP_FILL -> {
                NdSeqRuntime.fill(recv, args[0]);
                yield null;
            }
            case OP_COPY_OF ->
                    args.length == 0
                            ? NdSeqRuntime.copyOf(recv)
                            : NdSeqRuntime.copyOf1D(recv, ((Number) args[0]).intValue());
            case OP_COPY_TO -> {
                if (args.length == 1) {
                    NdSeqRuntime.copyTo(recv, args[0]);
                } else {
                    int dstOff = ((Number) args[1]).intValue();
                    int srcOff = args.length >= 3 ? ((Number) args[2]).intValue() : 0;
                    int len =
                            args.length >= 4
                                    ? ((Number) args[3]).intValue()
                                    : NdSeqRuntime.size(recv) - srcOff;
                    NdSeqRuntime.copyTo1D(recv, args[0], dstOff, srcOff, len);
                }
                yield null;
            }
            case OP_TO_ARRAY -> NdSeqRuntime.toArray(recv);
            case BLAS_DOT -> {
                if (pk == PrimitiveKind.DOUBLE) {
                    yield Double.valueOf(NdSeqRuntime.dotDouble(recv, args[0]));
                }
                yield Float.valueOf(NdSeqRuntime.dotFloat(recv, args[0]));
            }
            case BLAS_SCALE -> {
                if (pk == PrimitiveKind.DOUBLE) {
                    NdSeqRuntime.scaleDouble(recv, ((Number) args[0]).doubleValue());
                } else {
                    NdSeqRuntime.scaleFloat(recv, ((Number) args[0]).floatValue());
                }
                yield null;
            }
            case BLAS_AXPY -> {
                if (pk == PrimitiveKind.DOUBLE) {
                    NdSeqRuntime.axpyDouble(recv, ((Number) args[0]).doubleValue(), args[1]);
                } else {
                    NdSeqRuntime.axpyFloat(recv, ((Number) args[0]).floatValue(), args[1]);
                }
                yield null;
            }
            case BLAS_GEMV -> {
                Slice dst = NdSeqRuntime.toSlice1D(recv);
                NdSlice a = NdSeqRuntime.toNdSlice(args[1]);
                Slice x = NdSeqRuntime.toSlice1D(args[2]);
                if (pk == PrimitiveKind.DOUBLE) {
                    SliceBlas.gemvDouble(
                            dst,
                            ((Number) args[0]).doubleValue(),
                            a,
                            x,
                            ((Number) args[3]).doubleValue());
                } else {
                    SliceBlas.gemvFloat(
                            dst,
                            ((Number) args[0]).floatValue(),
                            a,
                            x,
                            ((Number) args[3]).floatValue());
                }
                yield null;
            }
            case BLAS_GER -> {
                NdSlice dst = NdSeqRuntime.toNdSlice(recv);
                Slice x = NdSeqRuntime.toSlice1D(args[1]);
                Slice y = NdSeqRuntime.toSlice1D(args[2]);
                if (pk == PrimitiveKind.DOUBLE) {
                    SliceBlas.gerDouble(dst, ((Number) args[0]).doubleValue(), x, y);
                } else {
                    SliceBlas.gerFloat(dst, ((Number) args[0]).floatValue(), x, y);
                }
                yield null;
            }
            case BLAS_GEMM -> {
                NdSlice dst = NdSeqRuntime.toNdSlice(recv);
                NdSlice a = NdSeqRuntime.toNdSlice(args[1]);
                NdSlice b = NdSeqRuntime.toNdSlice(args[2]);
                if (pk == PrimitiveKind.DOUBLE) {
                    SliceBlas.gemmDouble(
                            dst,
                            ((Number) args[0]).doubleValue(),
                            a,
                            b,
                            ((Number) args[3]).doubleValue());
                } else {
                    SliceBlas.gemmFloat(
                            dst,
                            ((Number) args[0]).floatValue(),
                            a,
                            b,
                            ((Number) args[3]).floatValue());
                }
                yield null;
            }
            case OP_WITH_DIMS -> NdSeqRuntime.withDims(recv, args[0]);
            case COERCE_TO_TENSOR ->
                    TensorRuntimeBridge.coerceSeqToTensor(
                            TensorTypeAlgebra.dtypeNameOf(plan.elemType()), recv);
        };
    }

    private static int[] toIntArray(Object[] args, int count) {
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            out[i] = ((Number) args[i]).intValue();
        }
        return out;
    }

    private static int[] resolveShape(Namespace ns, TensorShape shape) {
        if (shape == null || !shape.isFixedRank()) {
            return new int[0];
        }
        int[] out = new int[shape.fixedRank()];
        for (int i = 0; i < out.length; i++) {
            out[i] =
                    InterpreterTensorOps.evalDimWithThis(
                            ns, ((ShapeItem.Axis) shape.items().get(i)).dim(), null);
        }
        return out;
    }
}
