package org.babblelang.opt;

import java.util.Set;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirVar;

/**
 * Shared queries for the {@code literally ( ... )} optimization barrier ({@code BIP048}).
 *
 * <p>Passes that rewrite expressions never enter a {@link HirExpr.Literally} body ({@code
 * BIP048-D5}); passes that track variables (scalar replacement, FBIP reuse, borrow unboxing) use
 * {@link #collectVarIds} to treat every variable the body touches as escaping, so its {@code -O0}
 * HIR stays valid ({@code BIP048-D6}).
 */
public final class HirLiterally {
    private HirLiterally() {}

    /**
     * Adds the id of every variable read, assigned, declared or moved anywhere in {@code expr}
     * (including the patterns of its matches) to {@code out}.
     */
    public static void collectVarIds(HirExpr expr, Set<Integer> out) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case HirExpr.VarRead v -> out.add(v.var().id());
            case HirExpr.VarAssign a -> out.add(a.var().id());
            case HirExpr.Def d -> addVar(d.var(), out);
            case HirExpr.Move m -> addVar(m.var(), out);
            case HirExpr.ThisRef t -> addVar(t.var(), out);
            case HirExpr.Block b -> b.declaredVars().forEach(v -> addVar(v, out));
            case HirExpr.Match m -> {
                addVar(m.scrutineeVar(), out);
                for (HirExpr.MatchArm arm : m.arms()) {
                    arm.boundVars().forEach(v -> addVar(v, out));
                }
                if (m.elseArm() != null) {
                    addVar(m.elseArm().var(), out);
                }
            }
            default -> {}
        }
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    collectVarIds(child, out);
                    return child;
                });
    }

    /** True if {@code expr} contains a {@link HirExpr.Literally} anywhere. */
    public static boolean contains(HirExpr expr) {
        if (expr == null) {
            return false;
        }
        if (expr instanceof HirExpr.Literally) {
            return true;
        }
        boolean[] found = {false};
        HirRewriter.rewriteChildren(
                expr,
                child -> {
                    if (!found[0] && contains(child)) {
                        found[0] = true;
                    }
                    return child;
                });
        return found[0];
    }

    private static void addVar(HirVar v, Set<Integer> out) {
        if (v != null) {
            out.add(v.id());
        }
    }
}
