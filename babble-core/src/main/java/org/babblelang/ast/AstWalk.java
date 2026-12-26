package org.babblelang.ast;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Exhaustive Java 25 AST traversal hooks and parent-map builder ({@code BIP015-D4}, {@code
 * BIP015-D6}).
 */
public final class AstWalk {
    private AstWalk() {}

    /**
     * Indexes the immediate parent of every descendant node in {@code root} into an {@link
     * IdentityHashMap}.
     */
    public static Map<AstNode, AstNode> indexParents(AstNode root) {
        Map<AstNode, AstNode> parents = new IdentityHashMap<>();
        indexChildren(root, parents);
        return parents;
    }

    private static void indexChildren(AstNode parent, Map<AstNode, AstNode> parents) {
        forEachChild(
                parent,
                child -> {
                    parents.put(child, parent);
                    indexChildren(child, parents);
                });
    }

    /** Visits every direct non-null {@link AstNode} child of {@code node} in source order. */
    public static void forEachChild(AstNode node, Consumer<AstNode> visitor) {
        switch (node) {
            case AstFile f -> visitList(f.expressions(), visitor);
            case AstExpr e -> forEachExprChild(e, visitor);
            case AstType t -> forEachTypeChild(t, visitor);
            case AstPattern p -> forEachPatternChild(p, visitor);
            case AstExpr.Param p -> {
                visitOpt(p.type(), visitor);
                visitOpt(p.defaultValue(), visitor);
            }
            case AstExpr.ClassParam p -> {
                visitOpt(p.type(), visitor);
                visitOpt(p.defaultValue(), visitor);
            }
            case AstExpr.CallArg a -> visitor.accept(a.value());
            case AstExpr.CatchClause c -> {
                visitOpt(c.type(), visitor);
                visitor.accept(c.body());
            }
            case AstExpr.CaseClause c -> {
                visitor.accept(c.pattern());
                visitOpt(c.guard(), visitor);
                visitor.accept(c.body());
            }
            case AstExpr.ElseClause c -> visitor.accept(c.body());
            case AstExpr.EffectPrefix ep -> {
                visitOpt(ep.axiomToken(), visitor);
                visitOpt(ep.mutability(), visitor);
                visitOpt(ep.sharing(), visitor);
                visitOpt(ep.purity(), visitor);
                visitOpt(ep.nothrowToken(), visitor);
                visitOpt(ep.threadsafeToken(), visitor);
                visitList(ep.algebraicMods(), visitor);
                visitOpt(ep.callingClause(), visitor);
            }
            case AstExpr.CallingClause cc -> visitList(cc.names(), visitor);
            case AstExpr.WordToken ignored -> {}
            case AstType.CapPrefix cp -> {
                visitOpt(cp.mutability(), visitor);
                visitOpt(cp.sharing(), visitor);
            }
            case AstType.TypeParam.Named tp -> {
                visitOpt(tp.bound(), visitor);
                visitOpt(tp.boundEqDim(), visitor);
            }
            case AstType.TypeParam.Constraint tc -> {
                visitor.accept(tc.left());
                visitor.accept(tc.right());
            }
            case AstType.TypeArgs ta -> visitList(ta.args(), visitor);
            case AstType.TypeArg.LabeledDim ld -> visitor.accept(ld.dim());
            case AstType.TypeArg.NamedDimRefinement nd -> visitor.accept(nd.dim());
            case AstType.TypeArg.DimExprArg de -> visitor.accept(de.dim());
            case AstType.TypeArg.TypeOrDimRef td -> visitor.accept(td.type());
            case AstType.FnTypeParams ftp -> visitList(ftp.params(), visitor);
            case AstType.FnTypeParam fp -> visitor.accept(fp.type());
            case AstType.DimExpr.IntConst ignored -> {}
            case AstType.DimExpr.Path ignored -> {}
            case AstType.DimExpr.Binary b -> {
                visitor.accept(b.left());
                visitor.accept(b.right());
            }
            case AstType.DimExpr.Paren p -> visitor.accept(p.inner());
            case AstType.DimConstraint dc -> {
                visitor.accept(dc.left());
                visitor.accept(dc.right());
            }
            case AstType.ScalarBounds sb -> visitList(sb.constraints(), visitor);
            case AstType.ScalarConstraint.Neq n -> {
                visitor.accept(n.lo());
                visitOpt(n.hi(), visitor);
            }
            case AstType.ScalarConstraint.Rel r -> visitor.accept(r.bound());
            case AstType.ScalarConstraint.Range r -> {
                visitor.accept(r.lo());
                visitor.accept(r.hi());
            }
            case AstType.ConstScalarLit ignored -> {}
            case AstPattern.PatternArgs pa -> {
                visitList(pa.args(), visitor);
                visitOpt(pa.rest(), visitor);
            }
            case AstPattern.PatternArg pa -> visitor.accept(pa.pattern());
            case AstPattern.RestPattern ignored -> {}
            case AstPattern.DefDestrPattern.DefTuple dt -> visitList(dt.elements(), visitor);
            case AstPattern.DefDestrPattern.DefRecord dr -> visitList(dr.args(), visitor);
            case AstPattern.DefTupleElem.Bind b -> visitOpt(b.type(), visitor);
            case AstPattern.DefTupleElem.Nested n -> visitor.accept(n.pattern());
            case AstPattern.DefRecordArg a -> visitor.accept(a.elem());
            case AstPattern.DefRecordElem.Bind ignored -> {}
            case AstPattern.DefRecordElem.Nested n -> visitor.accept(n.pattern());
            case AstAxiom.Target ignored -> {}
            case AstAxiom.AxiomEffectPrefix aep -> {
                visitList(aep.words(), visitor);
                visitOpt(aep.callingClause(), visitor);
            }
            case AstAxiom.AxiomMember am -> visitor.accept(am.type());
            case AstAxiom.AxiomType.Fn af -> {
                visitList(af.typeParams(), visitor);
                visitOpt(af.effectPrefix(), visitor);
                visitOpt(af.params(), visitor);
                visitOpt(af.returnType(), visitor);
            }
            case AstAxiom.AxiomType.Class ac -> {
                visitList(ac.classWords(), visitor);
                visitList(ac.instanceMembers(), visitor);
                visitList(ac.staticMembers(), visitor);
            }
            case AstAxiom.AxiomType.Value av -> visitor.accept(av.type());
        }
    }

