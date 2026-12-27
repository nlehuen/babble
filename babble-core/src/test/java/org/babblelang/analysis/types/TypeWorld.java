package org.babblelang.analysis.types;

import static org.babblelang.analysis.model.Capability.CONST_BORROWED;
import static org.babblelang.analysis.model.Capability.CONST_SHARED;
import static org.babblelang.analysis.model.Capability.CONST_UNIQUE;
import static org.babblelang.analysis.model.Capability.MUT_BORROWED;
import static org.babblelang.analysis.model.Capability.MUT_SHARED;
import static org.babblelang.analysis.model.Capability.MUT_UNIQUE;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.random.RandomGenerator;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.HostEffects;
import org.babblelang.analysis.interop.JavaEffectResolver;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.common.ClassShape;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.Range;

/**
 * A small nominal world for {@link TypeAlgebraPropertyTestCase}: Babble classes, records,
 * interfaces and an enum whose declarations feed the production {@link ModalKindTable} and {@link
 * TypeVariance}, so {@link #algebra} answers the questions about immutability, {@code Send}, {@code
 * Sync} and variance as it does in a compilation, without an AST.
 */
final class TypeWorld {
    /** A declaration: its descriptor, type parameters, parents and the types of its members. */
    static final class Decl {
        final TypeDescriptor node;
        final List<TypeVar> vars = new ArrayList<>();
        final List<Type> parents = new ArrayList<>();
        final Map<String, Type> memberTypes = new HashMap<>();

        private Decl(TypeDescriptor node) {
            this.node = node;
            SymbolId owner = new SymbolId(node.name);
            for (int i = 0; i < node.typeParameters.size(); i++) {
                vars.add(new TypeVar(owner, node.typeParameters.get(i), i));
            }
        }

        TypeVar var(int i) {
            return vars.get(i);
        }

        Decl extend(Type parent) {
            parents.add(parent);
            switch (parent) {
                case InstanceType inst -> node.parents.add(inst.descriptor());
                case JavaInstanceType java -> node.parents.add(java.type());
                default -> throw new IllegalArgumentException("Not an interface: " + parent);
            }
            return this;
        }

        Decl field(String name, Type type, boolean mutable, Capability capability) {
            TypeDescriptor.Member member =
                    new TypeDescriptor.Member(
                            name,
                            mutable ? ClassShape.MUTABLE : 0,
                            node.members.size(),
                            false,
                            false);
            member.capability = capability;
            node.members.put(name, member);
            memberTypes.put(name, type);
            return this;
        }

        Decl method(String name, FunctionType type) {
            node.members.put(
                    name,
                    new TypeDescriptor.Member(
                            name, ClassShape.METHOD, node.members.size(), true, false));
            memberTypes.put(name, type);
            return this;
        }

        InstanceType of(Type... args) {
            return new InstanceType(node, List.of(args));
        }

        InstanceType of(Capability capability, Type... args) {
            return new InstanceType(
                    node, List.of(args), java.util.Collections.nCopies(args.length, capability));
        }
    }

    private final Map<TypeDescriptor, Decl> decls = new IdentityHashMap<>();

    /** Interfaces: {@code Square} is a {@code Shape} and a {@code Named}. */
    final Decl shape = decl("Shape", ClassShape.Kind.INTERFACE);

    final Decl named = decl("Named", ClassShape.Kind.INTERFACE);
    final Decl polygon = decl("Polygon", ClassShape.Kind.INTERFACE).extend(shape.of());

    /** A class with only {@code def} fields: deeply immutable. */
    final Decl square =
            decl("Square", ClassShape.Kind.CLASS)
                    .extend(polygon.of())
                    .extend(named.of())
                    .field("side", Type.INT, false, CONST_SHARED);

    /** A class with a {@code var} field: neither deeply immutable nor {@code Sync}. */
    final Decl blob =
            decl("Blob", ClassShape.Kind.CLASS)
                    .extend(shape.of())
                    .field("size", Type.INT, true, CONST_SHARED);

    final Decl color = decl("Color", ClassShape.Kind.ENUM);

    /** A sealed interface and its two permitted classes. */
    final Decl result = decl("Result", ClassShape.Kind.INTERFACE);

    final Decl ok =
            decl("Ok", ClassShape.Kind.VALUE_CLASS)
                    .extend(result.of())
                    .field("value", Type.INT, false, CONST_SHARED);
    final Decl failed =
            decl("Failed", ClassShape.Kind.CLASS)
                    .extend(result.of())
                    .field("retries", Type.INT, true, CONST_SHARED);

