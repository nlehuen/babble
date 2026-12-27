package org.babblelang.analysis.interop;

import java.lang.reflect.Method;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.common.TestOnly;
import org.babblelang.effects.Effect;

/**
 * Per-engine host effect policy (BIP007 §3.1, §6.2; BIP016-D8).
 *
 * <p>The assumptions a host registers on {@code BabbleScriptEngine} ({@code assumeEffects}, {@code
 * assumeConstructorEffects}, {@code markIO}) are lowered by {@link Registry} into an {@link
 * AxiomData.AxiomTable}, the same table {@code axiom X.m: fn ...} declarations build ({@code
 * BIP027-D6}): a method assumption is a named member axiom applying to the method's overrides, a
 * constructor assumption is a {@code new} axiom, and a class assumption is an {@code exact}
 * wildcard ({@code def *}) on the class itself.
 */
public final class HostEffects {

    public static final HostEffects DEFAULT =
            new HostEffects(
                    true,
                    true,
                    true,
                    AxiomData.AxiomTable.EMPTY,
                    AxiomRegistry.standard(),
                    Set.of());

    private final boolean allowAxioms;
    private final boolean allowTopLevelIO;
    private final boolean bytecodeEffectAnalysis;
    private final AxiomData.AxiomTable hostAxioms;
    private final AxiomRegistry axiomRegistry;
    private final Set<String> hostBindings;

    /**
     * The host's {@code babble.verify} setting for this analysis (a per-engine binding, like the
     * compiler's), or null to read the system property.
     */
    private final Boolean verify;

    /**
     * Optional target project {@link ClassLoader} for resolving Java types and bytecode effects
     * (used by {@code babble-maven-plugin} and hosts compiling against an isolated classpath; null
     * falls back to the compiler's own class loader).
     */
    private final ClassLoader classLoader;

    /**
     * Whether the module under analysis is the trusted embedded standard library, whose module
     * initialization (such as binding a Java class) is vouched for rather than checked.
     */
    private final boolean trustedInit;

    public HostEffects(
            boolean allowAxioms,
            boolean allowTopLevelIO,
            boolean bytecodeEffectAnalysis,
            AxiomData.AxiomTable hostAxioms,
            AxiomRegistry axiomRegistry) {
        this(
                allowAxioms,
                allowTopLevelIO,
                bytecodeEffectAnalysis,
                hostAxioms,
                axiomRegistry,
                Set.of());
    }

    public HostEffects(
            boolean allowAxioms,
            boolean allowTopLevelIO,
            boolean bytecodeEffectAnalysis,
            AxiomData.AxiomTable hostAxioms,
            AxiomRegistry axiomRegistry,
            Set<String> hostBindings) {
        this(
                allowAxioms,
                allowTopLevelIO,
                bytecodeEffectAnalysis,
                hostAxioms,
                axiomRegistry,
                hostBindings,
                null,
                null,
                false);
    }

    private HostEffects(
            boolean allowAxioms,
            boolean allowTopLevelIO,
            boolean bytecodeEffectAnalysis,
            AxiomData.AxiomTable hostAxioms,
            AxiomRegistry axiomRegistry,
            Set<String> hostBindings,
            Boolean verify,
            ClassLoader classLoader,
            boolean trustedInit) {
        this.trustedInit = trustedInit;
        this.verify = verify;
        this.classLoader = classLoader;
        this.allowAxioms = allowAxioms;
        this.allowTopLevelIO = allowTopLevelIO;
        this.bytecodeEffectAnalysis = bytecodeEffectAnalysis;
        this.hostAxioms = hostAxioms != null ? hostAxioms : AxiomData.AxiomTable.EMPTY;
        this.axiomRegistry = axiomRegistry != null ? axiomRegistry : AxiomRegistry.standard();
        this.hostBindings =
                hostBindings == null || hostBindings.isEmpty()
                        ? Set.of()
                        : Set.copyOf(hostBindings);
    }

    public boolean allowAxioms() {
        return allowAxioms;
    }

    public boolean allowTopLevelIO() {
        return allowTopLevelIO;
    }

    public boolean bytecodeEffectAnalysis() {
        return bytecodeEffectAnalysis;
    }

    public AxiomRegistry axiomRegistry() {
        return axiomRegistry;
    }

    /**
     * External binding names currently present in the host's {@code ENGINE_SCOPE}, for {@code
     * eval}.
     */
    public Set<String> hostBindings() {
        return hostBindings;
    }

    /** Returns a copy of this policy seeded with the given host binding names. */
    public HostEffects withHostBindings(Set<String> bindings) {
        Set<String> next = bindings == null || bindings.isEmpty() ? Set.of() : bindings;
        if (next.isEmpty() && hostBindings.isEmpty()) {
            return this;
        }
        return new HostEffects(
                allowAxioms,
                allowTopLevelIO,
                bytecodeEffectAnalysis,
                hostAxioms,
                axiomRegistry,
                next,
                verify,
                classLoader,
                trustedInit);
    }

