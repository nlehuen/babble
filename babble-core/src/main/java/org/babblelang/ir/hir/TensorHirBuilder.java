package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;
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
        boolean explicitFromArrayDims =
                (plan.kind() == OpKind.FACTORY_FROM_ARRAY
                                || plan.kind() == OpKind.FACTORY_FROM_UNIQUE)
                        && args.size() > 1;
        List<HirExpr> dims;
        if (plan.kind() == OpKind.FACTORY_FROM_MMAP && args.size() > 3) {
            dims = List.copyOf(args.subList(3, args.size()));
            args = new ArrayList<>(args.subList(0, 3));
        } else if (explicitFromArrayDims) {
            dims = List.copyOf(args.subList(1, args.size()));
            args = new ArrayList<>(args.subList(0, 1));
        } else {
            dims = buildDimExprs(b, plan, op.span());
        }
        ExprMeta meta = b.metaOf(op);
        return new HirExpr.TensorOp(plan, target, dims, args, false, meta);
    }

    static HirExpr lowerTensorUnary(HirBuilder b, TypedExpr.UnaryOp un, TensorCallPlan plan) {
        HirExpr operand = b.lowerExpr(un.operand());
        return new HirExpr.TensorOp(plan, operand, List.of(), List.of(), false, b.metaOf(un));
    }

    static HirExpr lowerTensorBinary(HirBuilder b, TypedExpr.BinaryOp bin, TensorCallPlan plan) {
        HirExpr left = b.lowerExpr(bin.left());
        HirExpr right = b.lowerExpr(bin.right());
        return new HirExpr.TensorOp(plan, left, List.of(), List.of(right), false, b.metaOf(bin));
    }

    static HirExpr lowerDimParamRead(HirBuilder b, TypedExpr.VarRef vr, Type.TypeVar dimVar) {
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
                            FACTORY_FROM_ARRAY,
                            FACTORY_FROM_UNIQUE,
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
        int line = span != null ? span.line() : 0;
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        return switch (dim) {
            case DimExpr.Const c -> new HirExpr.Const((int) c.value(), intMeta);
            case DimExpr.Dyn ignored -> new HirExpr.Const(-1, intMeta);
            case DimExpr.Var v -> {
                HirExpr derived = deriveDimFromCallableParams(b, v.var(), span);
                if (derived != null) {
                    yield derived;
                }
                yield new HirExpr.NameRead(v.var().name(), false, false, intMeta);
            }
            case DimExpr.Add a ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.ADD,
                            lowerDimExpr(b, a.left(), span),
                            lowerDimExpr(b, a.right(), span),
                            a.left().format(),
                            a.right().format(),
                            intMeta);
            case DimExpr.Sub s ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.SUB,
                            lowerDimExpr(b, s.left(), span),
                            lowerDimExpr(b, s.right(), span),
                            s.left().format(),
                            s.right().format(),
                            intMeta);
            case DimExpr.Mul m ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.MUL,
                            lowerDimExpr(b, m.left(), span),
                            lowerDimExpr(b, m.right(), span),
                            m.left().format(),
                            m.right().format(),
                            intMeta);
            case DimExpr.Div d ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.FLOOR_DIV,
                            lowerDimExpr(b, d.left(), span),
                            lowerDimExpr(b, d.right(), span),
                            d.left().format(),
                            d.right().format(),
                            intMeta);
        };
    }

    static HirExpr lowerDimParamReadByName(HirBuilder b, TypedExpr.VarRef vr) {
        return deriveDimByName(b, vr.name(), vr.span(), 0);
    }

    /**
     * Derives a runtime {@code int} expression for {@code dimVar} directly from an enclosing
     * callable's tensor parameter (e.g., {@code x.dim(axis)}) when parameter-derivable ({@code
     * BIP033} §9.3).
     */
    private static HirExpr deriveDimFromCallableParams(
            HirBuilder b, Type.TypeVar dimVar, SourceSpan span) {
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
        int line = span != null ? span.line() : 0;
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        // Pass 1: linear axis inversion (direct Var, Const*Var, Var+Const, Var-Const)
        for (TypedParam p : callable.params()) {
            if (!(Type.withoutNull(p.type()) instanceof Type.Tensor tensor)) {
                continue;
            }
            TensorShape shape = tensor.shape();
            HirVar hv = shape.isFixedRank() ? b.hirVar(p.binding()) : null;
            if (hv == null) {
                continue;
            }
            for (int i = 0; i < shape.fixedRank(); i++) {
                TensorShape.AxisInversion inv =
                        TensorShape.invertAxis(((ShapeItem.Axis) shape.items().get(i)).dim());
                if (inv instanceof TensorShape.AxisInversion.Linear lin
                        && lin.varName().equals(dimName)) {
                    HirExpr expr = dimCall(hv, shape, i, line, intMeta);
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
        for (TypedParam p : callable.params()) {
            if (!(Type.withoutNull(p.type()) instanceof Type.Tensor tensor)) {
                continue;
            }
            TensorShape shape = tensor.shape();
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
                                    dimCall(hv, shape, i, line, intMeta),
                                    other,
                                    intMeta);
                        }
                    }
                }
            }
        }
        return null;
    }

    private static HirExpr dimCall(
            HirVar hv, TensorShape shape, int axis, int line, ExprMeta intMeta) {
        HirExpr read = new HirExpr.VarRead(hv, ExprMeta.of(line, PrimitiveKind.NONE, false, false));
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
                        false,
                        false);
        return new HirExpr.TensorOp(dimPlan, read, List.of(), List.of(), false, intMeta);
    }

    private static HirExpr binInt(
            HirExpr.BinaryOp op, HirExpr left, HirExpr right, ExprMeta intMeta) {
        return new HirExpr.Binary(op, left, right, "dim", "dim", intMeta);
    }
}