    /** {@code record Pair of T (def first: T, def second: T?)}: covariant. */
    final Decl pair = decl("Pair", ClassShape.Kind.VALUE_CLASS, "T");

    /** {@code record Handler of T (def run: (T) -> int)}: {@code T} is contravariant. */
    final Decl handler = decl("Handler", ClassShape.Kind.VALUE_CLASS, "T");

    /** {@code class Cell of T (var value: T)}: covariant only through a borrowed view. */
    final Decl cell = decl("Cell", ClassShape.Kind.CLASS, "T");

    /** An interface that only produces {@code T}, and one that only consumes it. */
    final Decl source = decl("Source", ClassShape.Kind.INTERFACE, "T");

    final Decl sink = decl("Sink", ClassShape.Kind.INTERFACE, "T");

    /** {@code class Tap of T implements Source of T}, and one with a fixed argument. */
    final Decl tap = decl("Tap", ClassShape.Kind.CLASS, "T");

    final Decl counter = decl("Counter", ClassShape.Kind.CLASS);

    final ModalKindTable kinds =
            new ModalKindTable(
                    new ModalKindTable.Types() {
                        @Override
                        public boolean isJavaClassImmutable(Class<?> cls) {
                            return AxiomRegistry.current().isDeeplyImmutable(cls);
                        }

                        @Override
                        public boolean isJavaClassSend(Class<?> cls) {
                            return isJavaClassImmutable(cls) || AxiomRegistry.current().isSend(cls);
                        }

                        @Override
                        public boolean isJavaClassSync(Class<?> cls) {
                            return isJavaClassImmutable(cls) || AxiomRegistry.current().isSync(cls);
                        }

                        @Override
                        public Type memberType(TypeDescriptor node, TypeDescriptor.Member member) {
                            return decls.get(node).memberTypes.get(member.name);
                        }

                        @Override
                        public Map<TypeVar, Type> instanceEnv(InstanceType instance) {
                            Map<TypeVar, Type> env = new HashMap<>();
                            List<TypeVar> vars = decls.get(instance.descriptor()).vars;
                            for (int i = 0; i < instance.typeArguments().size(); i++) {
                                env.put(vars.get(i), instance.typeArguments().get(i));
                            }
                            return env;
                        }
                    });

    private final TypeVariance variance =
            new TypeVariance(
                    new TypeVariance.Lookup() {
                        @Override
                        public List<TypeVar> typeParameters(TypeDescriptor node) {
                            return decls.get(node).vars;
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return decls.get(node).parents.get(index);
                        }

                        @Override
                        public Type memberType(TypeDescriptor owner, TypeDescriptor.Member member) {
                            return decls.get(owner).memberTypes.get(member.name);
                        }

                        @Override
                        public boolean isJavaMethodMut(Class<?> owner, Method method) {
                            return JavaEffectResolver.isJavaMethodMutForVariance(
                                    HostEffects.DEFAULT, owner, method);
                        }
                    });

    /** The algebra of the final, effect-checking walk, and of the walks before it. */
    final TypeAlgebra algebra = algebra(true);

    final TypeAlgebra effectBlind = algebra(false);

    TypeWorld() {
        result.node.isSealed = true;
        result.node.permittedSubtypes.addAll(List.of(ok.node, failed.node));
        pair.field("first", pair.var(0), false, CONST_SHARED)
                .field("second", Type.nullable(pair.var(0)), false, CONST_SHARED);
        handler.field("run", fn(Type.INT, handler.var(0)), false, CONST_SHARED);
        cell.field("value", cell.var(0), true, CONST_SHARED);
        source.method("next", fn(source.var(0)));
        sink.method("put", fn(Type.NULL, sink.var(0)));
        tap.extend(source.of(tap.var(0)))
                .field("value", tap.var(0), false, CONST_SHARED)
                .method("next", fn(tap.var(0)));
        counter.extend(source.of(Type.INT)).method("next", fn(Type.INT));
    }

    private Decl decl(String name, ClassShape.Kind kind, String... typeParameters) {
        Decl decl =
                new Decl(
                        new TypeDescriptor(
                                "world#" + name, kind, name, List.of(typeParameters), true));
        decls.put(decl.node, decl);
        return decl;
    }

