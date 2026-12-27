package org.babblelang.analysis.types;

import static org.babblelang.analysis.model.Capability.CONST_BORROWED;
import static org.babblelang.analysis.model.Capability.CONST_SHARED;
import static org.babblelang.analysis.model.Capability.MUT_BORROWED;
import static org.babblelang.analysis.model.Capability.MUT_SHARED;
import static org.babblelang.analysis.model.Capability.MUT_UNIQUE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.function.BiPredicate;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.IntersectionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.Range;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Tier-3 laws of {@link TypeAlgebra} ({@code BIP032-I1}, §6.3): the relations are preorders that
 * nest, joins are upper bounds, narrowing partitions a type, and variance follows the members of a
 * declaration.
 *
 * <p>The laws are checked over a closed pool of types rather than random triples, which almost
 * never relate: each relation is computed once as a matrix, so transitivity covers every chain of
 * the pool. The {@linkplain #relationsAgreeWithTheValuesOfATypes value oracle} checks the algebra
 * against an independent definition of which values a type has. Pools are deterministic: a failure
 * names the smallest counterexample and reproduces as is.
 *
 * <p>The tests share one {@link TypeWorld}, whose {@link ModalKindTable} belongs to one thread.
 */
@Execution(ExecutionMode.SAME_THREAD)
class TypeAlgebraPropertyTestCase {
    private static final TypeWorld WORLD = new TypeWorld();
    private static final List<TypeAlgebra> ALGEBRAS = List.of(WORLD.algebra, WORLD.effectBlind);

    private static final List<Type> RAW = WORLD.pool(new SplittableRandom(32), 60);

    /** {@link #RAW} without capabilities that qualify immutable data, which mean nothing. */
    private static final List<Type> POOL =
            List.copyOf(new LinkedHashSet<>(RAW.stream().map(WORLD::canonical).toList()));

    // ---------------------------------------------------------------- reporting

    /** Collects the counterexamples of one law and fails with the smallest ones. */
    private static final class Law {
        private final String name;
        private final List<List<Type>> violations = new ArrayList<>();

        Law(String name) {
            this.name = name;
        }

        void check(boolean holds, Type... types) {
            if (!holds) {
                violations.add(List.of(types));
            }
        }

        void verify() {
            if (violations.isEmpty()) {
                return;
            }
            violations.sort(
                    Comparator.comparingInt(v -> v.stream().mapToInt(TypeWorld::size).sum()));
            StringBuilder report =
                    new StringBuilder(name)
                            .append(": ")
                            .append(violations.size())
                            .append(" counterexamples, smallest first");
            for (List<Type> violation : violations.subList(0, Math.min(8, violations.size()))) {
                report.append("\n  ").append(violation);
            }
            fail(report.toString());
        }
    }

    // ---------------------------------------------------------------- preorders

    @Test
    void relationsAreReflexive() {
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (var relation : TypeWorld.relations(algebra).entrySet()) {
                Law law = new Law(relation.getKey() + " is reflexive");
                for (Type t : RAW) {
                    law.check(relation.getValue().test(t, t), t);
                }
                law.verify();
            }
        }
    }

    @Test
    void capabilitiesOfImmutableDataMeanNothing() {
        for (TypeAlgebra algebra : ALGEBRAS) {
            Law law = new Law("a type and its canonical form are equivalent");
            for (Type t : RAW) {
                Type c = WORLD.canonical(t);
                law.check(algebra.subtype(t, c) && algebra.subtype(c, t), t, c);
            }
            law.verify();
        }
    }

    /**
     * {@code runtimeSubtype} and {@code borrowAssignable} are transitive. {@code subtype} and
     * {@code assignable} are too, but for one harmless gap: an immutable covariant container
     * ({@code tuple}, {@code range}) widens its element and then becomes an {@code Iterable} of the
     * wider element, a step the relation does not take at once because {@code Iterable} itself is
     * invariant. The gap rejects a sound program and never accepts an unsound one.
     */
    @Test
    void relationsAreTransitive() {
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (var relation : TypeWorld.relations(algebra).entrySet()) {
                boolean owned =
                        relation.getKey().equals("subtype")
                                || relation.getKey().equals("assignable");
                transitive(
                        relation.getKey(),
                        relation.getValue(),
                        POOL,
                        (from, to) ->
                                (relation.getKey().equals("runtimeSubtype") && !isTestable(to))
                                        || (owned
                                                && Type.anyMatch(from, t -> isImmutableIterable(t))
                                                && Type.anyMatch(to, t -> isIterable(t))));
            }
        }
    }

    /** Whether {@code is} and {@code as} accept {@code type}: markers are erased. */
    private static boolean isTestable(Type type) {
        return !Type.containsParallelMarker(type);
    }

    private static boolean isImmutableIterable(Type type) {
        return type instanceof TupleType
                || (type instanceof JavaInstanceType java && java.type() == Range.class);
    }

    private static boolean isIterable(Type type) {
        return type instanceof JavaInstanceType java && java.type() == Iterable.class;
    }

    private static void transitive(
            String name,
            BiPredicate<Type, Type> relation,
            List<Type> pool,
            BiPredicate<Type, Type> knownGap) {
        int n = pool.size();
        BitSet[] above = new BitSet[n];
        for (int i = 0; i < n; i++) {
            above[i] = new BitSet(n);
            for (int j = 0; j < n; j++) {
                above[i].set(j, relation.test(pool.get(i), pool.get(j)));
            }
        }
        Law law = new Law(name + " is transitive");
        for (int i = 0; i < n; i++) {
            for (int j = above[i].nextSetBit(0); j >= 0; j = above[i].nextSetBit(j + 1)) {
                BitSet missing = (BitSet) above[j].clone();
                missing.andNot(above[i]);
                for (int k = missing.nextSetBit(0); k >= 0; k = missing.nextSetBit(k + 1)) {
                    law.check(
                            knownGap.test(pool.get(i), pool.get(k)),
                            pool.get(i),
                            pool.get(j),
                            pool.get(k));
                }
            }
        }
        law.verify();
    }

    @Test
    void relationsNest() {
        Law owned = new Law("subtype implies assignable and canCast");
        Law erased = new Law("runtimeSubtype implies overlapsErased");
        Law borrowed = new Law("assignable implies borrowAssignable");
        Law effects = new Law("checking effects only rejects more");
        for (Type a : POOL) {
            for (Type b : POOL) {
                for (TypeAlgebra algebra : ALGEBRAS) {
                    if (algebra.subtype(a, b)) {
                        owned.check(
                                algebra.assignable(a, b)
                                        && (!isTestable(b) || algebra.canCast(a, b)),
                                a,
                                b);
                    }
                    if (algebra.runtimeSubtype(a, b)) {
                        erased.check(algebra.overlapsErased(a, b), a, b);
                    }
                    if (algebra.assignable(a, b)) {
                        borrowed.check(algebra.borrowAssignable(a, b), a, b);
                    }
                }
                if (WORLD.algebra.assignable(a, b)) {
                    effects.check(WORLD.effectBlind.assignable(a, b), a, b);
                }
            }
        }
        owned.verify();
        erased.verify();
        borrowed.verify();
        effects.verify();
    }

    @Test
    void nothingIsBottomAndNullableAnyIsTop() {
        Law law = new Law("nothing <= T <= any?, and T <= any unless T may be null");
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (Type t : POOL) {
                law.check(
                        algebra.subtype(Type.NOTHING, t)
                                && algebra.subtype(t, Type.NULLABLE_ANY)
                                && algebra.subtype(t, Type.ANY) == !Type.admitsNull(t),
                        t);
            }
        }
        law.verify();
    }

    // ---------------------------------------------------------------- joins

    /**
     * A join is an upper bound: of {@code assignable}, except when it merges two containers that
     * differ only by the capability of their elements ({@code list of Blob} and {@code list of mut
     * Blob}). Their join, {@code list of borrowed Blob}, is a read-only view: only a borrow of
     * either is one ({@code BIP053} §4.3.3). The effect checker makes the join a {@code borrowed}
     * view.
     */
    @Test
    void joinIsACommutativeUpperBound() {
        Law upper = new Law("join is an upper bound");
        Law commutes = new Law("join commutes");
        Law absorbs = new Law("the join of a type and its supertype is the supertype");
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (Type a : POOL) {
                for (Type b : POOL) {
                    Type join = algebra.join(a, b);
                    if (mergesConsumers(join)) {
                        continue;
                    }
                    BiPredicate<Type, Type> below =
                            Type.anyMatch(join, TypeAlgebraPropertyTestCase::isBorrowedView)
                                    ? algebra::borrowAssignable
                                    : algebra::assignable;
                    upper.check(below.test(a, join) && below.test(b, join), a, b, join);
                    Type flipped = algebra.join(b, a);
                    commutes.check(
                            algebra.borrowAssignable(join, flipped)
                                    && algebra.borrowAssignable(flipped, join),
                            a,
                            b,
                            join,
                            flipped);
                    // int(0..10) and long(0..100) widen to long, without bounds: sound, not least
                    if (algebra.assignable(a, b)
                            && PureOperatorRules.numericWideningJoin(a, b) == null) {
                        absorbs.check(algebra.borrowAssignable(join, b), a, b, join);
                    }
                }
            }
        }
        upper.verify();
        commutes.verify();
        absorbs.verify();
    }

    /** A container whose elements a join weakened to {@code borrowed}: no pool type has one. */
    private static boolean isBorrowedView(Type type) {
        return switch (type) {
            case Type.Array a -> a.elementCapability() == CONST_BORROWED;
            case Type.Slice s -> s.elementCapability() == CONST_BORROWED;
            case TupleType t ->
                    t.elements().stream().anyMatch(e -> e.capability() == CONST_BORROWED);
            case InstanceType i -> i.typeArgCapabilities().contains(CONST_BORROWED);
            case JavaInstanceType j -> j.typeArgCapabilities().contains(CONST_BORROWED);
            default -> false;
        };
    }

    /** A borrowed view of a type that consumes its argument, which nothing converts to. */
    private static boolean mergesConsumers(Type join) {
        return Type.anyMatch(
                join,
                t ->
                        t instanceof InstanceType i
                                && isBorrowedView(i)
                                && (i.descriptor() == WORLD.handler.node
                                        || i.descriptor() == WORLD.sink.node));
    }

    /**
     * What a reassigned {@code var} may hold is an upper bound of both values. The capabilities of
     * function parameters are checked separately, on the final type, so this holds before effects.
     */
    @Test
    void reassignmentJoinIsAnUpperBound() {
        Law law = new Law("reassignmentJoin is an upper bound");
        for (Type a : POOL) {
            for (Type b : POOL) {
                Type join = WORLD.effectBlind.reassignmentJoin(a, b);
                if (join != null) {
                    law.check(
                            WORLD.effectBlind.assignable(a, join)
                                    && WORLD.effectBlind.assignable(b, join),
                            a,
                            b,
                            join);
                }
            }
        }
        law.verify();
    }

    /** Every pair of functions that differ in capabilities, effects or {@code rest}. */
    @Test
    void functionJoinWeakensNoRequirement() {
        List<FunctionType> functions = new ArrayList<>();
        for (Capability parameter : Capability.values()) {
            for (Capability result : Capability.values()) {
                for (EffectSet effects :
                        List.of(EffectSet.EMPTY, TypeWorld.PURE, TypeWorld.PURE_NOTHROW)) {
                    for (boolean rest : List.of(false, true)) {
                        functions.add(
                                new FunctionType(
                                        List.of(),
                                        List.of(
                                                new CallableParam(
                                                        "x",
                                                        WORLD.blob.of(),
                                                        false,
                                                        false,
                                                        rest,
                                                        parameter)),
                                        WORLD.blob.of(),
                                        result,
                                        effects,
                                        Set.of(),
                                        Set.of()));
                    }
                }
            }
        }
        Law upper = new Law("both functions are values of their join");
        Law requirements = new Law("a joined function requires what both do");
        for (FunctionType a : functions) {
            for (FunctionType b : functions) {
                Type join = WORLD.algebra.join(a, b);
                upper.check(
                        WORLD.algebra.assignable(a, join) && WORLD.algebra.assignable(b, join),
                        a,
                        b,
                        join);
                if (join instanceof FunctionType merged) {
                    CallableParam p = merged.parameters().get(0);
                    requirements.check(
                            p.rest() == (a.restIndex() == 0 && b.restIndex() == 0)
                                    && transfers(p, a)
                                    && transfers(p, b),
                            a,
                            b,
                            join);
                }
            }
        }
        upper.verify();
        requirements.verify();
    }

    /** The parameters of a function called by position: required, then optional, then rest. */
    private record Arity(int required, int optional, boolean rest) {
        boolean accepts(int arguments) {
            return arguments >= required && (rest || arguments <= required + optional);
        }

        FunctionType function() {
            List<CallableParam> parameters = new ArrayList<>();
            for (int i = 0; i < required + optional; i++) {
                parameters.add(new CallableParam("p" + i, Type.INT, i >= required));
            }
            if (rest) {
                parameters.add(
                        new CallableParam("rest", Type.INT, false, false, true, CONST_BORROWED));
            }
            return new FunctionType(parameters, Type.INT, TypeWorld.PURE);
        }
    }

    /** A function stands for another only if it accepts every call the other does. */
    @Test
    void functionsAcceptTheCallsOfTheirSupertypes() {
        List<Arity> arities = new ArrayList<>();
        for (int required = 0; required <= 3; required++) {
            for (int optional = 0; optional <= 2; optional++) {
                arities.add(new Arity(required, optional, false));
                arities.add(new Arity(required, optional, true));
            }
        }
        Law law = new Law("a function accepts the argument counts of its supertypes");
        int related = 0;
        for (Arity from : arities) {
            for (Arity to : arities) {
                if (from.equals(to) || !WORLD.algebra.assignable(from.function(), to.function())) {
                    continue;
                }
                related++;
                for (int n = 0; n <= 7; n++) {
                    law.check(!to.accepts(n) || from.accepts(n), from.function(), to.function());
                }
            }
        }
        law.verify();
        assertTrue(related > arities.size(), related + " related arities");
    }

    /** A joined {@code fn (xs: Args...)} still takes a pack, not one argument of type Args. */
    @Test
    void functionJoinKeepsAPackParameter() {
        TypeVar pack = new TypeVar(new SymbolId("outer"), "Args", 0, null, true);
        List<FunctionType> functions = new ArrayList<>();
        for (EffectSet effects : List.of(EffectSet.EMPTY, TypeWorld.PURE, TypeWorld.NOTHROW)) {
            functions.add(
                    new FunctionType(
                            List.of(
                                    new CallableParam(
                                            "xs", pack, false, false, false, true, CONST_SHARED)),
                            Type.INT,
                            effects));
        }
        Law law = new Law("a join of pack functions is one, and an upper bound");
        for (FunctionType a : functions) {
            for (FunctionType b : functions) {
                Type join = WORLD.algebra.join(a, b);
                law.check(
                        join instanceof FunctionType merged
                                && merged.packRestIndex() == 0
                                && WORLD.algebra.assignable(a, join)
                                && WORLD.algebra.assignable(b, join),
                        a,
                        b,
                        join);
            }
        }
        law.verify();
    }

    private static boolean transfers(CallableParam joined, FunctionType original) {
        return Capability.implicitTransfer(
                        joined.capability(), original.parameters().get(0).capability())
                != null;
    }

    // ---------------------------------------------------------------- narrowing and overlap

    @Test
    void narrowingStaysWithinBothTypesAndOverlapIsSymmetric() {
        Law symmetric = new Law("overlapsErased is symmetric");
        Law within = new Law("what remains after a failed test is within the tested type");
        Law whole = new Law("testing a supertype keeps the type and leaves nothing");
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (Type a : POOL) {
                for (Type b : POOL) {
                    symmetric.check(
                            algebra.overlapsErased(a, b) == algebra.overlapsErased(b, a), a, b);
                    Type narrowed = algebra.narrowTarget(a, b);
                    Type rest = algebra.subtractType(a, b);
                    within.check(algebra.borrowAssignable(rest, a), a, b, rest);
                    if (isTestable(b) && algebra.runtimeSubtype(a, b)) {
                        whole.check(
                                rest == Type.NOTHING
                                        && algebra.subtype(a, narrowed)
                                        && algebra.subtype(narrowed, a),
                                a,
                                b,
                                narrowed,
                                rest);
                    }
                }
            }
        }
        symmetric.verify();
        within.verify();
        whole.verify();
    }

    // ---------------------------------------------------------------- the value oracle

    /** A run-time value: {@code null}, a scalar, an object or a tuple. */
    private sealed interface Value {
        record Null() implements Value {}

        record Scalar(Type.Simple type, long number) implements Value {}

        record Obj(TypeWorld.Decl decl) implements Value {}

        record Tuple(List<Value> elements) implements Value {}
    }

    /** Whether {@code value} has {@code type}: the meaning of {@code is}, without the algebra. */
    private static boolean has(Value value, Type type) {
        return switch (type) {
            case Type.Union u -> u.members().stream().anyMatch(m -> has(value, m));
            case IntersectionType i -> i.members().stream().allMatch(m -> has(value, m));
            case TupleType t -> {
                if (!(value instanceof Value.Tuple(List<Value> elements))
                        || elements.size() != t.size()) {
                    yield false;
                }
                for (int i = 0; i < t.size(); i++) {
                    if (!has(elements.get(i), t.elements().get(i).type())) {
                        yield false;
                    }
                }
                yield true;
            }
            case BoundedScalarType b ->
                    value instanceof Value.Scalar(Type.Simple base, long number)
                            && base == b.base()
                            && b.bounds().contains(number);
            case InstanceType i ->
                    value instanceof Value.Obj(TypeWorld.Decl decl)
                            && decl.node.isSubtypeOf(i.descriptor());
            case Type.Simple s -> {
                if (s == Type.NOTHING) {
                    yield false;
                }
                if (Type.isParallelMarker(s)) {
                    yield !(value instanceof Value.Obj(TypeWorld.Decl decl))
                            || (s == Type.SEND
                                    ? WORLD.algebra.assignable(decl.of(), Type.SEND)
                                    : WORLD.algebra.assignable(decl.of(), Type.SYNC));
                }
                if (s == Type.NULL || value instanceof Value.Null) {
                    yield s == Type.NULL && value instanceof Value.Null;
                }
                yield s == Type.ANY || (value instanceof Value.Scalar scalar && scalar.type() == s);
            }
            default -> throw new IllegalArgumentException("Not in the oracle's pool: " + type);
        };
    }

    private static List<Value> values() {
        List<Value> atoms =
                List.of(
                        new Value.Null(),
                        new Value.Scalar(Type.INT, 5),
                        new Value.Scalar(Type.INT, -5),
                        new Value.Scalar(Type.INT, 0),
                        new Value.Scalar(Type.LONG, 5),
                        new Value.Scalar(Type.CHAR, 'k'),
                        new Value.Scalar(Type.BOOL, 1),
                        new Value.Scalar(Type.STRING, 0),
                        new Value.Obj(WORLD.square),
                        new Value.Obj(WORLD.blob),
                        new Value.Obj(WORLD.color),
                        new Value.Obj(WORLD.ok),
                        new Value.Obj(WORLD.failed));
        List<Value> values = new ArrayList<>(atoms);
        for (Value first : atoms) {
            for (Value second : atoms) {
                values.add(new Value.Tuple(List.of(first, second)));
            }
        }
        return values;
    }

    /** Types whose values {@link #has} decides: no erased arguments, functions or arrays. */
    private static List<Type> decidableTypes() {
        List<Type> atoms =
                List.of(
                        Type.NULL,
                        Type.ANY,
                        Type.SEND,
                        Type.SYNC,
                        Type.INT,
                        Type.LONG,
                        Type.CHAR,
                        Type.BOOL,
                        Type.STRING,
                        TypeWorld.SMALL,
                        TypeWorld.POSITIVE,
                        TypeWorld.NON_ZERO,
                        TypeWorld.LETTER,
                        WORLD.shape.of(),
                        WORLD.named.of(),
                        WORLD.polygon.of(),
                        WORLD.square.of(),
                        WORLD.blob.of(),
                        WORLD.color.of(),
                        WORLD.result.of(),
                        WORLD.ok.of(),
                        WORLD.failed.of(),
                        Type.intersection(WORLD.shape.of(), WORLD.named.of()));
        SplittableRandom rng = new SplittableRandom(59);
        Set<Type> types = new LinkedHashSet<>(atoms);
        atoms.forEach(t -> types.add(Type.nullable(t)));
        while (types.size() < 80) {
            types.add(Type.union(pick(rng, atoms), pick(rng, atoms)));
        }
        List<Type> elements = List.copyOf(types);
        while (types.size() < 200) {
            types.add(TypeWorld.tuple(pick(rng, elements), pick(rng, elements)));
        }
        List<Type> all = List.copyOf(types);
        while (types.size() < 320) {
            types.add(Type.union(pick(rng, all), pick(rng, all)));
        }
        return List.copyOf(types);
    }

    private static Type pick(SplittableRandom rng, List<Type> types) {
        return types.get(rng.nextInt(types.size()));
    }

    /**
     * No value escapes its static type: a relation that holds is an inclusion of values, a test
     * that a value passes (or fails) keeps a type the value has, and types that share a value
     * overlap and cast to each other.
     */
    @Test
    void relationsAgreeWithTheValuesOfATypes() {
        List<Value> values = values();
        List<Type> types = decidableTypes();
        Map<Type, BitSet> members = new HashMap<>();
        Law subtype = new Law("a subtype's values are values of the supertype");
        Law overlap = new Law("types that share a value overlap, and cast to each other");
        Law narrow = new Law("a value that passes a test has the narrowed type");
        Law learn = new Law("the values of the narrowed type pass the test");
        Law subtract = new Law("a value that fails a test has the remaining type");
        Law join = new Law("a value has every join of its type");
        TypeAlgebra algebra = WORLD.algebra;
        for (Type a : types) {
            BitSet inA = members.computeIfAbsent(a, t -> membersOf(t, values));
            for (Type b : types) {
                BitSet inB = members.computeIfAbsent(b, t -> membersOf(t, values));
                BitSet both = (BitSet) inA.clone();
                both.and(inB);
                BitSet onlyA = (BitSet) inA.clone();
                onlyA.andNot(inB);
                if (algebra.subtype(a, b) || algebra.runtimeSubtype(a, b)) {
                    subtype.check(onlyA.isEmpty(), a, b);
                }
                if (!both.isEmpty()) {
                    overlap.check(
                            algebra.overlapsErased(a, b)
                                    && (!isTestable(b) || algebra.canCast(a, b)),
                            a,
                            b);
                }
                if (isTestable(b)) {
                    Type rest = algebra.subtractType(a, b);
                    subtract.check(within(onlyA, rest, values), a, b, rest);
                }
                if (isTestable(b) && !both.isEmpty()) {
                    Type narrowed = algebra.narrowTarget(a, b);
                    narrow.check(within(both, narrowed, values), a, b, narrowed);
                    BitSet outside = membersOf(narrowed, values);
                    outside.andNot(inB);
                    learn.check(outside.isEmpty(), a, b, narrowed);
                }
                if (PureOperatorRules.numericWideningJoin(a, b) == null) {
                    Type joined = algebra.join(a, b);
                    join.check(within(inA, joined, values), a, b, joined);
                }
            }
        }
        subtype.verify();
        overlap.verify();
        narrow.verify();
        learn.verify();
        subtract.verify();
        join.verify();
    }

    private static BitSet membersOf(Type type, List<Value> values) {
        BitSet members = new BitSet(values.size());
        for (int i = 0; i < values.size(); i++) {
            members.set(i, has(values.get(i), type));
        }
        return members;
    }

    private static boolean within(BitSet subset, Type type, List<Value> values) {
        return subset.stream().allMatch(i -> has(values.get(i), type));
    }

    /** What may be null stays so when joined with {@code any}, and stops being so once tested. */
    @Test
    void nullabilityIsNotLost() {
        TypeVar free = new TypeVar(new SymbolId("f"), "T", 0);
        TypeVar bounded = new TypeVar(new SymbolId("f"), "U", 1, Type.ANY);
        TypeVar sendable = new TypeVar(new SymbolId("f"), "V", 2, Type.SEND);
        for (Type nullable : List.of(Type.NULL, Type.SEND, Type.SYNC, free, sendable)) {
            assertTrue(Type.admitsNull(nullable), nullable.toString());
            assertEquals(Type.NULLABLE_ANY, Type.union(nullable, Type.ANY));
            assertEquals(Type.NULLABLE_ANY, WORLD.algebra.join(Type.ANY, nullable));
            assertFalse(WORLD.algebra.assignable(nullable, Type.ANY), nullable.toString());
            assertTrue(WORLD.algebra.assignable(nullable, Type.NULLABLE_ANY), nullable.toString());
            assertTrue(WORLD.algebra.overlapsErased(Type.NULL, nullable), nullable.toString());
        }
        assertFalse(Type.admitsNull(bounded));
        assertEquals(Type.ANY, Type.union(bounded, Type.ANY));
        for (Type marker : List.of(Type.SEND, Type.SYNC)) {
            Type nonNull = Type.knownNonNull(marker);
            assertEquals(Type.intersection(marker, Type.ANY), nonNull);
            assertTrue(WORLD.algebra.assignable(nonNull, Type.ANY));
            assertTrue(WORLD.algebra.assignable(nonNull, marker));
            assertFalse(WORLD.algebra.assignable(Type.NULL, nonNull));
            assertEquals(nonNull, Type.knownNonNull(Type.nullable(marker)));
        }
    }

    // ---------------------------------------------------------------- variance

    /**
     * {@code C of Sub} stands for {@code C of Super} only where the members of {@code C} allow it:
     * always for a record that produces {@code T}, through a borrow for a class with a {@code var}
     * of type {@code T}, and never for a type that consumes {@code T}.
     */
    @Test
    void varianceFollowsTheMembersOfADeclaration() {
        List<Type> arguments =
                List.of(
                        Type.INT,
                        TypeWorld.SMALL,
                        Type.nullable(Type.INT),
                        Type.ANY,
                        Type.NULLABLE_ANY,
                        WORLD.shape.of(),
                        WORLD.square.of(),
                        WORLD.blob.of());
        int strict = 0;
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (Type sub : arguments) {
                for (Type sup : arguments) {
                    if (!algebra.subtype(sub, sup) || algebra.subtype(sup, sub)) {
                        continue;
                    }
                    strict++;
                    String pair = sub + " < " + sup;
                    assertTrue(algebra.assignable(WORLD.pair.of(sub), WORLD.pair.of(sup)), pair);
                    for (TypeWorld.Decl owned : List.of(WORLD.cell, WORLD.source, WORLD.tap)) {
                        assertFalse(algebra.assignable(owned.of(sub), owned.of(sup)), pair);
                        assertTrue(algebra.borrowAssignable(owned.of(sub), owned.of(sup)), pair);
                    }
                    for (TypeWorld.Decl consumer : List.of(WORLD.handler, WORLD.sink)) {
                        assertFalse(algebra.assignable(consumer.of(sub), consumer.of(sup)), pair);
                        assertFalse(
                                algebra.borrowAssignable(consumer.of(sub), consumer.of(sup)), pair);
                    }
                    assertTrue(
                            algebra.assignable(
                                    TypeWorld.fn(Type.INT, sup), TypeWorld.fn(Type.INT, sub)),
                            pair);
                    assertFalse(
                            algebra.assignable(
                                    TypeWorld.fn(Type.INT, sub), TypeWorld.fn(Type.INT, sup)),
                            pair);
                }
            }
        }
        assertTrue(strict >= 20, "too few strict subtypes to be telling: " + strict);
    }

    /** No relation adds {@code mut} to elements that are neither immutable nor already mutable. */
    @Test
    void noRelationMakesConstElementsMutable() {
        Law law = new Law("const elements never become mut");
        for (TypeAlgebra algebra : ALGEBRAS) {
            List<Type> shared = WORLD.applied(WORLD.blob.of());
            for (Type from : shared) {
                for (Type to : shared) {
                    if (storesBlob(from, CONST_SHARED) && storesBlob(to, MUT_SHARED)) {
                        law.check(
                                !algebra.assignable(from, to)
                                        && !algebra.borrowAssignable(from, to),
                                from,
                                to);
                    }
                }
            }
        }
        law.verify();
    }

    private static boolean storesBlob(Type type, Capability capability) {
        return switch (type) {
            case Type.Array a -> a.elementCapability() == capability;
            case Type.Slice s -> s.elementCapability() == capability;
            case InstanceType i -> i.typeArgCapabilities().contains(capability);
            case JavaInstanceType j ->
                    j.typeArguments().getLast().equals(WORLD.blob.of())
                            && j.typeArgCapabilities().getLast() == capability;
            default -> false;
        };
    }

    // ---------------------------------------------------------------- unions and intersections

    @Test
    void intersectionDistributesOverUnion() {
        List<Type> interfaces =
                List.of(
                        WORLD.shape.of(),
                        WORLD.named.of(),
                        WORLD.polygon.of(),
                        WORLD.result.of(),
                        WORLD.source.of(Type.INT),
                        new JavaInstanceType(CharSequence.class),
                        new JavaInstanceType(Runnable.class));
        Law law = new Law("(A | B) & C and (A & C) | (B & C) are equivalent");
        for (TypeAlgebra algebra : ALGEBRAS) {
            for (Type a : interfaces) {
                for (Type b : interfaces) {
                    for (Type c : interfaces) {
                        Type factored = Type.intersection(Type.union(a, b), c);
                        Type distributed =
                                Type.union(Type.intersection(a, c), Type.intersection(b, c));
                        law.check(
                                algebra.subtype(factored, distributed)
                                        && algebra.subtype(distributed, factored),
                                factored,
                                distributed);
                    }
                }
            }
        }
        law.verify();
    }

    // ---------------------------------------------------------------- Send and Sync

    /**
     * {@code Send} and {@code Sync} are upward closed (a subtype of a type that crosses threads
     * crosses them), and a union crosses exactly when its members do.
     */
    @Test
    void parallelMarkersAreClosedUnderSubtypingAndUnion() {
        Law closed = new Law("a subtype of a Send or Sync type is one");
        Law nested = new Law("a record of a union crosses when the records of its members do");
        Law unions = new Law("a union is Send or Sync when both members are");
        for (Type marker : List.of(Type.SEND, Type.SYNC)) {
            for (Type a : POOL) {
                boolean crosses = WORLD.algebra.assignable(a, marker);
                for (Type b : POOL) {
                    if (WORLD.algebra.subtype(a, b) && WORLD.algebra.assignable(b, marker)) {
                        closed.check(crosses, a, b, marker);
                    }
                    Type union = Type.union(a, b);
                    if (!(union instanceof Type.Union u) || u.members().size() < 2) {
                        continue;
                    }
                    unions.check(
                            WORLD.algebra.assignable(union, marker)
                                    == (crosses && WORLD.algebra.assignable(b, marker)),
                            a,
                            b,
                            marker);
                    nested.check(
                            WORLD.algebra.assignable(WORLD.pair.of(union), marker)
                                    == (WORLD.algebra.assignable(WORLD.pair.of(a), marker)
                                            && WORLD.algebra.assignable(WORLD.pair.of(b), marker)),
                            a,
                            b,
                            marker);
                }
            }
        }
        closed.verify();
        unions.verify();
        nested.verify();
    }

    @Test
    void mutableStateIsNeitherSyncNorDeeplyImmutable() {
        assertFalse(WORLD.algebra.assignable(WORLD.blob.of(), Type.SYNC));
        assertTrue(WORLD.algebra.assignable(WORLD.square.of(), Type.SYNC));
        assertTrue(WORLD.algebra.assignable(WORLD.blob.of(), Type.SEND));
        assertFalse(WORLD.algebra.assignable(WORLD.result.of(), Type.SYNC));
        assertTrue(WORLD.algebra.assignable(WORLD.pair.of(WORLD.blob.of()), Type.SYNC));
        assertFalse(
                WORLD.algebra.assignable(WORLD.pair.of(MUT_SHARED, WORLD.blob.of()), Type.SYNC));
        assertEquals(
                List.of(true, false),
                List.of(
                        WORLD.kinds.isDeeplyImmutable(WORLD.pair.of(WORLD.blob.of())),
                        WORLD.kinds.isDeeplyImmutable(WORLD.pair.of(MUT_SHARED, WORLD.blob.of()))));
    }

    /** Guards the pool itself: a law over types that never relate would hold vacuously. */
    @Test
    void thePoolIsTelling() {
        int related = 0;
        for (Type a : POOL) {
            for (Type b : POOL) {
                if (!a.equals(b) && WORLD.algebra.assignable(a, b)) {
                    related++;
                }
            }
        }
        assertTrue(POOL.size() > 200, "pool of " + POOL.size());
        assertTrue(related > 2 * POOL.size(), related + " related pairs");
        for (Capability used : List.of(CONST_BORROWED, MUT_BORROWED, MUT_SHARED, MUT_UNIQUE)) {
            assertTrue(
                    POOL.stream()
                            .anyMatch(t ->
                                    t instanceof FunctionType f
                                            && f.parameters().stream()
                                                    .anyMatch(p -> p.capability() == used)),
                    used.display());
        }
    }
}
