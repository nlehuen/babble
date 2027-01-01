package org.babblelang.analysis.interop;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.CallableSummary;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaFactTiers;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.JavaMethodType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.JavaTypeBridge;
import org.babblelang.common.ClassShape;
import org.babblelang.effects.Associative;
import org.babblelang.effects.Commutative;
import org.babblelang.effects.Effect;
import org.babblelang.effects.IO;
import org.babblelang.effects.Idempotent;
import org.babblelang.effects.Injective;
import org.babblelang.effects.Monotone;
import org.babblelang.effects.Mut;
import org.babblelang.effects.Nothrow;
import org.babblelang.effects.Pure;
import org.babblelang.effects.Shared;
import org.babblelang.effects.Unique;
import org.babblelang.effects.Volatile;
import org.babblelang.runtime.jvm.CollectionEquality;

/**
 * AST-free 7-tier Java effect resolver, reflection bridge, and built-in type effect profiles
 * extracted from {@code EffectChecker} ({@code BIP027-I3}).
 *
 * <p>All {@code java.lang.reflect.*} access for effect checking lives here, and redundant-axiom
 * reporting state is scoped to this resolver instance rather than held in a JVM-global static set.
 */
public final class JavaEffectResolver {
    /** Minimal type-lookup host port implemented by {@code EffectHost} ({@code BIP098-D1}). */
    public interface TypeHost {
        boolean assignable(Type from, Type to);

        boolean isDeeplyImmutable(Type type);

        TypeDescriptor.Member findMember(TypeDescriptor owner, String name);

        Type memberType(TypeDescriptor owner, TypeDescriptor.Member member);

        Type instanceMemberType(InstanceType inst, TypeDescriptor.Member member);

        default Type projectToJava(Type type, Class<?> target) {
            return null;
        }
    }

    private final HostEffects hostEffects;
    private final TypeHost host;
    private final Supplier<AxiomData.AxiomTable> localAxioms;
    private final Function<TypeDescriptor.Member, CallableSummary> memberSummaryLookup;
    private final Set<String> reportedRedundantAxioms = new HashSet<>();
    private final Map<Class<?>, Boolean> provedImmutable = new ConcurrentHashMap<>();

    public JavaEffectResolver(
            HostEffects hostEffects,
            TypeHost host,
            Supplier<AxiomData.AxiomTable> localAxioms,
            Function<TypeDescriptor.Member, CallableSummary> memberSummaryLookup) {
        this.hostEffects = hostEffects;
        this.host = host;
        this.localAxioms = localAxioms;
        this.memberSummaryLookup = memberSummaryLookup;
    }

    public JavaCallProfile resolvePublicJavaMethodProfile(Class<?> owner, String methodName) {
        return resolveJavaMethodProfile(owner, methodName, lookupPublicMethod(owner, methodName));
    }

    public JavaCallProfile resolveJavaMethodProfile(
            Class<?> owner, String methodName, Method exactMethod) {
        return resolveJavaMethodProfile(owner, methodName, exactMethod, false);
    }

    /**
     * The contract of a call of {@code exactMethod}. When a subclass may override it, what its
     * bytecode shows holds only if {@code exactReceiver}: the receiver's class is exactly the one
     * whose method this is ({@code BIP054-D8}). Otherwise only axioms and annotations, which speak
     * for every implementation, narrow the top contract ({@code BIP054-I3}).
     */
    public JavaCallProfile resolveJavaMethodProfile(
            Class<?> owner, String methodName, Method exactMethod, boolean exactReceiver) {
        boolean bodyKnown =
                exactMethod != null
                        && hostEffects.bytecodeEffectAnalysis()
                        && (exactReceiver || JavaFactClassifier.isClosed(exactMethod));
        AxiomData.AxiomTable axioms = localAxioms.get();
        // Tier 1: File / module / session axioms (BIP019, BIP030).
        if (!axioms.isEmpty()) {
            AxiomData.MemberAxiom localAx =
                    AxiomData.lookupMethod(owner, methodName, exactMethod, axioms::directMembers);
            if (localAx != null && !localAx.inferredEffects()) {
                return labelled(
                        localAx.toProfile(exactMethod), exactMethod, localAx, false, exactReceiver);
            }
        }
        // Tier 2: Engine method assumptions (host axioms naming the method, BIP027-D6).
        AxiomData.AxiomTable host = hostEffects.hostAxioms();
        if (!host.isEmpty()) {
            AxiomData.MemberAxiom hostAx =
                    AxiomData.lookupMethod(owner, methodName, exactMethod, c -> named(host, c));
            if (hostAx != null) {
                return labelled(
                        hostAx.toProfile(exactMethod), exactMethod, hostAx, false, exactReceiver);
            }
        }
        // Tier 3: Java method annotations (@Pure, @Hermetic, @Mut, ...).
        if (exactMethod != null && hasAnyEffectAnnotation(exactMethod)) {
            return labelled(
                    profileFromAnnotations(exactMethod, exactMethod.getDeclaringClass(), false),
                    exactMethod,
                    null,
                    false,
                    exactReceiver);
        }
        // Tier 4: Engine class assumptions (exact host wildcards on the owner or the declaring
        // class).
        Class<?> declOwner = exactMethod != null ? exactMethod.getDeclaringClass() : owner;
        if (!host.isEmpty()) {
            AxiomData.MemberAxiom hostClass =
                    AxiomData.lookupMethod(owner, methodName, exactMethod, c -> wildcards(host, c));
            if (hostClass != null) {
                return labelled(
                        hostClass.toProfile(exactMethod),
                        exactMethod,
                        hostClass,
                        false,
                        exactReceiver);
            }
        }
        // Tier 5: Java class-level annotations on owner / declaring class.
        if (hasClassEffectAnnotation(owner)) {
            return labelled(
                    profileFromAnnotations(exactMethod, owner, true),
                    exactMethod,
                    null,
                    false,
                    exactReceiver);
        }
        if (declOwner != owner && hasClassEffectAnnotation(declOwner)) {
            return labelled(
                    profileFromAnnotations(exactMethod, declOwner, true),
                    exactMethod,
                    null,
                    false,
                    exactReceiver);
        }
        // Tier 6: Curated axioms (BIP019, BIP030).
        AxiomData.MemberAxiom curatedAx =
                hostEffects.axiomRegistry().methodAxiom(owner, methodName, exactMethod);
        if (curatedAx != null) {
            if (exactMethod != null && Boolean.getBoolean("babble.axioms.report")) {
                reportRedundantCuratedAxiom(exactMethod, curatedAx);
            }
            if (!curatedAx.inferredEffects()) {
                // An inherited supertype axiom (e.g. Object.hashCode/toString) is a floor contract:
                // if a concrete Java subclass overrides the method with strictly stronger proven
                // bytecode effects (e.g. deterministic hashCode/toString), keep the stronger proof.
                // Inherited `io` barriers (e.g. InputStream.close, MappedFile.close) stay `io`.
                if (bodyKnown
                        && !curatedAx.effects().isIO()
                        && curatedAx.ownerClass() != exactMethod.getDeclaringClass()
                        && curatedAx
                                .ownerClass()
                                .isAssignableFrom(exactMethod.getDeclaringClass())) {
                    BytecodeEffectAnalyzer.Result analyzed =
                            BytecodeEffectAnalyzer.analyzeRaw(
                                    exactMethod,
                                    hostEffects.axiomRegistry(),
                                    hostEffects.classLoader());
                    if (BytecodeEffectAnalyzer.isAtLeastAsStrongAs(
                            analyzed, curatedAx, exactMethod)) {
                        return labelled(
                                analyzed.toProfile(exactMethod),
                                exactMethod,
                                curatedAx,
                                analyzed.returnNonNull(),
                                exactReceiver);
                    }
                }
                return labelled(
                        curatedAx.toProfile(exactMethod),
                        exactMethod,
                        curatedAx,
                        false,
                        exactReceiver);
            }
        }
        // Tier 7: ASM bytecode static analysis (on by default, BIP019 §5).
        if (bodyKnown) {
            BytecodeEffectAnalyzer.Result analyzed =
                    BytecodeEffectAnalyzer.analyze(
                            exactMethod, hostEffects.axiomRegistry(), hostEffects.classLoader());
            if (!analyzed.effects().isUnconstrained()) {
                return labelled(
                        analyzed.toProfile(exactMethod),
                        exactMethod,
                        curatedAx,
                        analyzed.returnNonNull(),
                        exactReceiver);
            }
        }
        // Tier 8: Unconstrained default.
        int paramCount = exactMethod != null ? exactMethod.getParameterCount() : 0;
        return new JavaCallProfile(
                EffectSet.EMPTY,
                false,
                false,
                new boolean[paramCount],
                new boolean[paramCount],
                false);
    }

