package org.babblelang.analysis.interop;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.Nullness;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.effects.Effect;

/**
 * AST-free immutable query registry and lazy package cache for Babble's curated Java interop axioms
 * and built-in function signatures ({@code BIP019} §2.4, §3.4, {@code BIP098-D3}).
 *
 * <p>Parsing {@code curated.ba} and {@code builtins.ba} resources from Babble syntax is inverted
 * behind {@link SourceLoader} (discovered via {@link LoaderProvider} SPI and supplied by {@code
 * BuiltinAxioms} in {@code org.babblelang.analysis}), so {@code ir.hir}, {@code opt.hir}, {@code
 * analysis.types}, {@code analysis.interop}, and {@code analysis.effects} query curated contracts
 * with zero AST or parser dependencies.
 */
public final class AxiomRegistry {

    public static final String AXIOMS_RESOURCE_ROOT = "org/babblelang/axioms/";

    /** Inverted resource loader supplied by the AST front-end ({@code BuiltinAxioms}). */
    public interface SourceLoader {
        AxiomData.AxiomTable readPackageResource(String packageName);

        Map<String, Type> readBuiltinsResource();
    }

    /** {@link ServiceLoader} provider registering the standard classpath {@link SourceLoader}. */
    public interface LoaderProvider {
        SourceLoader createLoader();
    }

    /** Empty axiom set: knows nothing about Java classes, nullness, folding, or built-ins. */
    public static final AxiomRegistry EMPTY =
            new AxiomRegistry(null, AxiomData.AxiomTable.EMPTY, Map.of());

    private static volatile AxiomRegistry standardInstance;
    private static final ThreadLocal<AxiomRegistry> ACTIVE = new ThreadLocal<>();

    private final SourceLoader loader;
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
    private volatile Set<FunctionType> builtinFnSet;
    private volatile AnnotationStubs annotationStubs;

    private record ClassPair(Class<?> sub, Class<?> sup) {}

    private record AnnotationStubs(
            Map<String, Nullness> valueNullness, Map<String, Nullness> scopeNullness) {}

    private AxiomRegistry(
            SourceLoader loader, AxiomData.AxiomTable fixedTable, Map<String, Type> fixedBuiltins) {
        this.loader = loader;
        this.fixedTable = fixedTable;
        this.fixedBuiltins = fixedBuiltins;
    }

    /** Creates an {@link AxiomRegistry} backed by a fixed pre-parsed table and builtins map. */
    public static AxiomRegistry fixed(AxiomData.AxiomTable table, Map<String, Type> builtins) {
        return new AxiomRegistry(
                null,
                table != null ? table : AxiomData.AxiomTable.EMPTY,
                builtins != null ? Collections.unmodifiableMap(builtins) : Map.of());
    }

    /** Lazily creates and returns the standard classpath-backed {@link AxiomRegistry}. */
    public static AxiomRegistry standard() {
        AxiomRegistry std = standardInstance;
        if (std != null) {
            return std;
        }
        synchronized (AxiomRegistry.class) {
            std = standardInstance;
            if (std != null) {
                return std;
            }
            ClassLoader cl = AxiomRegistry.class.getClassLoader();
            for (LoaderProvider provider : ServiceLoader.load(LoaderProvider.class, cl)) {
                std = new AxiomRegistry(provider.createLoader(), null, null);
                standardInstance = std;
                return std;
            }
            throw new IllegalStateException(
                    "Missing AxiomRegistry.LoaderProvider service registration");
        }
    }

    /** Returns the currently active {@link AxiomRegistry} (defaults to {@link #standard()}). */
    public static AxiomRegistry current() {
        AxiomRegistry active = ACTIVE.get();
        return active != null ? active : standard();
    }

