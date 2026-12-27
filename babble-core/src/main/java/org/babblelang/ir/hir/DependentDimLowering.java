package org.babblelang.ir.hir;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.DimRoot;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Lowers path-dependent {@link DimExpr} expressions, unproven constructor {@code where} checks, and
 * refined {@code is}/{@code as} dim-field tests into portable HIR nodes that run identically on JVM
 * ({@code -O0/-O1/-O2}) and WebAssembly 3.0 ({@code BIP079-I3}).
 */
final class DependentDimLowering {
    private static final LoweringTargets.JavaConstructorTarget BABBLE_EXN_STRING_CTOR =
            resolveBabbleExceptionCtor();

    private DependentDimLowering() {}

    private static LoweringTargets.JavaConstructorTarget resolveBabbleExceptionCtor() {
        try {
            Constructor<BabbleException> c = BabbleException.class.getConstructor(String.class);
            return new LoweringTargets.JavaConstructorTarget(c, false);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Lowers any {@link DimExpr} into a primitive {@code int} HIR expression. When {@code
     * thisOverride} is non-null, {@link DimRoot.This} reads from that temporary local (used for
     * post-construction {@code where} checks on a freshly constructed instance).
     */
    static HirExpr lowerDimExpr(HirBuilder b, DimExpr dim, SourceSpan span, HirVar thisOverride) {
        int line = span != null ? span.line() : 0;
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        return switch (dim) {
            case DimExpr.Const c -> new HirExpr.Const((int) c.value(), intMeta);
            case DimExpr.Dyn ignored -> new HirExpr.Const(-1, intMeta);
            case DimExpr.Var v -> {
                HirExpr derived = TensorHirBuilder.deriveDimFromCallableParams(b, v.var(), span);
                if (derived != null) {
                    yield derived;
                }
                HirVar hv = b.lookupActiveVar(v.var().name());
                if (hv != null) {
                    yield new HirExpr.VarRead(hv, intMeta);
                }
                yield new HirExpr.NameRead(v.var().name(), false, false, intMeta);
            }
            case DimExpr.Path p -> lowerDimPath(b, p, span, thisOverride);
            case DimExpr.Add a ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.ADD,
                            lowerDimExpr(b, a.left(), span, thisOverride),
                            lowerDimExpr(b, a.right(), span, thisOverride),
                            a.left().format(),
                            a.right().format(),
                            intMeta);
            case DimExpr.Sub s ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.SUB,
                            lowerDimExpr(b, s.left(), span, thisOverride),
                            lowerDimExpr(b, s.right(), span, thisOverride),
                            s.left().format(),
                            s.right().format(),
                            intMeta);
            case DimExpr.Mul m ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.MUL,
                            lowerDimExpr(b, m.left(), span, thisOverride),
                            lowerDimExpr(b, m.right(), span, thisOverride),
                            m.left().format(),
                            m.right().format(),
                            intMeta);
            case DimExpr.Div d ->
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.FLOOR_DIV,
                            lowerDimExpr(b, d.left(), span, thisOverride),
                            lowerDimExpr(b, d.right(), span, thisOverride),
                            d.left().format(),
                            d.right().format(),
                            intMeta);
        };
    }

    private static HirExpr lowerDimPath(
            HirBuilder b, DimExpr.Path p, SourceSpan span, HirVar thisOverride) {
        int line = span != null ? span.line() : 0;
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE, false, false);
        boolean bare = p.fields().isEmpty();
        ExprMeta rootMeta = bare ? intMeta : objMeta;

        HirExpr cur =
                switch (p.root()) {
                    case DimRoot.This ignored ->
                            thisOverride != null
                                    ? new HirExpr.VarRead(thisOverride, objMeta)
                                    : new HirExpr.ThisRef(
                                            null, b.currentEnclosingClassId(), objMeta);
                    case DimRoot.Param pr -> lowerParamRoot(b, pr, rootMeta);
                    case DimRoot.Local l -> lowerLocalRoot(b, l.name(), rootMeta);
                    case DimRoot.ModuleDef md -> {
                        HirVar hv = b.lookupActiveVar(md.name());
                        if (hv != null) {
                            yield new HirExpr.VarRead(hv, rootMeta);
                        }
                        HirExpr.NameRead nr =
                                new HirExpr.NameRead(md.name(), true, false, rootMeta);
                        b.fileScopeNameReads.add(nr);
                        yield nr;
                    }
                };
        for (int i = 0; i < p.fields().size(); i++) {
            boolean last = i == p.fields().size() - 1;
            cur =
                    HirExpr.FieldGet.dynamicSelect(
                            cur,
                            p.format(),
                            p.fields().get(i),
                            false,
                            -1,
                            null,
                            last ? intMeta : objMeta);
        }
        return cur;
    }

    private static HirExpr lowerParamRoot(HirBuilder b, DimRoot.Param pr, ExprMeta rootMeta) {
        if (b.currentCallableId > 0) {
            TypedCallable fn = b.tree.callable(b.currentCallableId);
            if (fn != null && pr.index() >= 0 && pr.index() < fn.params().size()) {
                HirVar hv = b.hirVar(fn.params().get(pr.index()).binding());
                if (hv != null) {
                    return new HirExpr.VarRead(hv, rootMeta);
                }
            }
        }
        return lowerLocalRoot(b, pr.name(), rootMeta);
    }

    private static HirExpr lowerLocalRoot(HirBuilder b, String name, ExprMeta rootMeta) {
        HirVar hv = b.lookupActiveVar(name);
        if (hv != null) {
            return new HirExpr.VarRead(hv, rootMeta);
        }
        HirExpr.NameRead nr = new HirExpr.NameRead(name, true, false, rootMeta);
        b.fileScopeNameReads.add(nr);
        return nr;
    }

    /**
     * Wraps a constructor call with runtime {@code where} dimension checks when {@code
     * nb.runtimeWhereChecks()} is non-empty ({@code BIP079-D6}).
     */
    static HirExpr wrapWithWhereChecks(HirBuilder b, HirExpr ctorExpr, TypedExpr.NewBabble nb) {
        List<DimConstraint> checks = nb.runtimeWhereChecks();
        if (checks.isEmpty()) {
            return ctorExpr;
        }
        int line = nb.span().line();
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL, true, false);
        HirVar instVar = b.freshTempVar("$whereInst", PrimitiveKind.NONE);
        LoweringTargets.DefTarget lex =
                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);

        List<HirExpr> stmts = new ArrayList<>(checks.size() + 2);
        stmts.add(new HirExpr.Def(instVar.name(), lex, instVar, ctorExpr, objMeta));
        for (DimConstraint dc : checks) {
            HirExpr lhs = lowerDimExpr(b, dc.left(), nb.span(), instVar);
            HirExpr rhs = lowerDimExpr(b, dc.right(), nb.span(), instVar);
            HirExpr neq =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.NEQ,
                            lhs,
                            rhs,
                            dc.left().format(),
                            dc.right().format(),
                            boolMeta);
            HirExpr fail =
                    throwBabbleException("Dimension constraint failed: " + dc.format(), line);
            stmts.add(new HirExpr.If(neq, fail, new HirExpr.Const(null, objMeta), objMeta));
        }
        stmts.add(new HirExpr.VarRead(instVar, ctorExpr.meta()));
        return new HirExpr.Block(
                stmts, false, new String[0], List.of(instVar), -1, ctorExpr.meta());
    }

    /**
     * Lowers {@code x is Rec of (D = 4096)} or {@code x is tensor of (float, cfg.D)} into a base
     * {@code is} check conjoined with runtime dim equality checks, or returns {@code null} if
     * {@code tt} needs no extra dynamic dim checks.
     */
    static HirExpr lowerRefinedIs(HirBuilder b, TypedExpr.TypeTest tt) {
        Type target = tt.targetType();
        if (target == null) {
            return null;
        }
        boolean nullable = Type.containsNull(target);
        Type base = Type.withoutNull(target);
        if (base instanceof Type.Tensor tensor && hasDynamicAxisDims(tensor)) {
            return lowerTensorPathIs(b, tt, tensor, nullable);
        }
        if (!(base instanceof InstanceType inst) || inst.dimRefinements().isEmpty()) {
            return null;
        }
        int line = tt.span().line();
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL, true, false);

        HirVar tmp = b.freshTempVar("$isRef", PrimitiveKind.NONE);
        LoweringTargets.DefTarget lex =
                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
        HirExpr defStmt = new HirExpr.Def(tmp.name(), lex, tmp, b.lowerExpr(tt.expr()), objMeta);
        HirExpr cond =
                new HirExpr.Is(
                        new HirExpr.VarRead(tmp, objMeta),
                        tt.isBuiltin(),
                        b.lowering.isTarget(tt.nodeId()),
                        b.lowering.isIntersectionTargets(tt.nodeId()),
                        b.lowering.checkedType(tt.nodeId()),
                        boolMeta);
        HirExpr refChecks = null;
        for (Map.Entry<String, DimExpr> e : inst.dimRefinements().entrySet()) {
            if (e.getValue() instanceof DimExpr.Dyn) {
                continue;
            }
            HirExpr actualField =
                    HirExpr.FieldGet.dynamicSelect(
                            new HirExpr.VarRead(tmp, objMeta),
                            tmp.name(),
                            e.getKey(),
                            false,
                            -1,
                            null,
                            intMeta);
            HirExpr expectedDim = lowerDimExpr(b, e.getValue(), tt.span(), null);
            HirExpr eq =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.EQ,
                            actualField,
                            expectedDim,
                            e.getKey(),
                            e.getValue().format(),
                            boolMeta);
            refChecks =
                    refChecks == null
                            ? eq
                            : new HirExpr.Logic(
                                    HirExpr.LogicOp.AND, refChecks, eq, false, boolMeta);
        }
        if (refChecks != null) {
            if (nullable) {
                HirExpr isNull =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.EQ,
                                new HirExpr.VarRead(tmp, objMeta),
                                new HirExpr.Const(null, objMeta),
                                tmp.name(),
                                "null",
                                boolMeta);
                refChecks =
                        new HirExpr.Logic(HirExpr.LogicOp.OR, isNull, refChecks, false, boolMeta);
            }
            cond = new HirExpr.Logic(HirExpr.LogicOp.AND, cond, refChecks, false, boolMeta);
        }
        return new HirExpr.Block(
                List.of(defStmt, cond), false, new String[0], List.of(tmp), -1, b.metaOf(tt));
    }

    /**
     * Lowers {@code x as Rec of (D = 4096)} or {@code x as tensor of (float, cfg.D)} into a base
     * {@code as} cast followed by runtime dim equality checks, or returns {@code null} if {@code
     * tc} needs no extra dynamic dim checks.
     */
    static HirExpr lowerRefinedAs(HirBuilder b, TypedExpr.TypeCast tc) {
        Type target = tc.targetType();
        if (target == null) {
            return null;
        }
        boolean nullable = Type.containsNull(target);
        Type base = Type.withoutNull(target);
        if (base instanceof Type.Tensor tensor && hasDynamicAxisDims(tensor)) {
            return lowerTensorPathAs(b, tc, tensor, nullable);
        }
        if (!(base instanceof InstanceType inst) || inst.dimRefinements().isEmpty()) {
            return null;
        }
        int line = tc.span().line();
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL, true, false);
        ExprMeta castMeta = b.metaOf(tc);

        HirExpr baseAs =
                new HirExpr.As(
                        b.lowerExpr(tc.expr()),
                        b.lowering.asTarget(tc.nodeId()),
                        b.lowering.asSamTarget(tc.nodeId()),
                        b.lowering.checkedType(tc.nodeId()),
                        castMeta);
        HirVar tmp = b.freshTempVar("$asRef", PrimitiveKind.NONE);

        List<HirExpr> checks = new ArrayList<>(inst.dimRefinements().size());
        for (Map.Entry<String, DimExpr> e : inst.dimRefinements().entrySet()) {
            if (e.getValue() instanceof DimExpr.Dyn) {
                continue;
            }
            HirExpr actualField =
                    HirExpr.FieldGet.dynamicSelect(
                            new HirExpr.VarRead(tmp, objMeta),
                            tmp.name(),
                            e.getKey(),
                            false,
                            -1,
                            null,
                            intMeta);
            HirExpr expectedDim = lowerDimExpr(b, e.getValue(), tc.span(), null);
            HirExpr neq =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.NEQ,
                            actualField,
                            expectedDim,
                            e.getKey(),
                            e.getValue().format(),
                            boolMeta);
            HirExpr fail =
                    throwBabbleException(
                            "Type error: expected "
                                    + inst
                                    + " ("
                                    + e.getKey()
                                    + " == "
                                    + e.getValue().format()
                                    + ")",
                            line);
            checks.add(new HirExpr.If(neq, fail, new HirExpr.Const(null, objMeta), objMeta));
        }
        return wrapAsChecks(tmp, baseAs, checks, nullable, line, castMeta);
    }

    private static boolean hasDynamicAxisDims(Type.Tensor tensor) {
        if (!tensor.shape().isFixedRank()) {
            return false;
        }
        for (var it : tensor.shape().items()) {
            if (it instanceof org.babblelang.analysis.model.TensorShape.ShapeItem.Axis ax
                    && !(ax.dim() instanceof DimExpr.Dyn)
                    && org.babblelang.analysis.types.DimAlgebra.tryConstEval(ax.dim()).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static HirExpr tensorDimRead(HirVar tmp, Type.Tensor tensor, int axis, int line) {
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta intMeta = ExprMeta.of(line, PrimitiveKind.INT, true, false);
        var plan =
                new org.babblelang.analysis.model.TensorCallPlan(
                        org.babblelang.analysis.model.TensorCallPlan.OpKind.META_DIM,
                        null,
                        null,
                        null,
                        tensor.shape(),
                        new int[] {axis},
                        null,
                        null,
                        false,
                        false,
                        false,
                        false,
                        false,
                        false);
        return HirExpr.Intrinsic.tensorOp(
                plan, new HirExpr.VarRead(tmp, objMeta), List.of(), List.of(), false, intMeta);
    }

    private static HirExpr lowerTensorPathIs(
            HirBuilder b, TypedExpr.TypeTest tt, Type.Tensor tensor, boolean nullable) {
        int line = tt.span().line();
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL, true, false);
        HirVar tmp = b.freshTempVar("$isTen", PrimitiveKind.NONE);
        LoweringTargets.DefTarget lex =
                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
        HirExpr defStmt = new HirExpr.Def(tmp.name(), lex, tmp, b.lowerExpr(tt.expr()), objMeta);
        HirExpr cond =
                new HirExpr.Is(
                        new HirExpr.VarRead(tmp, objMeta),
                        tt.isBuiltin(),
                        b.lowering.isTarget(tt.nodeId()),
                        b.lowering.isIntersectionTargets(tt.nodeId()),
                        b.lowering.checkedType(tt.nodeId()),
                        boolMeta);
        HirExpr dimChecks = null;
        for (int i = 0; i < tensor.shape().fixedRank(); i++) {
            var ax =
                    (org.babblelang.analysis.model.TensorShape.ShapeItem.Axis)
                            tensor.shape().items().get(i);
            if (ax.dim() instanceof DimExpr.Dyn
                    || org.babblelang.analysis.types.DimAlgebra.tryConstEval(ax.dim())
                            .isPresent()) {
                continue;
            }
            HirExpr eq =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.EQ,
                            tensorDimRead(tmp, tensor, i, line),
                            lowerDimExpr(b, ax.dim(), tt.span(), null),
                            "dim(" + i + ")",
                            ax.dim().format(),
                            boolMeta);
            dimChecks =
                    dimChecks == null
                            ? eq
                            : new HirExpr.Logic(
                                    HirExpr.LogicOp.AND, dimChecks, eq, false, boolMeta);
        }
        if (dimChecks != null) {
            if (nullable) {
                HirExpr isNull =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.EQ,
                                new HirExpr.VarRead(tmp, objMeta),
                                new HirExpr.Const(null, objMeta),
                                tmp.name(),
                                "null",
                                boolMeta);
                dimChecks =
                        new HirExpr.Logic(HirExpr.LogicOp.OR, isNull, dimChecks, false, boolMeta);
            }
            cond = new HirExpr.Logic(HirExpr.LogicOp.AND, cond, dimChecks, false, boolMeta);
        }
        return new HirExpr.Block(
                List.of(defStmt, cond), false, new String[0], List.of(tmp), -1, b.metaOf(tt));
    }

    private static HirExpr lowerTensorPathAs(
            HirBuilder b, TypedExpr.TypeCast tc, Type.Tensor tensor, boolean nullable) {
        int line = tc.span().line();
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL, true, false);
        ExprMeta castMeta = b.metaOf(tc);
        HirExpr baseAs =
                new HirExpr.As(
                        b.lowerExpr(tc.expr()),
                        b.lowering.asTarget(tc.nodeId()),
                        b.lowering.asSamTarget(tc.nodeId()),
                        b.lowering.checkedType(tc.nodeId()),
                        castMeta);
        HirVar tmp = b.freshTempVar("$asTen", PrimitiveKind.NONE);
        List<HirExpr> checks = new ArrayList<>();
        for (int i = 0; i < tensor.shape().fixedRank(); i++) {
            var ax =
                    (org.babblelang.analysis.model.TensorShape.ShapeItem.Axis)
                            tensor.shape().items().get(i);
            if (ax.dim() instanceof DimExpr.Dyn
                    || org.babblelang.analysis.types.DimAlgebra.tryConstEval(ax.dim())
                            .isPresent()) {
                continue;
            }
            HirExpr neq =
                    new HirExpr.Binary(
                            HirExpr.BinaryOp.NEQ,
                            tensorDimRead(tmp, tensor, i, line),
                            lowerDimExpr(b, ax.dim(), tc.span(), null),
                            "dim(" + i + ")",
                            ax.dim().format(),
                            boolMeta);
            HirExpr fail =
                    throwBabbleException(
                            "Type error: expected "
                                    + tensor
                                    + " (axis "
                                    + i
                                    + " == "
                                    + ax.dim().format()
                                    + ")",
                            line);
            checks.add(new HirExpr.If(neq, fail, new HirExpr.Const(null, objMeta), objMeta));
        }
        return wrapAsChecks(tmp, baseAs, checks, nullable, line, castMeta);
    }

    private static HirExpr wrapAsChecks(
            HirVar tmp,
            HirExpr baseAs,
            List<HirExpr> checks,
            boolean nullable,
            int line,
            ExprMeta castMeta) {
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        ExprMeta boolMeta = ExprMeta.of(line, PrimitiveKind.BOOL, true, false);
        LoweringTargets.DefTarget lex =
                new LoweringTargets.DefTarget(LoweringTargets.DefKind.LEXICAL, -1);
        List<HirExpr> stmts = new ArrayList<>(3);
        stmts.add(new HirExpr.Def(tmp.name(), lex, tmp, baseAs, objMeta));
        if (!checks.isEmpty()) {
            if (nullable) {
                HirExpr notNull =
                        new HirExpr.Binary(
                                HirExpr.BinaryOp.NEQ,
                                new HirExpr.VarRead(tmp, objMeta),
                                new HirExpr.Const(null, objMeta),
                                tmp.name(),
                                "null",
                                boolMeta);
                HirExpr checkBlock =
                        new HirExpr.Block(checks, false, new String[0], List.of(), -1, objMeta);
                stmts.add(
                        new HirExpr.If(
                                notNull, checkBlock, new HirExpr.Const(null, objMeta), objMeta));
            } else {
                stmts.addAll(checks);
            }
        }
        stmts.add(new HirExpr.VarRead(tmp, castMeta));
        return new HirExpr.Block(stmts, false, new String[0], List.of(tmp), -1, castMeta);
    }

    private static HirExpr throwBabbleException(String message, int line) {
        ExprMeta objMeta = ExprMeta.of(line, PrimitiveKind.NONE);
        HirExpr exn =
                HirExpr.Call.javaConstructor(
                        null,
                        "exception",
                        true,
                        BABBLE_EXN_STRING_CTOR,
                        List.of(new HirExpr.Const(message, objMeta)),
                        objMeta);
        return new HirExpr.Throw(exn, true, objMeta);
    }
}
