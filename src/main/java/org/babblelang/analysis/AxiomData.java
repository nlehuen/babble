package org.babblelang.analysis;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.common.TestOnly;
import org.babblelang.effects.Effect;

/**
 * ANTLR-free representation, canonical word orders, and hierarchy lookup tables for BIP019 / BIP053
 * axioms ({@code docs/design/bip019_refactoring-axioms.md} §3, {@code BIP053-I1}).
 *
 * <p>ANTLR4 parse-tree decoding lives separately in {@link AxiomAnalyzer}.
 */
final class AxiomData {

    private AxiomData() {}

    enum MemberKind {
        INSTANCE,
        STATIC,
        ANY
    }

    /** Canonical order of class words in {@code class [words...] ( ... )}. */
    static final List<String> CLASS_WORD_ORDER =
            List.of("exact", "notnull", "immutable", "unordered");

    /** Optional axiom-only return scalar bound modifier ({@code BIP047-D14}). */
    enum ReturnBound {
        NONE,
        NONNEG,
        POSITIVE,
        NONZERO;

        IntBounds toIntBounds(PrimitiveKind kind) {
            if (!IntBounds.isDiscreteIntegral(kind)) return null;
            return switch (this) {
                case NONE -> null;
                case NONNEG -> IntBounds.nonNegative(kind);
                case POSITIVE -> IntBounds.positive(kind);
                case NONZERO -> IntBounds.nonZero(kind);
            };
        }

        String keyword() {
            return switch (this) {
                case NONE -> null;
                case NONNEG -> "nonneg";
                case POSITIVE -> "positive";
                case NONZERO -> "nonzero";
            };
        }
    }

    /** Canonical order of effect/member words in {@code fn [words...] ...}. */
    static final List<String> EFFECT_WORD_ORDER =
            List.of(
                    "io",
                    "...",
                    "volatile",
                    "pure",
                    "mut",
                    "shared",
                    "nothrow",
                    "idempotent",
                    "commutative",
                    "associative",
                    "monotone",
                    "injective",
                    "view",
                    "shallow",
                    "storesCallback",
                    "aliasesElements",
                    "fresh",
                    "foldable",
                    "nonneg",
                    "positive",
                    "nonzero",
                    "unique");

