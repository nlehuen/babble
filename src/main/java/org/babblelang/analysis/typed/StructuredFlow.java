package org.babblelang.analysis.typed;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Shared generic forward structured dataflow engine over {@link TypedExpr} ({@code BIP053-I1},
 * {@code BIP053-D10}).
 *
 * <p>Unifies branch joins, dead-after-jump propagation, {@link LoopId}-keyed {@code break}/{@code
 * continue} accumulators with fixed-point widening, and {@code try}/{@code catch}/{@code finally}
 * normal + abnormal-exit merging for both {@code FieldInitAnalysis} and {@code CoreEffectAnalyzer}.
 */
public final class StructuredFlow<S> {
    private static final int MAX_LOOP_ITERATIONS = 32;

    /** Semilattice operations for a forward dataflow state {@code S}. */
    public interface Domain<S> {
        S join(S a, S b);

        S copy(S s);

        boolean equivalent(S a, S b);

        default S widen(S prev, S next) {
            return join(prev, next);
        }
    }

    /** Structured outcome of walking an expression or statement sequence. */
    public static final class Outcome<S> {
        private final S normal;
        private final Map<LoopId, List<S>> breaks;
        private final Map<LoopId, List<S>> continues;
        private final List<S> returns;
        private final List<S> throws_;

        public Outcome(
                S normal,
                Map<LoopId, List<S>> breaks,
                Map<LoopId, List<S>> continues,
                List<S> returns,
                List<S> throws_) {
            this.normal = normal;
            this.breaks = breaks;
            this.continues = continues;
            this.returns = returns;
            this.throws_ = throws_;
        }

        public static <S> Outcome<S> normal(S state) {
            return new Outcome<>(state, Map.of(), Map.of(), List.of(), List.of());
        }

        public static <S> Outcome<S> unreachable() {
            return new Outcome<>(null, Map.of(), Map.of(), List.of(), List.of());
        }

        public static <S> Outcome<S> onBreak(LoopId loopId, S state) {
            Map<LoopId, List<S>> m = new HashMap<>();
            if (loopId != null) {
                m.put(loopId, List.of(state));
            }
            return new Outcome<>(null, m, Map.of(), List.of(), List.of());
        }

        public static <S> Outcome<S> onContinue(LoopId loopId, S state) {
            Map<LoopId, List<S>> m = new HashMap<>();
            if (loopId != null) {
                m.put(loopId, List.of(state));
            }
            return new Outcome<>(null, Map.of(), m, List.of(), List.of());
        }

        public static <S> Outcome<S> onReturn(S state) {
            return new Outcome<>(null, Map.of(), Map.of(), List.of(state), List.of());
        }

        public static <S> Outcome<S> onThrow(S state) {
            return new Outcome<>(null, Map.of(), Map.of(), List.of(), List.of(state));
        }

        public S normal() {
            return normal;
        }

        public boolean isUnreachable() {
            return normal == null;
        }

        public Map<LoopId, List<S>> breaks() {
            return breaks;
        }

        public Map<LoopId, List<S>> continues() {
            return continues;
        }

        public List<S> returns() {
            return returns;
        }

        public List<S> throws_() {
            return throws_;
        }

        public Outcome<S> withThrow(S throwState) {
            List<S> nextThrows = new ArrayList<>(throws_);
            nextThrows.add(throwState);
            return new Outcome<>(normal, breaks, continues, returns, nextThrows);
        }
    }

    /**
     * Result of a single {@code while} loop iteration: state when condition is false + body
     * outcome.
     */
    public record WhileIteration<S>(S condFalseState, Outcome<S> bodyOutcome) {}

    private final Domain<S> domain;

    public StructuredFlow(Domain<S> domain) {
        this.domain = domain;
    }

    /** Joins two optional states ({@code null} denotes unreachable / bottom). */
    public S joinNullable(S a, S b) {
        if (a == null) {
            return b == null ? null : domain.copy(b);
        }
        if (b == null) {
            return domain.copy(a);
        }
        return domain.join(a, b);
    }

    /** Joins a list of states, returning {@code null} when the list is empty. */
    public S joinAll(List<S> states) {
        S acc = null;
        for (S s : states) {
            acc = joinNullable(acc, s);
        }
        return acc;
    }

    /** Merges two parallel branch outcomes ({@code if}/{@code else} or {@code match} arms). */
    public Outcome<S> mergeBranches(Outcome<S> a, Outcome<S> b) {
        S mergedNormal = joinNullable(a.normal(), b.normal());
        Map<LoopId, List<S>> breaks = mergeLoopMap(a.breaks(), b.breaks());
        Map<LoopId, List<S>> continues = mergeLoopMap(a.continues(), b.continues());
        List<S> returns = concat(a.returns(), b.returns());
        List<S> throws_ = concat(a.throws_(), b.throws_());
        return new Outcome<>(mergedNormal, breaks, continues, returns, throws_);
    }

