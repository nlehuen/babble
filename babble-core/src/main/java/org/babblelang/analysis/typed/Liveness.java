package org.babblelang.analysis.typed;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import org.babblelang.analysis.model.Type;

/**
 * Backward live-variable analysis over {@link TypedExpr} ({@code BIP053-I2} §4.6, §5.3 rule 9).
 *
 * <p>Computes, for every {@link TypedExpr#nodeId()} in a callable or top-level statement list, the
 * set of {@link BindingId}s that may be read on some path after that expression (including loop
 * back-edges, {@code break}/{@code continue}, transitive lambda/local-type captures, and
 * exceptional edges into enclosing {@code catch} and {@code finally} handlers).
 */
public final class Liveness {

    /** Immutable query view of a completed backward liveness pass. */
    public static final class Result {
        public static final Result EMPTY = new Result(Map.of(), List.of(), Map.of(), new BitSet());

        private final List<BindingId> bindings;
        private final Map<Integer, BitSet> liveAfterExpr;
        private final BitSet entryLive;

        Result(
                Map<BindingId, Integer> slots,
                List<BindingId> bindings,
                Map<Integer, BitSet> liveAfterExpr,
                BitSet entryLive) {

            this.bindings = bindings;
            this.liveAfterExpr = liveAfterExpr;
            this.entryLive = entryLive;
        }

        /** Returns {@code true} iff liveness was recorded for {@code exprNodeId}. */
        public boolean hasNode(int exprNodeId) {
            return liveAfterExpr.containsKey(exprNodeId);
        }

        /** Returns {@code true} iff {@code binding} may be read after {@code exprNodeId}. */
        public boolean isLiveAfter(int exprNodeId, BindingId binding) {
            return binding != null && liveBindingsAfter(exprNodeId).contains(binding);
        }

        /** Returns all bindings live after {@code exprNodeId}. */
        public Set<BindingId> liveBindingsAfter(int exprNodeId) {
            return decodeBindings(liveAfterExpr.get(exprNodeId));
        }

        /** Returns the bindings live at entry to the analyzed body. */
        public Set<BindingId> entryLiveBindings() {
            return decodeBindings(entryLive);
        }

