package org.babblelang.opt.hir.ad;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.ir.hir.HirExpr;

/**
 * Target-neutral {@link HirExpr.Intrinsic#tensorOp} builders for {@link HirAdPass} ({@code
 * BIP107}).
 */
final class HirAdTensorOps {

    private HirAdTensorOps() {}

    static String dtypeNameOf(PrimitiveKind kind) {
        return kind.name().toLowerCase(Locale.ROOT);
    }

    static PrimitiveKind primKindOfDtype(String dtype) {
        return PrimitiveKind.valueOf(dtype.toUpperCase(Locale.ROOT));
    }

    private static TensorCallPlan axisPlan(OpKind kind, String dtype, int[] axes, boolean isView) {
        return new TensorCallPlan(
                kind, null, dtype, null, null, axes, null, null, false, isView, false, false,
                false);
    }

    static HirExpr tensorDim(HirExpr tensor, int axis, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.META_DIM, null, new int[] {axis}, false),
                HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.INT));
    }

    static HirExpr tensorDimDynamic(HirExpr tensor, HirExpr axisExpr, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.META_DIM, null, false),
                HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line),
                List.of(),
                List.of(HirAdContext.coerceToKind(axisExpr, PrimitiveKind.INT, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.INT));
    }

    static HirExpr tensorRank(HirExpr tensor, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.META_RANK, null, false),
                HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.INT));
    }

    static HirExpr tensorSize(HirExpr tensor, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.META_SIZE, null, false),
                HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.LONG));
    }

    static List<HirExpr> extractRuntimeDims(HirExpr tensor, TensorShape shape, int line) {
        if (shape == null || !shape.isFixedRank()) {
            return null;
        }
        int rank = shape.fixedRank();
        List<HirExpr> dims = new ArrayList<>(rank);
        for (int i = 0; i < rank; i++) {
            TensorShape.ShapeItem item = shape.items().get(i);
            if (item instanceof TensorShape.ShapeItem.Axis ax
                    && ax.dim() instanceof TensorShape.DimExpr.Const lit) {
                dims.add(HirAdContext.constInt((int) lit.value(), line));
            } else {
                dims.add(tensorDim(tensor, i, line));
            }
        }
        return dims;
    }

    static HirExpr tensorZerosLike(
            HirExpr tensor, PrimitiveKind elemKind, TensorShape shape, int line) {
        String dt = dtypeNameOf(elemKind);
        List<HirExpr> dims = extractRuntimeDims(tensor, shape, line);
        if (dims != null) {
            TensorCallPlan plan =
                    new TensorCallPlan(
                            OpKind.FACTORY_ZEROS,
                            null,
                            dt,
                            null,
                            shape,
                            null,
                            null,
                            null,
                            false,
                            false,
                            false,
                            false,
                            false);
            return HirExpr.Intrinsic.tensorOp(
                    plan,
                    null,
                    dims,
                    List.of(),
                    false,
                    HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
        }
        // NaN/Inf/-0.0-safe dynamic-rank zero: ((t == t) == (t != t)) is false everywhere -> +0.0!
        HirExpr eqSelf = tensorBinary("EQ", tensor, tensor, "bool", null, null, null, line);
        HirExpr neSelf = tensorBinary("NE", tensor, tensor, "bool", null, null, null, line);
        HirExpr allFalse = tensorBinary("EQ", eqSelf, neSelf, "bool", null, null, null, line);
        return tensorCast(allFalse, dt, line);
    }

    static HirExpr tensorOnesLike(
            HirExpr tensor, PrimitiveKind elemKind, TensorShape shape, int line) {
        String dt = dtypeNameOf(elemKind);
        List<HirExpr> dims = extractRuntimeDims(tensor, shape, line);
        if (dims != null) {
            TensorCallPlan plan =
                    new TensorCallPlan(
                            OpKind.FACTORY_ONES,
                            null,
                            dt,
                            null,
                            shape,
                            null,
                            null,
                            null,
                            false,
                            false,
                            false,
                            false,
                            false);
            return HirExpr.Intrinsic.tensorOp(
                    plan,
                    null,
                    dims,
                    List.of(),
                    false,
                    HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
        }
        HirExpr z = tensorZerosLike(tensor, elemKind, shape, line);
        return tensorBinaryScalar(
                "ADD", z, HirAdContext.constFloatScalar(1.0, elemKind, line), dt, false, line);
    }

    static HirExpr tensorZeros(String dtype, List<HirExpr> dims, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.FACTORY_ZEROS, dtype, false),
                null,
                dims,
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorFull(String dtype, HirExpr scalarVal, List<HirExpr> dims, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.FACTORY_FULL, dtype, false),
                null,
                dims,
                List.of(HirAdContext.coerceToKind(scalarVal, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorOf(String dtype, List<HirExpr> dims, List<HirExpr> elems, int line) {
        List<HirExpr> boxed = new ArrayList<>(elems.size());
        for (HirExpr e : elems) {
            boxed.add(HirAdContext.coerceToKind(e, PrimitiveKind.NONE, line));
        }
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.FACTORY_OF, dtype, false),
                null,
                dims,
                boxed,
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorCast(HirExpr tensor, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.OP_CAST, dtype, false),
                HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorUnary(String opDetail, HirExpr tensor, String dtype, int line) {
        TensorCallPlan plan =
                "SIGN".equals(opDetail)
                        ? TensorCallPlan.simple(OpKind.OP_SIGN, dtype, false)
                        : new TensorCallPlan(
                                OpKind.OP_UNARY,
                                opDetail,
                                dtype,
                                null,
                                null,
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false);
        return HirExpr.Intrinsic.tensorOp(
                plan,
                HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorBinary(
            String opDetail,
            HirExpr left,
            HirExpr right,
            String dtype,
            TensorShape targetShape,
            int[] leftBcast,
            int[] rightBcast,
            int line) {
        TensorCallPlan plan =
                new TensorCallPlan(
                        OpKind.OP_BINARY,
                        opDetail,
                        dtype,
                        null,
                        targetShape,
                        null,
                        leftBcast,
                        rightBcast,
                        false,
                        false,
                        false,
                        false,
                        false);
        return HirExpr.Intrinsic.tensorOp(
                plan,
                HirAdContext.coerceToKind(left, PrimitiveKind.NONE, line),
                List.of(),
                List.of(HirAdContext.coerceToKind(right, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorBinaryScalar(
            String opDetail,
            HirExpr tensor,
            HirExpr scalar,
            String dtype,
            boolean scalarOnLeft,
            int line) {
        TensorCallPlan plan =
                new TensorCallPlan(
                        OpKind.OP_BINARY,
                        opDetail,
                        dtype,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        scalarOnLeft,
                        !scalarOnLeft,
                        false);
        PrimitiveKind scalarKind =
                scalar.meta().kind().isNumeric()
                        ? scalar.meta().kind()
                        : ("bool".equals(dtype) ? PrimitiveKind.DOUBLE : primKindOfDtype(dtype));
        HirExpr unboxedScalar = HirAdContext.coerceToKind(scalar, scalarKind, line);
        HirExpr tensorExpr = HirAdContext.coerceToKind(tensor, PrimitiveKind.NONE, line);
        HirExpr target = scalarOnLeft ? unboxedScalar : tensorExpr;
        HirExpr arg = scalarOnLeft ? tensorExpr : unboxedScalar;
        return HirExpr.Intrinsic.tensorOp(
                plan,
                target,
                List.of(),
                List.of(arg),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorWhere(HirExpr cond, HirExpr a, HirExpr b, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.FACTORY_WHERE, dtype, false),
                null,
                List.of(),
                List.of(
                        HirAdContext.coerceToKind(cond, PrimitiveKind.NONE, line),
                        HirAdContext.coerceToKind(a, PrimitiveKind.NONE, line),
                        HirAdContext.coerceToKind(b, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorClamp(HirExpr t, HirExpr lo, HirExpr hi, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.OP_CLAMP, dtype, false),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.coerceToKind(lo, PrimitiveKind.DOUBLE, line),
                        HirAdContext.coerceToKind(hi, PrimitiveKind.DOUBLE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorReduce(
            String opDetail, HirExpr t, int[] axes, boolean keepDims, String dtype, int line) {
        TensorCallPlan plan =
                new TensorCallPlan(
                        OpKind.OP_REDUCE,
                        opDetail,
                        dtype,
                        null,
                        null,
                        axes,
                        null,
                        null,
                        keepDims,
                        false,
                        false,
                        false,
                        false);
        return HirExpr.Intrinsic.tensorOp(
                plan,
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorReshape(HirExpr t, List<HirExpr> dims, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.VIEW_RESHAPE, dtype, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                dims,
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorTranspose(HirExpr t, int ax0, int ax1, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_TRANSPOSE, dtype, new int[] {ax0, ax1}, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorPermute(HirExpr t, int[] perm, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_PERMUTE, dtype, perm, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorUnsqueeze(HirExpr t, int axis, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_UNSQUEEZE, dtype, new int[] {axis}, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorSqueeze(HirExpr t, int axis, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_SQUEEZE, dtype, new int[] {axis}, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorSlice(
            HirExpr t, int axis, HirExpr start, HirExpr end, HirExpr step, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_SLICE, dtype, new int[] {axis}, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.constInt(axis, line),
                        HirAdContext.coerceToKind(start, PrimitiveKind.INT, line),
                        HirAdContext.coerceToKind(end, PrimitiveKind.INT, line),
                        HirAdContext.coerceToKind(step, PrimitiveKind.INT, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorIndex(HirExpr t, int axis, HirExpr idx, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_INDEX, dtype, new int[] {axis}, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.constInt(axis, line),
                        HirAdContext.coerceToKind(idx, PrimitiveKind.INT, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorUnfold(
            HirExpr t, int axis, HirExpr size, HirExpr step, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.VIEW_UNFOLD, dtype, new int[] {axis}, true),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.constInt(axis, line),
                        HirAdContext.coerceToKind(size, PrimitiveKind.INT, line),
                        HirAdContext.coerceToKind(step, PrimitiveKind.INT, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    /**
     * The transpose of a view: zeros in the shape of {@code like} with {@code grad} added where the
     * view, made with {@code viewPlan} and {@code viewArgs}, takes its elements from.
     */
    static HirExpr tensorViewBackward(
            TensorCallPlan viewPlan, HirExpr like, List<HirExpr> viewArgs, HirExpr grad, int line) {
        List<HirExpr> args = new ArrayList<>(viewArgs.size() + 1);
        args.add(like);
        args.addAll(viewArgs);
        return HirExpr.Intrinsic.tensorOp(
                viewPlan(
                        OpKind.OP_VIEW_BACKWARD,
                        viewPlan.kind().name(),
                        viewPlan.dtypeName(),
                        viewPlan.resolvedAxes(),
                        false),
                HirAdContext.coerceToKind(grad, PrimitiveKind.NONE, line),
                List.of(),
                args,
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    /** The view whose transpose {@code plan} is, taken of {@code x}. */
    static HirExpr tensorViewOf(TensorCallPlan plan, HirExpr x, List<HirExpr> args, int line) {
        return HirExpr.Intrinsic.tensorOp(
                viewPlan(
                        OpKind.valueOf(plan.opDetail()),
                        null,
                        plan.dtypeName(),
                        plan.resolvedAxes(),
                        true),
                HirAdContext.coerceToKind(x, PrimitiveKind.NONE, line),
                List.of(),
                args.subList(1, args.size()),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    private static TensorCallPlan viewPlan(
            OpKind kind, String detail, String dtype, int[] axes, boolean isView) {
        return new TensorCallPlan(
                kind, detail, dtype, null, null, axes, null, null, false, isView, false, false,
                false);
    }

    /** The elements of {@code x} at {@code indices} along {@code axis}, all else being equal. */
    static HirExpr tensorTakeAlong(HirExpr x, int axis, HirExpr indices, String dtype, int line) {
        return along(OpKind.OP_TAKE_ALONG, x, axis, List.of(indices), dtype, line);
    }

    /** The transpose of {@link #tensorTakeAlong} on a tensor of the shape of {@code like}. */
    static HirExpr tensorPutAlong(
            HirExpr grad, int axis, HirExpr indices, HirExpr like, String dtype, int line) {
        return along(OpKind.OP_PUT_ALONG, grad, axis, List.of(indices, like), dtype, line);
    }

    private static HirExpr along(
            OpKind kind, HirExpr x, int axis, List<HirExpr> args, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(kind, dtype, new int[] {axis}, false),
                HirAdContext.coerceToKind(x, PrimitiveKind.NONE, line),
                List.of(),
                args,
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    /** Zeros like {@code x} if it is a tensor of floats at run time, else {@code x} itself. */
    static HirExpr zeroTangent(HirExpr x, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.OP_ZERO_TANGENT, null, true),
                null,
                List.of(),
                List.of(x),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    /** {@code x} with the shape of {@code like}, which has as many elements. */
    static HirExpr tensorReshapeLike(HirExpr x, HirExpr like, String dtype, int line) {
        return shapedLike(OpKind.OP_RESHAPE_LIKE, x, like, dtype, line);
    }

    /** {@code x} summed over the axes that broadcasting {@code like} to its shape adds. */
    static HirExpr tensorSumTo(HirExpr x, HirExpr like, String dtype, int line) {
        return shapedLike(OpKind.OP_SUM_TO, x, like, dtype, line);
    }

    private static HirExpr shapedLike(
            OpKind kind, HirExpr x, HirExpr like, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(kind, dtype, true),
                HirAdContext.coerceToKind(x, PrimitiveKind.NONE, line),
                List.of(),
                List.of(like),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE));
    }

    static HirExpr tensorSliceUpdate(
            HirExpr base, int axis, HirExpr start, HirExpr src, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.OP_SLICE_UPDATE, dtype, new int[] {axis}, false),
                HirAdContext.coerceToKind(base, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.constInt(axis, line),
                        HirAdContext.coerceToKind(start, PrimitiveKind.INT, line),
                        HirAdContext.coerceToKind(src, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorGather(HirExpr table, int axis, HirExpr indices, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.OP_GATHER, dtype, new int[] {axis}, false),
                HirAdContext.coerceToKind(table, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.constInt(axis, line),
                        HirAdContext.coerceToKind(indices, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorScatterAdd(
            HirExpr base, int axis, HirExpr indices, HirExpr src, String dtype, int line) {
        return HirExpr.Intrinsic.tensorOp(
                axisPlan(OpKind.OP_SCATTER_ADD, dtype, new int[] {axis}, false),
                HirAdContext.coerceToKind(base, PrimitiveKind.NONE, line),
                List.of(),
                List.of(
                        HirAdContext.constInt(axis, line),
                        HirAdContext.coerceToKind(indices, PrimitiveKind.NONE, line),
                        HirAdContext.coerceToKind(src, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorMatmul(HirExpr a, HirExpr b, String dtype, String accumDtype, int line) {
        TensorCallPlan plan =
                accumDtype != null
                        ? new TensorCallPlan(
                                OpKind.OP_MATMUL_ACCUM,
                                null,
                                dtype,
                                accumDtype,
                                null,
                                null,
                                null,
                                null,
                                false,
                                false,
                                false,
                                false,
                                false)
                        : TensorCallPlan.simple(OpKind.OP_MATMUL, dtype, false);
        return HirExpr.Intrinsic.tensorOp(
                plan,
                HirAdContext.coerceToKind(a, PrimitiveKind.NONE, line),
                List.of(),
                List.of(HirAdContext.coerceToKind(b, PrimitiveKind.NONE, line)),
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorEinsum(String spec, List<HirExpr> operands, String dtype, int line) {
        TensorCallPlan plan =
                new TensorCallPlan(
                        OpKind.FACTORY_EINSUM,
                        spec,
                        dtype,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false);
        List<HirExpr> args = new ArrayList<>(operands.size() + 1);
        args.add(new HirExpr.Const(spec, HirAdContext.meta(line, PrimitiveKind.NONE)));
        for (HirExpr op : operands) {
            args.add(HirAdContext.coerceToKind(op, PrimitiveKind.NONE, line));
        }
        return HirExpr.Intrinsic.tensorOp(
                plan,
                null,
                List.of(),
                args,
                false,
                HirAdContext.meta(line, PrimitiveKind.NONE).withUnique(true));
    }

    static HirExpr tensorItem(HirExpr t, PrimitiveKind elemKind, int line) {
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.OP_ITEM, dtypeNameOf(elemKind), false),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                List.of(),
                false,
                HirAdContext.meta(line, elemKind));
    }

    static HirExpr tensorGet(HirExpr t, List<HirExpr> coords, PrimitiveKind elemKind, int line) {
        List<HirExpr> intCoords = new ArrayList<>(coords.size());
        for (HirExpr c : coords) {
            intCoords.add(HirAdContext.coerceToKind(c, PrimitiveKind.INT, line));
        }
        return HirExpr.Intrinsic.tensorOp(
                TensorCallPlan.simple(OpKind.OP_GET, dtypeNameOf(elemKind), false),
                HirAdContext.coerceToKind(t, PrimitiveKind.NONE, line),
                List.of(),
                intCoords,
                false,
                HirAdContext.meta(line, elemKind));
    }
}