    private TypeAlgebra algebra(boolean checkingEffects) {
        return new TypeAlgebra(
                new TypeAlgebra.Env() {
                    @Override
                    public List<TypeVar> typeParameters(TypeDescriptor node) {
                        return decls.get(node).vars;
                    }

                    @Override
                    public Type parentType(TypeDescriptor node, int index) {
                        return decls.get(node).parents.get(index);
                    }

                    @Override
                    public FunctionType samFunctionType(JavaInstanceType java) {
                        return JavaTypeBridge.samFunctionType(java, null);
                    }

                    @Override
                    public boolean checkingEffects() {
                        return checkingEffects;
                    }

                    @Override
                    public boolean callableSatisfies(Type from, FunctionType target) {
                        return false;
                    }

                    @Override
                    public boolean isDeeplyImmutable(Type type) {
                        return kinds.isDeeplyImmutable(type);
                    }

                    @Override
                    public boolean isSend(Type type) {
                        return kinds.isSend(type);
                    }

                    @Override
                    public boolean isSync(Type type) {
                        return kinds.isSync(type);
                    }

                    @Override
                    public boolean isBabbleParamCovariant(
                            TypeDescriptor node, int paramIndex, boolean readOnly) {
                        return variance.isBabbleParamCovariant(node, paramIndex, readOnly);
                    }

                    @Override
                    public boolean isJavaParamCovariant(
                            Class<?> raw, int paramIndex, boolean readOnly) {
                        return variance.isJavaParamCovariant(raw, paramIndex, readOnly);
                    }
                });
    }

    // ---------------------------------------------------------------- building types

    static final EffectSet PURE = declared(Effect.PURE, Effect.DETERMINISTIC);
    static final EffectSet NOTHROW = declared(Effect.NOTHROW);
    static final EffectSet PURE_NOTHROW =
            declared(Effect.PURE, Effect.DETERMINISTIC, Effect.NOTHROW);
    static final EffectSet THREADSAFE = declared(Effect.THREADSAFE);

    private static EffectSet declared(Effect... effects) {
        return EffectSet.ofDeclared(EnumSet.copyOf(List.of(effects)), false, true, false);
    }

    static CallableParam param(Type type, Capability capability) {
        return new CallableParam("x", type, false, false, false, capability);
    }

    static FunctionType fn(Type result, Type... parameters) {
        return fn(EffectSet.EMPTY, result, parameters);
    }

    static FunctionType fn(EffectSet effects, Type result, Type... parameters) {
        List<CallableParam> params = new ArrayList<>();
        for (Type parameter : parameters) {
            params.add(param(parameter, CONST_BORROWED));
        }
        return new FunctionType(params, result, effects);
    }

    static JavaInstanceType java(Class<?> cls, Capability capability, Type... args) {
        return new JavaInstanceType(
                cls, List.of(args), java.util.Collections.nCopies(args.length, capability));
    }

    static Type list(Type element) {
        return java(List.class, CONST_SHARED, element);
    }

    static Type tuple(Type... elements) {
        return TupleType.of(elements);
    }

    // ---------------------------------------------------------------- the pool of types

    static final Type SMALL = Type.bounded(Type.INT, IntBounds.of(0, 10));
    static final Type POSITIVE = Type.bounded(Type.INT, IntBounds.POSITIVE_INT);
    static final Type NON_ZERO = Type.bounded(Type.INT, IntBounds.NON_ZERO_INT);
    static final Type SMALL_LONG = Type.bounded(Type.LONG, IntBounds.of(0, 100));
    static final Type LETTER = Type.bounded(Type.CHAR, IntBounds.of('a', 'z'));

    /** Types without constructors: every scalar, the special types, markers and plain classes. */
    List<Type> atoms() {
        return List.of(
                Type.NOTHING,
                Type.NULL,
                Type.ANY,
                Type.NULLABLE_ANY,
                Type.BYTE,
                Type.SHORT,
                Type.INT,
                Type.LONG,
                Type.FLOAT16,
                Type.BFLOAT16,
                Type.FLOAT,
                Type.DOUBLE,
                Type.BOOL,
                Type.CHAR,
                Type.STRING,
                Type.SEND,
                Type.SYNC,
                SMALL,
                POSITIVE,
                NON_ZERO,
                SMALL_LONG,
                LETTER,
                shape.of(),
                named.of(),
                polygon.of(),
                square.of(),
                blob.of(),
                color.of(),
                result.of(),
                ok.of(),
                failed.of(),
                counter.of(),
                new JavaInstanceType(StringBuilder.class),
                new JavaInstanceType(CharSequence.class),
                new JavaInstanceType(Runnable.class),
                new JavaInstanceType(java.math.BigInteger.class),
                new JavaInstanceType(Number.class),
                new Type.FlagSet(color.of()));
    }

