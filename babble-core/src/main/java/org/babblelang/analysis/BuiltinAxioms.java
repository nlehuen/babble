package org.babblelang.analysis;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.common.TestOnly;
import org.babblelang.effects.Effect;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.parser.BabbleParser;

/**
 * Loader and immutable query registry for Babble's curated axioms ({@code org.babblelang.axioms},
 * {@code BIP019} §2.4, §3.4).
 *
 * <p>Each Java package's {@code curated.ba} is loaded lazily on first use and cached per package.
 * {@link #EMPTY} knows nothing and is used by tests to verify that no assumption survives outside
 * the axioms directory.
 */
public final class BuiltinAxioms {

    static final String AXIOMS_RESOURCE_ROOT = "org/babblelang/axioms/";

    /** Empty axiom set: knows nothing about Java classes, nullness, folding, or built-ins. */
    public static final BuiltinAxioms EMPTY =
            new BuiltinAxioms(false, AxiomData.AxiomTable.EMPTY, Map.of());

    private static final BuiltinAxioms STANDARD = new BuiltinAxioms(true, null, null);

    private static final ThreadLocal<BuiltinAxioms> ACTIVE = new ThreadLocal<>();

    private final boolean loadFromClasspath;
    private final AxiomData.AxiomTable fixedTable;
    private final Map<String, Type> fixedBuiltins;
    private final Map<String, AxiomData.AxiomTable> packageCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Boolean> nullMarkedCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Boolean> immutableCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Boolean> sendCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Boolean> syncCache = new ConcurrentHashMap<>();
    private final Map<ClassPair, Boolean> effectLiskovViolationCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Boolean> curatedSupertypeViolationCache = new ConcurrentHashMap<>();
    private final Map<Class<?>, Optional<AxiomData.MemberAxiom>> retainedCallbackContractCache =
            new ConcurrentHashMap<>();
    private volatile Map<String, Type> builtinsCache;
    private volatile Set<Type.Function> builtinFnSet;
    private volatile AnnotationStubs annotationStubs;

    private record ClassPair(Class<?> sub, Class<?> sup) {}

    private record AnnotationStubs(
            Map<String, JavaNullability.Nullness> valueNullness,
            Map<String, JavaNullability.Nullness> scopeNullness) {}

    private BuiltinAxioms(
            boolean loadFromClasspath,
            AxiomData.AxiomTable fixedTable,
            Map<String, Type> fixedBuiltins) {
        this.loadFromClasspath = loadFromClasspath;
        this.fixedTable = fixedTable;
        this.fixedBuiltins = fixedBuiltins;
    }

    /** The standard immutable built-in axioms loaded lazily from {@code org/babblelang/axioms/}. */
    public static BuiltinAxioms standard() {
        return STANDARD;
    }

    /** Returns the currently active {@link BuiltinAxioms} (defaults to {@link #standard()}). */
    public static BuiltinAxioms current() {
        BuiltinAxioms active = ACTIVE.get();
        return active != null ? active : STANDARD;
    }

    /** Executes {@code action} with {@code axioms} bound as {@link #current()}. */
    public static <T> T withCurrent(BuiltinAxioms axioms, Supplier<T> action) {
        BuiltinAxioms prev = ACTIVE.get();
        if (axioms == null || axioms == STANDARD) {
            if (prev == null) {
                return action.get();
            }
            ACTIVE.remove();
        } else {
            ACTIVE.set(axioms);
        }
        try {
            return action.get();
        } finally {
            if (prev == null) {
                ACTIVE.remove();
            } else {
                ACTIVE.set(prev);
            }
        }
    }

    /** Executes {@code action} with {@code axioms} bound as {@link #current()}. */
    public static void runWithCurrent(BuiltinAxioms axioms, Runnable action) {
        withCurrent(
                axioms,
                () -> {
                    action.run();
                    return null;
                });
    }

    /** Builds a standalone {@link BuiltinAxioms} from Babble axiom source text. */
    @TestOnly
    public static BuiltinAxioms fromSource(String source, String sourceName) {
        Map<String, Type> builtins = new LinkedHashMap<>();
        AxiomData.AxiomTable table = parseAxiomFile(source, sourceName, true, builtins);
        return new BuiltinAxioms(false, table, Collections.unmodifiableMap(builtins));
    }

    public boolean isEmpty() {
        return this == EMPTY
                || (!loadFromClasspath
                        && (fixedTable == null || fixedTable.isEmpty())
                        && (fixedBuiltins == null || fixedBuiltins.isEmpty()));
    }

    // ================================================================ Queries (§2.4)