    /**
     * Whether the module under analysis is the trusted embedded standard library: its module
     * initialization is vouched hermetic, so it may bind Java classes at top level even when {@link
     * #allowTopLevelIO()} is off, and modules importing it still initialize hermetically.
     */
    public boolean trustedInit() {
        return trustedInit;
    }

    /**
     * Returns a copy of this policy for the trusted embedded standard library: it may declare
     * {@code axiom}s and its module initialization is trusted (see {@link #trustedInit()}), even on
     * an engine whose own code may do neither.
     */
    public HostEffects forTrustedStd() {
        if (allowAxioms && trustedInit) {
            return this;
        }
        return new HostEffects(
                true,
                allowTopLevelIO,
                bytecodeEffectAnalysis,
                hostAxioms,
                axiomRegistry,
                hostBindings,
                verify,
                classLoader,
                true);
    }

    /** {@code babble.verify} for this analysis: the host's setting, else the system property. */
    public boolean verify() {
        return verify != null ? verify : Boolean.getBoolean("babble.verify");
    }

    /** Returns a copy of this policy whose analyses verify as {@code verify} says. */
    public HostEffects withVerify(boolean verify) {
        if (this.verify != null && this.verify == verify) {
            return this;
        }
        return new HostEffects(
                allowAxioms,
                allowTopLevelIO,
                bytecodeEffectAnalysis,
                hostAxioms,
                axiomRegistry,
                hostBindings,
                verify,
                classLoader,
                trustedInit);
    }

    /** Optional target {@link ClassLoader} for Java type/effect resolution, or null for default. */
    public ClassLoader classLoader() {
        return classLoader;
    }

    /** Returns a copy of this policy resolving Java classes through {@code classLoader}. */
    public HostEffects withClassLoader(ClassLoader classLoader) {
        if (this.classLoader == classLoader) {
            return this;
        }
        return new HostEffects(
                allowAxioms,
                allowTopLevelIO,
                bytecodeEffectAnalysis,
                hostAxioms,
                axiomRegistry,
                hostBindings,
                verify,
                classLoader,
                trustedInit);
    }

    /** The host's assumptions, as axioms. */
    public AxiomData.AxiomTable hostAxioms() {
        return hostAxioms;
    }