    private static void forEachExprChild(AstExpr expr, Consumer<AstNode> visitor) {
        switch (expr) {
            case AstExpr.Def d -> {
                visitList(d.typeParams(), visitor);
                visitOpt(d.typeAnnotation(), visitor);
                visitOpt(d.value(), visitor);
            }
            case AstExpr.DefDestructure dd -> {
                visitor.accept(dd.pattern());
                visitor.accept(dd.value());
            }
            case AstExpr.Init i -> {
                visitOpt(i.effects(), visitor);
                visitList(i.params(), visitor);
                visitor.accept(i.body());
            }
            case AstExpr.Axiom a -> {
                visitor.accept(a.target());
                visitList(a.typeParams(), visitor);
                visitor.accept(a.axiomType());
            }
            case AstExpr.TypeAlias ta -> visitor.accept(ta.aliased());
            case AstExpr.Return r -> visitOpt(r.value(), visitor);
            case AstExpr.Break b -> visitOpt(b.value(), visitor);
            case AstExpr.Continue ignored -> {}
            case AstExpr.Throw t -> visitor.accept(t.value());
            case AstExpr.Assign a -> {
                visitor.accept(a.lhs());
                visitor.accept(a.value());
            }
            case AstExpr.BoolOpExpr b -> {
                visitor.accept(b.left());
                visitor.accept(b.right());
            }
            case AstExpr.If i -> {
                visitor.accept(i.test());
                visitor.accept(i.thenBlock());
                visitOpt(i.elseBranch(), visitor);
            }
            case AstExpr.Match m -> {
                visitor.accept(m.scrutinee());
                visitList(m.cases(), visitor);
                visitOpt(m.elseClause(), visitor);
            }
            case AstExpr.While w -> {
                visitor.accept(w.test());
                visitor.accept(w.body());
            }
            case AstExpr.For f -> {
                visitOpt(f.varType(), visitor);
                visitor.accept(f.iterable());
                visitor.accept(f.body());
            }
            case AstExpr.Forever f -> visitor.accept(f.body());
            case AstExpr.Literally l -> visitor.accept(l.body());
            case AstExpr.Parallel p -> {
                visitor.accept(p.parallelBlock());
                visitOpt(p.joinBlock(), visitor);
            }
            case AstExpr.Try t -> {
                visitor.accept(t.tryBlock());
                visitList(t.catches(), visitor);
                visitOpt(t.finallyBlock(), visitor);
            }
            case AstExpr.ClassDef c -> {
                visitList(c.params(), visitor);
                visitList(c.implementsList(), visitor);
                visitList(c.whereConstraints(), visitor);
                visitOpt(c.body(), visitor);
                visitOpt(c.staticBody(), visitor);
            }
            case AstExpr.InterfaceDef i -> {
                visitList(i.extendsList(), visitor);
                visitList(i.whereConstraints(), visitor);
                visitor.accept(i.body());
                visitOpt(i.staticBody(), visitor);
            }
            case AstExpr.EnumDef e -> {
                visitOpt(e.valueType(), visitor);
                visitList(e.implementsList(), visitor);
                visitor.accept(e.body());
                visitOpt(e.staticBody(), visitor);
            }
            case AstExpr.Fn f -> {
                visitList(f.typeParams(), visitor);
                visitOpt(f.effects(), visitor);
                visitList(f.params(), visitor);
                visitOpt(f.returnType(), visitor);
                visitor.accept(f.body());
            }
            case AstExpr.Overload o -> visitList(o.alternatives(), visitor);
            case AstExpr.Super s -> visitOpt(s.qualifier(), visitor);
            case AstExpr.Select s -> visitor.accept(s.target());
            case AstExpr.NonNull n -> visitor.accept(n.target());
            case AstExpr.TypeApply ta -> {
                visitor.accept(ta.target());
                visitor.accept(ta.typeArgs());
            }
            case AstExpr.Call c -> {
                visitor.accept(c.callee());
                visitList(c.args(), visitor);
            }
            case AstExpr.Block b -> visitList(b.expressions(), visitor);
            case AstExpr.Negate n -> visitor.accept(n.operand());
            case AstExpr.BitNot b -> visitor.accept(b.operand());
            case AstExpr.Not n -> visitor.accept(n.operand());
            case AstExpr.As a -> {
                visitor.accept(a.expr());
                visitor.accept(a.targetType());
            }
            case AstExpr.Binary b -> {
                visitor.accept(b.left());
                visitor.accept(b.right());
            }
            case AstExpr.NullCoalesce n -> {
                visitor.accept(n.left());
                visitor.accept(n.right());
            }
            case AstExpr.Range r -> {
                visitor.accept(r.left());
                visitor.accept(r.right());
            }
            case AstExpr.Is i -> {
                visitor.accept(i.expr());
                visitor.accept(i.targetType());
            }
            case AstExpr.In i -> {
                visitor.accept(i.left());
                visitor.accept(i.right());
            }
            case AstExpr.This ignored -> {}
            case AstExpr.Ident ignored -> {}
            case AstExpr.CoreCollection ignored -> {}
            case AstExpr.CoreScalar ignored -> {}
            case AstExpr.CoreException ignored -> {}
            case AstExpr.NullLit ignored -> {}
            case AstExpr.BoolLit ignored -> {}
            case AstExpr.Recurse ignored -> {}
            case AstExpr.IntLit ignored -> {}
            case AstExpr.LongLit ignored -> {}
            case AstExpr.Float16Lit ignored -> {}
            case AstExpr.BFloat16Lit ignored -> {}
            case AstExpr.FloatLit ignored -> {}
            case AstExpr.DoubleLit ignored -> {}
            case AstExpr.CharLit ignored -> {}
            case AstExpr.StringLit ignored -> {}
        }
    }