    /** Executes {@code action} with {@code axioms} bound as {@link #current()}. */
    public static <T> T withCurrent(AxiomRegistry axioms, Supplier<T> action) {
        AxiomRegistry prev = ACTIVE.get();
        if (axioms == null || axioms == standardInstance) {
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
    public static void runWithCurrent(AxiomRegistry axioms, Runnable action) {
        withCurrent(
                axioms,
                () -> {
                    action.run();
                    return null;
                });
    }

    private boolean isLoadFromClasspath() {
        return loader != null && fixedTable == null;
    }

    public boolean isEmpty() {
        return this == EMPTY
                || (!isLoadFromClasspath()
                        && (fixedTable == null || fixedTable.isEmpty())
                        && (fixedBuiltins == null || fixedBuiltins.isEmpty()));
    }

    // ================================================================ Queries (§2.4)

    /** Curated {@link AxiomData.MemberAxiom} for a Java method, or {@code null} if none applies. */
    public AxiomData.MemberAxiom methodAxiom(
            Class<?> owner, String methodName, Method exactMethod) {
        if (isEmpty() || owner == null) {
            return null;
        }
        return AxiomData.lookupMethod(owner, methodName, exactMethod, this::directMembers);
    }

    /**
     * Whether a curated axiom marks the Java method {@code aliasesElements}: the container it
     * returns holds its arguments as elements ({@code BIP054-D1}).
     */
    public boolean aliasesElements(Class<?> owner, String methodName) {
        AxiomData.MemberAxiom ax = methodAxiom(owner, methodName, null);
        return ax != null && ax.aliasesElements();
    }

    /**
     * Curated {@link AxiomData.MemberAxiom} for a Java constructor, or {@code null} if none
     * applies.
     */
    public AxiomData.MemberAxiom constructorAxiom(Class<?> owner, Constructor<?> exactCtor) {
        if (isEmpty() || owner == null) {
            return null;
        }
        return AxiomData.lookupConstructor(owner, exactCtor, this::directMembers);
    }

    /** The contract {@code owner} itself declares for {@code methodName}, if any. */
    public AxiomData.MemberAxiom ownContract(Class<?> owner, String methodName, int arity) {
        if (isEmpty()) {
            return null;
        }
        return AxiomData.lookupInheritedContract(
                Set.of(owner),
                methodName,
                arity,
                cls -> cls == owner ? directMembers(cls) : List.of());
    }

    public AxiomData.MemberAxiom inheritedContract(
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
    public Nullness returnNullness(Method method) {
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
    public Nullness returnElementNullness(Method method) {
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
    public Nullness parameterNullness(Executable exec, int index) {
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
    public Nullness parameterElementNullness(Executable exec, int index) {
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
     * callback it holds ({@code BIP032} round 16).
     */
    public AxiomData.MemberAxiom retainedCallbackContract(Class<?> cls) {
        if (isEmpty()
                || cls == null
                || cls.isPrimitive()
                || cls.isArray()
                || (!cls.isInterface() && Modifier.isFinal(cls.getModifiers()))) {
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
            if (Modifier.isStatic(m.getModifiers()) || !rt.isInterface() || rt == cls) {
                continue;
            }
            best = stricter(best, protocolContract(rt));
        }
        return best;
    }

    private AxiomData.MemberAxiom protocolContract(Class<?> cls) {
        AxiomData.MemberAxiom best = null;
        Set<Class<?>> visited = new HashSet<>();
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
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
        String ka = a.ownerClass().getName() + "." + a.name();
        String kb = b.ownerClass().getName() + "." + b.name();
        return ka.compareTo(kb) <= 0 ? a : b;
    }

    /**
     * Whether a curated Java subclass {@code sub} declares any instance method axiom whose effects
     * are strictly weaker than the curated contract of {@code sup} ({@code BIP032} J3).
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
     * are strictly weaker than the curated contract of any of its supertypes ({@code BIP032} J3).
     */
    public boolean violatesAnyCuratedSupertypeEffects(Class<?> sub) {
        if (isEmpty() || sub == null || sub == Object.class) {
            return false;
        }
        return curatedSupertypeViolationCache.computeIfAbsent(
                sub, this::computeCuratedViolatesAnySupertypeEffects);
    }

    private boolean computeCuratedViolatesAnySupertypeEffects(Class<?> sub) {
        Set<Class<?>> sups = new HashSet<>();
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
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
        Set<Class<?>> visited = new HashSet<>();
        ArrayDeque<Class<?>> queue = new ArrayDeque<>();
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
        if (computeCuratedViolatesSupertypeEffects(sub, sup)) {
            return true;
        }
        if (!isEmpty()
                && sup != Object.class
                && !sup.isInterface()
                && !Modifier.isAbstract(sup.getModifiers())) {
            for (Class<?> c = sub;
                    c != null && c != sup && sup.isAssignableFrom(c);
                    c = c.getSuperclass()) {
                for (Method subM : c.getDeclaredMethods()) {
                    int mods = subM.getModifiers();
                    if (!Modifier.isPublic(mods)
                            || Modifier.isStatic(mods)
                            || subM.isBridge()
                            || subM.isSynthetic()) {
                        continue;
                    }
                    Method supM;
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
                    if (subRes != BytecodeEffectAnalyzer.Result.UNCONSTRAINED
                            && isStrictlyWeaker(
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
        if (!isLoadFromClasspath()) {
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
            Map<String, Type> loaded = loader.readBuiltinsResource();
            Map<String, Type> unmod = Collections.unmodifiableMap(loaded);
            Set<FunctionType> idSet = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Type t : unmod.values()) {
                if (t instanceof FunctionType f) {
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
    public boolean isBuiltinFunction(FunctionType fn) {
        if (fn == null || this == EMPTY) {
            return false;
        }
        if (!isLoadFromClasspath()) {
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
        if (!isLoadFromClasspath()) {
            return fixedTable != null ? fixedTable : AxiomData.AxiomTable.EMPTY;
        }
        return loadPackage(cls.getPackageName());
    }

    public AxiomData.AxiomTable loadPackage(String packageName) {
        if (!isLoadFromClasspath()) {
            return fixedTable != null ? fixedTable : AxiomData.AxiomTable.EMPTY;
        }
        String key = packageName == null ? "" : packageName;
        return packageCache.computeIfAbsent(key, loader::readPackageResource);
    }

    /** Nullness meaning of a third-party annotation binary name, or {@code UNSPECIFIED}. */
    public Nullness annotationNullness(String annotationBinaryName) {
        if (!isLoadFromClasspath() || annotationBinaryName == null) {
            return Nullness.UNSPECIFIED;
        }
        return loadAnnotationStubs()
                .valueNullness()
                .getOrDefault(annotationBinaryName, Nullness.UNSPECIFIED);
    }

    /**
     * Null-marked scope meaning of a third-party annotation binary name, or {@code UNSPECIFIED}.
     */
    public Nullness annotationNullMarkedScope(String annotationBinaryName) {
        if (!isLoadFromClasspath() || annotationBinaryName == null) {
            return Nullness.UNSPECIFIED;
        }
        return loadAnnotationStubs()
                .scopeNullness()
                .getOrDefault(annotationBinaryName, Nullness.UNSPECIFIED);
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
            Map<String, Nullness> values = new HashMap<>();
            Map<String, Nullness> scopes = new HashMap<>();
            try {
                ClassLoader cl = AxiomRegistry.class.getClassLoader();
                for (String clsName : discoverAnnotationStubs()) {
                    Class<?> stub = Class.forName(clsName, false, cl);
                    org.babblelang.axioms.Axioms ax =
                            stub.getAnnotation(org.babblelang.axioms.Axioms.class);
                    if (ax == null || ax.targetName().isEmpty()) {
                        continue;
                    }
                    String target = ax.targetName();
                    if (stub.isAnnotationPresent(org.babblelang.axioms.MeansNonNull.class)) {
                        values.put(target, Nullness.NON_NULL);
                    } else if (stub.isAnnotationPresent(
                            org.babblelang.axioms.MeansNullable.class)) {
                        values.put(target, Nullness.NULLABLE);
                    }
                    if (stub.isAnnotationPresent(org.babblelang.axioms.MeansNullMarked.class)) {
                        scopes.put(target, Nullness.NON_NULL);
                    } else if (stub.isAnnotationPresent(
                            org.babblelang.axioms.MeansNullUnmarked.class)) {
                        scopes.put(target, Nullness.NULLABLE);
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
        ClassLoader cl = AxiomRegistry.class.getClassLoader();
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