        private Set<BindingId> decodeBindings(BitSet bits) {
            if (bits == null || bits.isEmpty()) {
                return Set.of();
            }
            Set<BindingId> out = new LinkedHashSet<>();
            for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
                out.add(bindings.get(i));
            }
            return Collections.unmodifiableSet(out);
        }
    }

    private static final class LoopTargets {

        final BitSet breakLive;
        BitSet continueLive;

        /** How many {@code finally} blocks enclose the loop: a jump to it doesn't run those. */
        final int enclosingFinallies;

        LoopTargets(BitSet breakLive, BitSet continueLive, int enclosingFinallies) {
            this.breakLive = breakLive;
            this.continueLive = continueLive;
            this.enclosingFinallies = enclosingFinallies;
        }
    }

    private record ActiveFinally(TypedExpr body, BitSet outerThrowLive) {}

    private final TypedProgramTree tree;
    private final IntFunction<Set<BindingId>> namedByCallable;
    private final IntFunction<Set<BindingId>> namedByType;
    private final Map<BindingId, Integer> slots = new HashMap<>();
    private final List<BindingId> bindings = new ArrayList<>();
    private final Map<Integer, BitSet> liveAfterExpr = new HashMap<>();
    private final Map<LoopId, LoopTargets> loopsById = new HashMap<>();
    private final Deque<LoopTargets> loopStack = new ArrayDeque<>();
    private final Deque<ActiveFinally> finallyStack = new ArrayDeque<>();
    private BitSet throwLive = new BitSet();

    private Liveness(TypedProgramTree tree) {
        this(tree, id -> Set.of(), id -> Set.of());
    }

    private Liveness(
            TypedProgramTree tree,
            IntFunction<Set<BindingId>> namedByCallable,
            IntFunction<Set<BindingId>> namedByType) {
        this.tree = tree;
        this.namedByCallable = namedByCallable;
        this.namedByType = namedByType;
    }

    /** Analyzes a single callable body. */
    public static Result analyze(TypedProgramTree tree, TypedCallable callable) {
        if (callable == null || callable.body() == null) {
            return Result.EMPTY;
        }
        return analyzeExpr(tree, callable.body());
    }

    /** Analyzes a top-level statement sequence. */
    public static Result analyzeTopLevel(TypedProgramTree tree) {
        return analyzeTopLevel(tree, id -> Set.of(), id -> Set.of());
    }

    /**
     * Analyzes a top-level statement sequence, given the module definitions that a callable and a
     * type declaration name: they aren't among the captured bindings, but using the callable or the
     * type uses them.
     */
    public static Result analyzeTopLevel(
            TypedProgramTree tree,
            IntFunction<Set<BindingId>> namedByCallable,
            IntFunction<Set<BindingId>> namedByType) {
        if (tree == null || tree.topLevelStatements().isEmpty()) {
            return Result.EMPTY;
        }
        Liveness pass = new Liveness(tree, namedByCallable, namedByType);
        return pass.statements(tree.topLevelStatements());
    }

    /** Analyzes an ordered statement sequence. */
    public static Result analyzeStatements(TypedProgramTree tree, List<TypedExpr> stmts) {
        if (tree == null || stmts == null || stmts.isEmpty()) {
            return Result.EMPTY;
        }
        return new Liveness(tree).statements(stmts);
    }

    private Result statements(List<TypedExpr> stmts) {
        BitSet live = new BitSet();
        for (int i = stmts.size() - 1; i >= 0; i--) {
            live = transfer(stmts.get(i), live);
        }
        return buildResult(live);
    }

    /** Analyzes a single expression (useful for unit tests and ad-hoc bodies). */
    public static Result analyzeExpr(TypedProgramTree tree, TypedExpr expr) {
        if (expr == null) {
            return Result.EMPTY;
        }
        Liveness pass = new Liveness(tree);
        BitSet entry = pass.transfer(expr, new BitSet());
        return pass.buildResult(entry);
    }

    private Result buildResult(BitSet entryLive) {
        return new Result(slots, bindings, liveAfterExpr, entryLive);
    }

    private int slotOf(BindingId binding) {
        Integer existing = slots.get(binding);
        if (existing != null) {
            return existing;
        }
        int idx = bindings.size();
        slots.put(binding, idx);
        bindings.add(binding);
        return idx;
    }

    private void use(BitSet set, BindingId binding) {
        if (binding != null) {
            set.set(slotOf(binding));
        }
    }

    private void useAll(BitSet set, Collection<BindingId> ids) {
        if (ids != null) {
            for (BindingId id : ids) {
                use(set, id);
            }
        }
    }

    private void kill(BitSet set, BindingId binding) {
        if (binding != null) {
            Integer slot = slots.get(binding);
            if (slot != null) {
                set.clear(slot);
            }
        }
    }

    private void killAll(BitSet set, List<BindingId> ids) {
        if (ids != null) {
            for (BindingId id : ids) {
                kill(set, id);
            }
        }
    }

    private static BitSet copy(BitSet set) {
        return (BitSet) set.clone();
    }

    private static BitSet union(BitSet a, BitSet b) {
        BitSet out = copy(a);
        out.or(b);
        return out;
    }

    private void recordLiveAfter(int nodeId, BitSet liveAfter) {
        if (nodeId > 0) {
            liveAfterExpr.put(nodeId, copy(liveAfter));
        }
    }

    /**
     * Applies, in reverse, the {@code finally} blocks a jump runs: the active ones, except the
     * {@code enclosing} outermost ones, which also enclose the jump's target.
     */
    private BitSet applyActiveFinallies(BitSet targetLive, int enclosing) {
        // In forward execution, on jump out, inner finally runs first, then outer finally.
        // In backward order, outer finally runs first, then inner finally.
        List<ActiveFinally> finallies = new ArrayList<>(finallyStack);
        BitSet savedThrow = this.throwLive;
        BitSet cur = copy(targetLive);
        try {
            for (int i = finallies.size() - 1 - enclosing; i >= 0; i--) {
                ActiveFinally af = finallies.get(i);
                this.throwLive = af.outerThrowLive;
                // A jump inside this block runs only the blocks around it.
                finallyStack.clear();
                finallyStack.addAll(finallies.subList(i + 1, finallies.size()));
                cur = transferWithoutRecording(af.body, cur);
            }
            return cur;
        } finally {
            finallyStack.clear();
            finallyStack.addAll(finallies);
            this.throwLive = savedThrow;
        }
    }

    private BitSet transferWithoutRecording(TypedExpr expr, BitSet liveAfter) {
        Map<Integer, BitSet> saved = new HashMap<>(liveAfterExpr);
        BitSet result = transfer(expr, liveAfter);
        liveAfterExpr.clear();
        liveAfterExpr.putAll(saved);
        return result;
    }

    private LoopTargets resolveLoop(LoopId target) {
        LoopTargets byId = target != null ? loopsById.get(target) : null;
        return byId != null ? byId : loopStack.peek();
    }

    private static boolean canThrow(TypedExpr expr) {
        return switch (expr) {
            case TypedExpr.Throw ignored -> true;
            case TypedExpr.CallBabble ignored -> true;
            case TypedExpr.CallMethod ignored -> true;
            case TypedExpr.CallJava ignored -> true;
            case TypedExpr.CallSuper ignored -> true;
            case TypedExpr.CallCollection ignored -> true;
            case TypedExpr.InvokeValue ignored -> true;
            case TypedExpr.NewBabble ignored -> true;
            case TypedExpr.ArrayNew ignored -> true;
            case TypedExpr.CollectionNew ignored -> true;
            case TypedExpr.TensorOp ignored -> true;
            case TypedExpr.SeqOp so -> so.plan() == null || !so.plan().nothrow();
            case TypedExpr.FlagSetOp ignored -> true;
            case TypedExpr.FieldRead ignored -> true;
            case TypedExpr.JavaFieldRead ignored -> true;
            case TypedExpr.BoundMethod ignored -> true;
            case TypedExpr.UnaryOp ignored -> true;
            case TypedExpr.BinaryOp ignored -> true;
            case TypedExpr.RangeExpr ignored -> true;
            case TypedExpr.NonNullAssert ignored -> true;
            case TypedExpr.TypeCast ignored -> true;
            case TypedExpr.In ignored -> true;
            case TypedExpr.For ignored -> true;
            case TypedExpr.Match ignored -> true;
            case TypedExpr.Assign a -> a.compoundOp() != null;
            case TypedExpr.FieldWrite fw ->
                    fw.compoundOp() != null
                            || (fw.receiver() != null && Type.containsNull(fw.receiver().type()));
            case TypedExpr.IndexWrite ignored -> true;
            case TypedExpr.JavaFieldWrite jfw ->
                    jfw.compoundOp() != null
                            || (!jfw.isStatic()
                                    && jfw.receiver() != null
                                    && Type.containsNull(jfw.receiver().type()));
            case TypedExpr.VarRef v ->
                    v.refKind() == TypedExpr.VarRefKind.LOCAL
                            || v.refKind() == TypedExpr.VarRefKind.GLOBAL;
            default -> false;
        };
    }

    private BitSet transfer(TypedExpr expr, BitSet liveAfter) {
        if (expr == null) {
            return copy(liveAfter);
        }
        BitSet out =
                !throwLive.isEmpty() && canThrow(expr) ? union(liveAfter, throwLive) : liveAfter;
        recordLiveAfter(expr.nodeId(), out);
        return switch (expr) {
            case TypedExpr.Literal ignored -> copy(out);
            case TypedExpr.ThisRef t -> {
                BitSet in = copy(out);
                use(in, t.binding());
                yield in;
            }
            case TypedExpr.SuperRef ignored -> copy(out);
            case TypedExpr.RecurseRef r -> {
                BitSet in = copy(out);
                use(in, r.binding());
                yield in;
            }
            case TypedExpr.CoreTypeRef ignored -> copy(out);
            case TypedExpr.NoOp ignored -> copy(out);
            case TypedExpr.VarRef v -> {
                BitSet in = copy(out);
                use(in, v.binding());
                yield in;
            }
            case TypedExpr.Lambda lam -> {
                BitSet in = copy(out);
                useCallableCaptures(in, lam.callableId());
                yield in;
            }
            case TypedExpr.TypeDeclExpr td -> {
                BitSet in = copy(out);
                useTypeDeclCaptures(in, td.typeDeclId());
                yield in;
            }
            case TypedExpr.BabbleEnumConstRef er ->
                    er.receiver() != null ? transfer(er.receiver(), out) : copy(out);
            case TypedExpr.LocalDecl d -> {
                BitSet afterInit = copy(out);
                kill(afterInit, d.binding());
                BitSet before = transfer(d.init(), afterInit);
                kill(before, d.binding());
                yield before;
            }
            case TypedExpr.Assign a -> {
                BitSet afterOp = copy(out);
                kill(afterOp, a.binding());
                BitSet beforeRhs = transfer(a.rhs(), afterOp);
                if (a.compoundOp() != null) {
                    use(beforeRhs, a.binding());
                }
                yield beforeRhs;
            }
            case TypedExpr.FieldWrite fw -> {
                BitSet beforeRhs = transfer(fw.rhs(), out);
                yield transfer(fw.receiver(), beforeRhs);
            }
            case TypedExpr.IndexWrite iw -> {
                BitSet cur = transfer(iw.rhs(), out);
                List<TypedExpr> idxs = iw.indices();
                for (int i = idxs.size() - 1; i >= 0; i--) {
                    cur = transfer(idxs.get(i), cur);
                }
                yield transfer(iw.receiver(), cur);
            }
            case TypedExpr.JavaFieldWrite jfw -> {
                BitSet beforeRhs = transfer(jfw.rhs(), out);
                yield transfer(jfw.receiver(), beforeRhs);
            }
            case TypedExpr.Block blk -> {
                BitSet cur = copy(out);
                List<TypedExpr> stmts = blk.statements();
                for (int i = stmts.size() - 1; i >= 0; i--) {
                    cur = transfer(stmts.get(i), cur);
                }
                killAll(cur, blk.declaredFrameBindings());
                yield cur;
            }
            case TypedExpr.If i -> {
                BitSet thenIn = transfer(i.thenBranch(), out);
                BitSet elseIn = i.elseBranch() != null ? transfer(i.elseBranch(), out) : copy(out);
                yield transfer(i.condition(), union(thenIn, elseIn));
            }
            case TypedExpr.NullCoalesce nc -> {
                BitSet rightIn = transfer(nc.right(), out);
                yield transfer(nc.left(), union(copy(out), rightIn));
            }
            case TypedExpr.While w -> transferWhile(w, out);
            case TypedExpr.For f -> transferFor(f, out);
            case TypedExpr.Forever fv -> transferForever(fv, out);
            case TypedExpr.Literally lit -> transfer(lit.body(), out);
            case TypedExpr.Break b -> {
                LoopTargets loop = resolveLoop(b.targetLoop());
                BitSet target =
                        loop != null
                                ? applyActiveFinallies(loop.breakLive, loop.enclosingFinallies)
                                : new BitSet();
                recordLiveAfter(b.nodeId(), target);
                yield b.value() != null ? transfer(b.value(), target) : target;
            }
            case TypedExpr.Continue c -> {
                LoopTargets loop = resolveLoop(c.targetLoop());
                BitSet target =
                        loop != null
                                ? applyActiveFinallies(loop.continueLive, loop.enclosingFinallies)
                                : new BitSet();
                recordLiveAfter(c.nodeId(), target);
                yield target;
            }
            case TypedExpr.Return r -> {
                BitSet target = applyActiveFinallies(new BitSet(), 0);
                recordLiveAfter(r.nodeId(), target);
                yield r.value() != null ? transfer(r.value(), target) : target;
            }
            case TypedExpr.Throw th -> {
                BitSet target = copy(throwLive);
                recordLiveAfter(th.nodeId(), target);
                yield transfer(th.value(), target);
            }
            case TypedExpr.Try t -> transferTry(t, out);
            case TypedExpr.Parallel p -> {
                BitSet liveAfterBranches =
                        p.joinBlock() != null ? transfer(p.joinBlock(), out) : copy(out);
                for (TypedExpr.ParallelBranch b : p.branches()) {
                    if (b.target() != null) {
                        kill(liveAfterBranches, b.target());
                    }
                }
                BitSet union = copy(liveAfterBranches);
                for (TypedExpr.ParallelBranch b : p.branches()) {
                    union.or(transfer(b.value(), liveAfterBranches));
                }
                yield union;
            }
            case TypedExpr.Match m -> transferMatch(m, out);
            case TypedExpr.In inExpr -> {
                BitSet beforeRight = transfer(inExpr.right(), out);
                yield transfer(inExpr.left(), beforeRight);
            }
            case TypedExpr.CallBabble cb -> {
                BitSet beforeArgs = transferArgsReverse(cb.args(), out);
                if (cb.calleeExpr() == null && cb.targetCallableId() >= 0) {
                    useCallableCaptures(beforeArgs, cb.targetCallableId());
                }
                yield transfer(cb.calleeExpr(), beforeArgs);
            }
            case TypedExpr.CallMethod cm ->
                    transferReceiverCall(cm.receiver(), cm.safeNull(), cm.args(), out);
            case TypedExpr.CallJava cj ->
                    transferReceiverCall(cj.receiver(), cj.safeNull(), cj.args(), out);
            case TypedExpr.CallCollection cc ->
                    transferReceiverCall(cc.receiver(), cc.safeNull(), cc.args(), out);
            case TypedExpr.CallSuper cs -> {
                BitSet beforeArgs = transferArgsReverse(cs.args(), out);
                yield transfer(cs.superRef(), beforeArgs);
            }
            case TypedExpr.InvokeValue iv -> {
                BitSet beforeArgs = transferArgsReverse(iv.args(), out);
                yield transfer(iv.calleeExpr(), beforeArgs);
            }
            case TypedExpr.NewBabble nb -> {
                BitSet beforeArgs = transferArgsReverse(nb.args(), out);
                useTypeDeclCaptures(beforeArgs, nb.typeDeclId());
                yield transfer(nb.classExpr(), beforeArgs);
            }
            case TypedExpr.ArrayNew an -> {
                BitSet beforeArgs = transferArgsReverse(an.args(), out);
                yield transfer(an.calleeExpr(), beforeArgs);
            }
            case TypedExpr.CollectionNew cn -> transferArgsReverse(cn.args(), out);
            case TypedExpr.TensorOp to -> {
                BitSet beforeArgs = transferArgsReverse(to.args(), out);
                yield to.receiver() != null ? transfer(to.receiver(), beforeArgs) : beforeArgs;
            }
            case TypedExpr.SeqOp so -> {
                BitSet beforeArgs = transferArgsReverse(so.args(), out);
                yield so.receiver() != null ? transfer(so.receiver(), beforeArgs) : beforeArgs;
            }
            case TypedExpr.FlagSetOp fs -> {
                BitSet beforeArgs = transferArgsReverse(fs.args(), out);
                yield fs.receiver() != null ? transfer(fs.receiver(), beforeArgs) : beforeArgs;
            }
            case TypedExpr.UnaryOp u -> transfer(u.operand(), out);
            case TypedExpr.BinaryOp b -> {
                BitSet beforeRight = transfer(b.right(), out);
                yield transfer(b.left(), beforeRight);
            }
            case TypedExpr.BooleanOp b -> {
                BitSet rightIn = transfer(b.right(), out);
                yield transfer(b.left(), union(out, rightIn));
            }
            case TypedExpr.RangeExpr r -> {
                BitSet beforeEnd = transfer(r.end(), out);
                yield transfer(r.start(), beforeEnd);
            }
            case TypedExpr.FieldRead fr -> transfer(fr.receiver(), out);
            case TypedExpr.JavaFieldRead jfr -> transfer(jfr.receiver(), out);
            case TypedExpr.BoundMethod bm -> transfer(bm.receiver(), out);
            case TypedExpr.OverloadLiteral ov -> {
                BitSet cur = copy(out);
                List<TypedExpr> alts = ov.alternatives();
                for (int i = alts.size() - 1; i >= 0; i--) {
                    cur = transfer(alts.get(i), cur);
                }
                yield cur;
            }
            case TypedExpr.TypeApplyExpr ta -> transfer(ta.target(), out);
            case TypedExpr.Widen w -> transfer(w.expr(), out);
            case TypedExpr.NonNullAssert nna -> transfer(nna.expr(), out);
            case TypedExpr.TypeTest tt -> transfer(tt.expr(), out);
            case TypedExpr.TypeCast tc -> transfer(tc.expr(), out);
        };
    }

    private BitSet transferArgsReverse(List<TypedExpr.CallArg> args, BitSet liveAfter) {
        BitSet cur = copy(liveAfter);
        for (int i = args.size() - 1; i >= 0; i--) {
            cur = transfer(args.get(i).expr(), cur);
        }
        return cur;
    }

    private BitSet transferReceiverCall(
            TypedExpr receiver, boolean safeNull, List<TypedExpr.CallArg> args, BitSet liveAfter) {
        BitSet beforeArgs = transferArgsReverse(args, liveAfter);
        BitSet recvOut = safeNull ? union(liveAfter, beforeArgs) : beforeArgs;
        return transfer(receiver, recvOut);
    }

    private BitSet transferWhile(TypedExpr.While w, BitSet liveAfter) {
        LoopTargets targets = new LoopTargets(copy(liveAfter), new BitSet(), finallyStack.size());
        loopStack.push(targets);
        if (w.loopId() != null) {
            loopsById.put(w.loopId(), targets);
        }
        try {
            BitSet headerLive = new BitSet();
            while (true) {
                targets.continueLive = copy(headerLive);
                BitSet bodyIn = transfer(w.body(), headerLive);
                BitSet condOut = union(liveAfter, bodyIn);
                BitSet nextHeader = transfer(w.condition(), condOut);
                nextHeader.or(headerLive);
                if (nextHeader.equals(headerLive)) {
                    return headerLive;
                }
                headerLive = nextHeader;
            }
        } finally {
            loopStack.removeFirstOccurrence(targets);
            if (w.loopId() != null) {
                loopsById.remove(w.loopId(), targets);
            }
        }
    }

    private BitSet transferFor(TypedExpr.For f, BitSet liveAfter) {
        LoopTargets targets = new LoopTargets(copy(liveAfter), new BitSet(), finallyStack.size());
        loopStack.push(targets);
        if (f.loopId() != null) {
            loopsById.put(f.loopId(), targets);
        }
        try {
            BitSet headerLive = union(liveAfter, throwLive);
            while (true) {
                targets.continueLive = copy(headerLive);
                BitSet bodyIn = transfer(f.body(), headerLive);
                kill(bodyIn, f.binding());
                BitSet nextHeader = union(liveAfter, bodyIn);
                nextHeader.or(throwLive);
                nextHeader.or(headerLive);
                if (nextHeader.equals(headerLive)) {
                    break;
                }
                headerLive = nextHeader;
            }
            return transfer(f.iterable(), headerLive);
        } finally {
            loopStack.removeFirstOccurrence(targets);
            if (f.loopId() != null) {
                loopsById.remove(f.loopId(), targets);
            }
        }
    }

    private BitSet transferForever(TypedExpr.Forever fv, BitSet liveAfter) {
        LoopTargets targets = new LoopTargets(copy(liveAfter), new BitSet(), finallyStack.size());
        loopStack.push(targets);
        try {
            BitSet headerLive = new BitSet();
            while (true) {
                targets.continueLive = copy(headerLive);
                BitSet bodyIn = transfer(fv.body(), headerLive);
                bodyIn.or(headerLive);
                if (bodyIn.equals(headerLive)) {
                    return headerLive;
                }
                headerLive = bodyIn;
            }
        } finally {
            loopStack.removeFirstOccurrence(targets);
        }
    }

    private BitSet transferTry(TypedExpr.Try t, BitSet liveAfter) {
        BitSet outerThrowLive = this.throwLive;
        BitSet afterTryOrCatch =
                t.finallyBody() != null ? transfer(t.finallyBody(), liveAfter) : copy(liveAfter);
        BitSet uncaughtThrowLive =
                t.finallyBody() != null
                        ? transferWithoutRecording(t.finallyBody(), outerThrowLive)
                        : copy(outerThrowLive);

        // Inside catch bodies, throws propagate to finally (if any) then outer handler.
        this.throwLive = uncaughtThrowLive;
        if (t.finallyBody() != null) {
            finallyStack.push(new ActiveFinally(t.finallyBody(), outerThrowLive));
        }
        BitSet tryThrowLive = copy(uncaughtThrowLive);
        try {
            for (TypedExpr.TypedCatch c : t.catches()) {
                BitSet catchIn = transfer(c.body(), afterTryOrCatch);
                kill(catchIn, c.binding());
                tryThrowLive.or(catchIn);
            }
            this.throwLive = tryThrowLive;
            return transfer(t.tryBody(), afterTryOrCatch);
        } finally {
            if (t.finallyBody() != null) {
                finallyStack.pop();
            }
            this.throwLive = outerThrowLive;
        }
    }

    private BitSet transferMatch(TypedExpr.Match m, BitSet liveAfter) {
        BitSet fallthrough;
        if (m.elseArm() != null) {
            fallthrough = transfer(m.elseArm().body(), liveAfter);
            kill(fallthrough, m.elseArm().binding());
        } else {
            fallthrough = copy(liveAfter);
        }
        List<TypedExpr.TypedMatchArm> arms = m.arms();
        for (int i = arms.size() - 1; i >= 0; i--) {
            TypedExpr.TypedMatchArm arm = arms.get(i);
            BitSet bodyIn = transfer(arm.body(), liveAfter);
            BitSet afterPat =
                    arm.guard() != null
                            ? transfer(arm.guard(), union(bodyIn, fallthrough))
                            : bodyIn;
            killAll(afterPat, arm.boundVars());
            killPatternBindings(afterPat, arm.pattern());
            BitSet beforePat = union(afterPat, fallthrough);
            fallthrough = transferPatternReverse(arm.pattern(), beforePat);
        }
        return transfer(m.scrutinee(), fallthrough);
    }

    private void killPatternBindings(BitSet live, TypedPattern pattern) {
        if (pattern == null) {
            return;
        }
        switch (pattern) {
            case TypedPattern.Bind b -> {
                kill(live, b.binding());
                killPatternBindings(live, b.nested());
            }
            case TypedPattern.TypeTest tt -> killPatternBindings(live, tt.nested());
            case TypedPattern.RecordDestructure rd -> {
                kill(live, rd.wholeBinding());
                for (TypedPattern.FieldSubPattern f : rd.fields()) {
                    killPatternBindings(live, f.pattern());
                }
            }
            case TypedPattern.SeqDestructure sd -> {
                kill(live, sd.wholeBinding());
                kill(live, sd.restBinding());
                for (TypedPattern p : sd.prefix()) {
                    killPatternBindings(live, p);
                }
            }
            case TypedPattern.Or or -> {
                for (TypedPattern alt : or.alternatives()) {
                    killPatternBindings(live, alt);
                }
            }
            case TypedPattern.Value ignored -> {}
            case TypedPattern.Range ignored -> {}
            case TypedPattern.Relational ignored -> {}
            case TypedPattern.InCollection ignored -> {}
        }
    }

    private BitSet transferPatternReverse(TypedPattern pattern, BitSet liveAfter) {
        if (pattern == null) {
            return copy(liveAfter);
        }
        return switch (pattern) {
            case TypedPattern.Bind b -> transferPatternReverse(b.nested(), liveAfter);
            case TypedPattern.Value v -> transfer(v.expr(), liveAfter);
            case TypedPattern.Range r -> {
                BitSet cur = transfer(r.step(), liveAfter);
                cur = transfer(r.high(), cur);
                yield transfer(r.low(), cur);
            }
            case TypedPattern.Relational rel -> transfer(rel.rhs(), liveAfter);
            case TypedPattern.InCollection ic -> transfer(ic.container(), liveAfter);
            case TypedPattern.TypeTest tt -> transferPatternReverse(tt.nested(), liveAfter);
            case TypedPattern.RecordDestructure rd -> {
                BitSet cur = copy(liveAfter);
                List<TypedPattern.FieldSubPattern> fields = rd.fields();
                for (int i = fields.size() - 1; i >= 0; i--) {
                    cur = transferPatternReverse(fields.get(i).pattern(), cur);
                }
                yield cur;
            }
            case TypedPattern.SeqDestructure sd -> {
                BitSet cur = copy(liveAfter);
                List<TypedPattern> prefix = sd.prefix();
                for (int i = prefix.size() - 1; i >= 0; i--) {
                    cur = transferPatternReverse(prefix.get(i), cur);
                }
                yield cur;
            }
            case TypedPattern.Or or -> {
                BitSet cur = copy(liveAfter);
                List<TypedPattern> alts = or.alternatives();
                for (int i = alts.size() - 1; i >= 0; i--) {
                    cur = union(cur, transferPatternReverse(alts.get(i), cur));
                }
                yield cur;
            }
        };
    }

    private void useCallableCaptures(BitSet set, int callableId) {
        if (tree == null || callableId < 0) {
            return;
        }
        TypedCallable c = tree.callable(callableId);
        if (c != null) {
            useAll(set, c.capturedBindings());
            useAll(set, namedByCallable.apply(callableId));
        }
    }

    private void useTypeDeclCaptures(BitSet set, int typeDeclId) {
        if (tree == null || typeDeclId < 0) {
            return;
        }
        TypedTypeDecl td = tree.typeDecl(typeDeclId);
        if (td != null) {
            useAll(set, td.capturedBindings());
            useAll(set, namedByType.apply(typeDeclId));
        }
    }
}
