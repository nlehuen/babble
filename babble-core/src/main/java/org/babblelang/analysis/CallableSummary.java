package org.babblelang.analysis;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.common.TestOnly;

/**
 * The inter-procedural effect and capability summary of one Babble callable, as {@link
 * EffectChecker} infers it and every call site applies it: effects, receiver and parameter {@link
 * CallContract.SlotMode}s, frame owners read or written, return provenance and return capability
 * ({@code BIP052}, {@code BIP053-I2}).
 */
record CallableSummary(
        EffectSet effects,
        CallContract.SlotMode receiverMode,
        CallContract.SlotMode[] paramModes,
        Set<Object> frameReadOwners,
        Set<Object> frameWriteOwners,
        BitSet returnParams,
        boolean returnThis,
        boolean returnExternal,
        boolean returnKnown,
        BitSet ctorStoredParams,
        boolean throwsJavaError,
        Capability returnCapability,
        CallableSummary.ThisFieldFootprint thisFootprint) {

    /**
     * Bounded per-field summary of {@code this} accesses performed by a callable (direct {@code
     * this.f} accesses and transitive intra-class {@code this.helper(...)} calls, {@code
     * BIP101-D4}). Falls back to {@code wholeThisRead}/{@code wholeThisMutated} whenever bare
     * {@code this} escapes, dispatches through an interface/external target, or exceeds {@link
     * #MAX_FIELDS}.
     */
    record ThisFieldFootprint(
            Set<String> readFields,
            Set<String> mutatedFields,
            boolean wholeThisRead,
            boolean wholeThisMutated) {
        static final int MAX_FIELDS = 16;
        static final ThisFieldFootprint EMPTY =
                new ThisFieldFootprint(Set.of(), Set.of(), false, false);

        ThisFieldFootprint {
            readFields =
                    wholeThisRead || readFields == null || readFields.isEmpty()
                            ? Set.of()
                            : Set.copyOf(readFields);
            mutatedFields =
                    wholeThisMutated || mutatedFields == null || mutatedFields.isEmpty()
                            ? Set.of()
                            : Set.copyOf(mutatedFields);
        }

        boolean isEmpty() {
            return !wholeThisRead
                    && !wholeThisMutated
                    && readFields.isEmpty()
                    && mutatedFields.isEmpty();
        }

        static ThisFieldFootprint join(ThisFieldFootprint a, ThisFieldFootprint b) {
            if (a == null || a.isEmpty()) {
                return b != null ? b : EMPTY;
            }
            if (b == null || b.isEmpty()) {
                return a;
            }
            boolean wholeR = a.wholeThisRead || b.wholeThisRead;
            boolean wholeM = a.wholeThisMutated || b.wholeThisMutated;
            Set<String> r = Set.of();
            if (!wholeR) {
                java.util.LinkedHashSet<String> merged =
                        new java.util.LinkedHashSet<>(a.readFields);
                merged.addAll(b.readFields);
                if (merged.size() > MAX_FIELDS) {
                    wholeR = true;
                } else {
                    r = Set.copyOf(merged);
                }
            }
            Set<String> m = Set.of();
            if (!wholeM) {
                java.util.LinkedHashSet<String> merged =
                        new java.util.LinkedHashSet<>(a.mutatedFields);
                merged.addAll(b.mutatedFields);
                if (merged.size() > MAX_FIELDS) {
                    wholeM = true;
                } else {
                    m = Set.copyOf(merged);
                }
            }
            return new ThisFieldFootprint(r, m, wholeR, wholeM);
        }
    }

    static final BitSet EMPTY_BITS = new BitSet(0);

    CallableSummary {
        returnCapability =
                returnCapability != null
                        ? returnCapability
                        : (effects != null && effects.uniqueResult()
                                ? Capability.MUT_UNIQUE
                                : Capability.CONST_BORROWED);
        thisFootprint = thisFootprint != null ? thisFootprint : ThisFieldFootprint.EMPTY;
    }

    CallableSummary(
            EffectSet effects,
            CallContract.SlotMode receiverMode,
            CallContract.SlotMode[] paramModes,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            BitSet returnParams,
            boolean returnThis,
            boolean returnExternal,
            boolean returnKnown,
            BitSet ctorStoredParams,
            boolean throwsJavaError,
            Capability returnCapability) {
        this(
                effects,
                receiverMode,
                paramModes,
                frameReadOwners,
                frameWriteOwners,
                returnParams,
                returnThis,
                returnExternal,
                returnKnown,
                ctorStoredParams,
                throwsJavaError,
                returnCapability,
                ThisFieldFootprint.EMPTY);
    }

    CallableSummary(
            EffectSet effects,
            CallContract.SlotMode receiverMode,
            CallContract.SlotMode[] paramModes,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            BitSet returnParams,
            boolean returnThis,
            boolean returnExternal,
            boolean returnKnown,
            BitSet ctorStoredParams,
            boolean throwsJavaError) {
        this(
                effects,
                receiverMode,
                paramModes,
                frameReadOwners,
                frameWriteOwners,
                returnParams,
                returnThis,
                returnExternal,
                returnKnown,
                ctorStoredParams,
                throwsJavaError,
                effects != null && effects.uniqueResult()
                        ? Capability.MUT_UNIQUE
                        : Capability.CONST_BORROWED);
    }

    CallableSummary(
            EffectSet effects,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            boolean deepMutThis,
            BitSet returnParams,
            boolean returnThis,
            boolean returnExternal,
            boolean returnKnown,
            BitSet ctorStoredParams,
            boolean[] readParams,
            boolean readsThis,
            boolean throwsJavaError) {
        this(
                effects,
                new CallContract.SlotMode(
                        effects.mutThis(),
                        effects.mutThis() && !deepMutThis,
                        effects.borrowThis(),
                        false,
                        readsThis),
                CallContract.SlotMode.fromArrays(mutParams, borrowParams, uniqueParams, readParams),
                frameReadOwners,
                frameWriteOwners,
                returnParams,
                returnThis,
                returnExternal,
                returnKnown,
                ctorStoredParams,
                throwsJavaError);
    }

    CallableSummary(
            EffectSet effects,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            boolean deepMutThis,
            BitSet returnParams,
            boolean returnThis,
            boolean returnExternal,
            boolean returnKnown,
            BitSet ctorStoredParams,
            boolean[] readParams,
            boolean readsThis) {
        this(
                effects,
                mutParams,
                borrowParams,
                uniqueParams,
                frameReadOwners,
                frameWriteOwners,
                deepMutThis,
                returnParams,
                returnThis,
                returnExternal,
                returnKnown,
                ctorStoredParams,
                readParams,
                readsThis,
                false);
    }

    CallableSummary(
            EffectSet effects,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            Set<Object> frameReadOwners,
            Set<Object> frameWriteOwners,
            boolean deepMutThis,
            BitSet returnParams,
            boolean returnThis,
            boolean returnExternal,
            boolean returnKnown,
            BitSet ctorStoredParams) {
        this(
                effects,
                mutParams,
                borrowParams,
                uniqueParams,
                frameReadOwners,
                frameWriteOwners,
                deepMutThis,
                returnParams,
                returnThis,
                returnExternal,
                returnKnown,
                ctorStoredParams,
                new boolean[mutParams.length],
                false,
                false);
    }

    boolean[] mutParams() {
        return CallContract.SlotMode.mutFlags(paramModes);
    }

    boolean[] borrowParams() {
        return CallContract.SlotMode.borrowFlags(paramModes);
    }

    boolean[] uniqueParams() {
        return CallContract.SlotMode.uniqueFlags(paramModes);
    }

    boolean[] readParams() {
        return CallContract.SlotMode.readFlags(paramModes);
    }

    boolean deepMutThis() {
        return receiverMode.mut() && !receiverMode.shallow();
    }

    boolean readsThis() {
        return receiverMode.read();
    }

    Purity purity() {
        return Purity.of(effects, paramModes);
    }

    @TestOnly
    CallableSummary(EffectSet effects, boolean[] mutParams, boolean[] borrowParams) {
        this(
                effects,
                mutParams,
                borrowParams,
                new boolean[mutParams.length],
                Set.of(),
                Set.of(),
                false,
                EMPTY_BITS,
                false,
                false,
                false,
                EMPTY_BITS,
                new boolean[mutParams.length],
                false);
    }

    CallableSummary(
            EffectSet effects,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams) {
        this(
                effects,
                mutParams,
                borrowParams,
                uniqueParams,
                Set.of(),
                Set.of(),
                false,
                EMPTY_BITS,
                false,
                false,
                false,
                EMPTY_BITS,
                new boolean[mutParams.length],
                false);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof CallableSummary that)) {
            return false;
        }
        return returnThis == that.returnThis
                && returnExternal == that.returnExternal
                && returnKnown == that.returnKnown
                && throwsJavaError == that.throwsJavaError
                && Objects.equals(effects, that.effects)
                && Objects.equals(receiverMode, that.receiverMode)
                && Arrays.equals(paramModes, that.paramModes)
                && Objects.equals(frameReadOwners, that.frameReadOwners)
                && Objects.equals(frameWriteOwners, that.frameWriteOwners)
                && Objects.equals(returnParams, that.returnParams)
                && Objects.equals(ctorStoredParams, that.ctorStoredParams)
                && returnCapability == that.returnCapability
                && Objects.equals(thisFootprint, that.thisFootprint);
    }

    @Override
    public int hashCode() {
        int result =
                Objects.hash(
                        effects,
                        receiverMode,
                        frameReadOwners,
                        frameWriteOwners,
                        returnParams,
                        returnThis,
                        returnExternal,
                        returnKnown,
                        ctorStoredParams,
                        throwsJavaError,
                        returnCapability,
                        thisFootprint);
        return 31 * result + Arrays.hashCode(paramModes);
    }
}