    /** Curated {@link AxiomData.MemberAxiom} for a Java method, or {@code null} if none applies. */
    AxiomData.MemberAxiom methodAxiom(Class<?> owner, String methodName, Method exactMethod) {
        if (isEmpty() || owner == null) {
            return null;
        }
        return AxiomData.lookupMethod(owner, methodName, exactMethod, this::directMembers);
    }

    /**
     * Whether a curated axiom marks the Java method {@code aliasesElements}: the container it
     * returns holds its arguments as elements ({@code BIP054-D1}).
     */
    boolean aliasesElements(Class<?> owner, String methodName) {
        AxiomData.MemberAxiom ax = methodAxiom(owner, methodName, null);
        return ax != null && ax.aliasesElements();
    }

    /**
     * Curated {@link AxiomData.MemberAxiom} for a Java constructor, or {@code null} if none
     * applies.
     */
    AxiomData.MemberAxiom constructorAxiom(Class<?> owner, Constructor<?> exactCtor) {
        if (isEmpty() || owner == null) {
            return null;
        }
        return AxiomData.lookupConstructor(owner, exactCtor, this::directMembers);
    }

    /** The contract {@code owner} itself declares for {@code methodName}, if any. */
    AxiomData.MemberAxiom ownContract(Class<?> owner, String methodName, int arity) {
        if (isEmpty()) {
            return null;
        }
        return AxiomData.lookupInheritedContract(
                Set.of(owner),
                methodName,
                arity,
                cls -> cls == owner ? directMembers(cls) : List.of());
    }

    AxiomData.MemberAxiom inheritedContract(
            Collection<Class<?>> javaSupertypes, String methodName, int arity) {
        if (isEmpty() || javaSupertypes == null || javaSupertypes.isEmpty()) {
            return null;
        }
        return AxiomData.lookupInheritedContract(
                javaSupertypes, methodName, arity, this::directMembers);
    }

    /**
     * Curated return nullness for a Java method, or {@code null} if no curated signature or return
     * type specifies it.
     */
    JavaNullability.Nullness returnNullness(Method method) {
        if (isEmpty() || method == null) {
            return null;
        }
        AxiomData.MemberAxiom ax =
                methodAxiom(method.getDeclaringClass(), method.getName(), method);
        if (ax != null && ax.returnNullness() != null) {
            return ax.returnNullness();
        }
        return null;
    }

    /**
     * Curated element nullness of a Java method's array return type ({@code (array of T?)!} in an
     * axiom), or {@code null} if no curated signature states it.
     */
    JavaNullability.Nullness returnElementNullness(Method method) {
        if (isEmpty() || method == null) {
            return null;
        }
        AxiomData.MemberAxiom ax =
                methodAxiom(method.getDeclaringClass(), method.getName(), method);
        return ax != null && ax.hasSignature() ? ax.returnElementNullness() : null;
    }

    /**
     * Curated parameter nullness for a Java method/constructor, or {@code null} if none specifies
     * it.
     */
    JavaNullability.Nullness parameterNullness(Executable exec, int index) {
        if (isEmpty() || exec == null || index < 0) {
            return null;
        }
        AxiomData.MemberAxiom ax =
                exec instanceof Method m
                        ? methodAxiom(m.getDeclaringClass(), m.getName(), m)
                        : exec instanceof Constructor<?> c
                                ? constructorAxiom(c.getDeclaringClass(), c)
                                : null;
        if (ax != null && ax.hasSignature() && index < ax.paramNullness().length) {
            return ax.paramNullness()[index];
        }
        return null;
    }

    /**
     * Curated array-element nullness for a Java method/constructor array parameter, or {@code null}
     * if unspecified.
     */
    JavaNullability.Nullness parameterElementNullness(Executable exec, int index) {
        if (isEmpty() || exec == null || index < 0) {
            return null;
        }
        AxiomData.MemberAxiom ax =
                exec instanceof Method m
                        ? methodAxiom(m.getDeclaringClass(), m.getName(), m)
                        : exec instanceof Constructor<?> c
                                ? constructorAxiom(c.getDeclaringClass(), c)
                                : null;
        if (ax != null && ax.hasSignature() && index < ax.paramElementNullness().length) {
            return ax.paramElementNullness()[index];
        }
        return null;
    }

    /** Whether a Java executable's declaring class is {@code notnull} by a curated axiom. */
    public boolean nullMarked(Executable exec) {
        return exec != null && nullMarked(exec.getDeclaringClass());
    }

    /** Whether a Java class is {@code notnull} by a curated axiom. */
    public boolean nullMarked(Class<?> cls) {
        if (isEmpty() || cls == null) {
            return false;
        }
        return nullMarkedCache.computeIfAbsent(
                cls,
                c ->
                        AxiomData.lookupClassFlag(
                                c, this::directClassAxiom, AxiomData.ClassAxiom::nullMarked));
    }

