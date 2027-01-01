package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.common.SourceSpan;

/**
 * Lowers {@link TypedExpr.TensorOp} and tensor unary/binary operators into structured {@link
 * HirExpr.TensorOp} nodes, reifying symbolic {@code dim} expressions into runtime {@code int}
 * expressions ({@code BIP033-I3}–{@code P5}).
 */
final class TensorHirBuilder {
    private TensorHirBuilder() {}

    static HirExpr lowerTensorOp(HirBuilder b, TypedExpr.TensorOp op) {
        TensorCallPlan plan = op.plan();
        HirExpr target = op.receiver() != null ? b.lowerExpr(op.receiver()) : null;
        List<HirExpr> args = new ArrayList<>(op.args().size());
        for (TypedExpr.CallArg arg : op.args()) {
            args.add(b.lowerExpr(arg.expr()));
        }
        if (plan.kind() == OpKind.FACTORY_EINSUM) {
            // The plan holds the constant subscripts, and a later pass may move these to locals.
            args.removeIf(a -> a.meta().stringType());
        }
        HirExpr slice = TensorSliceHirBuilder.lower(b, op, target, args);
        if (slice != null) {
            return slice;
        }
        List<HirExpr> dims;
        if (plan.kind() == OpKind.FACTORY_FROM_MMAP && args.size() > 3) {
            dims = List.copyOf(args.subList(3, args.size()));
            args = new ArrayList<>(args.subList(0, 3));
        } else {
            dims = buildDimExprs(b, plan, op.span());
        }
        ExprMeta meta = b.metaOf(op);
        return HirExpr.Intrinsic.tensorOp(plan, target, dims, args, false, meta);
    }

    static HirExpr lowerTensorUnary(HirBuilder b, TypedExpr.UnaryOp un, TensorCallPlan plan) {
        HirExpr operand = b.lowerExpr(un.operand());
        return HirExpr.Intrinsic.tensorOp(plan, operand, List.of(), List.of(), false, b.metaOf(un));
    }

    static HirExpr lowerTensorBinary(HirBuilder b, TypedExpr.BinaryOp bin, TensorCallPlan plan) {
        HirExpr left = b.lowerExpr(bin.left());
        HirExpr right = b.lowerExpr(bin.right());
        return HirExpr.Intrinsic.tensorOp(
                plan, left, List.of(), List.of(right), false, b.metaOf(bin));
    }

    static HirExpr lowerDimParamRead(HirBuilder b, TypedExpr.VarRef vr, TypeVar dimVar) {
        HirExpr derived = deriveDimFromCallableParams(b, dimVar, vr.span());
        if (derived != null) {
            return derived;
        }
        return new HirExpr.NameRead(vr.name(), false, false, b.metaOf(vr));
    }