    public JavaCallProfile resolveJavaConstructorProfile(Class<?> owner, Constructor<?> exactCtor) {
        AxiomData.AxiomTable axioms = localAxioms.get();
        // Tier 1: File / module / session constructor axioms (BIP019, BIP030).
        if (!axioms.isEmpty()) {
            AxiomData.MemberAxiom localAx =
                    AxiomData.lookupConstructor(owner, exactCtor, axioms::directMembers);
            if (localAx != null && !localAx.inferredEffects()) {
                return labelled(localAx.toProfile(exactCtor), exactCtor, localAx, false, true);
            }
        }
        // Tier 2: Engine constructor assumptions.
        AxiomData.AxiomTable host = hostEffects.hostAxioms();
        if (!host.isEmpty()) {
            AxiomData.MemberAxiom hostCtor =
                    AxiomData.lookupConstructor(owner, exactCtor, c -> named(host, c));
            if (hostCtor != null) {
                return labelled(hostCtor.toProfile(exactCtor), exactCtor, hostCtor, false, true);
            }
        }
        // Tier 3: Java constructor annotations.
        if (exactCtor != null && hasAnyEffectAnnotation(exactCtor)) {
            return labelled(
                    profileFromAnnotations(exactCtor, owner, false), exactCtor, null, false, true);
        }
        // Tier 4: Engine class assumptions.
        if (!host.isEmpty()) {
            AxiomData.MemberAxiom hostClass =
                    AxiomData.lookupConstructor(owner, exactCtor, c -> wildcards(host, c));
            if (hostClass != null) {
                return labelled(hostClass.toProfile(exactCtor), exactCtor, hostClass, false, true);
            }
        }
        // Tier 5: Java class-level annotations.
        if (hasClassEffectAnnotation(owner)) {
            return labelled(
                    profileFromAnnotations(exactCtor, owner, true), exactCtor, null, false, true);
        }
        // Tier 6: Curated axioms (BIP019, BIP030).
        AxiomData.MemberAxiom curatedAx =
                hostEffects.axiomRegistry().constructorAxiom(owner, exactCtor);
        if (curatedAx != null) {
            if (exactCtor != null && Boolean.getBoolean("babble.axioms.report")) {
                reportRedundantCuratedAxiom(exactCtor, curatedAx);
            }
            if (!curatedAx.inferredEffects()) {
                return labelled(curatedAx.toProfile(exactCtor), exactCtor, curatedAx, false, true);
            }
        }
        int paramCount = exactCtor != null ? exactCtor.getParameterCount() : 0;
        // Tier 7: ASM bytecode static analysis of constructors (on by default, BIP019 §5).
        if (exactCtor != null && hostEffects.bytecodeEffectAnalysis()) {
            BytecodeEffectAnalyzer.Result analyzed =
                    BytecodeEffectAnalyzer.analyze(
                            exactCtor, hostEffects.axiomRegistry(), hostEffects.classLoader());
            if (!analyzed.effects().isUnconstrained()) {
                return labelled(
                        analyzed.toProfile(exactCtor),
                        exactCtor,
                        curatedAx,
                        analyzed.returnNonNull(),
                        true);
            }
        }
        // Tier 8: Unconstrained default.
        return new JavaCallProfile(
                EffectSet.EMPTY,
                false,
                false,
                new boolean[paramCount],
                new boolean[paramCount],
                false);
    }

    /** Labels what {@code profile} states about {@code exec}, on demand ({@code BIP054-D4}). */
    private JavaCallProfile labelled(
            JavaCallProfile profile,
            Executable exec,
            AxiomData.MemberAxiom axiom,
            boolean returnNonNull,
            boolean exactReceiver) {
        return profile.withFacts(
                new JavaFactTiers(() ->
                        JavaFactClassifier.classify(
                                exec,
                                profile,
                                axiom,
                                returnNonNull,
                                exactReceiver,
                                hostEffects.bytecodeEffectAnalysis(),
                                hostEffects.classLoader())));
    }

