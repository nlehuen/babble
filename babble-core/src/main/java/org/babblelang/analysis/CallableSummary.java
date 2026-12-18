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
        Capability returnCapability) {

    static final BitSet EMPTY_BITS = new BitSet(0);

    CallableSummary {
        returnCapability =
                returnCapability != null
                        ? returnCapability
                        : (effects != null && effects.uniqueResult()
                                ? Capability.MUT_UNIQUE
                                : Capability.CONST_BORROWED);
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
                && returnCapability == that.returnCapability;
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
                        returnCapability);
        return 31 * result + Arrays.hashCode(paramModes);
    }
}