    /**
     * Whether a Java class is declared {@code immutable} (deeply immutable when type args are) by a
     * curated axiom.
     */
    public boolean isDeeplyImmutable(Class<?> cls) {
        if (isEmpty() || cls == null) {
            return false;
        }
        return immutableCache.computeIfAbsent(
                cls,
                c ->
                        AxiomData.lookupClassFlag(
                                c, this::directClassAxiom, AxiomData.ClassAxiom::immutable));
    }

    /**
     * Whether a Java class is declared {@code send} (or {@code sync}/{@code immutable}) by a
     * curated axiom.
     */
    public boolean isSend(Class<?> cls) {
        if (isEmpty() || cls == null) {
            return false;
        }
        return sendCache.computeIfAbsent(
                cls,
                c ->
                        AxiomData.lookupClassFlag(
                                c, this::directClassAxiom, AxiomData.ClassAxiom::send));
    }

    /**
     * Whether a Java class itself is declared {@code unordered} by a curated axiom: it iterates in
     * hash or identity order ({@code BIP054-D1}). Not inherited: {@code LinkedHashMap} extends
     * {@code HashMap} yet iterates in insertion order.
     */
    public boolean isUnordered(Class<?> cls) {
        if (isEmpty() || cls == null) {
            return false;
        }
        AxiomData.ClassAxiom ca = directClassAxiom(cls);
        return ca != null && ca.unordered();
    }

    /** Whether a Java class is declared {@code sync} (or {@code immutable}) by a curated axiom. */
    public boolean isSync(Class<?> cls) {
        if (isEmpty() || cls == null) {
            return false;
        }
        return syncCache.computeIfAbsent(
                cls,
                c ->
                        AxiomData.lookupClassFlag(
                                c, this::directClassAxiom, AxiomData.ClassAxiom::sync));
    }

    /**
     * Whether a Java method is marked {@code foldable} by a curated axiom (safe to invoke at
     * compile time).
     */
    public boolean isFoldable(Method method) {
        if (isEmpty() || method == null) {
            return false;
        }
        AxiomData.MemberAxiom ax =
                methodAxiom(method.getDeclaringClass(), method.getName(), method);
        return ax != null && ax.foldable();
    }

    /** Whether a Java method is marked {@code idempotent} by a curated axiom. */
    public boolean isIdempotent(Method method) {
        if (isEmpty() || method == null) {
            return false;
        }
        AxiomData.MemberAxiom ax =
                methodAxiom(method.getDeclaringClass(), method.getName(), method);
        return ax != null && ax.effects().has(Effect.IDEMPOTENT);
    }

    /**
     * Returns curated scalar return {@link IntBounds} ({@code nonneg}/{@code positive}/{@code
     * nonzero} or Layer 2 surface {@code int(...)}, {@code BIP047-D14}, {@code BIP047-D9}) for
     * {@code method}, or {@code null} when unspecified.
     */
    public IntBounds returnBounds(Method method, PrimitiveKind returnKind) {
        if (isEmpty() || method == null || !IntBounds.isDiscreteIntegral(returnKind)) {
            return null;
        }
        AxiomData.MemberAxiom ax =
                methodAxiom(method.getDeclaringClass(), method.getName(), method);
        return ax != null ? ax.effectiveReturnBounds(returnKind) : null;
    }

    /**
     * Returns curated scalar parameter {@link IntBounds} for parameter {@code index} of {@code
     * exec}, or {@code null} when unspecified.
     */
    public IntBounds parameterScalarBounds(Executable exec, int index, PrimitiveKind paramKind) {
        if (isEmpty()
                || exec == null
                || index < 0
                || index >= exec.getParameterCount()
                || !IntBounds.isDiscreteIntegral(paramKind)) {
            return null;
        }
        AxiomData.MemberAxiom ax =
                exec instanceof Method m
                        ? methodAxiom(m.getDeclaringClass(), m.getName(), m)
                        : exec instanceof Constructor<?> c
                                ? constructorAxiom(c.getDeclaringClass(), c)
                                : null;
        if (ax == null || !ax.hasSignature() || index >= ax.paramScalarBounds().length) {
            return null;
        }
        IntBounds raw = ax.paramScalarBounds()[index];
        return raw != null ? IntBounds.meet(raw, IntBounds.full(paramKind)) : null;
    }