    /** One member axiom: a method, constructor ({@code new}), or wildcard ({@code *}). */
    record MemberAxiom(
            Class<?> ownerClass,
            String name,
            MemberKind kind,
            boolean exact,
            boolean hasSignature,
            boolean inferredEffects,
            List<String> paramDescriptors,
            String returnDescriptor,
            JavaNullability.Nullness[] paramNullness,
            JavaNullability.Nullness[] paramElementNullness,
            JavaNullability.Nullness returnNullness,
            JavaNullability.Nullness returnElementNullness,
            EffectSet effects,
            boolean mutReceiver,
            boolean borrowReceiver,
            boolean sharedReceiver,
            boolean[] mutParams,
            boolean[] borrowParams,
            boolean[] uniqueParams,
            boolean[] sharedParams,
            boolean view,
            boolean shallow,
            boolean fresh,
            boolean foldable,
            ReturnBound returnBound,
            boolean explicitNothrow,
            boolean readsReceiver,
            boolean[] readParams,
            boolean curated,
            Set<Integer> callingParams,
            boolean storesCallback,
            boolean aliasesElements) {

        /**
         * An axiom without a signature stating {@code effects}, which a host registered on its
         * engine ({@link HostEffects.Registry}) rather than a program declared.
         */
        static MemberAxiom host(
                Class<?> owner,
                String name,
                MemberKind kind,
                boolean exact,
                EffectSet effects,
                boolean mutReceiver,
                boolean sharedReceiver,
                boolean nothrow) {
            return new MemberAxiom(
                    owner,
                    name,
                    kind,
                    exact,
                    false,
                    false,
                    List.of(),
                    null,
                    new JavaNullability.Nullness[0],
                    new JavaNullability.Nullness[0],
                    null,
                    null,
                    effects,
                    mutReceiver,
                    !sharedReceiver,
                    sharedReceiver,
                    new boolean[0],
                    new boolean[0],
                    new boolean[0],
                    new boolean[0],
                    false,
                    false,
                    false,
                    false,
                    ReturnBound.NONE,
                    nothrow,
                    true,
                    new boolean[0],
                    false,
                    Set.of(),
                    false,
                    false);
        }

        boolean isWildcard() {
            return "*".equals(name);
        }

        boolean isConstructor() {
            return "new".equals(name);
        }

        /** Whether this axiom matches the exact reflected {@link Executable}. */
        boolean matches(Executable exec) {
            if (exec instanceof Constructor<?> ctor) {
                if (ctor.getDeclaringClass() != ownerClass) {
                    return false;
                }
                if (!"new".equals(name) && !("*".equals(name) && kind == MemberKind.STATIC)) {
                    return false;
                }
                return !hasSignature || matchesParams(ctor.getParameterTypes());
            }
            if (exec instanceof Method m) {
                if ("new".equals(name)) {
                    return false;
                }
                if (!"*".equals(name) && !name.equals(m.getName())) {
                    return false;
                }
                boolean isStatic = Modifier.isStatic(m.getModifiers());
                if (kind == MemberKind.STATIC && !isStatic) {
                    return false;
                }
                if (kind == MemberKind.INSTANCE && isStatic) {
                    return false;
                }
                return !hasSignature || matchesParams(m.getParameterTypes());
            }
            return false;
        }

        boolean matchesMethodName(String methodName, boolean allowStatic, boolean allowInstance) {
            if ("new".equals(name)) {
                return false;
            }
            if (!"*".equals(name) && !name.equals(methodName)) {
                return false;
            }
            if (kind == MemberKind.STATIC && !allowStatic) {
                return false;
            }
            if (kind == MemberKind.INSTANCE && !allowInstance) {
                return false;
            }
            return true;
        }

        private boolean matchesParams(Class<?>[] paramTypes) {
            if (paramTypes.length != paramDescriptors.size()) {
                return false;
            }
            for (int i = 0; i < paramTypes.length; i++) {
                if (!jvmDescriptor(paramTypes[i]).equals(paramDescriptors.get(i))) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Converts this axiom to an {@link EffectChecker.JavaCallProfile} for {@code exec} (which
         * may be null).
         */
        EffectChecker.JavaCallProfile toProfile(Executable exec) {
            boolean isCtor = exec instanceof Constructor<?> || isConstructor();
            boolean isStatic =
                    isCtor
                            || (exec != null && Modifier.isStatic(exec.getModifiers()))
                            || kind == MemberKind.STATIC;
            int paramCount =
                    exec != null
                            ? exec.getParameterCount()
                            : (hasSignature ? paramDescriptors.size() : 0);
            boolean[] mParams = new boolean[paramCount];
            boolean[] bParams = new boolean[paramCount];
            boolean[] uParams = new boolean[paramCount];
            if (effects.isIO()) {
                return new EffectChecker.JavaCallProfile(
                        EffectSet.IO_DECLARED,
                        false,
                        false,
                        mParams,
                        bParams,
                        uParams,
                        false,
                        view,
                        shallow,
                        fresh,
                        true,
                        EffectChecker.allTrue(paramCount),
                        callingParams,
                        storesCallback,
                        aliasesElements,
                        true);
            }
            if (hasSignature) {
                int len = Math.min(paramCount, mutParams.length);
                System.arraycopy(mutParams, 0, mParams, 0, len);
                System.arraycopy(borrowParams, 0, bParams, 0, len);
                System.arraycopy(uniqueParams, 0, uParams, 0, len);
            } else {
                if (!sharedReceiver) {
                    Arrays.fill(bParams, true);
                }
                if (isStatic && !isCtor && mutReceiver && paramCount > 0) {
                    mParams[0] = true;
                }
            }
            boolean effMutReceiver = !isStatic && mutReceiver;
            boolean effBorrowReceiver = !isStatic && !sharedReceiver && borrowReceiver;
            EffectSet effSet = effects;
            if (isStatic && (effects.mutThis() || !effects.borrowThis() != sharedReceiver)) {
                EnumSet<Effect> copy = EffectSet.copySet(effects.effects());
                boolean anyParamMut = false;
                for (boolean mp : mParams) {
                    anyParamMut |= mp;
                }
                if (!anyParamMut
                        && !effects.isIO()
                        && !effects.isVolatile()
                        && effects.isHermetic()) {
                    // Preserve pure if no param is mutated.
                } else if (anyParamMut) {
                    copy.remove(Effect.PURE);
                }
                effSet =
                        new EffectSet(
                                copy,
                                effects.declared(),
                                false,
                                !sharedReceiver,
                                sharedReceiver,
                                effects.uniqueResult() || fresh,
                                effects.explicitUniqueResult(),
                                effects.terminating(),
                                effects.isIO(),
                                effects.explicitVolatile(),
                                effects.axiomatic());
            }
            boolean throwsJavaError =
                    !effSet.isNothrow()
                            && (exec == null
                                    || (!isCtor
                                            && !Modifier.isStatic(exec.getModifiers())
                                            && !Modifier.isPrivate(exec.getModifiers())
                                            && !Modifier.isFinal(exec.getModifiers())
                                            && (exec.getDeclaringClass().isInterface()
                                                    || Modifier.isAbstract(exec.getModifiers())
                                                    || Modifier.isAbstract(
                                                            exec.getDeclaringClass()
                                                                    .getModifiers()))));
            return new EffectChecker.JavaCallProfile(
                    effSet,
                    effMutReceiver,
                    effBorrowReceiver,
                    mParams,
                    bParams,
                    uParams,
                    explicitNothrow,
                    view,
                    shallow,
                    fresh,
                    readsReceiver,
                    readParams.length == paramCount
                            ? readParams
                            : EffectChecker.allTrue(paramCount),
                    callingParams,
                    storesCallback,
                    aliasesElements,
                    throwsJavaError);
        }

        /** Specificity rank within the same declaring class: higher wins. */
        int intraClassRank() {
            if (!isWildcard() && hasSignature) {
                return 3;
            }
            if (!isWildcard()) {
                return 2;
            }
            return 1;
        }
    }

    /**
     * Class-level axiom flags ({@code exact}, {@code notnull}, {@code immutable}, {@code
     * unordered}).
     */
    record ClassAxiom(
            Class<?> targetClass,
            boolean exact,
            boolean nullMarked,
            boolean immutable,
            boolean unordered,
            List<MemberAxiom> members) {}

    /**
     * Mutable builder / immutable table of axioms (for one package, or a program's local/exported
     * axioms).
     */
    static final class AxiomTable {
        static final AxiomTable EMPTY = new AxiomTable(Map.of(), Map.of());

        private final Map<Class<?>, ClassAxiom> classAxioms;
        private final Map<Class<?>, List<MemberAxiom>> membersByOwner;

        AxiomTable(
                Map<Class<?>, ClassAxiom> classAxioms,
                Map<Class<?>, List<MemberAxiom>> membersByOwner) {
            this.classAxioms =
                    classAxioms.isEmpty()
                            ? Map.of()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(classAxioms));
            if (membersByOwner.isEmpty()) {
                this.membersByOwner = Map.of();
            } else {
                Map<Class<?>, List<MemberAxiom>> copy = new LinkedHashMap<>();
                for (Map.Entry<Class<?>, List<MemberAxiom>> e : membersByOwner.entrySet()) {
                    copy.put(e.getKey(), List.copyOf(e.getValue()));
                }
                this.membersByOwner = Collections.unmodifiableMap(copy);
            }
        }

        boolean isEmpty() {
            return classAxioms.isEmpty() && membersByOwner.isEmpty();
        }

        @TestOnly
        Map<Class<?>, List<MemberAxiom>> membersByOwner() {
            return membersByOwner;
        }

        ClassAxiom directClassAxiom(Class<?> cls) {
            return classAxioms.get(cls);
        }

        List<MemberAxiom> directMembers(Class<?> cls) {
            return membersByOwner.getOrDefault(cls, List.of());
        }

        /**
         * Merges {@code other} on top of {@code this} (entries in {@code other} take precedence).
         */
        AxiomTable mergeOver(AxiomTable other) {
            if (other == null || other.isEmpty()) {
                return this;
            }
            if (this.isEmpty()) {
                return other;
            }
            Map<Class<?>, ClassAxiom> mergedClasses = new LinkedHashMap<>(this.classAxioms);
            mergedClasses.putAll(other.classAxioms);
            Map<Class<?>, List<MemberAxiom>> mergedMembers = new LinkedHashMap<>();
            for (Map.Entry<Class<?>, List<MemberAxiom>> e : this.membersByOwner.entrySet()) {
                mergedMembers.put(e.getKey(), new ArrayList<>(e.getValue()));
            }
            for (Map.Entry<Class<?>, List<MemberAxiom>> e : other.membersByOwner.entrySet()) {
                List<MemberAxiom> list =
                        mergedMembers.computeIfAbsent(e.getKey(), k -> new ArrayList<>());
                // Prepend newer entries so later/program axioms win on exact ties.
                list.addAll(0, e.getValue());
            }
            return new AxiomTable(mergedClasses, mergedMembers);
        }
    }

    /** Mutable accumulator for building an {@link AxiomTable}. */
    static final class Builder {
        private final Map<Class<?>, ClassAxiom> classAxioms = new LinkedHashMap<>();
        private final Map<Class<?>, List<MemberAxiom>> membersByOwner = new LinkedHashMap<>();

        void addClassAxiom(ClassAxiom cls) {
            classAxioms.put(cls.targetClass(), cls);
            for (MemberAxiom m : cls.members()) {
                addMemberAxiom(m);
            }
        }

        void addMemberAxiom(MemberAxiom member) {
            membersByOwner.computeIfAbsent(member.ownerClass(), k -> new ArrayList<>()).add(member);
        }

        boolean hasClassAxiom(Class<?> cls) {
            return classAxioms.containsKey(cls);
        }

        boolean hasMemberConflict(MemberAxiom candidate) {
            List<MemberAxiom> existing = membersByOwner.get(candidate.ownerClass());
            if (existing == null) {
                return false;
            }
            for (MemberAxiom m : existing) {
                if (m.name().equals(candidate.name())
                        && m.hasSignature() == candidate.hasSignature()
                        && (!m.hasSignature()
                                || m.paramDescriptors().equals(candidate.paramDescriptors()))
                        && kindsConflict(m.kind(), candidate.kind())) {
                    return true;
                }
            }
            return false;
        }

        private static boolean kindsConflict(MemberKind a, MemberKind b) {
            return a == b || a == MemberKind.ANY || b == MemberKind.ANY;
        }

        AxiomTable build() {
            return new AxiomTable(classAxioms, membersByOwner);
        }
    }

    // ================================================================ Hierarchy Lookup

    /**
     * Collects {@code owner} and all its supertypes (superclasses and transitive interfaces) in
     * deterministic breadth-first specificity order: {@code owner}, superclasses up to {@code
     * Object}, then interfaces closest-first.
     */
    static List<Class<?>> supertypesOf(Class<?> owner) {
        if (owner == null) {
            return List.of();
        }
        List<Class<?>> result = new ArrayList<>();
        Set<Class<?>> seen = new HashSet<>();
        Deque<Class<?>> ifaceQueue = new ArrayDeque<>();
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            if (seen.add(c)) {
                result.add(c);
            }
            for (Class<?> iface : c.getInterfaces()) {
                ifaceQueue.add(iface);
            }
        }
        while (!ifaceQueue.isEmpty()) {
            Class<?> iface = ifaceQueue.poll();
            if (seen.add(iface)) {
                result.add(iface);
                for (Class<?> parent : iface.getInterfaces()) {
                    ifaceQueue.add(parent);
                }
            }
        }
        if (owner.isInterface() && seen.add(Object.class)) {
            result.add(Object.class);
        }
        return result;
    }

