package org.babblelang.analysis.model;

import org.babblelang.common.TestOnly;

/**
 * The purity lattice Java call profiles ({@link JavaCallProfile}) and Babble callable summaries
 * ({@link CallableSummary}) share ({@code BIP027-I5}, {@code BIP098-D3}), after OPAL's unified
 * purity lattice (Helm et al., ASE 2018): how far a callee is from pure, as the product of three
 * bits, joined pointwise.
 *
 * <pre>
 *                 PURE
 *               /      \
 *   SIDE_EFFECT_FREE   CONTEXTUALLY_PURE
 *               \      /
 *    CONTEXTUALLY_SIDE_EFFECT_FREE
 *                  |
 *                IMPURE
 * </pre>
 *
 * <p>"Contextually" means the callee mutates its arguments ({@code mut} parameters) and nothing
 * else outside its frame; the receiver is left to {@link EffectSet#mutThis()}, which only matters
 * for a method call. {@code SIDE_EFFECT_FREE} is Babble's {@code volatile}: it reads state it does
 * not own, so its result is not deterministic. {@code IMPURE} is anything not hermetic: I/O, or
 * mutation of state outside the frame.
 *
 * <p>AST-free.
 */
public enum Purity {
    PURE(false, false, false),
    SIDE_EFFECT_FREE(false, true, false),
    CONTEXTUALLY_PURE(true, false, false),
    CONTEXTUALLY_SIDE_EFFECT_FREE(true, true, false),
    IMPURE(true, true, true);

    private final boolean mutatesArguments;
    private final boolean volatileReads;
    private final boolean impure;

    Purity(boolean mutatesArguments, boolean volatileReads, boolean impure) {
        this.mutatesArguments = mutatesArguments;
        this.volatileReads = volatileReads;
        this.impure = impure;
    }

    /**
     * The purity of a callee with {@code effects} that mutates the arguments it is given iff {@code
     * mutatesArguments}.
     */
    public static Purity of(EffectSet effects, boolean mutatesArguments) {
        if (!effects.isHermetic()) {
            return IMPURE;
        }
        return of(mutatesArguments, !effects.isDeterministic(), false);
    }

    /**
     * {@link #of(EffectSet, boolean)} for a callee whose {@code mut} parameters are {@code
     * mutParams}.
     */
    public static Purity of(EffectSet effects, boolean[] mutParams) {
        boolean any = false;
        if (mutParams != null) {
            for (boolean b : mutParams) {
                if (b) {
                    any = true;
                    break;
                }
            }
        }
        return of(effects, any);
    }

    /** {@link #of(EffectSet, boolean)} for a callee using {@link CallContract.SlotMode} slots. */
    public static Purity of(EffectSet effects, CallContract.SlotMode[] paramModes) {
        boolean anyMut = false;
        if (paramModes != null) {
            for (CallContract.SlotMode m : paramModes) {
                if (m.mut() && !m.unique()) {
                    anyMut = true;
                    break;
                }
            }
        }
        return of(effects, anyMut);
    }

    private static Purity of(boolean mutatesArguments, boolean volatileReads, boolean impure) {
        if (impure) {
            return IMPURE;
        }
        if (mutatesArguments) {
            return volatileReads ? CONTEXTUALLY_SIDE_EFFECT_FREE : CONTEXTUALLY_PURE;
        }
        return volatileReads ? SIDE_EFFECT_FREE : PURE;
    }

    /** Hermetic, and mutates none of its arguments. */
    public boolean mutatesNothing() {
        return !impure && !mutatesArguments;
    }

    /** Hermetic, and its result depends on its arguments only. */
    @TestOnly
    public boolean isDeterministic() {
        return !impure && !volatileReads;
    }

    /** The join: what calling either may do (downward in the diagram). */
    @TestOnly
    public Purity join(Purity other) {
        return of(
                mutatesArguments || other.mutatesArguments,
                volatileReads || other.volatileReads,
                impure || other.impure);
    }

    /** Whether this is at least as pure as {@code other} (above it in the diagram, or it). */
    @TestOnly
    public boolean atLeastAsPureAs(Purity other) {
        return join(other) == other;
    }
}