    private void reportRedundantCuratedAxiom(Executable exec, AxiomData.MemberAxiom curated) {
        String key =
                exec.getDeclaringClass().getName()
                        + "."
                        + (exec instanceof Constructor<?> ? "new" : exec.getName())
                        + Arrays.toString(exec.getParameterTypes());
        if (!reportedRedundantAxioms.add(key)) {
            return;
        }
        BytecodeEffectAnalyzer.Result inferred =
                BytecodeEffectAnalyzer.analyzeRaw(
                        exec, hostEffects.axiomRegistry(), hostEffects.classLoader());
        if (BytecodeEffectAnalyzer.isAtLeastAsStrongAs(inferred, curated, exec)) {
            System.err.println(
                    "Axiom report: " + key + " curated axiom can be inferred as is or stronger");
        }
    }

    public JavaCallProfile resolveJavaMethodForCallableSatisfies(
            JavaMethodType jm, List<CallableParam> targetParams) {
        Method exact =
                JavaTypeBridge.resolveMethodForTarget(
                        jm.owner(), jm.name(), targetParams, host::assignable);
        return resolveJavaMethodProfile(jm.owner(), jm.name(), exact);
    }

    /**
     * Whether an axiom declares {@code cls} {@code immutable}, or its structure proves it ({@code
     * BIP054-I4}): in both cases, if its type arguments are.
     */
    public boolean isJavaClassDeeplyImmutable(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        AxiomData.AxiomTable axioms = localAxioms.get();
        if (!axioms.isEmpty()
                && AxiomData.lookupClassFlag(
                        cls, axioms::directClassAxiom, AxiomData.ClassAxiom::immutable)) {
            return true;
        }
        AxiomRegistry registry = hostEffects.axiomRegistry();
        return registry.isDeeplyImmutable(cls)
                || (hostEffects.bytecodeEffectAnalysis()
                        && Modifier.isFinal(cls.getModifiers())
                        && provedImmutable.computeIfAbsent(
                                cls,
                                c ->
                                        StructuralImmutability.proves(
                                                c, registry::isDeeplyImmutable)));
    }

    public boolean isJavaClassSend(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        AxiomData.AxiomTable axioms = localAxioms.get();
        if (!axioms.isEmpty()
                && AxiomData.lookupClassFlag(
                        cls, axioms::directClassAxiom, AxiomData.ClassAxiom::send)) {
            return true;
        }
        return hostEffects.axiomRegistry().isSend(cls);
    }

    public boolean isJavaClassSync(Class<?> cls) {
        if (cls == null) {
            return false;
        }
        AxiomData.AxiomTable axioms = localAxioms.get();
        if (!axioms.isEmpty()
                && AxiomData.lookupClassFlag(
                        cls, axioms::directClassAxiom, AxiomData.ClassAxiom::sync)) {
            return true;
        }
        return hostEffects.axiomRegistry().isSync(cls);
    }

    public static boolean isJavaMethodMutForVariance(
            HostEffects hostEffects, Class<?> owner, java.lang.reflect.Method method) {
        if (method.isAnnotationPresent(org.babblelang.effects.Mut.class)) {
            return true;
        }
        AxiomData.MemberAxiom ax =
                hostEffects.axiomRegistry().methodAxiom(owner, method.getName(), method);
        if (ax != null && !ax.inferredEffects()) {
            return ax.effects().mutThis();
        }
        if (hostEffects.bytecodeEffectAnalysis()) {
            BytecodeEffectAnalyzer.Result r =
                    BytecodeEffectAnalyzer.analyze(
                            method, hostEffects.axiomRegistry(), hostEffects.classLoader());
            return !r.effects().isUnconstrained() && r.effects().mutThis();
        }
        return false;
    }

    public boolean isDeeplyImmutable(Type type) {
        return host.isDeeplyImmutable(type);
    }

    public boolean isImmutableConstantValue(Type type) {
        if (isDeeplyImmutable(type)) {
            return true;
        }
        return type instanceof FunctionType
                || type instanceof Type.Overloaded
                || type instanceof Type.ClassValue
                || type instanceof Type.JavaClassValue
                || type instanceof Type.JavaPackage
                || type instanceof JavaMethodType
                || type instanceof Type.Module;
    }

    public FunctionType applySamJavaEffects(Method samMethod, FunctionType rawSam) {
        JavaCallProfile profile =
                resolveJavaMethodProfile(
                        samMethod.getDeclaringClass(), samMethod.getName(), samMethod);
        if (profile.effects().isUnconstrained()
                && !anyTrue(profile.mutParams())
                && !anyTrue(profile.borrowParams())
                && !anyTrue(profile.uniqueParams())) {
            return rawSam;
        }
        if (!profile.effects().hasExplicitAnnotations()
                && !anyTrue(profile.mutParams())
                && !anyTrue(profile.borrowParams())
                && !anyTrue(profile.uniqueParams())) {
            return rawSam;
        }
        List<CallableParam> updated = new ArrayList<>(rawSam.parameters().size());
        for (int i = 0; i < rawSam.parameters().size(); i++) {
            CallableParam p = rawSam.parameters().get(i);
            boolean mut = i < profile.mutParams().length && profile.mutParams()[i];
            boolean borrow = i < profile.borrowParams().length && profile.borrowParams()[i];
            boolean unique = i < profile.uniqueParams().length && profile.uniqueParams()[i];
            updated.add(p.withModes(mut, borrow, !borrow && !unique, unique));
        }
        EffectSet fnEffects =
                new EffectSet(
                        profile.effects().effects(),
                        profile.effects().declared(),
                        false,
                        false,
                        false,
                        profile.effects().uniqueResult(),
                        profile.effects().explicitUniqueResult(),
                        profile.effects().terminating(),
                        profile.effects().isIO(),
                        profile.effects().explicitVolatile(),
                        false);
        return new FunctionType(
                rawSam.typeParameters(),
                updated,
                rawSam.result(),
                rawSam.returnCapability(),
                fnEffects,
                rawSam.forwardedEffectParams(),
                rawSam.capturedCallings());
    }