    /**
     * Finds the most specific matching {@link MemberAxiom} for a Java method across {@code owner}'s
     * type hierarchy, consulting {@code lookup} for each candidate class.
     */
    static MemberAxiom lookupMethod(
            Class<?> owner,
            String methodName,
            Method exactMethod,
            java.util.function.Function<Class<?>, List<MemberAxiom>> lookup) {
        if (owner == null || methodName == null) {
            return null;
        }
        List<Class<?>> supertypes = supertypesOf(owner);
        MemberAxiom best = null;
        for (Class<?> candidate : supertypes) {
            List<MemberAxiom> members = lookup.apply(candidate);
            if (members == null || members.isEmpty()) {
                continue;
            }
            for (MemberAxiom m : members) {
                if (m.exact()
                        && candidate != owner
                        && !(exactMethod != null && exactMethod.getDeclaringClass() == candidate)) {
                    continue;
                }
                boolean matches =
                        exactMethod != null
                                ? m.matches(exactMethod)
                                : m.matchesMethodName(methodName, true, true);
                if (!matches) {
                    continue;
                }
                if (best == null || isMoreSpecific(m, best)) {
                    best = m;
                }
            }
        }
        return best;
    }

    /**
     * Finds the most specific matching {@link MemberAxiom} for a Java constructor (constructors are
     * never inherited, so only {@code owner} itself is checked).
     */
    static MemberAxiom lookupConstructor(
            Class<?> owner,
            Constructor<?> exactCtor,
            java.util.function.Function<Class<?>, List<MemberAxiom>> lookup) {
        if (owner == null) {
            return null;
        }
        List<MemberAxiom> members = lookup.apply(owner);
        if (members == null || members.isEmpty()) {
            return null;
        }
        MemberAxiom best = null;
        for (MemberAxiom m : members) {
            boolean matches;
            if (exactCtor != null) {
                matches = m.matches(exactCtor);
            } else {
                matches = m.isConstructor() || (m.isWildcard() && m.kind() == MemberKind.STATIC);
            }
            if (!matches) {
                continue;
            }
            if (best == null || m.intraClassRank() > best.intraClassRank()) {
                best = m;
            }
        }
        return best;
    }

