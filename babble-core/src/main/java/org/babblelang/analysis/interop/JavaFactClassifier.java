package org.babblelang.analysis.interop;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaFact;
import org.babblelang.analysis.model.JavaFactTiers.Tier;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.effects.Effect;

/**
 * Labels every fact of a Java call contract {@link Tier#VERIFIED} or {@link Tier#TRUSTED} ({@code
 * BIP054-D4}).
 *
 * <p>A fact is verified when {@link BytecodeEffectAnalyzer} still proves it with no axiom at all,
 * on the method or on anything it calls. A fact inferred through a curated callee is therefore
 * trusted: its proof is only as good as that axiom. A method that a subclass may override is
 * trusted too, since the proof covers only the body that was read. Failing to prove a fact never
 * removes it ({@code BIP054-D5}).
 */
public final class JavaFactClassifier {
    private JavaFactClassifier() {}

    /**
     * The tiers of what {@code profile}, and {@code axiom} if not null, state about {@code exec}.
     */
    static Map<JavaFact, Tier> classify(
            Executable exec,
            JavaCallProfile profile,
            AxiomData.MemberAxiom axiom,
            boolean returnNonNull,
            boolean exactReceiver,
            boolean bytecodeAnalysis,
            ClassLoader loader) {
        Set<JavaFact> stated = stated(exec, profile, axiom, returnNonNull);
        Set<JavaFact> proved =
                stated.isEmpty()
                                || exec == null
                                || !bytecodeAnalysis
                                || !(exactReceiver || isClosed(exec))
                        ? Set.of()
                        : proved(
                                exec,
                                profile,
                                stated,
                                BytecodeEffectAnalyzer.analyze(exec, AxiomRegistry.EMPTY, loader),
                                loader);
        Map<JavaFact, Tier> out = new EnumMap<>(JavaFact.class);
        for (JavaFact fact : stated) {
            out.put(fact, proved.contains(fact) ? Tier.VERIFIED : Tier.TRUSTED);
        }
        return out;
    }

    /** Whether no subclass can replace the body of {@code exec} that bytecode analysis reads. */
    static boolean isClosed(Executable exec) {
        int mods = exec.getModifiers();
        return exec instanceof Constructor<?>
                || Modifier.isStatic(mods)
                || Modifier.isPrivate(mods)
                || Modifier.isFinal(mods)
                || Modifier.isFinal(exec.getDeclaringClass().getModifiers());
    }

    private static Set<JavaFact> stated(
            Executable exec,
            JavaCallProfile profile,
            AxiomData.MemberAxiom axiom,
            boolean returnNonNull) {
        Set<JavaFact> out = EnumSet.noneOf(JavaFact.class);
        EffectSet effects = profile.effects();
        boolean hasReceiver =
                exec instanceof Method m
                        ? !Modifier.isStatic(m.getModifiers())
                        : exec == null && (profile.mutReceiver() || profile.borrowReceiver());
        boolean[] borrow = profile.borrowParams();
        boolean[] mut = profile.mutParams();
        boolean[] references = referenceParams(exec, mut.length);
        addEffects(effects, out);
        for (Effect e : EffectSet.ALGEBRAIC_ORDER) {
            if (effects.has(e)) {
                out.add(JavaFact.ALGEBRAIC);
            }
        }
        for (int i = 0; i < references.length; i++) {
            if (references[i] && borrow[i]) {
                out.add(JavaFact.ARGUMENTS_NOT_KEPT);
            }
            if (references[i] && !mut[i] && effects.isHermetic()) {
                out.add(JavaFact.ARGUMENTS_UNCHANGED);
            }
        }
        if (hasReceiver) {
            if (profile.borrowReceiver()) {
                out.add(JavaFact.RECEIVER_NOT_KEPT);
            }
            if (effects.isHermetic() && !profile.mutReceiver()) {
                out.add(JavaFact.RECEIVER_UNCHANGED);
            }
            if (profile.mutReceiver() && profile.shallow()) {
                out.add(JavaFact.RECEIVER_SHALLOW);
            }
        }
        if (returnsReference(exec)) {
            if (profile.fresh() || effects.uniqueResult()) {
                out.add(JavaFact.RESULT_FRESH);
            }
            if (profile.view()) {
                out.add(JavaFact.RESULT_VIEW);
            }
            if (returnNonNull && exec instanceof Method) {
                out.add(JavaFact.RESULT_NON_NULL);
            }
        }
        if (!profile.callingParams().isEmpty() || !profile.inferredCallingParams().isEmpty()) {
            out.add(JavaFact.CALLBACKS_DURING_CALL);
        }
        if (axiom != null) {
            if (axiom.foldable()) {
                out.add(JavaFact.FOLDABLE);
            }
            if (axiom.returnBound() != AxiomData.ReturnBound.NONE
                    || axiom.returnScalarBounds() != null) {
                out.add(JavaFact.RESULT_BOUNDS);
            }
            if (axiom.returnNullness() == Nullness.NON_NULL && returnsReference(exec)) {
                out.add(JavaFact.RESULT_NON_NULL);
            }
        }
        return out;
    }