    private static void forEachTypeChild(AstType type, Consumer<AstNode> visitor) {
        switch (type) {
            case AstType.Qualified q -> {
                visitor.accept(q.cap());
                visitor.accept(q.inner());
            }
            case AstType.Union u -> visitList(u.members(), visitor);
            case AstType.Intersection i -> visitList(i.members(), visitor);
            case AstType.Paren p -> visitor.accept(p.inner());
            case AstType.Simple s -> {
                visitOpt(s.bounds(), visitor);
                visitOpt(s.typeArgs(), visitor);
            }
            case AstType.Function f -> {
                visitList(f.typeParams(), visitor);
                visitOpt(f.effects(), visitor);
                visitor.accept(f.params());
                visitOpt(f.returnType(), visitor);
            }
            case AstType.Overload o -> visitList(o.alternatives(), visitor);
            case AstType.Null ignored -> {}
        }
    }

    private static void forEachPatternChild(AstPattern pat, Consumer<AstNode> visitor) {
        switch (pat) {
            case AstPattern.Or o -> visitList(o.alternatives(), visitor);
            case AstPattern.Binding b -> {
                visitOpt(b.type(), visitor);
                visitOpt(b.args(), visitor);
            }
            case AstPattern.TypeOrDestructure td -> {
                visitor.accept(td.type());
                visitOpt(td.args(), visitor);
            }
            case AstPattern.Relational r -> visitor.accept(r.rhs());
            case AstPattern.Membership m -> visitor.accept(m.container());
            case AstPattern.Value v -> visitor.accept(v.expr());
        }
    }

    private static void visitOpt(AstNode node, Consumer<AstNode> visitor) {
        if (node != null) {
            visitor.accept(node);
        }
    }

    private static void visitList(List<? extends AstNode> nodes, Consumer<AstNode> visitor) {
        if (nodes == null) {
            return;
        }
        for (AstNode n : nodes) {
            visitor.accept(n);
        }
    }
}