    /** Profile of converting {@code type} to string in {@code string + x} (BIP007 §4.3, §4.6). */
    public EffectSet toStringProfile(Type type) {
        return toStringProfile(type, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private EffectSet toStringProfile(Type type, Set<TypeDescriptor> visiting) {
        if (type == null || type == Type.ERROR || type == Type.NOTHING) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (Type.isCoreScalar(type) || type == Type.NULL) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (type instanceof Type.Union u) {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (Type m : u.members()) {
                acc = acc.intersect(toStringProfile(m, visiting));
            }
            return acc;
        }
        if (type instanceof InstanceType inst) {
            TypeDescriptor node = inst.descriptor();
            Set<Class<?>> cIfaces = contentInterfaces(node);
            if (!cIfaces.isEmpty()) {
                EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
                for (Class<?> cls : cIfaces) {
                    acc =
                            acc.intersect(
                                    resolveJavaMethodProfile(
                                                    cls,
                                                    "toString",
                                                    lookupPublicMethod(cls, "toString"))
                                            .effects());
                }
                for (Type ta : delegatedElementTypes(inst)) {
                    acc =
                            acc.intersect(
                                    Type.withoutNull(ta) == Type.ANY
                                            ? objectMethodProfile("toString")
                                            : toStringProfile(ta, visiting));
                }
                for (Type ta : inst.typeArguments()) {
                    acc =
                            acc.intersect(
                                    Type.withoutNull(ta) == Type.ANY
                                            ? objectMethodProfile("toString")
                                            : toStringProfile(ta, visiting));
                }
                return acc;
            }
            TypeDescriptor.Member custom = host.findMember(node, "toString");
            if (custom != null && custom.hasFunction) {
                if (!node.isInterface()) {
                    CallableSummary cs = memberSummaryLookup.apply(custom);
                    if (cs != null) {
                        return cs.effects();
                    }
                }
                Type mt = host.memberType(node, custom);
                if (mt instanceof FunctionType tf) {
                    return tf.effects();
                }
            }
            if (node.kind == ClassShape.Kind.VALUE_CLASS) {
                EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
                if (!visiting.add(node)) {
                    return acc;
                }
                try {
                    for (TypeDescriptor.Member m : node.members.values()) {
                        if (!m.hasFunction) {
                            Type mt = host.instanceMemberType(inst, m);
                            if (mt == null) {
                                return EffectSet.EMPTY;
                            }
                            acc = acc.intersect(toStringProfile(mt, visiting));
                        }
                    }
                    return acc;
                } finally {
                    visiting.remove(node);
                }
            }
            if (node.isInterface()) {
                // Any implementing class can override toString to throw or diverge (BIP032 E1).
                return EffectSet.ofInferred(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC), false, true, false, false);
            }
            return EffectSet.ofInferred(
                    EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.NOTHROW, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);
        }
        if (type instanceof JavaInstanceType ji) {
            return resolveJavaMethodProfile(
                            ji.type(), "toString", lookupPublicMethod(ji.type(), "toString"))
                    .effects()
                    .intersect(containerElementsProfile(ji, "toString"));
        }
        if (type instanceof Type.Array arr) {
            return toStringProfile(arr.element(), visiting);
        }
        if (type instanceof Type.Slice sl) {
            return toStringProfile(sl.element(), visiting);
        }
        if (type instanceof TupleType tup) {
            return toStringProfile(tup.elementUnion(), visiting);
        }
        return EffectSet.EMPTY;
    }

    private static final EffectSet PURE_DETERMINISTIC_NOTHROW =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE,
                            Effect.HERMETIC,
                            Effect.DETERMINISTIC,
                            Effect.NOTHROW,
                            Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    /**
     * Profile of {@code type}'s own {@code hashCode}: identity hashes ({@code Object}, {@code any},
     * classes and closures without their own) follow the curated {@code Object.hashCode}, records
     * and arrays combine their fields' or elements', and containers add their elements' (BIP032
     * {@code J2}).
     */
    public EffectSet hashCodeProfile(Type type) {
        return hashCodeProfile(type, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /**
     * Profile of the {@code toString} or {@code hashCode} of the elements a container's own method
     * delegates to ({@code Collection}, {@code Map}, {@code Map.Entry}, {@code Optional}): a {@code
     * list(java.lang.Object())} prints and hashes by identity, whatever the curated {@code List}
     * methods say (BIP032 {@code J2}). Other types delegate to nothing.
     */
    public EffectSet containerElementsProfile(Type type, String method) {
        EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
        for (Type element : delegatedElementTypes(type)) {
            Type base = Type.withoutNull(element);
            EffectSet elementProfile =
                    base == Type.ANY
                            ? objectMethodProfile(method)
                            : "hashCode".equals(method)
                                    ? hashCodeProfile(element)
                                    : toStringProfile(element);
            acc = acc.intersect(elementProfile);
        }
        // `unordered` hash collections (`HashSet`, `HashMap`, `Hashtable`, ...) iterate in
        // hash-bucket order during `toString()`, so identity-hashed elements/keys make
        // `toString()` volatile (BIP032 J2, BIP054-D1).
        if ("toString".equals(method)) {
            Type keyOrElem = unorderedHashKeyType(type);
            if (keyOrElem != null) {
                acc = acc.intersect(hashCodeProfile(keyOrElem));
            }
        }
        return acc;
    }

    /**
     * The key (or element) type of a container whose class is curated {@code unordered}, whose
     * iteration order follows that type's {@code hashCode} ({@code BIP054-D1}); {@code null} for
     * any other type. A class without type arguments ({@code java.util.Properties}) holds {@code
     * any}.
     */
    public Type unorderedHashKeyType(Type type) {
        if (Type.withoutNull(type) instanceof JavaInstanceType ji
                && hostEffects.axiomRegistry().isUnordered(ji.type())) {
            return ji.typeArguments().isEmpty() ? Type.ANY : ji.typeArguments().get(0);
        }
        return null;
    }

    /** The type arguments of a Java or open-collection container, or {@code any} when raw. */
    private List<Type> delegatedElementTypes(Type type) {
        Type base = Type.withoutNull(type);
        if (base instanceof JavaInstanceType ji) {
            Class<?> cls = ji.type();
            if (java.util.Collection.class.isAssignableFrom(cls)
                    || java.util.Map.class.isAssignableFrom(cls)
                    || java.util.Map.Entry.class.isAssignableFrom(cls)
                    || cls == java.util.Optional.class) {
                return ji.typeArguments().isEmpty() ? List.of(Type.ANY) : ji.typeArguments();
            }
        } else if (base instanceof InstanceType inst) {
            Set<Class<?>> cIfaces = contentInterfaces(inst.descriptor());
            if (!cIfaces.isEmpty()) {
                List<Type> out = new ArrayList<>();
                for (Class<?> cls : cIfaces) {
                    Type proj = host.projectToJava(inst, cls);
                    if (proj instanceof JavaInstanceType pji) {
                        out.addAll(
                                pji.typeArguments().isEmpty()
                                        ? List.of(Type.ANY)
                                        : pji.typeArguments());
                    }
                }
                return out;
            }
        }
        return List.of();
    }

    private EffectSet objectMethodProfile(String method) {
        return resolveJavaMethodProfile(
                        Object.class, method, lookupPublicMethod(Object.class, method))
                .effects();
    }

    private EffectSet hashCodeProfile(Type type, Set<TypeDescriptor> visiting) {
        if (type == null
                || type == Type.ERROR
                || type == Type.NOTHING
                || Type.isCoreScalar(type)
                || type == Type.NULL) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (type instanceof Type.Union u) {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (Type m : u.members()) {
                acc = acc.intersect(hashCodeProfile(m, visiting));
            }
            return acc;
        }
        if (type instanceof InstanceType inst) {
            TypeDescriptor node = inst.descriptor();
            TypeDescriptor.Member custom = host.findMember(node, "hashCode");
            if (custom != null && custom.hasFunction) {
                if (!node.isInterface()) {
                    CallableSummary cs = memberSummaryLookup.apply(custom);
                    if (cs != null) {
                        return cs.effects();
                    }
                }
                Type mt = host.memberType(node, custom);
                if (mt instanceof FunctionType tf) {
                    return tf.effects();
                }
            }
            if (node.isEnum()) {
                return PURE_DETERMINISTIC_NOTHROW;
            }
            Set<Class<?>> cIfaces = contentInterfaces(node);
            if (!cIfaces.isEmpty()) {
                EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
                for (Class<?> cls : cIfaces) {
                    acc =
                            acc.intersect(
                                    resolveJavaMethodProfile(
                                                    cls,
                                                    "hashCode",
                                                    lookupPublicMethod(cls, "hashCode"))
                                            .effects());
                }
                for (Type ta : delegatedElementTypes(inst)) {
                    acc =
                            acc.intersect(
                                    Type.withoutNull(ta) == Type.ANY
                                            ? objectMethodProfile("hashCode")
                                            : hashCodeProfile(ta, visiting));
                }
                for (Type ta : inst.typeArguments()) {
                    acc =
                            acc.intersect(
                                    Type.withoutNull(ta) == Type.ANY
                                            ? objectMethodProfile("hashCode")
                                            : hashCodeProfile(ta, visiting));
                }
                return acc;
            }
            if (node.isInterface()) {
                return interfaceHashCodeProfile(node, visiting);
            }
            if (node.kind != ClassShape.Kind.VALUE_CLASS) {
                return objectMethodProfile("hashCode");
            }
            if (!visiting.add(node)) {
                return PURE_DETERMINISTIC_NOTHROW;
            }
            try {
                EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
                for (TypeDescriptor.Member m : node.members.values()) {
                    if (!m.hasFunction) {
                        Type mt = host.instanceMemberType(inst, m);
                        if (mt == null) {
                            return EffectSet.EMPTY;
                        }
                        acc = acc.intersect(hashCodeProfile(mt, visiting));
                    }
                }
                return acc;
            } finally {
                visiting.remove(node);
            }
        }
        if (type instanceof JavaInstanceType ji) {
            return resolveJavaMethodProfile(
                            ji.type(), "hashCode", lookupPublicMethod(ji.type(), "hashCode"))
                    .effects()
                    .intersect(containerElementsProfile(ji, "hashCode"));
        }
        if (type instanceof Type.Array arr) {
            return hashCodeProfile(arr.element(), visiting);
        }
        if (type instanceof Type.Slice sl) {
            return hashCodeProfile(sl.element(), visiting);
        }
        if (type instanceof TupleType tup) {
            return hashCodeProfile(tup.elementUnion(), visiting);
        }
        return objectMethodProfile("hashCode");
    }

    public EffectSet equalityProfile(Type left, Type right) {
        if (left == Type.NULL || right == Type.NULL) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        return singleEqualityProfile(left).intersect(singleEqualityProfile(right));
    }

    public EffectSet singleEqualityProfile(Type type) {
        return singleEqualityProfile(type, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    private EffectSet singleEqualityProfile(Type type, Set<TypeDescriptor> visiting) {
        if (type == null
                || type == Type.ERROR
                || type == Type.NOTHING
                || Type.isCoreScalar(type)
                || type == Type.NULL
                || type instanceof FunctionType
                || type instanceof Type.ClassValue
                || type instanceof Type.JavaClassValue) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (type instanceof Type.Union u) {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (Type m : u.members()) {
                acc = acc.intersect(singleEqualityProfile(m, visiting));
            }
            return acc;
        }
        if (type instanceof InstanceType inst) {
            Set<Class<?>> contentInterfaces = contentInterfaces(inst.descriptor());
            if (!contentInterfaces.isEmpty()) {
                EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
                for (Class<?> cls : contentInterfaces) {
                    acc = acc.intersect(javaEqualsProfile(cls));
                }
                return acc;
            }
            if (inst.descriptor().kind == ClassShape.Kind.VALUE_CLASS) {
                EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
                if (!visiting.add(inst.descriptor())) {
                    return acc;
                }
                try {
                    for (TypeDescriptor.Member m : inst.descriptor().members.values()) {
                        if (!m.hasFunction) {
                            Type mt = host.instanceMemberType(inst, m);
                            if (mt != null) {
                                acc = acc.intersect(singleEqualityProfile(mt, visiting));
                            }
                        }
                    }
                    return acc;
                } finally {
                    visiting.remove(inst.descriptor());
                }
            }
            if (inst.descriptor().isInterface()) {
                return interfaceEqualityProfile(inst.descriptor(), visiting);
            }
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (type instanceof JavaInstanceType ji) {
            return javaEqualsProfile(ji.type());
        }
        if (type instanceof Type.Array arr) {
            return singleEqualityProfile(arr.element(), visiting);
        }
        if (type instanceof Type.Slice sl) {
            return singleEqualityProfile(sl.element(), visiting);
        }
        if (type instanceof TupleType tup) {
            return singleEqualityProfile(tup.elementUnion(), visiting);
        }
        return UNKNOWN_EQUALITY;
    }

    private EffectSet interfaceHashCodeProfile(TypeDescriptor node, Set<TypeDescriptor> visiting) {
        if (!node.isSealed || node.permittedSubtypes.isEmpty()) {
            return UNKNOWN_HASH;
        }
        if (!visiting.add(node)) {
            return objectMethodProfile("hashCode");
        }
        try {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (TypeDescriptor sub : node.permittedSubtypes) {
                acc =
                        acc.intersect(
                                sub.typeParameters.isEmpty()
                                        ? hashCodeProfile(new InstanceType(sub), visiting)
                                        : UNKNOWN_HASH);
            }
            return acc;
        } finally {
            visiting.remove(node);
        }
    }

    /**
     * Hash of values of an unknown interface implementation: volatile, and a user override can
     * throw.
     */
    private static final EffectSet UNKNOWN_HASH =
            EffectSet.ofInferred(
                    EnumSet.of(Effect.HERMETIC, Effect.THREADSAFE), false, true, false, false);

    /**
     * Equality of values known by an interface: any class may implement it, and the equality of a
     * record or of a user's collection can throw. A sealed one is compared as its subtypes are.
     */
    private EffectSet interfaceEqualityProfile(TypeDescriptor node, Set<TypeDescriptor> visiting) {
        if (!node.isSealed || node.permittedSubtypes.isEmpty()) {
            return UNKNOWN_EQUALITY;
        }
        if (!visiting.add(node)) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        try {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (TypeDescriptor sub : node.permittedSubtypes) {
                acc =
                        acc.intersect(
                                sub.typeParameters.isEmpty()
                                        ? singleEqualityProfile(new InstanceType(sub), visiting)
                                        : UNKNOWN_EQUALITY);
            }
            return acc;
        } finally {
            visiting.remove(node);
        }
    }

    /** Equality of values of an unknown class: pure, but it can throw. */
    private static final EffectSet UNKNOWN_EQUALITY =
            EffectSet.ofInferred(
                    EnumSet.of(
                            Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC, Effect.THREADSAFE),
                    false,
                    true,
                    false,
                    true);

    private EffectSet javaEqualsProfile(Class<?> cls) {
        return resolveJavaMethodProfile(
                        cls, "equals", lookupPublicMethod(cls, "equals", Object.class))
                .effects();
    }

    /**
     * The Java collection and entry interfaces that make the instances of {@code node} compare by
     * contents, through the methods of its class ({@link CollectionEquality}).
     */
    private static Set<Class<?>> contentInterfaces(TypeDescriptor node) {
        Set<Class<?>> result = new java.util.LinkedHashSet<>();
        if (!node.isEnum()) {
            collectContentInterfaces(
                    node, result, Collections.newSetFromMap(new IdentityHashMap<>()));
        }
        return result;
    }

    private static void collectContentInterfaces(
            TypeDescriptor node, Set<Class<?>> result, Set<TypeDescriptor> seen) {
        if (!seen.add(node)) {
            return;
        }
        if (node.openCollectionSpec != null) {
            result.add(node.openCollectionSpec.javaInterface);
        }
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> cls && CollectionEquality.isByContents(cls)) {
                result.add(cls);
            } else if (parent instanceof TypeDescriptor iface) {
                collectContentInterfaces(iface, result, seen);
            }
        }
    }

    public EffectSet comparisonProfile(Type left, Type right) {
        if (left instanceof Type.Union lu) {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (Type m : lu.members()) {
                acc = acc.intersect(comparisonProfile(m, right));
            }
            return acc;
        }
        if (right instanceof Type.Union ru) {
            EffectSet acc = PURE_DETERMINISTIC_NOTHROW;
            for (Type m : ru.members()) {
                acc = acc.intersect(comparisonProfile(left, m));
            }
            return acc;
        }
        if (left instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return comparisonProfile(tv.bound(), right);
        }
        if (right instanceof TypeVar tv && tv.bound() != null && tv.bound() != Type.ERROR) {
            return comparisonProfile(left, tv.bound());
        }
        if (left instanceof TupleType lt && right instanceof TupleType rt) {
            if (lt.elements().isEmpty() || rt.elements().isEmpty()) {
                return PURE_DETERMINISTIC_NOTHROW;
            }
            return comparisonProfile(lt.elementUnion(), rt.elementUnion());
        }
        if (Type.isCoreScalar(left) && Type.isCoreScalar(right)) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (left instanceof InstanceType li
                && right instanceof InstanceType ri
                && li.descriptor().isEnum()
                && li.descriptor().id.equals(ri.descriptor().id)) {
            return PURE_DETERMINISTIC_NOTHROW;
        }
        if (left instanceof JavaInstanceType ji) {
            Method cmp = lookupPublicMethod(ji.type(), "compareTo", ji.type());
            if (cmp == null) {
                cmp = lookupPublicMethod(ji.type(), "compareTo", Object.class);
            }
            return resolveJavaMethodProfile(ji.type(), "compareTo", cmp).effects();
        }
        return EffectSet.EMPTY;
    }

    /**
     * Whether a call to {@code owner.methodName(paramTypes)} (a constructor for {@code <init>})
     * that is not {@code nothrow} may throw a {@code java.lang.Error}, inferred from bytecode
     * ({@code BIP054-D2}). An unresolved target, or analysis turned off, may. The answer is about
     * the method's own body, not about an override ({@code BIP054-I3}).
     */
    public boolean throwsJavaError(Class<?> owner, String methodName, Class<?>[] paramTypes) {
        if (owner == null || methodName == null || paramTypes == null) {
            return true;
        }
        if (!hostEffects.bytecodeEffectAnalysis()) {
            return true;
        }
        Executable exec;
        try {
            exec =
                    "<init>".equals(methodName)
                            ? owner.getConstructor(paramTypes)
                            : owner.getMethod(methodName, paramTypes);
        } catch (NoSuchMethodException | SecurityException e) {
            return true;
        }
        return JavaErrorAnalyzer.throwsJavaError(
                exec, hostEffects.axiomRegistry(), hostEffects.classLoader());
    }

    /**
     * Whether the bytecode of {@code owner.methodName(paramTypes)} (a constructor for {@code
     * <init>}) proves that it runs its callback parameter {@code index} only during the call
     * ({@code BIP054-D9}). Like {@link #throwsJavaError}, the answer is not about an override.
     */
    public boolean runsOnlyDuringCall(
            Class<?> owner, String methodName, Class<?>[] paramTypes, int index) {
        if (!hostEffects.bytecodeEffectAnalysis()) {
            return false;
        }
        try {
            return CallbackLifetimes.runsOnlyDuringCall(
                    "<init>".equals(methodName)
                            ? owner.getConstructor(paramTypes)
                            : owner.getMethod(methodName, paramTypes),
                    index);
        } catch (NoSuchMethodException | SecurityException e) {
            return false;
        }
    }

    /** Whether no subclass can replace the body of {@code method}. */
    public static boolean isClosed(Method method) {
        return JavaFactClassifier.isClosed(method);
    }

    public static Method lookupPublicMethod(Class<?> cls, String name, Class<?>... params) {
        if (cls == null) {
            return null;
        }
        try {
            return cls.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    public static Field findJavaField(Class<?> cls, String name) {
        try {
            return cls.getField(name);
        } catch (NoSuchFieldException e) {
            return null;
        }
    }

    public static Set<Class<?>> collectJavaSupertypes(TypeDescriptor node) {
        Set<Class<?>> result = new LinkedHashSet<>();
        result.add(Object.class);
        collectJavaSupertypesInto(node, result, Collections.newSetFromMap(new IdentityHashMap<>()));
        return result;
    }

    private static void collectJavaSupertypesInto(
            TypeDescriptor node, Set<Class<?>> out, Set<TypeDescriptor> visited) {
        if (node == null || !visited.add(node)) {
            return;
        }
        if (node.openCollectionSpec != null) {
            out.add(node.openCollectionSpec.javaInterface);
        }
        for (Object parent : node.parents) {
            if (parent instanceof Class<?> cls) {
                out.add(cls);
            } else if (parent instanceof TypeDescriptor tn) {
                collectJavaSupertypesInto(tn, out, visited);
            }
        }
    }

    public static boolean hasJavaMethodWithArity(Class<?> owner, String name, int arity) {
        for (Method m : owner.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) {
                return true;
            }
        }
        for (Method m : owner.getDeclaredMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == arity) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a curated axiom marks {@code owner.methodName} {@code aliasesElements}: the container
     * it returns holds its arguments as elements ({@code BIP054-D1}).
     */
    public boolean aliasesElements(Class<?> owner, String methodName) {
        return owner != null
                && methodName != null
                && hostEffects.axiomRegistry().aliasesElements(owner, methodName);
    }

    /**
     * Whether an axiom says that no other thread runs the callback given to {@code
     * owner.methodName(paramTypes)} (a constructor for {@code <init>}): the axiom has no {@code
     * io}, or it is {@code storesCallback} ({@code BIP054-D10}).
     */
    public boolean trustedOnThread(Class<?> owner, String methodName, Class<?>[] paramTypes) {
        AxiomData.AxiomTable local = localAxioms.get();
        AxiomData.MemberAxiom axiom;
        try {
            if ("<init>".equals(methodName)) {
                Constructor<?> ctor = owner.getConstructor(paramTypes);
                axiom = AxiomData.lookupConstructor(owner, ctor, local::directMembers);
                if (axiom == null) {
                    axiom = hostEffects.axiomRegistry().constructorAxiom(owner, ctor);
                }
            } else {
                Method method = owner.getMethod(methodName, paramTypes);
                axiom = AxiomData.lookupMethod(owner, methodName, method, local::directMembers);
                if (axiom == null) {
                    axiom = hostEffects.axiomRegistry().methodAxiom(owner, methodName, method);
                }
            }
        } catch (NoSuchMethodException | SecurityException e) {
            return false;
        }
        return axiom != null
                && (axiom.storesCallback()
                        || (!axiom.inferredEffects() && axiom.effects().isHermetic()));
    }

    /** The host axioms naming a member of {@code owner} (tier 2). */
    private static List<AxiomData.MemberAxiom> named(AxiomData.AxiomTable host, Class<?> owner) {
        List<AxiomData.MemberAxiom> members = host.directMembers(owner);
        return members.isEmpty() ? members : members.stream().filter(m -> !m.isWildcard()).toList();
    }

    /** The host wildcards about all of {@code owner}'s members (tier 4). */
    private static List<AxiomData.MemberAxiom> wildcards(
            AxiomData.AxiomTable host, Class<?> owner) {
        List<AxiomData.MemberAxiom> members = host.directMembers(owner);
        return members.isEmpty()
                ? members
                : members.stream().filter(AxiomData.MemberAxiom::isWildcard).toList();
    }

    private static boolean allParamsPrimitiveOrString(Executable exec) {
        for (Class<?> pt : exec.getParameterTypes()) {
            if (!pt.isPrimitive() && pt != String.class) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasAnyEffectAnnotation(Executable exec) {
        if (hasElementEffectAnnotation(exec)) {
            return true;
        }
        for (Parameter p : exec.getParameters()) {
            if (p.isAnnotationPresent(Mut.class)
                    || p.isAnnotationPresent(Shared.class)
                    || p.isAnnotationPresent(Unique.class)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasClassEffectAnnotation(Class<?> cls) {
        return cls != null && hasElementEffectAnnotation(cls);
    }

    private static boolean hasElementEffectAnnotation(AnnotatedElement el) {
        return el.isAnnotationPresent(Pure.class)
                || el.isAnnotationPresent(Volatile.class)
                || el.isAnnotationPresent(Mut.class)
                || el.isAnnotationPresent(Shared.class)
                || el.isAnnotationPresent(Unique.class)
                || el.isAnnotationPresent(Nothrow.class)
                || el.isAnnotationPresent(Idempotent.class)
                || el.isAnnotationPresent(Commutative.class)
                || el.isAnnotationPresent(Associative.class)
                || el.isAnnotationPresent(Monotone.class)
                || el.isAnnotationPresent(Injective.class)
                || el.isAnnotationPresent(IO.class);
    }

    private static JavaCallProfile profileFromAnnotations(
            Executable exec, Class<?> classSource, boolean classLevelOnly) {
        int paramCount = exec != null ? exec.getParameterCount() : 0;
        boolean[] mutParams = new boolean[paramCount];
        boolean[] borrowParams = new boolean[paramCount];
        boolean[] uniqueParams = new boolean[paramCount];
        AnnotatedElement primary = (!classLevelOnly && exec != null) ? exec : classSource;
        if (primary.isAnnotationPresent(IO.class)) {
            return new JavaCallProfile(
                    EffectSet.IO_DECLARED,
                    false,
                    false,
                    mutParams,
                    borrowParams,
                    uniqueParams,
                    false);
        }
        EnumSet<Effect> effects = EnumSet.noneOf(Effect.class);
        collectAnnotationsInto(classSource, effects);
        if (!classLevelOnly && exec != null) {
            collectAnnotationsInto(exec, effects);
        }
        boolean isStaticOrCtor =
                exec instanceof Constructor<?>
                        || (exec != null && Modifier.isStatic(exec.getModifiers()));
        boolean mutReceiver =
                !classLevelOnly
                        && exec instanceof Method
                        && !isStaticOrCtor
                        && exec.isAnnotationPresent(Mut.class)
                        && exec.getDeclaringClass() != String.class;
        boolean explicitVolatile =
                (!classLevelOnly && exec != null && exec.isAnnotationPresent(Volatile.class))
                        || (classSource != null
                                && classSource.isAnnotationPresent(Volatile.class)
                                && (classLevelOnly
                                        || exec == null
                                        || !exec.isAnnotationPresent(Pure.class)));
        boolean explicitShared =
                (!classLevelOnly && exec != null && exec.isAnnotationPresent(Shared.class))
                        || (classSource != null && classSource.isAnnotationPresent(Shared.class));
        boolean uniqueResult =
                !classLevelOnly
                        && exec != null
                        && (exec.isAnnotationPresent(Unique.class)
                                || (exec instanceof Constructor<?>
                                        && effects.contains(Effect.HERMETIC)
                                        && allParamsPrimitiveOrString(exec)));
        if (exec != null) {
            Parameter[] params = exec.getParameters();
            for (int i = 0; i < params.length; i++) {
                if (params[i].isAnnotationPresent(Mut.class)
                        && params[i].getType() != String.class) {
                    mutParams[i] = true;
                }
                if (params[i].isAnnotationPresent(Unique.class)) {
                    uniqueParams[i] = true;
                    borrowParams[i] = false;
                } else {
                    borrowParams[i] =
                            !params[i].isAnnotationPresent(Shared.class) && !explicitShared;
                }
            }
        }
        if (explicitVolatile) {
            effects.add(Effect.HERMETIC);
            effects.remove(Effect.DETERMINISTIC);
            if (!mutReceiver && !anyTrue(mutParams)) {
                effects.add(Effect.PURE);
            }
        } else if ((mutReceiver || anyTrue(mutParams)) && !effects.contains(Effect.HERMETIC)) {
            effects.add(Effect.HERMETIC);
            effects.add(Effect.DETERMINISTIC);
        }
        if (mutReceiver || anyTrue(mutParams)) {
            effects.remove(Effect.PURE);
        }
        boolean borrowReceiver = !isStaticOrCtor && !explicitShared;
        boolean explicitNothrow = effects.contains(Effect.NOTHROW);
        EffectSet set =
                EffectSet.ofDeclared(
                        effects,
                        mutReceiver,
                        isStaticOrCtor || !explicitShared,
                        !isStaticOrCtor && explicitShared,
                        uniqueResult,
                        false,
                        explicitVolatile,
                        true);
        return new JavaCallProfile(
                set,
                mutReceiver,
                borrowReceiver,
                mutParams,
                borrowParams,
                uniqueParams,
                explicitNothrow);
    }

    private static void collectAnnotationsInto(AnnotatedElement el, EnumSet<Effect> out) {
        if (el == null) {
            return;
        }
        if (el.isAnnotationPresent(org.babblelang.effects.ThreadSafe.class)) {
            out.add(Effect.THREADSAFE);
        }
        if (el.isAnnotationPresent(IO.class)) {
            return;
        }
        if (el.isAnnotationPresent(Pure.class)) {
            out.add(Effect.PURE);
            out.add(Effect.HERMETIC);
            out.add(Effect.DETERMINISTIC);
            out.add(Effect.THREADSAFE);
        }
        if (el.isAnnotationPresent(Volatile.class)) {
            out.add(Effect.HERMETIC);
            out.remove(Effect.DETERMINISTIC);
        }
        if (el.isAnnotationPresent(Nothrow.class)) {
            out.add(Effect.NOTHROW);
        }
        if (el.isAnnotationPresent(Idempotent.class)) {
            out.add(Effect.IDEMPOTENT);
        }
        if (el.isAnnotationPresent(Commutative.class)) {
            out.add(Effect.COMMUTATIVE);
        }
        if (el.isAnnotationPresent(Associative.class)) {
            out.add(Effect.ASSOCIATIVE);
        }
        if (el.isAnnotationPresent(Monotone.class)) {
            out.add(Effect.MONOTONE);
        }
        if (el.isAnnotationPresent(Injective.class)) {
            out.add(Effect.INJECTIVE);
        }
    }

    private static final Method MAP_GET_METHOD = resolveJavaMapMethod("get", Object.class);
    private static final Method MAP_PUT_METHOD =
            resolveJavaMapMethod("put", Object.class, Object.class);

    private static Method resolveJavaMapMethod(String name, Class<?>... params) {
        try {
            return java.util.Map.class.getMethod(name, params);
        } catch (NoSuchMethodException e) {
            throw new AssertionError(e);
        }
    }

    public JavaCallProfile mapGetProfile(Class<?> owner) {
        return resolveJavaMethodProfile(owner, "get", MAP_GET_METHOD);
    }

    public JavaCallProfile mapPutProfile(Class<?> owner) {
        return resolveJavaMethodProfile(owner, "put", MAP_PUT_METHOD);
    }

    public JavaCallProfile resolveJavaMethodProfile(Class<?> owner, String name) {
        return resolveJavaMethodProfile(owner, name, null);
    }

    /**
     * Whether every public overload of {@code owner.name} taking {@code arity} arguments is
     * hermetic and mutates neither its receiver nor its arguments ({@code BIP100-D2}).
     */
    public boolean isMutationFree(Class<?> owner, String name, int arity) {
        boolean found = false;
        for (Method m : owner.getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != arity || m.isBridge()) {
                continue;
            }
            JavaCallProfile profile = resolveJavaMethodProfile(owner, name, m);
            if (!profile.effects().isHermetic()
                    || profile.mutReceiver()
                    || anyTrue(profile.mutParams())) {
                return false;
            }
            found = true;
        }
        return found;
    }

    public static boolean isStaticField(LoweringTargets.JavaFieldTarget jft) {
        return java.lang.reflect.Modifier.isStatic(jft.field().getModifiers());
    }

    public static boolean isFinalField(LoweringTargets.JavaFieldTarget jft) {
        return java.lang.reflect.Modifier.isFinal(jft.field().getModifiers());
    }

    public static boolean isMutableStaticJavaField(Class<?> cls, String fieldName) {
        java.lang.reflect.Field f = findJavaField(cls, fieldName);
        return f != null
                && java.lang.reflect.Modifier.isStatic(f.getModifiers())
                && !java.lang.reflect.Modifier.isFinal(f.getModifiers());
    }

    private static boolean anyTrue(boolean[] arr) {
        for (boolean b : arr) {
            if (b) {
                return true;
            }
        }
        return false;
    }
}
