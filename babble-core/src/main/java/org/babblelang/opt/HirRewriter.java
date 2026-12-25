package org.babblelang.opt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.babblelang.ir.hir.HirCallArg;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.HirParam;
import org.babblelang.ir.hir.HirPattern;
import org.babblelang.ir.hir.HirStaticBlock;

/**
 * Copy-on-write structural rewriter over immutable {@link HirExpr} and {@link HirModule} trees
 * (BIP014-I2).
 *
 * <p>Only allocates new record instances along rewritten paths; unchanged subtrees are shared by
 * reference.
 */
public final class HirRewriter {
    private HirRewriter() {}

    /**
     * Rewrites all children of {@code expr} using {@code transform}, returning {@code expr} itself
     * if none changed.
     */
    public static HirExpr rewriteChildren(HirExpr expr, UnaryOperator<HirExpr> transform) {
        return expr == null ? null : expr.mapChildren(transform);
    }

    public static HirPattern rewritePattern(HirPattern pattern, UnaryOperator<HirExpr> transform) {
        return pattern == null ? null : pattern.mapChildren(transform);
    }

    public static List<HirExpr> rewriteList(List<HirExpr> list, UnaryOperator<HirExpr> transform) {
        List<HirExpr> copy = null;
        for (int i = 0; i < list.size(); i++) {
            HirExpr old = list.get(i);
            HirExpr nw = transform.apply(old);
            if (nw != old) {
                if (copy == null) {
                    copy = new ArrayList<>(list);
                }
                copy.set(i, nw);
            }
        }
        return copy != null ? copy : list;
    }

    public static List<HirCallArg> rewriteCallArgs(
            List<HirCallArg> list, UnaryOperator<HirExpr> transform) {
        List<HirCallArg> copy = null;
        for (int i = 0; i < list.size(); i++) {
            HirCallArg old = list.get(i);
            HirExpr nw = transform.apply(old.value());
            if (nw != old.value()) {
                if (copy == null) {
                    copy = new ArrayList<>(list);
                }
                copy.set(i, old.withValue(nw));
            }
        }
        return copy != null ? copy : list;
    }

    public static List<HirParam> rewriteParams(
            List<HirParam> params, UnaryOperator<HirExpr> transform) {
        List<HirParam> copy = null;
        for (int i = 0; i < params.size(); i++) {
            HirParam old = params.get(i);
            if (old.defaultValue() != null) {
                HirExpr nw = transform.apply(old.defaultValue());
                if (nw != old.defaultValue()) {
                    if (copy == null) {
                        copy = new ArrayList<>(params);
                    }
                    copy.set(i, old.withDefaultValue(nw));
                }
            }
        }
        return copy != null ? copy : params;
    }

    public static HirExpr withMeta(HirExpr expr, org.babblelang.ir.hir.ExprMeta meta) {
        return expr == null ? null : expr.withMeta(meta);
    }

    /** Unwraps single-expression transparent blocks (no scope, no locals, no inner widening). */
    public static HirExpr unwrapTransparent(HirExpr expr) {
        while (expr instanceof HirExpr.Block b && b.isTransparentSingleExpr()) {
            expr = b.statements().get(0);
        }
        return expr;
    }

    /** Rewriter callback invoked for each statement list in a {@link HirModule}. */
    @FunctionalInterface
    public interface BodyRewriter {
        /**
         * @param ownerMethodId HIR owner id ({@code 0} for top-level, {@code fn.id()} for
         *     functions, {@code cls.id()} / {@code iface.id()} for types)
         * @param currentFnId {@code fn.id()} inside a function body, {@code -1} elsewhere
         * @param statements statement list to rewrite
         */
        List<HirExpr> rewrite(int ownerMethodId, int currentFnId, List<HirExpr> statements);
    }

    /**
     * Applies a statement-list rewriter across every body and parameter default in {@code module}.
     */
    public static HirModule rewriteModuleBodies(
            HirModule module, UnaryOperator<List<HirExpr>> stmtListRewriter) {
        return rewriteModule(
                module,
                (ownerId, fnId, stmts) -> stmtListRewriter.apply(stmts),
                ex -> {
                    List<HirExpr> r = stmtListRewriter.apply(List.of(ex));
                    return r.size() == 1 ? r.get(0) : ex;
                },
                module::nextVarId);
    }

    /**
     * General copy-on-write module rewriter used across HIR optimization passes (BIP027-I2),
     * avoiding duplicated traversal of top-level statements, functions, classes, interfaces, and
     * static blocks.
     */
    public static HirModule rewriteModule(
            HirModule module,
            BodyRewriter bodyRewriter,
            UnaryOperator<HirExpr> paramDefaultRewriter,
            java.util.function.IntSupplier nextVarIdSupplier) {
        List<HirExpr> newTop = bodyRewriter.rewrite(0, -1, module.topLevelStatements());
        boolean changed = newTop != module.topLevelStatements();

        Map<Integer, HirFunction> newFns = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirFunction> e : module.functions().entrySet()) {
            HirFunction fn = e.getValue();
            List<HirParam> np =
                    paramDefaultRewriter != null
                            ? rewriteParams(fn.params(), paramDefaultRewriter)
                            : fn.params();
            List<HirExpr> nb = bodyRewriter.rewrite(fn.id(), fn.id(), fn.body());
            if (np != fn.params() || nb != fn.body()) {
                changed = true;
                fn = fn.withParamsAndBody(np, nb);
            }
            newFns.put(e.getKey(), fn);
        }