    /**
     * Finds the most specific non-exact {@link MemberAxiom} inherited from a set of Java supertypes
     * (used to verify Babble class overrides against Java interface / {@code Object} axiom
     * contracts, BIP019 §3.2).
     */
    static MemberAxiom lookupInheritedContract(
            Collection<Class<?>> javaSupertypes,
            String methodName,
            int arity,
            java.util.function.Function<Class<?>, List<MemberAxiom>> lookup) {
        if (javaSupertypes == null || javaSupertypes.isEmpty()) {
            return null;
        }
        Set<Class<?>> visited = new LinkedHashSet<>();
        for (Class<?> root : javaSupertypes) {
            visited.addAll(supertypesOf(root));
        }
        MemberAxiom best = null;
        for (Class<?> candidate : visited) {
            List<MemberAxiom> members = lookup.apply(candidate);
            if (members == null || members.isEmpty()) {
                continue;
            }
            for (MemberAxiom m : members) {
                if (m.exact()
                        || m.isConstructor()
                        || m.kind() == MemberKind.STATIC
                        || m.isWildcard()
                        || m.inferredEffects()) {
                    continue;
                }
                if (!m.name().equals(methodName)) {
                    continue;
                }
                if (m.hasSignature() && m.paramDescriptors().size() != arity) {
                    continue;
                }
                if (best == null || isMoreSpecific(m, best)) {
                    best = m;
                }
            }
        }
        return best;
    }

