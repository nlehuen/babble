package org.babblelang.ir.hir;

import java.util.List;

/** Whether an expression always leaves through a {@code return}, {@code throw} or loop jump. */
final class HirJumps {
    private HirJumps() {}

    /** {@code true} only if evaluating {@code expr} never reaches what follows it. */
    static boolean always(HirExpr expr) {
        return switch (expr) {
            case null -> false;
            case HirExpr.Return ignored -> true;
            case HirExpr.Throw ignored -> true;
            case HirExpr.Break ignored -> true;
            case HirExpr.Continue ignored -> true;
            case HirExpr.Def d -> always(d.value());
            case HirExpr.VarAssign a -> always(a.value());
            case HirExpr.NameAssign a -> always(a.value());
            case HirExpr.Coerce c -> always(c.operand());
            case HirExpr.Annotation a -> always(a.operand());
            case HirExpr.Unary u -> always(u.operand());
            case HirExpr.As a -> always(a.left());
            case HirExpr.Is i -> always(i.left());
            case HirExpr.FieldGet g -> always(g.receiver());
            case HirExpr.FieldSet f -> always(f.receiver()) || always(f.value());
            case HirExpr.Intrinsic i ->
                    always(i.receiver()) || i.args().stream().anyMatch(HirJumps::always);
            case HirExpr.DirectNew n -> n.args().stream().anyMatch(HirJumps::always);
            case HirExpr.Binary b -> always(b.left()) || always(b.right());
            case HirExpr.Logic l -> always(l.left());
            case HirExpr.Call c ->
                    always(c.receiver())
                            || (!(c.target() instanceof HirCallTarget.Safe)
                                    && c.args().stream().anyMatch(a -> always(a.value())));
            case HirExpr.Block b -> any(b.statements());
            case HirExpr.If i ->
                    always(i.cond()) || (always(i.thenBranch()) && always(i.elseBranch()));
            case HirExpr.Match m ->
                    always(m.scrutinee())
                            || (m.elseArm() != null
                                    && always(m.elseArm().body())
                                    && m.arms().stream().allMatch(a -> always(a.body())));
            case HirExpr.Try t ->
                    any(t.finallyBody())
                            || (any(t.tryBody())
                                    && t.catches().stream().allMatch(c -> any(c.body())));
            default -> false;
        };
    }

    private static boolean any(List<HirExpr> statements) {
        return statements.stream().anyMatch(HirJumps::always);
    }
}