    /**
     * Threads forward state through a statement list. If {@code walkDeadCode} is true, unreachable
     * statements are still visited with {@code deadFallback} so diagnostics inside dead code still
     * fire, while the outcome remains unreachable.
     */
    public Outcome<S> runSequence(
            List<TypedExpr> statements,
            S initial,
            boolean walkDeadCode,
            BiFunction<TypedExpr, S, Outcome<S>> step) {
        S cur = initial;
        Map<LoopId, List<S>> breaks = new HashMap<>();
        Map<LoopId, List<S>> continues = new HashMap<>();
        List<S> returns = new ArrayList<>();
        List<S> throws_ = new ArrayList<>();

        for (TypedExpr stmt : statements) {
            if (cur == null) {
                if (!walkDeadCode) {
                    break;
                }
                step.apply(stmt, null);
                continue;
            }
            Outcome<S> out = step.apply(stmt, cur);
            cur = out.normal();
            addAllLoopMap(breaks, out.breaks());
            addAllLoopMap(continues, out.continues());
            returns.addAll(out.returns());
            throws_.addAll(out.throws_());
        }
        return new Outcome<>(cur, breaks, continues, returns, throws_);
    }

    /** Fixed-point iteration for a {@code while} loop with explicit {@link LoopId}. */
    public Outcome<S> runWhile(
            LoopId loopId, S beforeLoop, Function<S, WhileIteration<S>> runIter) {
        S headState = domain.copy(beforeLoop);
        WhileIteration<S> last = null;
        for (int iter = 0; iter < MAX_LOOP_ITERATIONS; iter++) {
            last = runIter.apply(domain.copy(headState));
            Outcome<S> body = last.bodyOutcome();
            S backEdge = body.normal();
            List<S> conts = body.continues().get(loopId);
            if (conts != null) {
                backEdge = joinNullable(backEdge, joinAll(conts));
            }
            if (backEdge == null) {
                break;
            }
            S widened = domain.widen(headState, backEdge);
            if (domain.equivalent(headState, widened)) {
                headState = widened;
                break;
            }
            headState = widened;
        }
        if (last == null) {
            return Outcome.normal(beforeLoop);
        }
        Outcome<S> body = last.bodyOutcome();
        S exit = last.condFalseState();
        List<S> loopBreaks = body.breaks().get(loopId);
        if (loopBreaks != null) {
            exit = joinNullable(exit, joinAll(loopBreaks));
        }
        return new Outcome<>(
                exit,
                withoutLoop(body.breaks(), loopId),
                withoutLoop(body.continues(), loopId),
                body.returns(),
                body.throws_());
    }

    /** Fixed-point iteration for a {@code for} loop with explicit {@link LoopId}. */
    public Outcome<S> runFor(LoopId loopId, S afterIterable, Function<S, Outcome<S>> runBody) {
        S headState = domain.copy(afterIterable);
        Outcome<S> lastBody = null;
        for (int iter = 0; iter < MAX_LOOP_ITERATIONS; iter++) {
            lastBody = runBody.apply(domain.copy(headState));
            S backEdge = lastBody.normal();
            List<S> conts = lastBody.continues().get(loopId);
            if (conts != null) {
                backEdge = joinNullable(backEdge, joinAll(conts));
            }
            if (backEdge == null) {
                break;
            }
            S widened = domain.widen(headState, backEdge);
            if (domain.equivalent(headState, widened)) {
                headState = widened;
                break;
            }
            headState = widened;
        }
        if (lastBody == null) {
            return Outcome.normal(afterIterable);
        }
        // Zero-iteration path (afterIterable) joined with normal body completion and loop breaks.
        S exit = joinNullable(afterIterable, lastBody.normal());
        List<S> loopBreaks = lastBody.breaks().get(loopId);
        if (loopBreaks != null) {
            exit = joinNullable(exit, joinAll(loopBreaks));
        }
        return new Outcome<>(
                exit,
                withoutLoop(lastBody.breaks(), loopId),
                withoutLoop(lastBody.continues(), loopId),
                lastBody.returns(),
                lastBody.throws_());
    }