    /**
     * Every one-argument constructor applied to {@code argument}: containers in both stored
     * capabilities, Babble generics of each variance, functions, tuples, arrays and nullables.
     */
    List<Type> applied(Type argument) {
        List<Type> out = new ArrayList<>();
        for (Capability cap : List.of(CONST_SHARED, MUT_SHARED)) {
            out.add(java(List.class, cap, argument));
            out.add(java(java.util.Collection.class, cap, argument));
            out.add(java(Iterable.class, cap, argument));
            out.add(java(java.util.Optional.class, cap, argument));
            out.add(java(Map.class, cap, Type.STRING, argument));
            out.add(new Type.Array(argument, cap));
            out.add(new Type.Slice(argument, cap));
            out.add(new TupleType(List.of(new TupleElem(argument, cap))));
            for (Decl generic : List.of(pair, handler, cell, source, sink, tap)) {
                out.add(generic.of(cap, argument));
            }
        }
        if (Type.isDiscreteRangeElement(argument)) {
            out.add(java(Range.class, CONST_SHARED, argument));
        }
        out.add(tuple(argument, Type.INT));
        out.add(Type.nullable(argument));
        for (Capability cap : Capability.values()) {
            out.add(new FunctionType(List.of(param(argument, cap)), Type.INT));
        }
        out.add(fn(argument));
        out.add(fn(PURE, argument));
        out.add(fn(PURE_NOTHROW, argument, Type.INT));
        out.add(fn(NOTHROW, Type.INT, argument));
        return out;
    }

    /**
     * A closed pool: the atoms, every constructor over a few telling arguments, and {@code random}
     * deeper types (unions, intersections, nested generics, variadic and optional parameters) drawn
     * from {@code rng}.
     */
    List<Type> pool(RandomGenerator rng, int random) {
        Set<Type> pool = new LinkedHashSet<>(atoms());
        for (Type argument :
                List.of(
                        Type.INT,
                        Type.DOUBLE,
                        SMALL,
                        Type.nullable(Type.INT),
                        Type.STRING,
                        Type.ANY,
                        Type.NULLABLE_ANY,
                        shape.of(),
                        square.of(),
                        blob.of(),
                        Type.nullable(blob.of()))) {
            pool.addAll(applied(argument));
        }
        List<Type> atoms = atoms();
        int target = pool.size() + random;
        while (pool.size() < target) {
            pool.add(random(rng, atoms, 3));
        }
        return List.copyOf(pool);
    }

    private Type random(RandomGenerator rng, List<Type> atoms, int depth) {
        if (depth == 0 || rng.nextInt(5) == 0) {
            return atoms.get(rng.nextInt(atoms.size()));
        }
        return switch (rng.nextInt(6)) {
            case 0 -> Type.union(random(rng, atoms, depth - 1), random(rng, atoms, depth - 1));
            case 1 -> randomIntersection(rng);
            case 2 -> randomFunction(rng, atoms, depth);
            case 3 ->
                    new TupleType(
                            List.of(
                                    new TupleElem(
                                            random(rng, atoms, depth - 1), stored(rng), false),
                                    new TupleElem(
                                            random(rng, atoms, depth - 1), stored(rng), false)));
            default -> {
                Type argument = random(rng, atoms, depth - 1);
                if (argument == Type.NOTHING) {
                    argument = Type.INT;
                }
                List<Type> choices = applied(argument);
                yield choices.get(rng.nextInt(choices.size()));
            }
        };
    }

    private Type randomIntersection(RandomGenerator rng) {
        List<Type> interfaces =
                List.of(
                        shape.of(),
                        named.of(),
                        polygon.of(),
                        result.of(),
                        Type.SEND,
                        Type.SYNC,
                        source.of(Type.INT),
                        source.of(Type.ANY),
                        new JavaInstanceType(CharSequence.class),
                        new JavaInstanceType(Runnable.class),
                        Type.union(shape.of(), named.of()));
        return Type.intersection(
                interfaces.get(rng.nextInt(interfaces.size())),
                interfaces.get(rng.nextInt(interfaces.size())));
    }