    /** What {@code proof} establishes about {@code exec}, for the slots {@code profile} narrows. */
    private static Set<JavaFact> proved(
            Executable exec,
            JavaCallProfile profile,
            Set<JavaFact> stated,
            BytecodeEffectAnalyzer.Result proof,
            ClassLoader loader) {
        Set<JavaFact> out = EnumSet.noneOf(JavaFact.class);
        if (proof.returnNonNull()) {
            out.add(JavaFact.RESULT_NON_NULL);
        }
        Set<Integer> verifiedCalling =
                (stated.contains(JavaFact.CALLBACKS_DURING_CALL)
                                        || stated.contains(JavaFact.ARGUMENTS_NOT_KEPT))
                                && JavaCallbackAnalyzer.hasSamParam(exec)
                        ? JavaCallbackAnalyzer.duringCallSamParams(
                                exec, AxiomRegistry.EMPTY, loader)
                        : Set.of();
        if (stated.contains(JavaFact.CALLBACKS_DURING_CALL)
                && verifiedCalling.containsAll(profile.callingParams())
                && verifiedCalling.containsAll(profile.inferredCallingParams())) {
            out.add(JavaFact.CALLBACKS_DURING_CALL);
        }
        boolean[] references = referenceParams(exec, exec.getParameterCount());
        if (proof.effects().isUnconstrained()) {
            if (stated.contains(JavaFact.ARGUMENTS_NOT_KEPT) && !verifiedCalling.isEmpty()) {
                boolean notKept = true;
                for (int i = 0; i < references.length; i++) {
                    if (references[i] && profile.borrowParams()[i]) {
                        notKept &= verifiedCalling.contains(i);
                    }
                }
                if (notKept) {
                    out.add(JavaFact.ARGUMENTS_NOT_KEPT);
                }
            }
            return out;
        }
        JavaCallProfile proven = proof.toProfile(exec);
        addEffects(proof.effects(), out);
        if (proven.borrowReceiver()) {
            out.add(JavaFact.RECEIVER_NOT_KEPT);
        }
        if (!proven.mutReceiver()) {
            out.add(JavaFact.RECEIVER_UNCHANGED);
        }
        if (!proven.mutReceiver() || proven.shallow()) {
            out.add(JavaFact.RECEIVER_SHALLOW);
        }
        if (proven.fresh()) {
            out.add(JavaFact.RESULT_FRESH);
        }
        if (proven.view()) {
            out.add(JavaFact.RESULT_VIEW);
        }
        boolean unchanged = true;
        boolean notKept = true;
        for (int i = 0; i < references.length; i++) {
            if (references[i]) {
                unchanged &= profile.mutParams()[i] || !proven.mutParams()[i];
                notKept &=
                        !profile.borrowParams()[i]
                                || proven.borrowParams()[i]
                                || verifiedCalling.contains(i);
            }
        }
        if (unchanged) {
            out.add(JavaFact.ARGUMENTS_UNCHANGED);
        }
        if (notKept) {
            out.add(JavaFact.ARGUMENTS_NOT_KEPT);
        }
        return out;
    }

    private static void addEffects(EffectSet effects, Set<JavaFact> out) {
        if (effects.isHermetic()) {
            out.add(JavaFact.NO_IO);
        }
        if (effects.isDeterministic()) {
            out.add(JavaFact.DETERMINISTIC);
        }
        if (effects.isNothrow()) {
            out.add(JavaFact.NOTHROW);
        }
        if (effects.terminating()) {
            out.add(JavaFact.TERMINATING);
        }
        if (effects.has(Effect.THREADSAFE)) {
            out.add(JavaFact.THREADSAFE);
        }
    }

    private static boolean[] referenceParams(Executable exec, int count) {
        boolean[] out = new boolean[count];
        Class<?>[] types = exec != null ? exec.getParameterTypes() : null;
        for (int i = 0; i < count; i++) {
            out[i] = types == null || !types[i].isPrimitive();
        }
        return out;
    }

    private static boolean returnsReference(Executable exec) {
        return !(exec instanceof Method m) || !m.getReturnType().isPrimitive();
    }
}