    public static boolean hasMethodNamed(Class<?> owner, String methodName) {
        for (Method m : owner.getMethods()) {
            if (m.getName().equals(methodName)) {
                return true;
            }
        }
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(methodName)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * An engine's host registrations, the last one about a target replacing the previous one. Not
     * thread-safe: the engine guards it.
     */
    public static final class Registry {
        private record Key(Class<?> owner, String member) {}

        private final Map<Key, List<AxiomData.MemberAxiom>> entries = new LinkedHashMap<>();

        public boolean isEmpty() {
            return entries.isEmpty();
        }

        /** All methods and constructors of {@code target}. */
        public void assumeClass(Class<?> target, Effect... effects) {
            Objects.requireNonNull(target, "target");
            Lowered lowered = lower(Kind.CLASS, effects);
            putClass(target, lowered);
        }

        /** All overloads of {@code methodName} on {@code owner} and their overrides. */
        public void assumeMethod(Class<?> owner, String methodName, Effect... effects) {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(methodName, "methodName");
            Lowered lowered = lower(Kind.METHOD, effects);
            entries.put(
                    new Key(owner, methodName),
                    List.of(member(owner, methodName, AxiomData.MemberKind.ANY, false, lowered)));
        }

        /** The constructors of {@code target}. */
        public void assumeConstructor(Class<?> target, Effect... effects) {
            Objects.requireNonNull(target, "target");
            Lowered lowered = lower(Kind.CONSTRUCTOR, effects);
            entries.put(
                    new Key(target, "new"),
                    List.of(member(target, "new", AxiomData.MemberKind.STATIC, false, lowered)));
        }

        /** All methods and constructors of {@code target} perform I/O. */
        public void markIO(Class<?> target) {
            Objects.requireNonNull(target, "target");
            putClass(target, Lowered.IO);
        }

        /** The methods named {@code methodName} on {@code owner} perform I/O. */
        public void markIO(Class<?> owner, String methodName) {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(methodName, "methodName");
            entries.put(
                    new Key(owner, methodName),
                    List.of(
                            member(
                                    owner,
                                    methodName,
                                    AxiomData.MemberKind.ANY,
                                    false,
                                    Lowered.IO)));
        }

        /** The engine's policy with these registrations. */
        @TestOnly
        public HostEffects toHostEffects(
                boolean allowAxioms, boolean bytecodeEffectAnalysis, AxiomRegistry axiomRegistry) {
            return toHostEffects(allowAxioms, true, bytecodeEffectAnalysis, axiomRegistry);
        }

        /** The engine's policy with these registrations and top-level I/O setting. */
        public HostEffects toHostEffects(
                boolean allowAxioms,
                boolean allowTopLevelIO,
                boolean bytecodeEffectAnalysis,
                AxiomRegistry axiomRegistry) {
            if (allowAxioms
                    && allowTopLevelIO
                    && bytecodeEffectAnalysis
                    && entries.isEmpty()
                    && axiomRegistry == AxiomRegistry.standard()) {
                return DEFAULT;
            }
            AxiomData.Builder builder = new AxiomData.Builder();
            for (List<AxiomData.MemberAxiom> members : entries.values()) {
                for (AxiomData.MemberAxiom m : members) {
                    builder.addMemberAxiom(m);
                }
            }
            return new HostEffects(
                    allowAxioms,
                    allowTopLevelIO,
                    bytecodeEffectAnalysis,
                    builder.build(),
                    axiomRegistry);
        }

        private void putClass(Class<?> target, Lowered lowered) {
            // An exact wildcard on the class itself: the instance one for its methods, the static
            // one for its static methods and constructors.
            entries.put(
                    new Key(target, "*"),
                    List.of(
                            member(target, "*", AxiomData.MemberKind.INSTANCE, true, lowered),
                            member(target, "*", AxiomData.MemberKind.STATIC, true, lowered)));
        }

        private static AxiomData.MemberAxiom member(
                Class<?> owner,
                String name,
                AxiomData.MemberKind kind,
                boolean exact,
                Lowered lowered) {
            return AxiomData.MemberAxiom.host(
                    owner,
                    name,
                    kind,
                    exact,
                    lowered.effects(),
                    lowered.mutReceiver(),
                    lowered.sharedReceiver(),
                    lowered.nothrow());
        }
    }

    private enum Kind {
        METHOD,
        CONSTRUCTOR,
        CLASS
    }

    /** A host registration's {@link Effect}s, normalized into the effect set its axiom states. */
    private record Lowered(
            EffectSet effects, boolean mutReceiver, boolean sharedReceiver, boolean nothrow) {
        static final Lowered IO = new Lowered(EffectSet.IO_DECLARED, false, false, false);
    }

    private static Lowered lower(Kind kind, Effect... rawEffects) {
        Objects.requireNonNull(rawEffects, "effects");
        if (rawEffects.length == 0) {
            throw new IllegalArgumentException("Expected at least one Effect");
        }
        EnumSet<Effect> set = EnumSet.noneOf(Effect.class);
        for (Effect e : rawEffects) {
            Objects.requireNonNull(e, "effect");
            set.add(e);
        }
        if (set.contains(Effect.IO)) {
            if (set.size() > 1) {
                throw new IllegalArgumentException(
                        "Effect.IO cannot be combined with positive effects");
            }
            return Lowered.IO;
        }
        if (set.contains(Effect.PURE) && set.contains(Effect.MUT)) {
            throw new IllegalArgumentException(
                    "Effect.PURE and Effect.MUT are mutually exclusive: use Effect.MUT (or Effect.VOLATILE, Effect.MUT)");
        }
        if (set.contains(Effect.PURE) && set.contains(Effect.VOLATILE)) {
            throw new IllegalArgumentException(
                    "Effect.PURE and Effect.VOLATILE are mutually exclusive");
        }
        if (set.contains(Effect.BORROW) && set.contains(Effect.SHARED)) {
            throw new IllegalArgumentException(
                    "Effect.BORROW and Effect.SHARED are mutually exclusive");
        }
        if (kind == Kind.CONSTRUCTOR && set.contains(Effect.MUT)) {
            throw new IllegalArgumentException("Constructors cannot declare Effect.MUT");
        }
        if (kind == Kind.CLASS && set.contains(Effect.MUT)) {
            throw new IllegalArgumentException(
                    "Bare class overrides cannot declare Effect.MUT: register per method instead");
        }
        boolean mutReceiver = set.remove(Effect.MUT);
        boolean sharedReceiver = set.remove(Effect.SHARED);
        set.remove(Effect.BORROW);
        boolean uniqueResult = set.remove(Effect.UNIQUE);
        boolean volatileEffect = set.remove(Effect.VOLATILE);
        if (set.contains(Effect.PURE)) {
            set.add(Effect.HERMETIC);
            set.add(Effect.DETERMINISTIC);
        } else if (volatileEffect) {
            set.add(Effect.HERMETIC);
            set.remove(Effect.DETERMINISTIC);
            if (!mutReceiver) {
                set.add(Effect.PURE);
            }
        } else if (mutReceiver && !set.contains(Effect.HERMETIC)) {
            set.add(Effect.HERMETIC);
            set.add(Effect.DETERMINISTIC);
        }
        if (mutReceiver) {
            set.remove(Effect.PURE);
        }
        EffectSet effects =
                EffectSet.ofDeclared(
                        set,
                        mutReceiver,
                        !sharedReceiver,
                        sharedReceiver,
                        uniqueResult,
                        false,
                        volatileEffect,
                        true);
        return new Lowered(effects, mutReceiver, sharedReceiver, set.contains(Effect.NOTHROW));
    }
}
