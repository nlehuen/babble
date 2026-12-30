package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.babblelang.analysis.model.AutogradPlan;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.typed.TypedExpr;

/**
 * Lowers typed {@code std/autograd} calls carrying an {@link AutogradPlan} into transient {@link
 * HirIntrinsic.AutogradOp} nodes for {@code HirAdPass} ({@code BIP107}).
 */
final class AutogradHirBuilder {
    private static final List<String> CHECK_GRAD_OPTIONS = Arrays.asList("eps", "rtol", "atol");

    private AutogradHirBuilder() {}

    static HirExpr lower(
            HirBuilder b,
            TypedExpr call,
            HirCallLowerer.SelectorView sel,
            List<TypedExpr.CallArg> args,
            AutogradPlan plan,
            ExprMeta meta) {
        int line = call.span().line();
        HirExpr receiver = sel != null ? b.lowerExpr(sel.receiver()) : null;
        List<HirExpr> loweredArgs;
        if (plan.kind() == AutogradPlan.Kind.CHECK_GRAD) {
            HirExpr fnArg = b.lowerExpr(args.get(0).expr());
            HirExpr xArg = b.lowerExpr(args.get(1).expr());
            double[] defaults = {1.0e-3, 1.0e-2, 1.0e-3};
            HirExpr[] options = new HirExpr[defaults.length];
            for (int i = 0; i < defaults.length; i++) {
                options[i] =
                        new HirExpr.Const(defaults[i], ExprMeta.of(line, PrimitiveKind.DOUBLE));
            }
            for (int i = 2; i < args.size(); i++) {
                int named = CHECK_GRAD_OPTIONS.indexOf(args.get(i).namedParam());
                options[named >= 0 ? named : i - 2] = b.lowerExpr(args.get(i).expr());
            }
            loweredArgs = List.of(fnArg, xArg, options[0], options[1], options[2]);
        } else {
            loweredArgs = new ArrayList<>(args.size());
            for (TypedExpr.CallArg a : args) {
                loweredArgs.add(b.lowerExpr(a.expr()));
            }
        }
        ExprMeta outMeta =
                plan.kind().producesUniqueWhenTensor()
                                && plan.paramTree()
                                        instanceof AutogradPlan.ParamTreeNode.FloatTensorLeaf
                        ? meta.withUnique(true)
                        : meta;
        return HirExpr.Intrinsic.autogradOp(plan, receiver, loweredArgs, outMeta);
    }
}
