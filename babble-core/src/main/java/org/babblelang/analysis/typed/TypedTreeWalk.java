package org.babblelang.analysis.typed;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Exhaustive, AST-free child traversal helpers for {@link TypedExpr} and {@link TypedPattern}
 * ({@code BIP053-I1}).
 */
public final class TypedTreeWalk {
    private TypedTreeWalk() {}

    static <T> List<T> copyList(List<T> list) {
        return list != null ? List.copyOf(list) : List.of();
    }

    static <T> Set<T> copySet(Set<T> set) {
        return set != null ? Set.copyOf(set) : Set.of();
    }

    static <K, V> Map<K, V> copyMap(Map<K, V> map) {
        return map != null ? Collections.unmodifiableMap(new LinkedHashMap<>(map)) : Map.of();
    }

    static boolean[] copyBools(boolean[] arr) {
        return arr != null ? arr.clone() : new boolean[0];
    }

    /** Visits every immediate child {@link TypedExpr} of {@code expr} in evaluation order. */
    public static void forEachChild(TypedExpr expr, Consumer<TypedExpr> visitor) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case TypedExpr.Literal ignored -> {}
            case TypedExpr.VarRef ignored -> {}
            case TypedExpr.ThisRef ignored -> {}
            case TypedExpr.SuperRef ignored -> {}
            case TypedExpr.RecurseRef ignored -> {}
            case TypedExpr.CoreTypeRef ignored -> {}
            case TypedExpr.NoOp ignored -> {}
            case TypedExpr.Lambda ignored -> {}
            case TypedExpr.TypeDeclExpr ignored -> {}
            case TypedExpr.Continue ignored -> {}
            case TypedExpr.LocalDecl d -> acceptIfNonNull(d.init(), visitor);
            case TypedExpr.Assign a -> acceptIfNonNull(a.rhs(), visitor);
            case TypedExpr.FieldWrite fw -> {
                acceptIfNonNull(fw.receiver(), visitor);
                acceptIfNonNull(fw.rhs(), visitor);
            }
            case TypedExpr.IndexWrite iw -> {
                acceptIfNonNull(iw.receiver(), visitor);
                for (TypedExpr idx : iw.indices()) {
                    acceptIfNonNull(idx, visitor);
                }
                acceptIfNonNull(iw.rhs(), visitor);
            }
            case TypedExpr.JavaFieldWrite jfw -> {
                acceptIfNonNull(jfw.receiver(), visitor);
                acceptIfNonNull(jfw.rhs(), visitor);
            }
            case TypedExpr.Block blk -> {
                for (TypedExpr stmt : blk.statements()) {
                    acceptIfNonNull(stmt, visitor);
                }
            }
            case TypedExpr.If i -> {
                acceptIfNonNull(i.condition(), visitor);
                acceptIfNonNull(i.thenBranch(), visitor);
                acceptIfNonNull(i.elseBranch(), visitor);
            }
            case TypedExpr.NullCoalesce nc -> {
                acceptIfNonNull(nc.left(), visitor);
                acceptIfNonNull(nc.right(), visitor);
            }
            case TypedExpr.While w -> {
                acceptIfNonNull(w.condition(), visitor);
                acceptIfNonNull(w.body(), visitor);
            }
            case TypedExpr.For f -> {
                acceptIfNonNull(f.iterable(), visitor);
                acceptIfNonNull(f.body(), visitor);
            }
            case TypedExpr.Break b -> acceptIfNonNull(b.value(), visitor);
            case TypedExpr.Return r -> acceptIfNonNull(r.value(), visitor);
            case TypedExpr.Forever fv -> acceptIfNonNull(fv.body(), visitor);
            case TypedExpr.Literally lit -> acceptIfNonNull(lit.body(), visitor);
            case TypedExpr.Try t -> {
                acceptIfNonNull(t.tryBody(), visitor);
                for (TypedExpr.TypedCatch c : t.catches()) {
                    acceptIfNonNull(c.body(), visitor);
                }
                acceptIfNonNull(t.finallyBody(), visitor);
            }
            case TypedExpr.Parallel p -> {
                for (TypedExpr.ParallelBranch b : p.branches()) {
                    acceptIfNonNull(b.value(), visitor);
                }
                acceptIfNonNull(p.joinBlock(), visitor);
            }
            case TypedExpr.Throw th -> acceptIfNonNull(th.value(), visitor);
            case TypedExpr.Match m -> {
                acceptIfNonNull(m.scrutinee(), visitor);
                for (TypedExpr.TypedMatchArm arm : m.arms()) {
                    forEachPatternExpr(arm.pattern(), visitor);
                    acceptIfNonNull(arm.guard(), visitor);
                    acceptIfNonNull(arm.body(), visitor);
                }
                if (m.elseArm() != null) {
                    acceptIfNonNull(m.elseArm().body(), visitor);
                }
            }
            case TypedExpr.In in -> {
                acceptIfNonNull(in.left(), visitor);
                acceptIfNonNull(in.right(), visitor);
            }
            case TypedExpr.CallBabble cb -> {
                acceptIfNonNull(cb.calleeExpr(), visitor);
                for (TypedExpr.CallArg arg : cb.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.CallMethod cm -> {
                acceptIfNonNull(cm.receiver(), visitor);
                for (TypedExpr.CallArg arg : cm.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.CallJava cj -> {
                acceptIfNonNull(cj.receiver(), visitor);
                for (TypedExpr.CallArg arg : cj.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.CallCollection cc -> {
                acceptIfNonNull(cc.receiver(), visitor);
                for (TypedExpr.CallArg arg : cc.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.CallSuper cs -> {
                acceptIfNonNull(cs.superRef(), visitor);
                for (TypedExpr.CallArg arg : cs.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.InvokeValue iv -> {
                acceptIfNonNull(iv.calleeExpr(), visitor);
                for (TypedExpr.CallArg arg : iv.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.NewBabble nb -> {
                acceptIfNonNull(nb.classExpr(), visitor);
                for (TypedExpr.CallArg arg : nb.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.ArrayNew an -> {
                acceptIfNonNull(an.calleeExpr(), visitor);
                for (TypedExpr.CallArg arg : an.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.CollectionNew cn -> {
                for (TypedExpr.CallArg arg : cn.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.TensorOp to -> {
                acceptIfNonNull(to.receiver(), visitor);
                for (TypedExpr.CallArg arg : to.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.SeqOp so -> {
                acceptIfNonNull(so.receiver(), visitor);
                for (TypedExpr.CallArg arg : so.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.FlagSetOp fs -> {
                acceptIfNonNull(fs.receiver(), visitor);
                for (TypedExpr.CallArg arg : fs.args()) {
                    acceptIfNonNull(arg.expr(), visitor);
                }
            }
            case TypedExpr.UnaryOp u -> acceptIfNonNull(u.operand(), visitor);
            case TypedExpr.BinaryOp b -> {
                acceptIfNonNull(b.left(), visitor);
                acceptIfNonNull(b.right(), visitor);
            }
            case TypedExpr.BooleanOp b -> {
                acceptIfNonNull(b.left(), visitor);
                acceptIfNonNull(b.right(), visitor);
            }
            case TypedExpr.RangeExpr r -> {
                acceptIfNonNull(r.start(), visitor);
                acceptIfNonNull(r.end(), visitor);
            }
            case TypedExpr.FieldRead fr -> acceptIfNonNull(fr.receiver(), visitor);
            case TypedExpr.JavaFieldRead jfr -> acceptIfNonNull(jfr.receiver(), visitor);
            case TypedExpr.BabbleEnumConstRef er -> acceptIfNonNull(er.receiver(), visitor);
            case TypedExpr.BoundMethod bm -> acceptIfNonNull(bm.receiver(), visitor);
            case TypedExpr.OverloadLiteral ov -> {
                for (TypedExpr alt : ov.alternatives()) {
                    acceptIfNonNull(alt, visitor);
                }
            }
            case TypedExpr.TypeApplyExpr ta -> acceptIfNonNull(ta.target(), visitor);
            case TypedExpr.Widen w -> acceptIfNonNull(w.expr(), visitor);
            case TypedExpr.NonNullAssert nna -> acceptIfNonNull(nna.expr(), visitor);
            case TypedExpr.TypeTest tt -> acceptIfNonNull(tt.expr(), visitor);
            case TypedExpr.TypeCast tc -> acceptIfNonNull(tc.expr(), visitor);
        }
    }

    /** Visits every {@link TypedExpr} embedded inside a {@link TypedPattern}. */
    public static void forEachPatternExpr(TypedPattern pattern, Consumer<TypedExpr> visitor) {
        if (pattern == null) {
            return;
        }
        switch (pattern) {
            case TypedPattern.Bind b -> forEachPatternExpr(b.nested(), visitor);
            case TypedPattern.Value v -> acceptIfNonNull(v.expr(), visitor);
            case TypedPattern.Range r -> {
                acceptIfNonNull(r.low(), visitor);
                acceptIfNonNull(r.high(), visitor);
                acceptIfNonNull(r.step(), visitor);
            }
            case TypedPattern.Relational rel -> acceptIfNonNull(rel.rhs(), visitor);
            case TypedPattern.InCollection ic -> acceptIfNonNull(ic.container(), visitor);
            case TypedPattern.TypeTest tt -> forEachPatternExpr(tt.nested(), visitor);
            case TypedPattern.RecordDestructure rd -> {
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    forEachPatternExpr(f.pattern(), visitor);
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                for (TypedPattern p : sd.prefix()) {
                    forEachPatternExpr(p, visitor);
                }
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    forEachPatternExpr(alt, visitor);
                }
            }
        }
    }

    private static void acceptIfNonNull(TypedExpr expr, Consumer<TypedExpr> visitor) {
        if (expr != null) {
            visitor.accept(expr);
        }
    }
}