    private FunctionType randomFunction(RandomGenerator rng, List<Type> atoms, int depth) {
        List<EffectSet> effects =
                List.of(EffectSet.EMPTY, PURE, NOTHROW, PURE_NOTHROW, THREADSAFE, EffectSet.EMPTY);
        int arity = rng.nextInt(3);
        List<CallableParam> params = new ArrayList<>();
        for (int i = 0; i < arity; i++) {
            boolean last = i == arity - 1;
            boolean rest = last && rng.nextInt(4) == 0;
            params.add(
                    new CallableParam(
                            "x" + i,
                            random(rng, atoms, depth - 1),
                            last && !rest && rng.nextInt(4) == 0,
                            false,
                            rest,
                            any(rng)));
        }
        return new FunctionType(
                List.of(),
                params,
                random(rng, atoms, depth - 1),
                List.of(CONST_BORROWED, CONST_SHARED, MUT_SHARED, MUT_UNIQUE, CONST_UNIQUE)
                        .get(rng.nextInt(5)),
                effects.get(rng.nextInt(effects.size())),
                Set.of(),
                Set.of());
    }

    private static Capability stored(RandomGenerator rng) {
        return rng.nextBoolean() ? CONST_SHARED : MUT_SHARED;
    }

    private static Capability any(RandomGenerator rng) {
        return List.of(
                        CONST_BORROWED,
                        CONST_BORROWED,
                        CONST_SHARED,
                        MUT_BORROWED,
                        MUT_SHARED,
                        MUT_UNIQUE)
                .get(rng.nextInt(6));
    }

    /**
     * {@code type} with every capability that qualifies deeply immutable data reset to the default
     * of its position. Such a capability means nothing ({@code BIP053} §4.9), so {@code type} and
     * its canonical form relate both ways.
     */
    Type canonical(Type type) {
        return Type.mapTypes(type, t -> canonicalNode(t));
    }

    private Type canonicalNode(Type type) {
        return switch (type) {
            case Type.Array a ->
                    new Type.Array(
                            canonical(a.element()), canonical(a.element(), a.elementCapability()));
            case Type.Slice s ->
                    new Type.Slice(
                            canonical(s.element()), canonical(s.element(), s.elementCapability()));
            case TupleType t ->
                    new TupleType(
                            t.elements().stream()
                                    .map(e ->
                                            new TupleElem(
                                                    canonical(e.type()),
                                                    canonical(e.type(), e.capability()),
                                                    e.spread()))
                                    .toList());
            case InstanceType i when !i.typeArguments().isEmpty() ->
                    new InstanceType(
                            i.descriptor(),
                            i.typeArguments().stream().map(this::canonical).toList(),
                            canonical(i.typeArguments(), i.typeArgCapabilities()));
            case JavaInstanceType j when !j.typeArguments().isEmpty() ->
                    new JavaInstanceType(
                            j.type(),
                            j.typeArguments().stream().map(this::canonical).toList(),
                            canonical(j.typeArguments(), j.typeArgCapabilities()));
            case FunctionType f ->
                    new FunctionType(
                            f.typeParameters(),
                            f.parameters().stream()
                                    .map(p ->
                                            p.withType(canonical(p.type()))
                                                    .withCapability(
                                                            kinds.isDeeplyImmutable(p.type())
                                                                    ? CONST_BORROWED
                                                                    : p.capability()))
                                    .toList(),
                            canonical(f.result()),
                            kinds.isDeeplyImmutable(f.result())
                                    ? CONST_BORROWED
                                    : f.returnCapability(),
                            f.effects(),
                            f.forwardedEffectParams(),
                            f.capturedCallings());
            case Type.Union u -> Type.union(u.members().stream().map(this::canonical).toList());
            default -> null;
        };
    }

    private Capability canonical(Type argument, Capability capability) {
        return kinds.isDeeplyImmutable(argument) ? CONST_SHARED : capability;
    }

    private List<Capability> canonical(List<Type> arguments, List<Capability> capabilities) {
        List<Capability> out = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            out.add(canonical(arguments.get(i), capabilities.get(i)));
        }
        return out;
    }

    /** The number of nodes of {@code type}, to report the smallest counterexample. */
    static int size(Type type) {
        int[] nodes = {0};
        boolean stopped =
                Type.anyMatch(
                        type,
                        t -> {
                            nodes[0]++;
                            return false;
                        });
        return stopped ? 0 : nodes[0];
    }

    /** Relations by name, in the order a report lists them. */
    static Map<String, java.util.function.BiPredicate<Type, Type>> relations(TypeAlgebra algebra) {
        Map<String, java.util.function.BiPredicate<Type, Type>> out = new LinkedHashMap<>();
        out.put("runtimeSubtype", algebra::runtimeSubtype);
        out.put("subtype", algebra::subtype);
        out.put("assignable", algebra::assignable);
        out.put("borrowAssignable", algebra::borrowAssignable);
        return out;
    }
}