    /**
     * The curated contract a Java object of {@code cls} is assumed to keep when it runs a Babble
     * callback it holds: the strictest curated (not inferred) instance method that {@code cls}
     * declares or inherits, or that an interface returned by one of its public instance methods
     * declares or inherits ({@code Stream.iterator()} yields an {@code Iterator}), except {@code
     * java.lang.Object}'s. Every implementation of such a method is trusted to be hermetic (and
     * deterministic when it says so), so a callback a Java call keeps in an object of {@code cls}
     * must be too (a final class is its own, known implementation and needs nothing), or a pure
     * caller of {@code Comparator.compare} or {@code Iterator.hasNext} would run its effects
     * ({@code BIP032} round 16). {@code null} when no such method exists.
     */
    public AxiomData.MemberAxiom retainedCallbackContract(Class<?> cls) {
        if (isEmpty()
                || cls == null
                || cls.isPrimitive()
                || cls.isArray()
                || (!cls.isInterface() && java.lang.reflect.Modifier.isFinal(cls.getModifiers()))) {
            // A final class is its own implementation (Integer.compareTo runs no callback).
            return null;
        }
        return retainedCallbackContractCache
                .computeIfAbsent(cls, c -> Optional.ofNullable(computeRetainedContract(c)))
                .orElse(null);
    }

