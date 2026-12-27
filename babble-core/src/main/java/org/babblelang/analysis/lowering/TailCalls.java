package org.babblelang.analysis.lowering;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.IntPredicate;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.typed.LoopId;
import org.babblelang.analysis.typed.LoweringSink;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedLoweringData;
import org.babblelang.analysis.typed.TypedParam;
import org.babblelang.analysis.typed.TypedProgramTree;
import org.babblelang.analysis.typed.TypedTreeWalk;
import org.babblelang.analysis.typed.TypedTypeDecl;
import org.babblelang.common.SourceSpan;

/**
 * AST-free self-tail-call and non-terminating loop/recursion detector over {@link TypedProgramTree}
 * ({@code BIP024-D1}–{@code D8}, {@code BIP053-I1}).
 */
public final class TailCalls {
    public static final String FOREVER_HINT =
            ". If this is intended, wrap the expression with forever (...)";

    private final TypedProgramTree tree;
    private final TypedLoweringData lowering;
    private final LoweringSink sink;
    private final IntPredicate callableNothrow;
    private final IntPredicate loopNothrow;
    private final BiConsumer<String, SourceSpan> error;

    private TailCalls(
            TypedProgramTree tree,
            LoweringSink sink,
            IntPredicate callableNothrow,
            IntPredicate loopNothrow,
            BiConsumer<String, SourceSpan> error) {
        this.tree = tree;
        this.lowering = tree.lowering();
        this.sink = sink != null ? sink : LoweringSink.NOOP;
        this.callableNothrow = callableNothrow;
        this.loopNothrow = loopNothrow;
        this.error = error;
    }

    private record PendingError(String message, SourceSpan span) {}

    public static void publish(
            TypedProgramTree tree,
            LoweringSink sink,
            IntPredicate callableNothrow,
            IntPredicate loopNothrow,
            BiConsumer<String, SourceSpan> error) {
        List<PendingError> pending = new ArrayList<>();
        TailCalls tc =
                new TailCalls(
                        tree,
                        sink,
                        callableNothrow,
                        loopNothrow,
                        (msg, span) -> pending.add(new PendingError(msg, span)));
        for (TypedCallable callable : tree.callables()) {
            if (callable.isFunction()) {
                tc.function(callable);
            }
            for (TypedParam p : callable.params()) {
                tc.scanLoops(p.defaultValue());
            }
            tc.scanLoops(callable.body());
        }
        for (TypedExpr stmt : tree.topLevelStatements()) {
            tc.scanLoops(stmt);
        }
        for (TypedTypeDecl decl : tree.types()) {
            for (TypedExpr stmt : decl.bodyStatements()) {
                tc.scanLoops(stmt);
            }
            for (TypedExpr stmt : decl.staticStatements()) {
                tc.scanLoops(stmt);
            }
        }
        pending.sort(
                java.util.Comparator.comparingInt((PendingError e) -> e.span().line())
                        .thenComparingInt(e -> e.span().column())
                        .thenComparing(PendingError::message));
        for (PendingError e : pending) {
            error.accept(e.message(), e.span());
        }
    }

    private void function(TypedCallable fn) {
        if (fn.isInterfaceMember() || fn.body() == null) {
            return;
        }
        TypedExpr rawBody = fn.body();
        TypedExpr innerBody = rawBody instanceof TypedExpr.Widen w ? w.expr() : rawBody;
        boolean bodyClean =
                !(rawBody instanceof TypedExpr.Widen)
                        && lowering.samTarget(innerBody.nodeId()) == null
                        && lowering.checkedType(innerBody.nodeId()) == null;
        walkBlock(fn, rawBody, bodyClean, false);
        TypedExpr tail = lastExpression(rawBody);
        if (tail != null
                && alwaysRecurses(tail)
                && !returnsOtherwise(fn.body())
                && !acknowledged(tail)
                && !acknowledgedReturn(fn.body())
                && callableNothrow.test(fn.id())) {
            String name = fn.displayName();
            error.accept(
                    "Recursion without a base case: "
                            + (name != null ? name : "function")
                            + FOREVER_HINT,
                    tail.span());
        }
    }