    private static boolean isMoreSpecific(MemberAxiom candidate, MemberAxiom current) {
        Class<?> c1 = candidate.ownerClass();
        Class<?> c2 = current.ownerClass();
        if (c1 == c2) {
            return candidate.intraClassRank() > current.intraClassRank();
        }
        if (c2.isAssignableFrom(c1)) {
            return true;
        }
        if (c1.isAssignableFrom(c2)) {
            return false;
        }
        if (!c1.isInterface() && c2.isInterface()) {
            return true;
        }
        if (c1.isInterface() && !c2.isInterface()) {
            return false;
        }
        return candidate.intraClassRank() > current.intraClassRank();
    }

    static boolean lookupClassFlag(
            Class<?> owner,
            java.util.function.Function<Class<?>, ClassAxiom> lookup,
            java.util.function.Predicate<ClassAxiom> flag) {
        if (owner == null) {
            return false;
        }
        for (Class<?> candidate : supertypesOf(owner)) {
            ClassAxiom ca = lookup.apply(candidate);
            if (ca != null && (!ca.exact() || candidate == owner) && flag.test(ca)) {
                return true;
            }
        }
        return false;
    }

    static String jvmDescriptor(Class<?> cls) {
        return org.objectweb.asm.Type.getDescriptor(cls);
    }
}
