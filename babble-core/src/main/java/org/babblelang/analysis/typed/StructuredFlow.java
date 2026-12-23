package org.babblelang.analysis.typed;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Shared structured forward dataflow engine over {@link TypedExpr} ({@code BIP053-I1}, {@code
 * BIP053-I2} §6.3–§6.4).
 *
 * <p>Provides null-safe lattice joins ({@code null} = unreachable bottom), {@link LoopId}-keyed
 * {@code break}/{@code continue} accumulators with monotone loop fixed-point iteration, structured
 * {@code try}/{@code catch}/{@code finally} exceptional-edge tracking via {@link #mayThrow}, and
 * shared structural utilities ({@link #unwrapTransparent}, {@link #alwaysExits}).
 */
public final class StructuredFlow<S> {

    /** Abstract lattice domain for flow state {@code S}. */
    public interface Domain<S> {
        S join(S a, S b);

        S copy(S state);

        /** Loop-head widening on iteration {@code iteration} (0-based). */
        default S widen(S prev, S next, int iteration) {
            return join(prev, next);
        }

        /** Lattice equality check for fixed-point convergence. */
        default boolean same(S a, S b) {
            return Objects.equals(a, b);
        }
    }

    /** Per-loop break/continue accumulator keyed by {@link LoopId}. */
    public static final class LoopScope<S> {
        private final LoopId loopId;
        private final UnaryOperator<S> sanitizer;
        private S breakState;
        private S continueState;

        LoopScope(LoopId loopId, UnaryOperator<S> sanitizer) {
            this.loopId = loopId;
            this.sanitizer = sanitizer;
        }

        public S breakState() {
            return breakState;
        }

        public S continueState() {
            return continueState;
        }

        public void clearContinue() {
            this.continueState = null;
        }

        S sanitize(S state) {
            return state == null || sanitizer == null ? state : sanitizer.apply(state);
        }
    }

    /** Enclosing {@code try} scope accumulating states reaching any may-throw point. */
    public static final class TryScope<S> {
        private S thrownState;

        TryScope(S initialThrown) {
            this.thrownState = initialThrown;
        }

        public S thrownState() {
            return thrownState;
        }
    }

    private final Domain<S> domain;
    private final Map<LoopId, LoopScope<S>> loopsById = new HashMap<>();
    private final Deque<LoopScope<S>> loopStack = new ArrayDeque<>();
    private final Deque<TryScope<S>> tryStack = new ArrayDeque<>();

    public StructuredFlow(Domain<S> domain) {
        this.domain = Objects.requireNonNull(domain, "domain");
    }

    /** Joins two nullable states, treating {@code null} as bottom (unreachable). */
    public S joinNullable(S a, S b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return domain.join(a, b);
    }

    /** Copies a nullable state, preserving {@code null} (bottom). */
    public S copyNullable(S state) {
        return state == null ? null : domain.copy(state);
    }

    /** Null-safe lattice equality check. */
    public boolean sameNullable(S a, S b) {
        return a == b || (a != null && b != null && domain.same(a, b));
    }

    // ---------------------------------------------------------------- loops (LoopId-keyed)

    public LoopScope<S> enterLoop(LoopId loopId, UnaryOperator<S> sanitizer) {
        LoopScope<S> scope = new LoopScope<>(loopId, sanitizer);
        loopStack.push(scope);
        if (loopId != null) {
            loopsById.put(loopId, scope);
        }
        return scope;
    }

    public void exitLoop(LoopScope<S> scope) {
        loopStack.removeFirstOccurrence(scope);
        if (scope.loopId != null) {
            loopsById.remove(scope.loopId, scope);
        }
    }

    private LoopScope<S> resolveLoop(LoopId target) {
        LoopScope<S> byId = target != null ? loopsById.get(target) : null;
        return byId != null ? byId : loopStack.peek();
    }

    /** Records a {@code break} state into {@code target}'s loop scope and returns bottom. */
    public S recordBreak(LoopId target, S state) {
        LoopScope<S> scope = resolveLoop(target);
        if (scope != null && state != null) {
            S sanitized = scope.sanitize(domain.copy(state));
            scope.breakState = joinNullable(scope.breakState, sanitized);
        }
        return null;
    }

    /** Records a {@code continue} state into {@code target}'s loop scope and returns bottom. */
    public S recordContinue(LoopId target, S state) {
        LoopScope<S> scope = resolveLoop(target);
        if (scope != null && state != null) {
            S sanitized = scope.sanitize(domain.copy(state));
            scope.continueState = joinNullable(scope.continueState, sanitized);
        }
        return null;
    }

    /**
     * Runs a monotone loop fixed-point iteration ({@code X_{k+1} = widen(X_k, backEdge, k)}) until
     * convergence, merging {@code continue} states into the back-edge and {@code break} states into
     * the post-loop exit state.
     */
    public S runLoopFixpoint(
            LoopId loopId, S entry, UnaryOperator<S> sanitizer, UnaryOperator<S> bodyRunner) {
        LoopScope<S> scope = enterLoop(loopId, sanitizer);
        try {
            S cur = copyNullable(entry);
            int iter = 0;
            while (true) {
                scope.clearContinue();
                S before = copyNullable(cur);
                S bodyExit = bodyRunner.apply(copyNullable(cur));
                S backEdge = joinNullable(scope.sanitize(bodyExit), scope.continueState());
                S merged =
                        before == null || backEdge == null
                                ? joinNullable(before, backEdge)
                                : domain.widen(before, backEdge, iter);
                iter++;
                if (sameNullable(merged, before)) {
                    return joinNullable(merged, scope.breakState());
                }
                cur = merged;
            }
        } finally {
            exitLoop(scope);
        }
    }

    // ---------------------------------------------------------------- try / exceptional edges

    /** Enters a {@code try} scope, optionally seeded with {@code initialThrownState}. */
    public TryScope<S> enterTry(S initialThrownState) {
        TryScope<S> scope = new TryScope<>(copyNullable(initialThrownState));
        tryStack.push(scope);
        return scope;
    }

    /** Exits the given {@code try} scope and returns the accumulated thrown state. */
    public S exitTry(TryScope<S> scope) {
        tryStack.removeFirstOccurrence(scope);
        return scope.thrownState();
    }

    /**
     * Records a potential throw at the current evaluation point ({@code BIP053} §5.3 rule 8),
     * joining a copy of {@code currentState} into every enclosing {@link TryScope}.
     */
    public void mayThrow(S currentState) {
        if (currentState == null || tryStack.isEmpty()) {
            return;
        }
        for (TryScope<S> scope : tryStack) {
            scope.thrownState = joinNullable(scope.thrownState, domain.copy(currentState));
        }
    }

    // ---------------------------------------------------------------- structural utilities

    /**
     * Unwraps transparent optimization barriers ({@link TypedExpr.Literally}) and trivial
     * single-statement non-scoping expression {@link TypedExpr.Block} wrappers.
     */
    public static TypedExpr unwrapTransparent(TypedExpr expr) {
        TypedExpr cur = expr;
        while (cur != null) {
            if (cur instanceof TypedExpr.Literally lit) {
                cur = lit.body();
            } else if (cur instanceof TypedExpr.Block blk
                    && blk.statements().size() == 1
                    && !blk.opensScope()
                    && blk.declaredFrameBindings().isEmpty()) {
                cur = blk.statements().get(0);
            } else {
                break;
            }
        }
        return cur;
    }

    /**
     * Returns {@code true} iff {@code expr} never falls through normally (every path ends in {@code
     * return}, {@code throw}, {@code break}, {@code continue}, or an exhaustive exiting branch).
     */
    public static boolean alwaysExits(TypedExpr expr) {
        if (expr instanceof TypedExpr.Widen w) {
            return alwaysExits(w.expr());
        }
        if (expr instanceof TypedExpr.Literally lit) {
            return alwaysExits(lit.body());
        }
        if (expr instanceof TypedExpr.Block blk) {
            for (TypedExpr stmt : blk.statements()) {
                if (alwaysExits(stmt)) {
                    return true;
                }
            }
            return false;
        }
        if (expr instanceof TypedExpr.Return
                || expr instanceof TypedExpr.Throw
                || expr instanceof TypedExpr.Break
                || expr instanceof TypedExpr.Continue) {
            return true;
        }
        if (expr instanceof TypedExpr.If ifExpr) {
            return ifExpr.elseBranch() != null
                    && alwaysExits(ifExpr.thenBranch())
                    && alwaysExits(ifExpr.elseBranch());
        }
        if (expr instanceof TypedExpr.NullCoalesce nc) {
            return alwaysExits(nc.left())
                    || (nc.left().type() == org.babblelang.analysis.model.Type.NULL
                            && alwaysExits(nc.right()));
        }
        if (expr instanceof TypedExpr.Match m && m.elseArm() != null) {
            if (!alwaysExits(m.elseArm().body())) {
                return false;
            }
            for (TypedExpr.TypedMatchArm arm : m.arms()) {
                if (!alwaysExits(arm.body())) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
