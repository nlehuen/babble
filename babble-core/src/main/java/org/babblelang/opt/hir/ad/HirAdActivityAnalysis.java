package org.babblelang.opt.hir.ad;

import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Set;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TensorCallPlan;
import org.babblelang.analysis.model.TensorCallPlan.OpKind;
import org.babblelang.ir.hir.HirCallTarget;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirIntrinsic;
import org.babblelang.ir.hir.HirVar;

/**
 * Forward differentiable-activity fixpoint analysis over a {@link HirFunction} body ({@code
 * BIP107}).
 *
 * <p>Identifies all local {@link HirVar}s and {@link HirExpr} subtrees carrying a floating-point
 * dependence on the differentiated parameter(s), stopping at {@code stopGradient}, discrete scalar
 * casts ({@code int}, {@code long}, {@code bool}), and boolean comparisons. Inactive expressions
 * (such as frozen quantized base weights {@code wBase} in QLoRA) receive zero tangent or cotangent
 * code in {@link HirAdJvpTransform} and {@link HirAdVjpTransform}.
 */
final class HirAdActivityAnalysis {

    final Set<Integer> activeVarIds = new HashSet<>();
    private final Set<HirExpr> activeExprs = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<HirExpr> writers = Collections.newSetFromMap(new IdentityHashMap<>());

    private HirAdActivityAnalysis() {}

    /** Whether {@code e} has a value to differentiate, or writes to a variable that has. */
    boolean needsTransform(HirExpr e) {
        return isActive(e) || writers.contains(e);
    }

    private boolean findWriters(HirExpr e) {
        boolean[] writes = {
            switch (e) {
                case HirExpr.Def d -> isVarActive(d.var());
                case HirExpr.VarAssign va -> isVarActive(va.var());
                case HirExpr.Call c ->
                        c.target() instanceof HirCallTarget.JavaMethod jm
                                && ("add".equals(jm.target().method().getName())
                                        || "set".equals(jm.target().method().getName()))
                                && isVarActive(aliasedVar(c.receiver()));
                case HirExpr.Intrinsic in ->
                        in.op() instanceof HirIntrinsic.ArrayOp ao
                                && ao.kind() == LoweringTargets.ArrayOpKind.SET
                                && isVarActive(aliasedVar(in.receiver()));
                default -> false;
            }
        };
        e.forEachChild(c -> writes[0] |= findWriters(c));
        if (writes[0]) {
            writers.add(e);
        }
        return writes[0];
    }

    boolean isVarActive(HirVar v) {
        return v != null && activeVarIds.contains(v.id());
    }

    boolean isActive(HirExpr e) {
        return e != null && activeExprs.contains(e);
    }

    static HirAdActivityAnalysis analyze(HirFunction fn, Set<Integer> activeParams) {
        HirAdActivityAnalysis out = new HirAdActivityAnalysis();
        for (int p : activeParams) {
            out.activate(fn.params().get(p).var());
        }
        // Until loops bring no new dependence
        int before;
        do {
            before = out.activeVarIds.size() + out.activeExprs.size();
            fn.body().forEach(out::visit);
        } while (out.activeVarIds.size() + out.activeExprs.size() > before);
        fn.body().forEach(out::findWriters);
        return out;
    }

    private void activate(HirVar v) {
        if (mayCarryFloat(v.primitiveKind())) {
            activeVarIds.add(v.id());
        }
    }

    private static boolean mayCarryFloat(PrimitiveKind k) {
        return k == PrimitiveKind.NONE || HirAdScalarRules.isFloatKind(k);
    }

    /** Whether {@code e} has a derivative, after everything in it has been looked at. */
    private boolean visit(HirExpr e) {
        boolean[] any = {false};
        e.forEachChild(c -> any[0] |= visit(c));
        boolean active =
                switch (e) {
                    case HirExpr.VarRead r -> isVarActive(r.var());
                    case HirExpr.Def d -> {
                        if (any[0]) {
                            activate(d.var());
                        } else if (isVarActive(d.var())
                                && d.var().primitiveKind() == PrimitiveKind.NONE) {
                            // A write through the new name also changes the object of the old one
                            activateReceiver(d.value());
                        }
                        yield any[0];
                    }
                    case HirExpr.VarAssign a -> {
                        if (any[0]) {
                            activate(a.var());
                        }
                        yield any[0];
                    }
                    case HirExpr.Block b ->
                            !b.statements().isEmpty() && isActive(b.statements().getLast());
                    case HirExpr.If f -> isActive(f.thenBranch()) || isActive(f.elseBranch());
                    case HirExpr.Try tr ->
                            (!tr.tryBody().isEmpty() && isActive(tr.tryBody().getLast()))
                                    || tr.catches().stream()
                                            .anyMatch(c ->
                                                    !c.body().isEmpty()
                                                            && isActive(c.body().getLast()));
                    case HirExpr.Logic _, HirExpr.Is _, HirExpr.Match _ -> false;
                    case HirExpr.Binary b -> any[0] && !b.op().isComparison();
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.AutogradOp ao ->
                            any[0] && ao.plan().kind() == AutogradPlan.Kind.CUSTOM_VJP;
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.TensorOp op ->
                            any[0] && isDifferentiable(op.plan());
                    case HirExpr.Intrinsic in when in.op() instanceof HirIntrinsic.ArrayOp ao -> {
                        if (any[0] && ao.kind() == LoweringTargets.ArrayOpKind.SET) {
                            activateReceiver(in.receiver());
                        }
                        yield any[0];
                    }
                    case HirExpr.Call c -> {
                        // A method can put an argument into its receiver, such as list.add
                        if (any[0]) {
                            activateReceiver(c.receiver());
                        }
                        yield any[0];
                    }
                    default -> any[0];
                };
        if (active && mayCarryFloat(e.meta().kind())) {
            activeExprs.add(e);
            return true;
        }
        return false;
    }

    private void activateReceiver(HirExpr receiver) {
        HirVar v = aliasedVar(receiver);
        if (v != null) {
            activate(v);
        }
    }

    /** The variable whose object {@code e} reads, such as {@code a} for {@code a!}, or null. */
    private static HirVar aliasedVar(HirExpr e) {
        return switch (e) {
            case HirExpr.VarRead r -> r.var();
            case HirExpr.Coerce c -> aliasedVar(c.operand());
            case HirExpr.Annotation a -> aliasedVar(a.operand());
            case HirExpr.As a -> aliasedVar(a.left());
            case null, default -> null;
        };
    }

    private static boolean isDifferentiable(TensorCallPlan plan) {
        return HirAdTensorRules.isFloatDtype(plan.dtypeName())
                && plan.kind() != OpKind.OP_SIGN
                && plan.kind() != OpKind.OP_ZERO_TANGENT
                && !plan.kind().name().startsWith("META_");
    }
}
