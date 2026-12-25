package org.babblelang.ir.hir;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Single source of truth for zero-allocation child traversal ({@link HirExpr#forEachChild}),
 * copy-on-write child rewriting ({@link HirExpr#mapChildren}), and metadata replacement ({@link
 * HirExpr#withMeta}) across all {@link HirExpr} variants ({@code BIP091-D2}).
 */
final class HirExprTraversal {
    private HirExprTraversal() {}

    static List<HirExpr> rewriteList(List<HirExpr> list, UnaryOperator<HirExpr> fn) {
        List<HirExpr> copy = null;
        for (int i = 0; i < list.size(); i++) {
            HirExpr old = list.get(i);
            HirExpr nw = fn.apply(old);
            if (nw != old) {
                if (copy == null) {
                    copy = new ArrayList<>(list);
                }
                copy.set(i, nw);
            }
        }
        return copy != null ? copy : list;
    }

    static List<HirCallArg> rewriteCallArgs(List<HirCallArg> args, UnaryOperator<HirExpr> fn) {
        List<HirCallArg> copy = null;
        for (int i = 0; i < args.size(); i++) {
            HirCallArg old = args.get(i);
            HirCallArg nw = old.withValue(fn.apply(old.value()));
            if (nw != old) {
                if (copy == null) {
                    copy = new ArrayList<>(args);
                }
                copy.set(i, nw);
            }
        }
        return copy != null ? copy : args;
    }

    static void forEachChild(HirExpr expr, Consumer<HirExpr> visitor) {
        switch (expr) {
            case HirExpr.Const ignored -> {}
            case HirExpr.CoreCollectionRef ignored -> {}
            case HirExpr.CoreExceptionRef ignored -> {}
            case HirExpr.VarRead ignored -> {}
            case HirExpr.NameRead ignored -> {}
            case HirExpr.ThisRef ignored -> {}
            case HirExpr.RecurseRef ignored -> {}
            case HirExpr.Continue ignored -> {}
            case HirExpr.FunctionRef ignored -> {}
            case HirExpr.ClassExpr ignored -> {}
            case HirExpr.InterfaceExpr ignored -> {}
            case HirExpr.Def d -> {
                if (d.value() != null) {
                    visitor.accept(d.value());
                }
            }
            case HirExpr.VarAssign a -> visitor.accept(a.value());
            case HirExpr.NameAssign a -> visitor.accept(a.value());
            case HirExpr.FieldSet s -> {
                if (s.receiver() != null) {
                    visitor.accept(s.receiver());
                }
                visitor.accept(s.value());
            }
            case HirExpr.FieldGet g -> {
                if (g.receiver() != null) {
                    visitor.accept(g.receiver());
                }
            }
            case HirExpr.Intrinsic in -> {
                if (in.receiver() != null) {
                    visitor.accept(in.receiver());
                }
                forEachExpr(in.args(), visitor);
            }
            case HirExpr.TensorFusedKernel fk -> forEachExpr(fk.inputs(), visitor);
            case HirExpr.Unary u -> visitor.accept(u.operand());
            case HirExpr.Binary b -> {
                visitor.accept(b.left());
                visitor.accept(b.right());
            }
            case HirExpr.Logic l -> {
                visitor.accept(l.left());
                visitor.accept(l.right());
            }
            case HirExpr.Is i -> visitor.accept(i.left());
            case HirExpr.As a -> visitor.accept(a.left());
            case HirExpr.Coerce c -> visitor.accept(c.operand());
            case HirExpr.Annotation a -> visitor.accept(a.operand());
            case HirExpr.Block b -> forEachExpr(b.statements(), visitor);
            case HirExpr.If i -> {
                visitor.accept(i.cond());
                visitor.accept(i.thenBranch());
                if (i.elseBranch() != null) {
                    visitor.accept(i.elseBranch());
                }
            }
            case HirExpr.Match m -> {
                visitor.accept(m.scrutinee());
                for (HirExpr.MatchArm arm : m.arms()) {
                    arm.pattern().forEachChild(visitor);
                    if (arm.guard() != null) {
                        visitor.accept(arm.guard());
                    }
                    visitor.accept(arm.body());
                }
                if (m.elseArm() != null) {
                    visitor.accept(m.elseArm().body());
                }
            }
            case HirExpr.While w -> {
                visitor.accept(w.cond());
                visitor.accept(w.body());
            }
            case HirExpr.For f -> {
                if (f.iterable() != null) {
                    visitor.accept(f.iterable());
                }
                HirExpr.CountedRangeLoop cr = f.countedRange();
                if (cr != null) {
                    visitor.accept(cr.start());
                    visitor.accept(cr.end());
                    if (cr.step() != null) {
                        visitor.accept(cr.step());
                    }
                }
                forEachExpr(f.body(), visitor);
            }
            case HirExpr.Try t -> {
                forEachExpr(t.tryBody(), visitor);
                for (HirExpr.HirCatch cc : t.catches()) {
                    forEachExpr(cc.body(), visitor);
                }
                forEachExpr(t.finallyBody(), visitor);
            }
            case HirExpr.Parallel p -> {
                for (HirExpr.ParallelBranch br : p.branches()) {
                    visitor.accept(br.value());
                }
                forEachExpr(p.joinBody(), visitor);
            }
            case HirExpr.Break b -> {
                if (b.value() != null) {
                    visitor.accept(b.value());
                }
            }
            case HirExpr.Return r -> {
                if (r.value() != null) {
                    visitor.accept(r.value());
                }
            }
            case HirExpr.Throw t -> visitor.accept(t.value());
            case HirExpr.Call c -> {
                if (c.receiver() != null) {
                    visitor.accept(c.receiver());
                }
                forEachCallArg(c.args(), visitor);
            }
            case HirExpr.SelfTailCall c -> forEachCallArg(c.args(), visitor);
            case HirExpr.MakeOverloadSet m -> forEachExpr(m.operands(), visitor);
            case HirExpr.OverloadSelect s -> visitor.accept(s.set());
            case HirExpr.DirectNew r -> {
                visitor.accept(r.classRef());
                forEachExpr(r.args(), visitor);
            }
            case HirExpr.RecordReuse r -> {
                visitor.accept(r.target());
                forEachExpr(r.args(), visitor);
            }
            case HirExpr.Literally l -> visitor.accept(l.body());
            case HirExpr.EnumConstRef e -> {
                if (e.receiver() != null) {
                    visitor.accept(e.receiver());
                }
            }
        }
    }

    private static void forEachExpr(List<HirExpr> list, Consumer<HirExpr> visitor) {
        for (int i = 0, n = list.size(); i < n; i++) {
            visitor.accept(list.get(i));
        }
    }

    private static void forEachCallArg(List<HirCallArg> args, Consumer<HirExpr> visitor) {
        for (int i = 0, n = args.size(); i < n; i++) {
            visitor.accept(args.get(i).value());
        }
    }

    static HirExpr mapChildren(HirExpr expr, UnaryOperator<HirExpr> fn) {
        return switch (expr) {
            case HirExpr.Const c -> c;
            case HirExpr.CoreCollectionRef r -> r;
            case HirExpr.CoreExceptionRef r -> r;
            case HirExpr.VarRead v -> v;
            case HirExpr.NameRead n -> n;
            case HirExpr.ThisRef t -> t;
            case HirExpr.RecurseRef r -> r;
            case HirExpr.Continue c -> c;
            case HirExpr.FunctionRef f -> f;
            case HirExpr.ClassExpr c -> c;
            case HirExpr.InterfaceExpr i -> i;
            case HirExpr.Def d -> {
                HirExpr nv = d.value() != null ? fn.apply(d.value()) : null;
                yield nv == d.value()
                        ? d
                        : new HirExpr.Def(d.name(), d.target(), d.var(), nv, d.meta());
            }
            case HirExpr.VarAssign a -> {
                HirExpr nv = fn.apply(a.value());
                yield nv == a.value()
                        ? a
                        : new HirExpr.VarAssign(
                                a.var(), a.operator(), nv, a.targetText(), a.valueText(), a.meta());
            }
            case HirExpr.NameAssign a -> {
                HirExpr nv = fn.apply(a.value());
                yield nv == a.value()
                        ? a
                        : new HirExpr.NameAssign(
                                a.name(),
                                a.operator(),
                                nv,
                                a.targetText(),
                                a.valueText(),
                                a.meta());
            }
            case HirExpr.FieldSet s -> {
                HirExpr nr = s.receiver() != null ? fn.apply(s.receiver()) : null;
                HirExpr nv = fn.apply(s.value());
                yield s.withReceiverAndValue(nr, nv);
            }
            case HirExpr.FieldGet g -> {
                HirExpr nr = g.receiver() != null ? fn.apply(g.receiver()) : null;
                yield g.withReceiver(nr);
            }
            case HirExpr.Intrinsic in -> {
                HirExpr nr = in.receiver() != null ? fn.apply(in.receiver()) : null;
                List<HirExpr> na = rewriteList(in.args(), fn);
                yield in.withReceiverAndArgs(nr, na);
            }
            case HirExpr.TensorFusedKernel fk -> {
                List<HirExpr> ni = rewriteList(fk.inputs(), fn);
                yield ni == fk.inputs()
                        ? fk
                        : new HirExpr.TensorFusedKernel(
                                fk.dtypeName(), fk.steps(), ni, fk.reuseFirstUnique(), fk.meta());
            }
            case HirExpr.Unary u -> {
                HirExpr no = fn.apply(u.operand());
                yield no == u.operand()
                        ? u
                        : new HirExpr.Unary(u.op(), no, u.operandText(), u.meta());
            }
            case HirExpr.Binary b -> {
                HirExpr nl = fn.apply(b.left());
                HirExpr nr = fn.apply(b.right());
                yield (nl == b.left() && nr == b.right())
                        ? b
                        : new HirExpr.Binary(b.op(), nl, nr, b.leftText(), b.rightText(), b.meta());
            }
            case HirExpr.Logic l -> {
                HirExpr nl = fn.apply(l.left());
                HirExpr nr = fn.apply(l.right());
                yield (nl == l.left() && nr == l.right())
                        ? l
                        : new HirExpr.Logic(l.op(), nl, nr, l.rightNarrowed(), l.meta());
            }
            case HirExpr.Is i -> {
                HirExpr nl = fn.apply(i.left());
                yield nl == i.left()
                        ? i
                        : new HirExpr.Is(
                                nl,
                                i.builtin(),
                                i.target(),
                                i.intersectionTargets(),
                                i.descriptor(),
                                i.meta());
            }
            case HirExpr.As a -> {
                HirExpr nl = fn.apply(a.left());
                yield nl == a.left()
                        ? a
                        : new HirExpr.As(
                                nl, a.target(), a.samTarget(), a.targetDescriptor(), a.meta());
            }
            case HirExpr.Coerce c -> c.withOperand(fn.apply(c.operand()));
            case HirExpr.Annotation a -> {
                HirExpr no = fn.apply(a.operand());
                if (a.op() instanceof AnnotationOp.Move m) {
                    HirVar nv = no instanceof HirExpr.VarRead vr ? vr.var() : m.var();
                    yield (no == a.operand() && nv == m.var())
                            ? a
                            : HirExpr.Annotation.move(nv, no, a.meta());
                }
                yield a.withOperand(no);
            }
            case HirExpr.Block b -> {
                List<HirExpr> ns = rewriteList(b.statements(), fn);
                yield ns == b.statements()
                        ? b
                        : new HirExpr.Block(
                                ns,
                                b.opensNamespaceScope(),
                                b.declaredNames(),
                                b.declaredVars(),
                                b.innerWideningRank(),
                                b.meta());
            }
            case HirExpr.If i -> {
                HirExpr nc = fn.apply(i.cond());
                HirExpr nt = fn.apply(i.thenBranch());
                HirExpr ne = i.elseBranch() != null ? fn.apply(i.elseBranch()) : null;
                yield (nc == i.cond() && nt == i.thenBranch() && ne == i.elseBranch())
                        ? i
                        : new HirExpr.If(nc, nt, ne, i.meta());
            }
            case HirExpr.Match m -> {
                HirExpr ns = fn.apply(m.scrutinee());
                List<HirExpr.MatchArm> narms = null;
                for (int idx = 0; idx < m.arms().size(); idx++) {
                    HirExpr.MatchArm arm = m.arms().get(idx);
                    HirPattern np = arm.pattern().mapChildren(fn);
                    HirExpr ng = arm.guard() != null ? fn.apply(arm.guard()) : null;
                    HirExpr nb = fn.apply(arm.body());
                    if (np != arm.pattern() || ng != arm.guard() || nb != arm.body()) {
                        if (narms == null) {
                            narms = new ArrayList<>(m.arms());
                        }
                        narms.set(
                                idx,
                                new HirExpr.MatchArm(
                                        np,
                                        arm.boundVars(),
                                        ng,
                                        nb,
                                        arm.bodyWideningRank(),
                                        arm.line()));
                    }
                }
                HirExpr.MatchElse ne = m.elseArm();
                if (ne != null) {
                    HirExpr neb = fn.apply(ne.body());
                    if (neb != ne.body()) {
                        ne = new HirExpr.MatchElse(ne.var(), neb, ne.bodyWideningRank(), ne.line());
                    }
                }
                yield (ns == m.scrutinee() && narms == null && ne == m.elseArm())
                        ? m
                        : new HirExpr.Match(
                                ns,
                                m.scrutineeVar(),
                                narms != null ? narms : m.arms(),
                                ne,
                                m.exhaustive(),
                                m.meta());
            }
            case HirExpr.While w -> {
                HirExpr nc = fn.apply(w.cond());
                HirExpr nb = fn.apply(w.body());
                yield (nc == w.cond() && nb == w.body()) ? w : new HirExpr.While(nc, nb, w.meta());
            }
            case HirExpr.For f -> {
                HirExpr ni = f.iterable() != null ? fn.apply(f.iterable()) : null;
                HirExpr.CountedRangeLoop cr = f.countedRange();
                HirExpr.CountedRangeLoop ncr = cr;
                if (cr != null) {
                    HirExpr ns = fn.apply(cr.start());
                    HirExpr ne = fn.apply(cr.end());
                    HirExpr nk = cr.step() != null ? fn.apply(cr.step()) : null;
                    if (ns != cr.start() || ne != cr.end() || nk != cr.step()) {
                        ncr =
                                new HirExpr.CountedRangeLoop(
                                        ns, ne, nk, cr.inclusive(), cr.descending(), cr.elemKind());
                    }
                }
                List<HirExpr> nb = rewriteList(f.body(), fn);
                yield (ni == f.iterable() && ncr == cr && nb == f.body())
                        ? f
                        : new HirExpr.For(
                                ni,
                                f.target(),
                                f.loopVar(),
                                f.bodyDeclaredVars(),
                                nb,
                                f.bodyWideningRank(),
                                f.elemSamTarget(),
                                ncr,
                                f.meta());
            }
            case HirExpr.Try t -> {
                List<HirExpr> ntb = rewriteList(t.tryBody(), fn);
                List<HirExpr.HirCatch> ncs = null;
                for (int idx = 0; idx < t.catches().size(); idx++) {
                    HirExpr.HirCatch cc = t.catches().get(idx);
                    List<HirExpr> ncb = rewriteList(cc.body(), fn);
                    if (ncb != cc.body()) {
                        if (ncs == null) {
                            ncs = new ArrayList<>(t.catches());
                        }
                        ncs.set(
                                idx,
                                new HirExpr.HirCatch(
                                        cc.var(),
                                        cc.target(),
                                        ncb,
                                        cc.declaredVars(),
                                        cc.opensNamespaceScope(),
                                        cc.declaredNames(),
                                        cc.wideningRank(),
                                        cc.line()));
                    }
                }
                List<HirExpr> nfb = rewriteList(t.finallyBody(), fn);
                yield (ntb == t.tryBody() && ncs == null && nfb == t.finallyBody())
                        ? t
                        : new HirExpr.Try(
                                ntb,
                                t.tryDeclaredVars(),
                                t.tryOpensNamespaceScope(),
                                t.tryDeclaredNames(),
                                t.tryWideningRank(),
                                ncs != null ? ncs : t.catches(),
                                nfb,
                                t.finallyDeclaredVars(),
                                t.finallyOpensNamespaceScope(),
                                t.finallyDeclaredNames(),
                                t.finallyNothrow(),
                                t.hasFinally(),
                                t.meta());
            }
            case HirExpr.Parallel p -> {
                List<HirExpr.ParallelBranch> nbrs = null;
                for (int idx = 0; idx < p.branches().size(); idx++) {
                    HirExpr.ParallelBranch br = p.branches().get(idx);
                    HirExpr nv = fn.apply(br.value());
                    if (nv != br.value()) {
                        if (nbrs == null) {
                            nbrs = new ArrayList<>(p.branches());
                        }
                        nbrs.set(idx, new HirExpr.ParallelBranch(br.name(), br.target(), nv));
                    }
                }
                List<HirExpr> njb = rewriteList(p.joinBody(), fn);
                yield (nbrs == null && njb == p.joinBody())
                        ? p
                        : new HirExpr.Parallel(
                                nbrs != null ? nbrs : p.branches(),
                                njb,
                                p.joinDeclaredVars(),
                                p.joinOpensNamespaceScope(),
                                p.joinDeclaredNames(),
                                p.hasJoin(),
                                p.meta());
            }
            case HirExpr.Break b -> {
                HirExpr nv = b.value() != null ? fn.apply(b.value()) : null;
                yield nv == b.value() ? b : new HirExpr.Break(nv, b.meta());
            }
            case HirExpr.Return r -> {
                HirExpr nv = fn.apply(r.value());
                yield nv == r.value() ? r : new HirExpr.Return(nv, r.meta());
            }
            case HirExpr.Throw th -> {
                HirExpr nv = fn.apply(th.value());
                yield nv == th.value()
                        ? th
                        : new HirExpr.Throw(nv, th.isJavaThrowable(), th.meta());
            }
            case HirExpr.Call c -> {
                HirExpr nr = c.receiver() != null ? fn.apply(c.receiver()) : null;
                List<HirCallArg> na = rewriteCallArgs(c.args(), fn);
                yield c.withReceiverAndArgs(nr, na);
            }
            case HirExpr.SelfTailCall c -> {
                List<HirCallArg> na = rewriteCallArgs(c.args(), fn);
                yield na == c.args()
                        ? c
                        : new HirExpr.SelfTailCall(c.functionId(), na, c.binding(), c.meta());
            }
            case HirExpr.MakeOverloadSet m -> {
                List<HirExpr> no = rewriteList(m.operands(), fn);
                yield no == m.operands() ? m : new HirExpr.MakeOverloadSet(no, m.metas(), m.meta());
            }
            case HirExpr.OverloadSelect s -> {
                HirExpr ns = fn.apply(s.set());
                yield ns == s.set()
                        ? s
                        : new HirExpr.OverloadSelect(
                                ns, s.index(), s.signatureKey(), s.exactSet(), s.meta());
            }
            case HirExpr.DirectNew r -> {
                HirExpr nc = fn.apply(r.classRef());
                List<HirExpr> na = rewriteList(r.args(), fn);
                yield (nc == r.classRef() && na == r.args()) ? r : r.withRefAndArgs(nc, na);
            }
            case HirExpr.RecordReuse r -> {
                HirExpr nt = fn.apply(r.target());
                List<HirExpr> na = rewriteList(r.args(), fn);
                yield (nt == r.target() && na == r.args())
                        ? r
                        : new HirExpr.RecordReuse(
                                nt,
                                r.classId(),
                                r.classTypeId(),
                                r.classJvmName(),
                                r.paramKinds(),
                                na,
                                r.meta());
            }
            case HirExpr.Literally l -> {
                HirExpr nb = fn.apply(l.body());
                yield nb == l.body() ? l : new HirExpr.Literally(nb, l.meta());
            }
            case HirExpr.EnumConstRef e -> {
                HirExpr nr = e.receiver() != null ? fn.apply(e.receiver()) : null;
                yield nr == e.receiver()
                        ? e
                        : new HirExpr.EnumConstRef(
                                nr,
                                e.classId(),
                                e.externalEnumJvmName(),
                                e.typeId(),
                                e.enumName(),
                                e.constantName(),
                                e.ordinal(),
                                e.meta());
            }
        };
    }

    static HirExpr withMeta(HirExpr expr, ExprMeta meta) {
        return switch (expr) {
            case HirExpr.Const c -> new HirExpr.Const(c.value(), meta);
            case HirExpr.CoreCollectionRef r ->
                    new HirExpr.CoreCollectionRef(r.collectionKind(), meta);
            case HirExpr.CoreExceptionRef r -> new HirExpr.CoreExceptionRef(meta);
            case HirExpr.VarRead v -> new HirExpr.VarRead(v.var(), meta);
            case HirExpr.NameRead n ->
                    new HirExpr.NameRead(n.name(), n.finalBinding(), n.definitelyDefined(), meta);
            case HirExpr.ThisRef t -> new HirExpr.ThisRef(t.var(), t.enclosingClassId(), meta);
            case HirExpr.RecurseRef r -> new HirExpr.RecurseRef(r.var(), meta);
            case HirExpr.Def d -> new HirExpr.Def(d.name(), d.target(), d.var(), d.value(), meta);
            case HirExpr.VarAssign a ->
                    new HirExpr.VarAssign(
                            a.var(), a.operator(), a.value(), a.targetText(), a.valueText(), meta);
            case HirExpr.NameAssign a ->
                    new HirExpr.NameAssign(
                            a.name(), a.operator(), a.value(), a.targetText(), a.valueText(), meta);
            case HirExpr.FieldSet s -> s.withMeta(meta);
            case HirExpr.FieldGet g -> g.withMeta(meta);
            case HirExpr.Intrinsic in ->
                    new HirExpr.Intrinsic(in.op(), in.receiver(), in.args(), meta);
            case HirExpr.TensorFusedKernel fk ->
                    new HirExpr.TensorFusedKernel(
                            fk.dtypeName(), fk.steps(), fk.inputs(), fk.reuseFirstUnique(), meta);
            case HirExpr.Unary u -> new HirExpr.Unary(u.op(), u.operand(), u.operandText(), meta);
            case HirExpr.Binary b ->
                    new HirExpr.Binary(
                            b.op(), b.left(), b.right(), b.leftText(), b.rightText(), meta);
            case HirExpr.Logic l ->
                    new HirExpr.Logic(l.op(), l.left(), l.right(), l.rightNarrowed(), meta);
            case HirExpr.Is i ->
                    new HirExpr.Is(
                            i.left(),
                            i.builtin(),
                            i.target(),
                            i.intersectionTargets(),
                            i.descriptor(),
                            meta);
            case HirExpr.As a ->
                    new HirExpr.As(a.left(), a.target(), a.samTarget(), a.targetDescriptor(), meta);
            case HirExpr.Coerce c -> c.withMeta(meta);
            case HirExpr.Annotation a -> a.withMeta(meta);
            case HirExpr.Block b ->
                    new HirExpr.Block(
                            b.statements(),
                            b.opensNamespaceScope(),
                            b.declaredNames(),
                            b.declaredVars(),
                            b.innerWideningRank(),
                            meta);
            case HirExpr.If i -> new HirExpr.If(i.cond(), i.thenBranch(), i.elseBranch(), meta);
            case HirExpr.Match m ->
                    new HirExpr.Match(
                            m.scrutinee(),
                            m.scrutineeVar(),
                            m.arms(),
                            m.elseArm(),
                            m.exhaustive(),
                            meta);
            case HirExpr.While w -> new HirExpr.While(w.cond(), w.body(), meta);
            case HirExpr.For f ->
                    new HirExpr.For(
                            f.iterable(),
                            f.target(),
                            f.loopVar(),
                            f.bodyDeclaredVars(),
                            f.body(),
                            f.bodyWideningRank(),
                            f.elemSamTarget(),
                            f.countedRange(),
                            meta);
            case HirExpr.Try t ->
                    new HirExpr.Try(
                            t.tryBody(),
                            t.tryDeclaredVars(),
                            t.tryOpensNamespaceScope(),
                            t.tryDeclaredNames(),
                            t.tryWideningRank(),
                            t.catches(),
                            t.finallyBody(),
                            t.finallyDeclaredVars(),
                            t.finallyOpensNamespaceScope(),
                            t.finallyDeclaredNames(),
                            t.finallyNothrow(),
                            t.hasFinally(),
                            meta);
            case HirExpr.Parallel p ->
                    new HirExpr.Parallel(
                            p.branches(),
                            p.joinBody(),
                            p.joinDeclaredVars(),
                            p.joinOpensNamespaceScope(),
                            p.joinDeclaredNames(),
                            p.hasJoin(),
                            meta);
            case HirExpr.Break b -> new HirExpr.Break(b.value(), meta);
            case HirExpr.Continue c -> new HirExpr.Continue(meta);
            case HirExpr.Return r -> new HirExpr.Return(r.value(), meta);
            case HirExpr.Throw th -> new HirExpr.Throw(th.value(), th.isJavaThrowable(), meta);
            case HirExpr.Call c -> new HirExpr.Call(c.target(), c.receiver(), c.args(), meta);
            case HirExpr.SelfTailCall c ->
                    new HirExpr.SelfTailCall(c.functionId(), c.args(), c.binding(), meta);
            case HirExpr.MakeOverloadSet m ->
                    new HirExpr.MakeOverloadSet(m.operands(), m.metas(), meta);
            case HirExpr.OverloadSelect s ->
                    new HirExpr.OverloadSelect(
                            s.set(), s.index(), s.signatureKey(), s.exactSet(), meta);
            case HirExpr.FunctionRef f -> new HirExpr.FunctionRef(f.functionId(), meta);
            case HirExpr.ClassExpr c -> new HirExpr.ClassExpr(c.classId(), c.typeRefVars(), meta);
            case HirExpr.InterfaceExpr i ->
                    new HirExpr.InterfaceExpr(i.interfaceId(), i.typeRefVars(), meta);
            case HirExpr.DirectNew r -> r.withMeta(meta);
            case HirExpr.RecordReuse r ->
                    new HirExpr.RecordReuse(
                            r.target(),
                            r.classId(),
                            r.classTypeId(),
                            r.classJvmName(),
                            r.paramKinds(),
                            r.args(),
                            meta);
            case HirExpr.Literally l -> new HirExpr.Literally(l.body(), meta);
            case HirExpr.EnumConstRef e ->
                    new HirExpr.EnumConstRef(
                            e.receiver(),
                            e.classId(),
                            e.externalEnumJvmName(),
                            e.typeId(),
                            e.enumName(),
                            e.constantName(),
                            e.ordinal(),
                            meta);
        };
    }
}
