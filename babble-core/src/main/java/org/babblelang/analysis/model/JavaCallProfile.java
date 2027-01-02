package org.babblelang.analysis.model;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

/**
 * The effect and capability profile of one Java method or constructor, as curated axioms or
 * bytecode inference describe it to {@code JavaEffectResolver}: effects, receiver and parameter
 * {@link CallContract.SlotMode}s, {@code nothrow}, view and freshness of the result, and callback
 * parameters ({@code BIP052}, {@code BIP053-I2}, {@code BIP098-D3}). {@code facts} says how each of
 * those facts is known ({@code BIP054-D4}); it explains the profile, so equality ignores it.
 */
public record JavaCallProfile(
        EffectSet effects,
        CallContract.SlotMode receiverMode,
        CallContract.SlotMode[] paramModes,
        boolean explicitNothrow,
        boolean view,
        boolean fresh,
        Set<Integer> callingParams,
        boolean storesCallback,
        JavaFactTiers facts,
        Set<Integer> inferredCallingParams) {

    public JavaCallProfile {
        callingParams = callingParams != null ? callingParams : Set.of();
        inferredCallingParams = inferredCallingParams != null ? inferredCallingParams : Set.of();
    }

    public JavaCallProfile(
            EffectSet effects,
            CallContract.SlotMode receiverMode,
            CallContract.SlotMode[] paramModes,
            boolean explicitNothrow,
            boolean view,
            boolean fresh,
            Set<Integer> callingParams,
            boolean storesCallback,
            JavaFactTiers facts) {
        this(
                effects,
                receiverMode,
                paramModes,
                explicitNothrow,
                view,
                fresh,
                callingParams,
                storesCallback,
                facts,
                Set.of());
    }

    /** This profile, with each of its facts labelled verified or trusted by {@code tiers}. */
    public JavaCallProfile withFacts(JavaFactTiers tiers) {
        return new JavaCallProfile(
                effects,
                receiverMode,
                paramModes,
                explicitNothrow,
                view,
                fresh,
                callingParams,
                storesCallback,
                tiers,
                inferredCallingParams);
    }

    /**
     * This profile, with bytecode-proven during-call SAM parameter indices marked borrowed ({@code
     * BIP054-D9}).
     */
    public JavaCallProfile withInferredCallingParams(Set<Integer> duringCall) {
        if (duringCall == null || duringCall.isEmpty()) {
            return this;
        }
        CallContract.SlotMode[] nextModes = paramModes.clone();
        for (int p : duringCall) {
            if (p >= 0 && p < nextModes.length) {
                CallContract.SlotMode old = nextModes[p];
                if (!old.borrow()) {
                    nextModes[p] =
                            new CallContract.SlotMode(
                                    old.mut(),
                                    old.shallow(),
                                    true,
                                    old.unique(),
                                    old.read(),
                                    old.mayWriteRef());
                }
            }
        }
        return new JavaCallProfile(
                effects,
                receiverMode,
                nextModes,
                explicitNothrow,
                view,
                fresh,
                callingParams,
                storesCallback,
                facts,
                Set.copyOf(duringCall));
    }

    /** Whether parameter {@code paramIdx} is curated or bytecode-proven to run only during call. */
    public boolean isDuringCall(int paramIdx) {
        return callingParams.contains(paramIdx) || inferredCallingParams.contains(paramIdx);
    }

    public JavaCallProfile asTerminating() {
        return new JavaCallProfile(
                effects.asTerminating(),
                receiverMode,
                paramModes,
                explicitNothrow,
                view,
                fresh,
                callingParams,
                storesCallback,
                facts,
                inferredCallingParams);
    }

    public JavaCallProfile(
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean explicitNothrow,
            boolean view,
            boolean shallow,
            boolean fresh,
            boolean readsReceiver,
            boolean[] readParams,
            Set<Integer> callingParams,
            boolean storesCallback) {
        this(
                effects,
                new CallContract.SlotMode(
                        mutReceiver, shallow, borrowReceiver, false, readsReceiver),
                CallContract.SlotMode.fromArrays(mutParams, borrowParams, uniqueParams, readParams),
                explicitNothrow,
                view,
                fresh,
                callingParams != null ? callingParams : Set.of(),
                storesCallback,
                JavaFactTiers.NONE,
                Set.of());
    }

    public JavaCallProfile(
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean explicitNothrow,
            boolean view,
            boolean shallow,
            boolean fresh,
            boolean readsReceiver,
            boolean[] readParams) {
        this(
                effects,
                mutReceiver,
                borrowReceiver,
                mutParams,
                borrowParams,
                uniqueParams,
                explicitNothrow,
                view,
                shallow,
                fresh,
                readsReceiver,
                readParams,
                Set.of(),
                false);
    }

    public JavaCallProfile(
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean explicitNothrow,
            boolean view,
            boolean shallow,
            boolean fresh) {
        this(
                effects,
                mutReceiver,
                borrowReceiver,
                mutParams,
                borrowParams,
                uniqueParams,
                explicitNothrow,
                view,
                shallow,
                fresh,
                true,
                allTrue(mutParams.length));
    }

    public JavaCallProfile(
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean explicitNothrow) {
        this(
                effects,
                mutReceiver,
                borrowReceiver,
                mutParams,
                borrowParams,
                uniqueParams,
                explicitNothrow,
                false,
                false,
                false,
                true,
                allTrue(mutParams.length));
    }

    public JavaCallProfile(
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean explicitNothrow) {
        this(
                effects,
                mutReceiver,
                borrowReceiver,
                mutParams,
                borrowParams,
                new boolean[mutParams.length],
                explicitNothrow,
                false,
                false,
                false,
                true,
                allTrue(mutParams.length));
    }

    public boolean mutReceiver() {
        return receiverMode.mut();
    }

    public boolean borrowReceiver() {
        return receiverMode.borrow();
    }

    public boolean shallow() {
        return receiverMode.shallow();
    }

    public boolean readsReceiver() {
        return receiverMode.read();
    }

    public boolean[] mutParams() {
        return CallContract.SlotMode.mutFlags(paramModes);
    }

    public boolean[] borrowParams() {
        return CallContract.SlotMode.borrowFlags(paramModes);
    }

    public boolean[] uniqueParams() {
        return CallContract.SlotMode.uniqueFlags(paramModes);
    }

    public boolean[] readParams() {
        return CallContract.SlotMode.readFlags(paramModes);
    }

    public Purity purity() {
        return Purity.of(effects, paramModes);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof JavaCallProfile that)) {
            return false;
        }
        return explicitNothrow == that.explicitNothrow
                && view == that.view
                && fresh == that.fresh
                && storesCallback == that.storesCallback
                && Objects.equals(effects, that.effects)
                && Objects.equals(receiverMode, that.receiverMode)
                && Objects.equals(callingParams, that.callingParams)
                && Objects.equals(inferredCallingParams, that.inferredCallingParams)
                && Arrays.equals(paramModes, that.paramModes);
    }

    @Override
    public int hashCode() {
        int result =
                Objects.hash(
                        effects,
                        receiverMode,
                        explicitNothrow,
                        view,
                        fresh,
                        callingParams,
                        inferredCallingParams,
                        storesCallback);
        return 31 * result + Arrays.hashCode(paramModes);
    }

    private static boolean[] allTrue(int n) {
        boolean[] arr = new boolean[n];
        Arrays.fill(arr, true);
        return arr;
    }
}