    private void scanLoops(TypedExpr expr) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return;
        }
        if (expr instanceof TypedExpr.While wh) {
            if (isTrue(wh.condition())
                    && !exits(wh.body(), wh.loopId())
                    && loopNothrow.test(wh.nodeId())
                    && !wh.foreverAcknowledged()) {
                error.accept("Loop without an exit: while true" + FOREVER_HINT, wh.span());
            }
        }
        TypedTreeWalk.forEachChild(expr, this::scanLoops);
    }

    private static TypedExpr lastExpression(TypedExpr expr) {
        if (expr instanceof TypedExpr.Widen w) {
            expr = w.expr();
        }
        if (expr instanceof TypedExpr.Block blk) {
            List<TypedExpr> stmts = blk.statements();
            return stmts.isEmpty() ? null : stmts.get(stmts.size() - 1);
        }
        return expr;
    }

    private boolean alwaysRecurses(TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case TypedExpr.CallBabble cb -> lowering.isSelfTailCall(cb.nodeId());
            case TypedExpr.CallMethod cm -> lowering.isSelfTailCall(cm.nodeId());
            case TypedExpr.InvokeValue iv -> lowering.isSelfTailCall(iv.nodeId());
            case TypedExpr.Block b -> {
                TypedExpr last = lastExpression(b);
                yield last != null && alwaysRecurses(last);
            }
            case TypedExpr.If i -> {
                TypedExpr thenE = lastExpression(i.thenBranch());
                if (thenE == null || !alwaysRecurses(thenE)) {
                    yield false;
                }
                TypedExpr elseE =
                        i.elseBranch() instanceof TypedExpr.If nested
                                ? nested
                                : lastExpression(i.elseBranch());
                yield elseE != null && alwaysRecurses(elseE);
            }
            case TypedExpr.NullCoalesce nc ->
                    nc.left().type() == org.babblelang.analysis.model.Type.NULL
                            && alwaysRecurses(nc.right());
            case TypedExpr.Match m -> {
                for (TypedExpr.TypedMatchArm arm : m.arms()) {
                    TypedExpr armLast = lastExpression(arm.body());
                    if (armLast == null || !alwaysRecurses(armLast)) {
                        yield false;
                    }
                }
                if (m.elseArm() != null) {
                    TypedExpr elseLast = lastExpression(m.elseArm().body());
                    yield elseLast != null && alwaysRecurses(elseLast);
                }
                yield !m.arms().isEmpty();
            }
            case TypedExpr.Return r -> alwaysRecurses(r.value());
            case TypedExpr.Forever f -> alwaysRecurses(f.body());
            case TypedExpr.Literally lit -> alwaysRecurses(lit.body());
            default -> false;
        };
    }

    private static boolean acknowledged(TypedExpr expr) {
        if (expr == null) {
            return false;
        }
        return switch (expr) {
            case TypedExpr.Forever ignored -> true;
            case TypedExpr.Literally lit -> acknowledged(lit.body());
            case TypedExpr.Block b -> {
                TypedExpr last = lastExpression(b);
                yield last != null && acknowledged(last);
            }
            case TypedExpr.If i -> {
                TypedExpr thenE = lastExpression(i.thenBranch());
                if (thenE != null && acknowledged(thenE)) {
                    yield true;
                }
                TypedExpr elseE =
                        i.elseBranch() instanceof TypedExpr.If nested
                                ? nested
                                : lastExpression(i.elseBranch());
                yield elseE != null && acknowledged(elseE);
            }
            case TypedExpr.NullCoalesce nc -> acknowledged(nc.right());
            case TypedExpr.Match m -> {
                for (TypedExpr.TypedMatchArm arm : m.arms()) {
                    TypedExpr armLast = lastExpression(arm.body());
                    if (armLast != null && acknowledged(armLast)) {
                        yield true;
                    }
                }
                if (m.elseArm() != null) {
                    TypedExpr elseLast = lastExpression(m.elseArm().body());
                    yield elseLast != null && acknowledged(elseLast);
                }
                yield false;
            }
            case TypedExpr.Return r -> acknowledged(r.value());
            default -> false;
        };
    }

    private static boolean acknowledgedReturn(TypedExpr expr) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return false;
        }
        if (expr instanceof TypedExpr.Return r && acknowledged(r.value())) {
            return true;
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && acknowledgedReturn(child)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private boolean returnsOtherwise(TypedExpr expr) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return false;
        }
        if (expr instanceof TypedExpr.Return r && !alwaysRecurses(r.value())) {
            return true;
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && returnsOtherwise(child)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private static boolean isTrue(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur instanceof TypedExpr.Block b && b.statements().size() == 1) {
            cur = b.statements().get(0);
        }
        return cur instanceof TypedExpr.Literal lit
                && lit.kind() == TypedExpr.LiteralKind.BOOL
                && Boolean.TRUE.equals(lit.value());
    }

    private static boolean exits(TypedExpr expr, LoopId targetLoop) {
        if (expr == null
                || expr instanceof TypedExpr.Lambda
                || expr instanceof TypedExpr.TypeDeclExpr) {
            return false;
        }
        if (expr instanceof TypedExpr.Return) {
            return true;
        }
        if (expr instanceof TypedExpr.Break brk
                && (targetLoop == null
                        || brk.targetLoop() == null
                        || targetLoop.equals(brk.targetLoop()))) {
            return true;
        }
        boolean[] found = {false};
        TypedTreeWalk.forEachChild(
                expr,
                child -> {
                    if (!found[0] && exits(child, targetLoop)) {
                        found[0] = true;
                    }
                });
        return found[0];
    }

    private void walkBlock(TypedCallable fn, TypedExpr expr, boolean tail, boolean inHandler) {
        if (expr == null) {
            return;
        }
        boolean clean = tail && isCleanNode(expr);
        if (expr instanceof TypedExpr.Block blk) {
            List<TypedExpr> stmts = blk.statements();
            int lastIdx = stmts.size() - 1;
            for (int i = 0; i < stmts.size(); i++) {
                walkStatement(fn, stmts.get(i), clean && i == lastIdx, inHandler);
            }
            return;
        }
        walkStatement(fn, expr, clean, inHandler);
    }

    private void walkStatement(TypedCallable fn, TypedExpr expr, boolean tail, boolean inHandler) {
        if (expr == null) {
            return;
        }
        boolean clean = tail && isCleanNode(expr);
        switch (expr) {
            case TypedExpr.Block b -> walkBlock(fn, b, clean, inHandler);
            case TypedExpr.If i -> {
                walkBlock(fn, i.thenBranch(), clean, inHandler);
                if (i.elseBranch() instanceof TypedExpr.If nested) {
                    walkStatement(fn, nested, clean, inHandler);
                } else if (i.elseBranch() != null) {
                    walkBlock(fn, i.elseBranch(), clean, inHandler);
                }
            }
            case TypedExpr.NullCoalesce nc -> {
                walkStatement(fn, nc.left(), false, inHandler);
                walkStatement(
                        fn,
                        nc.right(),
                        clean && !(nc.right() instanceof TypedExpr.Widen),
                        inHandler);
            }
            case TypedExpr.Match m -> {
                for (TypedExpr.TypedMatchArm arm : m.arms()) {
                    walkBlock(
                            fn,
                            arm.body(),
                            clean && !(arm.body() instanceof TypedExpr.Widen),
                            inHandler);
                }
                if (m.elseArm() != null) {
                    walkBlock(
                            fn,
                            m.elseArm().body(),
                            clean && !(m.elseArm().body() instanceof TypedExpr.Widen),
                            inHandler);
                }
            }
            case TypedExpr.While w -> walkBlock(fn, w.body(), false, inHandler);
            case TypedExpr.For f -> walkBlock(fn, f.body(), false, inHandler);
            case TypedExpr.Try t -> {
                walkBlock(fn, t.tryBody(), false, true);
                boolean hasFinally = t.finallyBody() != null;
                for (TypedExpr.TypedCatch cc : t.catches()) {
                    walkBlock(fn, cc.body(), clean && !hasFinally, inHandler || hasFinally);
                }
                if (hasFinally) {
                    walkBlock(fn, t.finallyBody(), false, true);
                }
            }
            case TypedExpr.Parallel p -> {
                for (TypedExpr.ParallelBranch b : p.branches()) {
                    walkStatement(fn, b.value(), false, true);
                }
                if (p.joinBlock() != null) {
                    walkBlock(fn, p.joinBlock(), clean, inHandler);
                }
            }
            case TypedExpr.Return r -> walkStatement(fn, r.value(), !inHandler, inHandler);
            case TypedExpr.Forever f -> walkStatement(fn, f.body(), clean, inHandler);
            case TypedExpr.Literally lit -> walkStatement(fn, lit.body(), clean, inHandler);
            case TypedExpr.Widen w ->
                    walkStatement(
                            fn, w.expr(), false,
                            inHandler); // widened value cannot be a self tail call
            case TypedExpr.CallBabble cb -> {
                if (clean && isSelfTailBabble(fn, cb)) {
                    markTail(cb);
                }
            }
            case TypedExpr.CallMethod cm -> {
                if (clean && isSelfTailMethod(fn, cm)) {
                    markTail(cm);
                }
            }
            case TypedExpr.InvokeValue iv -> {
                if (clean && isSelfTailInvoke(fn, iv)) {
                    markTail(iv);
                }
            }
            default -> {}
        }
    }

    private void markTail(TypedExpr call) {
        lowering.markSelfTailCall(call.nodeId());
        sink.onSelfTailCall(call.astOrigin());
    }

    private boolean isCleanNode(TypedExpr expr) {
        if (expr instanceof TypedExpr.Widen) {
            return false;
        }
        int nid = expr.nodeId();
        return lowering.numericWidening(nid) == 0
                && lowering.checkedType(nid) == null
                && lowering.samTarget(nid) == null;
    }

    private boolean isSelfTailBabble(TypedCallable fn, TypedExpr.CallBabble cb) {
        if (cb.isDelegatingThis()) {
            return false;
        }
        boolean callsSelf =
                cb.targetCallableId() == fn.id()
                        || cb.calleeExpr() instanceof TypedExpr.RecurseRef
                        || lowering.babbleCallTarget(cb.nodeId()) == fn.id();
        return callsSelf && bindsStatically(fn, cb.nodeId(), cb.args(), cb.argBinding());
    }

    private boolean isSelfTailMethod(TypedCallable fn, TypedExpr.CallMethod cm) {
        if (cm.safeNull() || cm.isStatic()) {
            return false;
        }
        boolean callsSelf =
                cm.receiver() instanceof TypedExpr.ThisRef
                        && fn.ownerTypeDeclId() >= 0
                        && !fn.isStaticMethod()
                        && fn.memberName() != null
                        && fn.memberName().equals(cm.methodName())
                        && (cm.targetCallableId() == fn.id()
                                || (cm.targetCallableId() < 0
                                        && lowering.babbleCallTarget(cm.nodeId()) == fn.id()));
        return callsSelf && bindsStatically(fn, cm.nodeId(), cm.args(), cm.argBinding());
    }

    private boolean isSelfTailInvoke(TypedCallable fn, TypedExpr.InvokeValue iv) {
        if (iv.checkedType() != null) {
            return false;
        }
        boolean callsSelf =
                iv.calleeExpr() instanceof TypedExpr.RecurseRef
                        || lowering.babbleCallTarget(iv.nodeId()) == fn.id()
                        || (iv.calleeExpr() instanceof TypedExpr.VarRef vr
                                && tree.boundCallableId(vr.binding()) == fn.id());
        return callsSelf && bindsStatically(fn, iv.nodeId(), iv.args(), iv.argBinding());
    }

    private boolean bindsStatically(
            TypedCallable fn,
            int callNodeId,
            List<TypedExpr.CallArg> args,
            LoweringTargets.ArgumentBinding binding) {
        if (fn.restIndex() >= 0) {
            return false;
        }
        for (TypedExpr.CallArg a : args) {
            if (a.isSpread()) {
                return false;
            }
        }
        if (binding != null || lowering.argumentBinding(callNodeId) != null) {
            return true;
        }
        for (TypedExpr.CallArg a : args) {
            if (a.namedParam() != null) {
                return false;
            }
        }
        return args.size() == fn.params().size();
    }
}