    private AxiomData.MemberAxiom computeRetainedContract(Class<?> cls) {
        AxiomData.MemberAxiom best = protocolContract(cls);
        for (Method m : cls.getMethods()) {
            Class<?> rt = m.getReturnType();
            // Only an interface it yields may be a view delegating to the callback (an Iterator
            // pulling through Stream.map): a class such as Throwable is not.
            if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                    || !rt.isInterface()
                    || rt == cls) {
                continue;
            }
            best = stricter(best, protocolContract(rt));
        }
        return best;
    }

    private AxiomData.MemberAxiom protocolContract(Class<?> cls) {
        AxiomData.MemberAxiom best = null;
        Set<Class<?>> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        queue.add(cls);
        visited.add(cls);
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            if (cur == Object.class) {
                continue;
            }
            List<AxiomData.MemberAxiom> members = directMembers(cur);
            if (members != null) {
                for (AxiomData.MemberAxiom ax : members) {
                    if (ax.kind() == AxiomData.MemberKind.INSTANCE
                            && ax.curated()
                            && !ax.inferredEffects()
                            && ax.callingParams().isEmpty()
                            && ax.effects().isHermetic()) {
                        best = stricter(best, ax);
                    }
                }
            }
            Class<?> sc = cur.getSuperclass();
            if (sc != null && visited.add(sc)) {
                queue.add(sc);
            }
            for (Class<?> itf : cur.getInterfaces()) {
                if (visited.add(itf)) {
                    queue.add(itf);
                }
            }
        }
        return best;
    }

    private static AxiomData.MemberAxiom stricter(
            AxiomData.MemberAxiom a, AxiomData.MemberAxiom b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (a.effects().isDeterministic() != b.effects().isDeterministic()) {
            return a.effects().isDeterministic() ? a : b;
        }
        // Class.getMethods() has no defined order: name the same contract on every JVM.
        String ka = a.ownerClass().getName() + "." + a.name();
        String kb = b.ownerClass().getName() + "." + b.name();
        return ka.compareTo(kb) <= 0 ? a : b;
    }

    /**
     * Whether a curated Java subclass {@code sub} declares any instance method axiom whose effects
     * are strictly weaker than the curated contract of {@code sup} (e.g., {@code
     * IdentityHashMap.hashCode} is {@code volatile} while {@code Map.hashCode} is deterministic,
     * {@code Scanner.hasNext} is {@code io} while {@code Iterator.hasNext} is pure, or {@code
     * LinkedHashMap.get} is {@code mut} while {@code Map.get} is read-only). Upcasting {@code sub}
     * to {@code sup} would silently launder those weaker effects ({@code BIP032} J3).
     */
    public boolean violatesSupertypeEffects(Class<?> sub, Class<?> sup) {
        if (isEmpty() || sub == null || sup == null || sub == sup || !sup.isAssignableFrom(sub)) {
            return false;
        }
        return effectLiskovViolationCache.computeIfAbsent(
                new ClassPair(sub, sup), p -> computeViolatesSupertypeEffects(p.sub(), p.sup()));
    }

    /**
     * Whether a curated Java subclass {@code sub} declares any instance method axiom whose effects
     * are strictly weaker than the curated contract of any of its supertypes (e.g. {@code Scanner}
     * vs {@code Iterator}, {@code ServiceLoader} vs {@code Iterable}, {@code LinkedHashMap}/ {@code
     * WeakHashMap}/{@code IdentityHashMap} vs {@code Map}). Widening such a class to {@code any}
     * would allow two-step {@code any -> is/as Supertype} effect laundering ({@code BIP032} J3).
     */
    public boolean violatesAnyCuratedSupertypeEffects(Class<?> sub) {
        if (isEmpty() || sub == null || sub == Object.class) {
            return false;
        }
        return curatedSupertypeViolationCache.computeIfAbsent(
                sub, this::computeCuratedViolatesAnySupertypeEffects);
    }

    private boolean computeCuratedViolatesAnySupertypeEffects(Class<?> sub) {
        Set<Class<?>> sups = new java.util.HashSet<>();
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        queue.add(sub);
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            Class<?> sc = cur.getSuperclass();
            if (sc != null && sups.add(sc)) {
                queue.add(sc);
            }
            for (Class<?> itf : cur.getInterfaces()) {
                if (sups.add(itf)) {
                    queue.add(itf);
                }
            }
        }
        for (Class<?> sup : sups) {
            if (computeCuratedViolatesSupertypeEffects(sub, sup)) {
                return true;
            }
        }
        return false;
    }

    private boolean computeCuratedViolatesSupertypeEffects(Class<?> sub, Class<?> sup) {
        Set<Class<?>> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        queue.add(sub);
        visited.add(sub);
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            if (cur == sup || !sup.isAssignableFrom(cur)) {
                continue;
            }
            List<AxiomData.MemberAxiom> members = directMembers(cur);
            if (members != null) {
                for (AxiomData.MemberAxiom subAx : members) {
                    if (subAx.kind() != AxiomData.MemberKind.INSTANCE || subAx.inferredEffects()) {
                        continue;
                    }
                    AxiomData.MemberAxiom supAx =
                            subAx.hasSignature()
                                    ? inheritedContract(
                                            List.of(sup),
                                            subAx.name(),
                                            subAx.paramDescriptors().size())
                                    : methodAxiom(sup, subAx.name(), null);
                    if (supAx == null || supAx.inferredEffects()) {
                        continue;
                    }
                    if (isStrictlyWeaker(subAx, supAx)) {
                        return true;
                    }
                }
            }
            Class<?> sc = cur.getSuperclass();
            if (sc != null && visited.add(sc)) {
                queue.add(sc);
            }
            for (Class<?> itf : cur.getInterfaces()) {
                if (visited.add(itf)) {
                    queue.add(itf);
                }
            }
        }
        return false;
    }

    private boolean computeViolatesSupertypeEffects(Class<?> sub, Class<?> sup) {
        Set<Class<?>> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<Class<?>> queue = new java.util.ArrayDeque<>();
        queue.add(sub);
        visited.add(sub);
        while (!queue.isEmpty()) {
            Class<?> cur = queue.poll();
            if (cur == sup || !sup.isAssignableFrom(cur)) {
                continue;
            }
            List<AxiomData.MemberAxiom> members = directMembers(cur);
            if (members != null) {
                for (AxiomData.MemberAxiom subAx : members) {
                    if (subAx.kind() != AxiomData.MemberKind.INSTANCE || subAx.inferredEffects()) {
                        continue;
                    }
                    AxiomData.MemberAxiom supAx =
                            subAx.hasSignature()
                                    ? inheritedContract(
                                            List.of(sup),
                                            subAx.name(),
                                            subAx.paramDescriptors().size())
                                    : methodAxiom(sup, subAx.name(), null);
                    if (supAx == null || supAx.inferredEffects()) {
                        continue;
                    }
                    if (isStrictlyWeaker(subAx, supAx)) {
                        return true;
                    }
                }
            }
            Class<?> sc = cur.getSuperclass();
            if (sc != null && visited.add(sc)) {
                queue.add(sc);
            }
            for (Class<?> itf : cur.getInterfaces()) {
                if (visited.add(itf)) {
                    queue.add(itf);
                }
            }
        }
        // Also check tier-7 bytecode-inferred Liskov violations when upcasting to a concrete
        // non-Object superclass whose non-final instance methods BytecodeEffectAnalyzer analyzes
        // as closed (e.g. PatternSyntaxException/NullPointerException -> Throwable, BIP032 J1).
        if (sup != Object.class
                && !sup.isInterface()
                && !java.lang.reflect.Modifier.isAbstract(sup.getModifiers())) {
            for (Class<?> c = sub;
                    c != null && c != sup && sup.isAssignableFrom(c);
                    c = c.getSuperclass()) {
                for (java.lang.reflect.Method subM : c.getDeclaredMethods()) {
                    int mods = subM.getModifiers();
                    if (!java.lang.reflect.Modifier.isPublic(mods)
                            || java.lang.reflect.Modifier.isStatic(mods)
                            || subM.isBridge()
                            || subM.isSynthetic()) {
                        continue;
                    }
                    java.lang.reflect.Method supM;
                    try {
                        supM = sup.getMethod(subM.getName(), subM.getParameterTypes());
                    } catch (NoSuchMethodException ignored) {
                        continue;
                    }
                    if (supM.getDeclaringClass() == Object.class) {
                        continue;
                    }
                    AxiomData.MemberAxiom supCurated = methodAxiom(sup, supM.getName(), supM);
                    if (supCurated != null && !supCurated.inferredEffects()) {
                        continue;
                    }
                    BytecodeEffectAnalyzer.Result supRes =
                            BytecodeEffectAnalyzer.analyze(supM, this);
                    if (supRes == BytecodeEffectAnalyzer.Result.UNCONSTRAINED) {
                        continue;
                    }
                    BytecodeEffectAnalyzer.Result subRes =
                            BytecodeEffectAnalyzer.analyze(subM, this);
                    if (isStrictlyWeaker(
                            subRes.effects(),
                            subRes.mutReceiver(),
                            supRes.effects(),
                            supRes.mutReceiver())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean isStrictlyWeaker(
            AxiomData.MemberAxiom subAx, AxiomData.MemberAxiom supAx) {
        return isStrictlyWeaker(
                subAx.effects(), subAx.mutReceiver(), supAx.effects(), supAx.mutReceiver());
    }

    private static boolean isStrictlyWeaker(
            EffectSet subEff, boolean subMutRecv, EffectSet supEff, boolean supMutRecv) {
        if (supEff.isHermetic() && !subEff.isHermetic()) {
            return true;
        }
        if (supEff.isDeterministic() && !subEff.isDeterministic()) {
            return true;
        }
        if (supEff.isPure() && !subEff.isPure()) {
            return true;
        }
        if (supEff.isNothrow() && !subEff.isNothrow()) {
            return true;
        }
        return !supMutRecv && subMutRecv;
    }

    /**
     * Built-in Babble function and overload signatures from {@code builtins.ba} (empty when {@link
     * #EMPTY}).
     */
    public Map<String, Type> builtins() {
        if (this == EMPTY) {
            return Map.of();
        }
        if (!loadFromClasspath) {
            return fixedBuiltins != null ? fixedBuiltins : Map.of();
        }
        Map<String, Type> cached = builtinsCache;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = builtinsCache;
            if (cached != null) {
                return cached;
            }
            String resourcePath = AXIOMS_RESOURCE_ROOT + "builtins.ba";
            ClassLoader cl = BuiltinAxioms.class.getClassLoader();
            Map<String, Type> loaded = new LinkedHashMap<>();
            try (InputStream in =
                    cl != null
                            ? cl.getResourceAsStream(resourcePath)
                            : ClassLoader.getSystemResourceAsStream(resourcePath)) {
                if (in != null) {
                    String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    parseAxiomFile(source, resourcePath, true, loaded);
                }
            } catch (IOException e) {
                throw new IllegalStateException(
                        "Failed to read built-in axioms resource " + resourcePath, e);
            }
            Map<String, Type> unmod = Collections.unmodifiableMap(loaded);
            Set<Type.Function> idSet = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Type t : unmod.values()) {
                if (t instanceof Type.Function f) {
                    idSet.add(f);
                } else if (t instanceof Type.Overloaded ov) {
                    idSet.addAll(ov.alternatives());
                }
            }
            builtinFnSet = idSet;
            builtinsCache = unmod;
            return unmod;
        }
    }

    /** Whether {@code fn} is a built-in function type loaded from {@code builtins.ba}. */
    boolean isBuiltinFunction(Type.Function fn) {
        if (fn == null || this == EMPTY) {
            return false;
        }
        if (!loadFromClasspath) {
            if (fixedBuiltins == null) {
                return false;
            }
            for (Type t : fixedBuiltins.values()) {
                if (t == fn) {
                    return true;
                }
                if (t instanceof Type.Overloaded ov && ov.alternatives().contains(fn)) {
                    return true;
                }
            }
            return false;
        }
        if (builtinFnSet == null) {
            builtins();
        }
        return builtinFnSet != null && builtinFnSet.contains(fn);
    }

    // ================================================================ Lazy Package Loading (§3.4)

    private AxiomData.ClassAxiom directClassAxiom(Class<?> cls) {
        return tableFor(cls).directClassAxiom(cls);
    }

    private List<AxiomData.MemberAxiom> directMembers(Class<?> cls) {
        return tableFor(cls).directMembers(cls);
    }

    private AxiomData.AxiomTable tableFor(Class<?> cls) {
        if (!loadFromClasspath) {
            return fixedTable != null ? fixedTable : AxiomData.AxiomTable.EMPTY;
        }
        String pkg = cls.getPackageName();
        return loadPackage(pkg);
    }

    AxiomData.AxiomTable loadPackage(String packageName) {
        if (!loadFromClasspath) {
            return fixedTable != null ? fixedTable : AxiomData.AxiomTable.EMPTY;
        }
        String key = packageName == null ? "" : packageName;
        return packageCache.computeIfAbsent(key, this::readPackageResource);
    }

    private AxiomData.AxiomTable readPackageResource(String packageName) {
        String resourcePath =
                packageName.isEmpty()
                        ? AXIOMS_RESOURCE_ROOT + "curated.ba"
                        : AXIOMS_RESOURCE_ROOT + packageName.replace('.', '/') + "/curated.ba";
        ClassLoader cl = BuiltinAxioms.class.getClassLoader();
        try (InputStream in =
                cl != null
                        ? cl.getResourceAsStream(resourcePath)
                        : ClassLoader.getSystemResourceAsStream(resourcePath)) {
            if (in == null) {
                return AxiomData.AxiomTable.EMPTY;
            }
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return parseAxiomFile(source, resourcePath, true, null);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Failed to read curated axioms resource " + resourcePath, e);
        }
    }

    static AxiomData.AxiomTable parseAxiomFile(
            String source,
            String sourceName,
            boolean curated,
            Map<String, Type> babbleBuiltinsOut) {
        BabbleParser.FileContext file;
        try {
            file = BabbleScriptEngine.parseSource(source, sourceName);
        } catch (javax.script.ScriptException e) {
            throw new IllegalStateException(
                    "Failed to parse axiom file " + sourceName + ": " + e.getMessage(), e);
        }
        AxiomData.Builder builder = new AxiomData.Builder();
        List<String> errors = new ArrayList<>();
        AxiomParser.ErrorSink sink =
                (msg, at) -> {
                    int line = at != null && at.getStart() != null ? at.getStart().getLine() : 0;
                    errors.add(sourceName + ":" + line + ": " + msg);
                };
        for (BabbleParser.ExpressionContext expr : file.expression()) {
            if (!(expr instanceof BabbleParser.AxiomExpressionContext ax)) {
                sink.report("Expected axiom declaration", expr);
                continue;
            }
            if (AxiomParser.isBabbleNameAxiom(ax)) {
                String bName = AxiomParser.babbleName(ax);
                Type bt = AxiomParser.parseBabbleBuiltinAxiom(ax, sink);
                if (bt != null && babbleBuiltinsOut != null) {
                    if (babbleBuiltinsOut.containsKey(bName)) {
                        sink.report("Duplicate built-in axiom: " + bName, ax);
                    } else {
                        babbleBuiltinsOut.put(bName, bt);
                    }
                }
                continue;
            }
            AxiomParser.ParsedAxiom parsed = AxiomParser.parse(ax, null, curated, sink);
            if (parsed == null) {
                continue;
            }
            if (parsed.classAxiom() != null) {
                if (builder.hasClassAxiom(parsed.classAxiom().targetClass())) {
                    sink.report(
                            "Duplicate class axiom: " + parsed.classAxiom().targetClass().getName(),
                            ax);
                } else {
                    for (AxiomData.MemberAxiom m : parsed.classAxiom().members()) {
                        if (builder.hasMemberConflict(m)) {
                            sink.report(
                                    "Duplicate axiom for member: "
                                            + m.ownerClass().getName()
                                            + "."
                                            + m.name(),
                                    ax);
                        }
                    }
                    builder.addClassAxiom(parsed.classAxiom());
                }
            } else if (parsed.memberAxiom() != null) {
                if (builder.hasMemberConflict(parsed.memberAxiom())) {
                    sink.report(
                            "Duplicate axiom for member: "
                                    + parsed.memberAxiom().ownerClass().getName()
                                    + "."
                                    + parsed.memberAxiom().name(),
                            ax);
                } else {
                    builder.addMemberAxiom(parsed.memberAxiom());
                }
            }
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException(
                    "Invalid curated axiom file " + sourceName + ":\n" + String.join("\n", errors));
        }
        return builder.build();
    }

    /** Nullness meaning of a third-party annotation binary name, or {@code UNSPECIFIED}. */
    JavaNullability.Nullness annotationNullness(String annotationBinaryName) {
        if (!loadFromClasspath || annotationBinaryName == null) {
            return JavaNullability.Nullness.UNSPECIFIED;
        }
        return loadAnnotationStubs()
                .valueNullness()
                .getOrDefault(annotationBinaryName, JavaNullability.Nullness.UNSPECIFIED);
    }

    /**
     * Null-marked scope meaning of a third-party annotation binary name, or {@code UNSPECIFIED}.
     */
    JavaNullability.Nullness annotationNullMarkedScope(String annotationBinaryName) {
        if (!loadFromClasspath || annotationBinaryName == null) {
            return JavaNullability.Nullness.UNSPECIFIED;
        }
        return loadAnnotationStubs()
                .scopeNullness()
                .getOrDefault(annotationBinaryName, JavaNullability.Nullness.UNSPECIFIED);
    }

    private AnnotationStubs loadAnnotationStubs() {
        AnnotationStubs cached = annotationStubs;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            cached = annotationStubs;
            if (cached != null) {
                return cached;
            }
            Map<String, JavaNullability.Nullness> values = new HashMap<>();
            Map<String, JavaNullability.Nullness> scopes = new HashMap<>();
            try {
                ClassLoader cl = BuiltinAxioms.class.getClassLoader();
                for (String clsName : discoverAnnotationStubs()) {
                    Class<?> stub = Class.forName(clsName, false, cl);
                    org.babblelang.axioms.Axioms ax =
                            stub.getAnnotation(org.babblelang.axioms.Axioms.class);
                    if (ax == null || ax.targetName().isEmpty()) {
                        continue;
                    }
                    String target = ax.targetName();
                    if (stub.isAnnotationPresent(org.babblelang.axioms.MeansNonNull.class)) {
                        values.put(target, JavaNullability.Nullness.NON_NULL);
                    } else if (stub.isAnnotationPresent(
                            org.babblelang.axioms.MeansNullable.class)) {
                        values.put(target, JavaNullability.Nullness.NULLABLE);
                    }
                    if (stub.isAnnotationPresent(org.babblelang.axioms.MeansNullMarked.class)) {
                        scopes.put(target, JavaNullability.Nullness.NON_NULL);
                    } else if (stub.isAnnotationPresent(
                            org.babblelang.axioms.MeansNullUnmarked.class)) {
                        scopes.put(target, JavaNullability.Nullness.NULLABLE);
                    }
                }
            } catch (IOException | ClassNotFoundException e) {
                throw new IllegalStateException("Failed to discover annotation axiom stubs", e);
            }
            AnnotationStubs built =
                    new AnnotationStubs(
                            Collections.unmodifiableMap(values),
                            Collections.unmodifiableMap(scopes));
            annotationStubs = built;
            return built;
        }
    }

    /**
     * Lists binary names of all {@code *Axioms} Java stub classes under {@code
     * org/babblelang/axioms/}.
     */
    public static Set<String> discoverAnnotationStubs() throws IOException {
        Set<String> stubs = new TreeSet<>();
        ClassLoader cl = BuiltinAxioms.class.getClassLoader();
        Enumeration<URL> roots = cl.getResources(AXIOMS_RESOURCE_ROOT);
        while (roots.hasMoreElements()) {
            URL url = roots.nextElement();
            if ("file".equals(url.getProtocol())) {
                try {
                    Path dir = Path.of(url.toURI());
                    try (Stream<Path> walk = Files.walk(dir)) {
                        walk.filter(
                                        p -> {
                                            String fn = p.getFileName().toString();
                                            return fn.endsWith("Axioms.class")
                                                    && !fn.equals("Axioms.class");
                                        })
                                .forEach(p -> {
                                    Path rel = dir.relativize(p);
                                    String s = rel.toString().replace('\\', '/');
                                    String cls =
                                            "org.babblelang.axioms."
                                                    + s.substring(0, s.length() - ".class".length())
                                                            .replace('/', '.');
                                    stubs.add(cls);
                                });
                    }
                } catch (Exception e) {
                    throw new IOException("Failed to scan annotation axiom stubs in " + url, e);
                }
            } else if ("jar".equals(url.getProtocol())) {
                JarURLConnection conn = (JarURLConnection) url.openConnection();
                conn.setUseCaches(false);
                try (JarFile jar = conn.getJarFile()) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        String name = entries.nextElement().getName();
                        if (name.startsWith(AXIOMS_RESOURCE_ROOT)
                                && name.endsWith("Axioms.class")
                                && !name.equals(AXIOMS_RESOURCE_ROOT + "Axioms.class")) {
                            String cls =
                                    name.substring(0, name.length() - ".class".length())
                                            .replace('/', '.');
                            stubs.add(cls);
                        }
                    }
                }
            }
        }
        return Collections.unmodifiableSet(stubs);
    }
}