    private static List<HirExpr> buildDimExprs(HirBuilder b, TensorCallPlan plan, SourceSpan span) {
        if (plan == null || plan.targetShape() == null) {
            return List.of();
        }
        OpKind kind = plan.kind();
        boolean needsDims =
                switch (kind) {
                    case FACTORY_ZEROS,
                            FACTORY_ONES,
                            FACTORY_EYE,
                            FACTORY_FULL,
                            FACTORY_OF,
                            FACTORY_RAND,
                            FACTORY_FROM_MMAP,
                            FACTORY_BUILDER,
                            VIEW_RESHAPE,
                            VIEW_BROADCAST ->
                            true;
                    default -> false;
                };
        if (!needsDims) {
            return List.of();
        }
        TensorShape shape = plan.targetShape();
        if (!shape.isFixedRank()) {
            return List.of();
        }
        List<HirExpr> dims = new ArrayList<>(shape.fixedRank());
        for (ShapeItem item : shape.items()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) item;
            dims.add(lowerDimExpr(b, ax.dim(), span));
        }
        return dims;
    }

    private static HirExpr lowerDimExpr(HirBuilder b, DimExpr dim, SourceSpan span) {
        return DependentDimLowering.lowerDimExpr(b, dim, span, null);
    }

    static HirExpr lowerDimParamReadByName(HirBuilder b, TypedExpr.VarRef vr) {
        int current = b.currentCallableId;
        List<Integer> inner = new ArrayList<>();
        try {
            while (true) {
                HirExpr dim = deriveDimByName(b, vr.name(), vr.span(), 0);
                if (dim != null) {
                    return inner.isEmpty() ? dim : capturedBy(b, inner, dim);
                }
                TypedCallable fn =
                        b.currentCallableId > 0 ? b.tree.callable(b.currentCallableId) : null;
                if (fn == null || fn.ownerTypeDeclId() >= 0) {
                    return null;
                }
                inner.add(b.currentCallableId);
                b.currentCallableId = fn.enclosingCallableId();
            }
        } finally {
            b.currentCallableId = current;
        }
    }

    /** {@code expr}, whose variables the closures {@code callableIds} then capture. */
    private static HirExpr capturedBy(HirBuilder b, List<Integer> callableIds, HirExpr expr) {
        if (expr instanceof HirExpr.VarRead r) {
            HirVar captured = r.var().asCapturedByValue();
            for (int cid : callableIds) {
                b.dimCaptures.computeIfAbsent(cid, _ -> new LinkedHashSet<>()).add(captured);
            }
            return new HirExpr.VarRead(captured, r.meta());
        }
        return expr.mapChildren(c -> capturedBy(b, callableIds, c));
    }

    /**
     * Derives a runtime {@code int} expression for {@code dimVar} directly from an enclosing
     * callable's tensor parameter (e.g., {@code x.dim(axis)}) when parameter-derivable ({@code
     * BIP033} §9.3).
     */
    static HirExpr deriveDimFromCallableParams(HirBuilder b, TypeVar dimVar, SourceSpan span) {
        return deriveDimByName(b, dimVar.name(), span, 0);
    }

    private static HirExpr deriveDimByName(
            HirBuilder b, String dimName, SourceSpan span, int depth) {
        if (depth > 3 || b.currentCallableId <= 0) {
            return null;
        }
        TypedCallable callable = b.tree.callable(b.currentCallableId);
        if (callable == null) {
            return null;
        }
        // A nullable parameter can hold null at run time: read a size from one only as a last
        // resort.
        List<TypedParam> params = new ArrayList<>(callable.params());
        params.sort(Comparator.comparing(p -> Type.containsNull(p.type())));
        int line = span != null ? span.line() : 0;
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        // Pass 1: linear axis inversion (direct Var, Const*Var, Var+Const, Var-Const)
        for (TypedParam p : params) {
            Type basePt = Type.withoutNull(p.type());
            TensorShape shape = rankedShapeOf(basePt);
            if (shape == null) {
                continue;
            }
            HirVar hv = shape.isFixedRank() ? b.hirVar(p.binding()) : null;
            if (hv == null) {
                continue;
            }
            for (int i = 0; i < shape.fixedRank(); i++) {
                TensorShape.AxisInversion inv =
                        TensorShape.invertAxis(((ShapeItem.Axis) shape.items().get(i)).dim());
                if (inv instanceof TensorShape.AxisInversion.Linear lin
                        && lin.varName().equals(dimName)) {
                    HirExpr expr = dimCall(hv, basePt, shape, i, line, intMeta);
                    if (lin.offset() != 0) {
                        expr =
                                binInt(
                                        HirExpr.BinaryOp.SUB,
                                        expr,
                                        new HirExpr.Const(lin.offset(), intMeta),
                                        intMeta);
                    }
                    if (lin.scale() != 1) {
                        expr =
                                binInt(
                                        HirExpr.BinaryOp.FLOOR_DIV,
                                        expr,
                                        new HirExpr.Const(lin.scale(), intMeta),
                                        intMeta);
                    }
                    return expr;
                }
            }
        }
        // Pass 2: binary products where the other factor is derivable
        for (TypedParam p : params) {
            Type basePt = Type.withoutNull(p.type());
            TensorShape shape = rankedShapeOf(basePt);
            if (shape == null) {
                continue;
            }
            HirVar hv = shape.isFixedRank() ? b.hirVar(p.binding()) : null;
            if (hv == null) {
                continue;
            }
            for (int i = 0; i < shape.fixedRank(); i++) {
                TensorShape.AxisInversion inv =
                        TensorShape.invertAxis(((ShapeItem.Axis) shape.items().get(i)).dim());
                if (inv instanceof TensorShape.AxisInversion.Product prod) {
                    String otherName =
                            prod.left().equals(dimName)
                                    ? prod.right()
                                    : prod.right().equals(dimName) ? prod.left() : null;
                    if (otherName != null) {
                        HirExpr other = deriveDimByName(b, otherName, span, depth + 1);
                        if (other != null) {
                            return binInt(
                                    HirExpr.BinaryOp.FLOOR_DIV,
                                    dimCall(hv, basePt, shape, i, line, intMeta),
                                    other,
                                    intMeta);
                        }
                    }
                }
            }
        }
        return null;
    }

    static TensorShape rankedShapeOf(Type basePt) {
        if (basePt instanceof Type.Tensor t) return t.shape();
        if (basePt instanceof Type.Array a) return a.shape();
        if (basePt instanceof Type.Slice s) return s.shape();
        return null;
    }

    static HirExpr dimCall(
            HirVar hv, Type basePt, TensorShape shape, int axis, int line, ExprMeta intMeta) {
        HirExpr read = new HirExpr.VarRead(hv, ExprMeta.of(line, PrimitiveKind.NONE, false, false));
        if (basePt instanceof Type.Array || basePt instanceof Type.Slice) {
            Type elem =
                    basePt instanceof Type.Array a ? a.element() : ((Type.Slice) basePt).element();
            PrimitiveKind ek = PrimitiveKind.of(elem);
            org.babblelang.analysis.model.SeqCallPlan sPlan =
                    new org.babblelang.analysis.model.SeqCallPlan(
                            org.babblelang.analysis.model.SeqCallPlan.OpKind.META_DIM,
                            elem,
                            shape,
                            new int[] {axis},
                            null,
                            false,
                            false,
                            false,
                            true);
            return HirExpr.Intrinsic.ndSeqOp(
                    sPlan,
                    ek,
                    NdSeqHirBuilder.buildHirElementType(elem, ek, null),
                    null,
                    read,
                    List.of(),
                    List.of(),
                    false,
                    intMeta);
        }
        TensorCallPlan dimPlan =
                new TensorCallPlan(
                        OpKind.META_DIM,
                        null,
                        null,
                        null,
                        shape,
                        new int[] {axis},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false);
        return HirExpr.Intrinsic.tensorOp(dimPlan, read, List.of(), List.of(), false, intMeta);
    }

    private static HirExpr binInt(
            HirExpr.BinaryOp op, HirExpr left, HirExpr right, ExprMeta intMeta) {
        return new HirExpr.Binary(op, left, right, "dim", "dim", intMeta);
    }
}