    /**
     * Merges a {@code try} body, zero or more {@code catch} handlers, and an optional {@code
     * finally} handler over both normal and abnormal exits.
     */
    public Outcome<S> runTry(
            S beforeTry,
            Outcome<S> tryRes,
            List<Function<S, Outcome<S>>> catchHandlers,
            boolean catchesAll,
            Function<S, Outcome<S>> finallyHandler) {
        S throwEntry = joinNullable(beforeTry, joinAll(tryRes.throws_()));
        S mergedNormal = tryRes.normal();
        Map<LoopId, List<S>> breaks = new HashMap<>();
        addAllLoopMap(breaks, tryRes.breaks());
        Map<LoopId, List<S>> continues = new HashMap<>();
        addAllLoopMap(continues, tryRes.continues());
        List<S> returns = new ArrayList<>(tryRes.returns());
        List<S> throws_ = new ArrayList<>();
        if (!catchesAll) {
            throws_.addAll(tryRes.throws_());
        }

        for (Function<S, Outcome<S>> handler : catchHandlers) {
            Outcome<S> catchRes = handler.apply(domain.copy(throwEntry));
            mergedNormal = joinNullable(mergedNormal, catchRes.normal());
            addAllLoopMap(breaks, catchRes.breaks());
            addAllLoopMap(continues, catchRes.continues());
            returns.addAll(catchRes.returns());
            throws_.addAll(catchRes.throws_());
        }

        Outcome<S> preFinally = new Outcome<>(mergedNormal, breaks, continues, returns, throws_);
        if (finallyHandler == null) {
            return preFinally;
        }

        // Normal path through finally.
        S finalNormal = null;
        Map<LoopId, List<S>> finalBreaks = new HashMap<>();
        Map<LoopId, List<S>> finalContinues = new HashMap<>();
        List<S> finalReturns = new ArrayList<>();
        List<S> finalThrows = new ArrayList<>();

        if (preFinally.normal() != null) {
            Outcome<S> fNorm = finallyHandler.apply(domain.copy(preFinally.normal()));
            finalNormal = fNorm.normal();
            addAllLoopMap(finalBreaks, fNorm.breaks());
            addAllLoopMap(finalContinues, fNorm.continues());
            finalReturns.addAll(fNorm.returns());
            finalThrows.addAll(fNorm.throws_());
        }

        // Abnormal exits run finally before propagating (if finally completes normally).
        for (Map.Entry<LoopId, List<S>> e : preFinally.breaks().entrySet()) {
            S joined = joinAll(e.getValue());
            if (joined != null) {
                Outcome<S> fOut = finallyHandler.apply(domain.copy(joined));
                if (fOut.normal() != null) {
                    finalBreaks
                            .computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                            .add(fOut.normal());
                }
                addAllLoopMap(finalBreaks, fOut.breaks());
                addAllLoopMap(finalContinues, fOut.continues());
                finalReturns.addAll(fOut.returns());
                finalThrows.addAll(fOut.throws_());
            }
        }
        for (Map.Entry<LoopId, List<S>> e : preFinally.continues().entrySet()) {
            S joined = joinAll(e.getValue());
            if (joined != null) {
                Outcome<S> fOut = finallyHandler.apply(domain.copy(joined));
                if (fOut.normal() != null) {
                    finalContinues
                            .computeIfAbsent(e.getKey(), k -> new ArrayList<>())
                            .add(fOut.normal());
                }
                addAllLoopMap(finalBreaks, fOut.breaks());
                addAllLoopMap(finalContinues, fOut.continues());
                finalReturns.addAll(fOut.returns());
                finalThrows.addAll(fOut.throws_());
            }
        }
        S joinedReturns = joinAll(preFinally.returns());
        if (joinedReturns != null) {
            Outcome<S> fOut = finallyHandler.apply(domain.copy(joinedReturns));
            if (fOut.normal() != null) {
                finalReturns.add(fOut.normal());
            }
            addAllLoopMap(finalBreaks, fOut.breaks());
            addAllLoopMap(finalContinues, fOut.continues());
            finalReturns.addAll(fOut.returns());
            finalThrows.addAll(fOut.throws_());
        }
        S joinedThrows = joinAll(preFinally.throws_());
        if (joinedThrows != null) {
            Outcome<S> fOut = finallyHandler.apply(domain.copy(joinedThrows));
            if (fOut.normal() != null) {
                finalThrows.add(fOut.normal());
            }
            addAllLoopMap(finalBreaks, fOut.breaks());
            addAllLoopMap(finalContinues, fOut.continues());
            finalReturns.addAll(fOut.returns());
            finalThrows.addAll(fOut.throws_());
        }

        return new Outcome<>(finalNormal, finalBreaks, finalContinues, finalReturns, finalThrows);
    }

    private static <S> Map<LoopId, List<S>> mergeLoopMap(
            Map<LoopId, List<S>> a, Map<LoopId, List<S>> b) {
        if (a.isEmpty() && b.isEmpty()) {
            return Map.of();
        }
        Map<LoopId, List<S>> merged = new HashMap<>();
        addAllLoopMap(merged, a);
        addAllLoopMap(merged, b);
        return merged;
    }

    private static <S> void addAllLoopMap(
            Map<LoopId, List<S>> target, Map<LoopId, List<S>> source) {
        for (Map.Entry<LoopId, List<S>> entry : source.entrySet()) {
            target.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).addAll(entry.getValue());
        }
    }

    private static <S> Map<LoopId, List<S>> withoutLoop(
            Map<LoopId, List<S>> source, LoopId excluded) {
        if (source.isEmpty() || !source.containsKey(excluded)) {
            return source;
        }
        Map<LoopId, List<S>> copy = new HashMap<>(source);
        copy.remove(excluded);
        return copy;
    }

    private static <S> List<S> concat(List<S> a, List<S> b) {
        if (a.isEmpty()) {
            return b;
        }
        if (b.isEmpty()) {
            return a;
        }
        List<S> merged = new ArrayList<>(a.size() + b.size());
        merged.addAll(a);
        merged.addAll(b);
        return merged;
    }
}