        Map<Integer, HirClass> newClasses = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirClass> e : module.classes().entrySet()) {
            HirClass cls = e.getValue();
            List<HirParam> np =
                    paramDefaultRewriter != null
                            ? rewriteParams(cls.params(), paramDefaultRewriter)
                            : cls.params();
            List<HirExpr> nb = bodyRewriter.rewrite(cls.id(), -1, cls.body());
            List<org.babblelang.ir.hir.HirConstructor> newCtors = cls.constructors();
            boolean ctorsChanged = false;
            if (!cls.constructors().isEmpty()) {
                List<org.babblelang.ir.hir.HirConstructor> ctorsCopy =
                        new ArrayList<>(cls.constructors().size());
                for (org.babblelang.ir.hir.HirConstructor ctor : cls.constructors()) {
                    List<HirParam> cnp =
                            paramDefaultRewriter != null
                                    ? rewriteParams(ctor.params(), paramDefaultRewriter)
                                    : ctor.params();
                    List<HirExpr> cPre =
                            bodyRewriter.rewrite(ctor.ownerId(), -1, ctor.preDelegateBody());
                    List<HirCallArg> cDel = ctor.delegateArgs();
                    if (!cDel.isEmpty()) {
                        List<HirCallArg> delCopy = null;
                        for (int di = 0; di < cDel.size(); di++) {
                            HirCallArg da = cDel.get(di);
                            List<HirExpr> rw =
                                    bodyRewriter.rewrite(ctor.ownerId(), -1, List.of(da.value()));
                            HirExpr nv = rw.size() == 1 ? rw.get(0) : da.value();
                            if (nv != da.value()) {
                                if (delCopy == null) {
                                    delCopy = new ArrayList<>(cDel);
                                }
                                delCopy.set(di, da.withValue(nv));
                            }
                        }
                        if (delCopy != null) {
                            cDel = delCopy;
                        }
                    }
                    List<HirExpr> cBody = bodyRewriter.rewrite(ctor.ownerId(), -1, ctor.body());
                    if (cnp != ctor.params()
                            || cPre != ctor.preDelegateBody()
                            || cDel != ctor.delegateArgs()
                            || cBody != ctor.body()) {
                        ctorsChanged = true;
                        ctorsCopy.add(ctor.withBodies(cnp, cPre, cDel, cBody));
                    } else {
                        ctorsCopy.add(ctor);
                    }
                }
                if (ctorsChanged) {
                    newCtors = ctorsCopy;
                }
            }
            HirStaticBlock ns = cls.staticBlock();
            if (ns != null) {
                List<HirExpr> nsb = bodyRewriter.rewrite(cls.id(), -1, ns.body());
                if (nsb != ns.body()) {
                    ns = ns.withBody(nsb);
                }
            }
            org.babblelang.ir.hir.HirEnumInfo ne = cls.enumInfo();
            if (ne != null) {
                int cid = cls.id();
                ne =
                        ne.rewriteInits(init -> {
                            List<HirExpr> res = bodyRewriter.rewrite(cid, -1, List.of(init));
                            return res.size() == 1 ? res.get(0) : init;
                        });
            }
            if (np != cls.params()
                    || nb != cls.body()
                    || ctorsChanged
                    || ns != cls.staticBlock()
                    || ne != cls.enumInfo()) {
                changed = true;
                cls = cls.withBodyAndStatic(np, nb, newCtors, ns);
                if (ne != cls.enumInfo()) {
                    cls = cls.withEnumInfo(ne);
                }
            }
            newClasses.put(e.getKey(), cls);
        }

        Map<Integer, HirInterface> newIfaces = new LinkedHashMap<>();
        for (Map.Entry<Integer, HirInterface> e : module.interfaces().entrySet()) {
            HirInterface iface = e.getValue();
            List<HirExpr> nb = bodyRewriter.rewrite(iface.id(), -1, iface.body());
            HirStaticBlock ns = iface.staticBlock();
            if (ns != null) {
                List<HirExpr> nsb = bodyRewriter.rewrite(iface.id(), -1, ns.body());
                if (nsb != ns.body()) {
                    ns = ns.withBody(nsb);
                }
            }
            if (nb != iface.body() || ns != iface.staticBlock()) {
                changed = true;
                iface = iface.withBodyAndStatic(nb, ns);
            }
            newIfaces.put(e.getKey(), iface);
        }

        if (!changed) {
            return module;
        }
        return module.withUpdates(
                newTop,
                newFns,
                newClasses,
                newIfaces,
                nextVarIdSupplier.getAsInt(),
                module.nextOwnerId());
    }
}
