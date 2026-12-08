package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.Tuple;
import org.junit.jupiter.api.Test;

/**
 * Direct Java-value law tests for {@link TuplePackAlgebra} ({@code BIP059-I1}, {@code BIP059-I2}).
 */
public class TuplePackAlgebraTestCase {

    private static final TypeDescriptor BOX_DESC =
            new TypeDescriptor("test#Box", ClassShape.Kind.CLASS, "Box", List.of(), false);
    private static final Type.Instance BOX = new Type.Instance(BOX_DESC);

    private static final TypeAlgebra ALGEBRA =
            new TypeAlgebra(
                    new TypeAlgebra.Env() {
                        @Override
                        public List<Type.TypeVar> typeParameters(TypeDescriptor node) {
                            return List.of();
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return Type.ERROR;
                        }

                        @Override
                        public Type.Function samFunctionType(Type.JavaInstance java) {
                            return null;
                        }

                        @Override
                        public boolean checkingEffects() {
                            return true;
                        }

                        @Override
                        public boolean callableSatisfies(Type from, Type.Function target) {
                            return false;
                        }

                        @Override
                        public boolean isDeeplyImmutable(Type type) {
                            return type == null
                                    || Type.isCoreScalar(type)
                                    || type == Type.NULL
                                    || (type instanceof Type.Tuple t
                                            && t.isConcrete()
                                            && t.elements().stream()
                                                    .allMatch(e -> isDeeplyImmutable(e.type())));
                        }
                    });

    private static Type.TypeVar packVar(String name, Type bound) {
        return new Type.TypeVar(new Type.SymbolId(name), name, 0, bound, true);
    }

    private static Type.Tuple tupleOf(Type... types) {
        List<Type.TupleElem> elems = new java.util.ArrayList<>(types.length);
        for (Type t : types) {
            elems.add(new Type.TupleElem(t));
        }
        return new Type.Tuple(elems);
    }

    @Test
    public void substituteTupleAndFunctionParamsCoverPackSplicingAndCapabilities() {
        Type.TypeVar args = packVar("Args", null);
        Type.TypeVar rest = packVar("Rest", null);
        Type.TypeVar tVar = new Type.TypeVar(new Type.SymbolId("T"), "T", 0);

        assertSame(
                Type.Tuple.EMPTY,
                TuplePackAlgebra.substituteTuple(
                        ALGEBRA, Type.Tuple.EMPTY, Map.of(args, Type.INT)));
        Type.Tuple plain = tupleOf(Type.INT, Type.STRING);
        assertSame(plain, TuplePackAlgebra.substituteTuple(ALGEBRA, plain, Map.of()));
        assertSame(
                plain,
                TuplePackAlgebra.substituteTuple(ALGEBRA, plain, Map.of(args, Type.Tuple.EMPTY)));

        // Splicing concrete tuple with mutable capability into spread pack element
        Type.Tuple packTup =
                new Type.Tuple(List.of(new Type.TupleElem(args, Capability.MUT_SHARED, true)));
        Type.Tuple boundTup =
                new Type.Tuple(
                        List.of(
                                new Type.TupleElem(Type.INT, Capability.CONST_SHARED, false),
                                new Type.TupleElem(BOX, Capability.CONST_SHARED, false)));
        Type.Tuple subbed =
                TuplePackAlgebra.substituteTuple(ALGEBRA, packTup, Map.of(args, boundTup));
        assertEquals(2, subbed.size());
        assertEquals(Capability.CONST_SHARED, subbed.elements().get(0).capability());
        assertEquals(Capability.MUT_SHARED, subbed.elements().get(1).capability());

        // Pack bound to another variadic TypeVar, to a single non-tuple type, and nested tuple
        // spread
        Type.Tuple subOther =
                TuplePackAlgebra.substituteTuple(ALGEBRA, packTup, Map.of(args, rest));
        assertTrue(subOther.elements().get(0).spread());
        assertEquals(rest, subOther.elements().get(0).type());

        Type.Tuple subSingle =
                TuplePackAlgebra.substituteTuple(ALGEBRA, packTup, Map.of(args, BOX));
        assertFalse(subSingle.elements().get(0).spread());
        assertEquals(Capability.MUT_SHARED, subSingle.elements().get(0).capability());

        Type.Tuple nestedSpread =
                new Type.Tuple(
                        List.of(
                                new Type.TupleElem(
                                        new Type.Tuple(
                                                List.of(
                                                        new Type.TupleElem(
                                                                tVar,
                                                                Capability.CONST_SHARED,
                                                                false))),
                                        Capability.CONST_SHARED,
                                        true)));
        Type.Tuple subNested =
                TuplePackAlgebra.substituteTuple(ALGEBRA, nestedSpread, Map.of(tVar, Type.INT));
        assertEquals(1, subNested.size());
        assertEquals(Type.INT, subNested.elements().get(0).type());

        // substituteFunctionParams: empty bindings, spread tuple element, variadic TypeVar,
        // non-tuple
        Type.Parameter pPack =
                new Type.Parameter("xs", args, false, false, false, true, Capability.CONST_SHARED);
        Type.Function fn = new Type.Function(List.of(pPack), Type.INT);
        assertSame(
                fn.parameters(), TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of()));

        Type.Tuple mixedPack =
                new Type.Tuple(
                        List.of(
                                new Type.TupleElem(Type.INT),
                                new Type.TupleElem(rest, Capability.CONST_SHARED, true)));
        List<Type.Parameter> expMixed =
                TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of(args, mixedPack));
        assertEquals(2, expMixed.size());
        assertFalse(expMixed.get(0).packRest());
        assertTrue(expMixed.get(1).packRest());
        assertEquals(rest, expMixed.get(1).type());

        List<Type.Parameter> expOtherVar =
                TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of(args, rest));
        assertEquals(rest, expOtherVar.get(0).type());

        List<Type.Parameter> expScalar =
                TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of(args, Type.INT));
        assertEquals(Type.INT, expScalar.get(0).type());
    }

    @Test
    public void projectToJavaComparableAndOverlapsErasedTuple() {
        Type.Tuple cmp = tupleOf(Type.INT, Type.STRING);
        Type.Tuple nonCmp = tupleOf(Type.INT, BOX);
        assertEquals(Type.ANY, TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Object.class));
        assertEquals(
                new Type.JavaInstance(Tuple.class),
                TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Tuple.class));
        assertNotNull(TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Iterable.class));
        assertNotNull(TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Comparable.class));
        assertNull(TuplePackAlgebra.projectToJava(ALGEBRA, nonCmp, Comparable.class));
        assertNull(TuplePackAlgebra.projectToJava(ALGEBRA, cmp, String.class));
        assertEquals(Capability.CONST_SHARED, TuplePackAlgebra.elementUnionCap(Type.Tuple.EMPTY));

        Type.TypeVar unbounded = packVar("U", null);
        Type.TypeVar boundedInt = packVar("N", Type.INT);
        Type.Tuple openTup =
                new Type.Tuple(
                        List.of(new Type.TupleElem(unbounded, Capability.CONST_SHARED, true)));
        assertTrue(TuplePackAlgebra.overlapsErasedTuple(ALGEBRA, openTup, cmp));
        assertTrue(TuplePackAlgebra.overlapsErasedTuple(ALGEBRA, cmp, openTup));
        assertFalse(TuplePackAlgebra.overlapsErasedTuple(ALGEBRA, cmp, tupleOf(Type.INT)));
        assertFalse(
                TuplePackAlgebra.overlapsErasedTuple(ALGEBRA, cmp, tupleOf(Type.INT, Type.INT)));
        assertTrue(
                TuplePackAlgebra.overlapsErasedTuple(ALGEBRA, cmp, tupleOf(Type.ANY, Type.STRING)));

        // satisfiesPackBound
        assertTrue(TuplePackAlgebra.satisfiesPackBound(ALGEBRA, boundedInt, null, Type.INT));
        assertTrue(TuplePackAlgebra.satisfiesPackBound(ALGEBRA, boundedInt, Type.ERROR, Type.INT));
        assertTrue(TuplePackAlgebra.satisfiesPackBound(ALGEBRA, boundedInt, Type.INT, null));
        assertTrue(TuplePackAlgebra.satisfiesPackBound(ALGEBRA, boundedInt, boundedInt, Type.ANY));
        assertFalse(TuplePackAlgebra.satisfiesPackBound(ALGEBRA, boundedInt, unbounded, Type.INT));
        assertFalse(TuplePackAlgebra.satisfiesPackBound(ALGEBRA, boundedInt, Type.INT, Type.INT));
        assertTrue(
                TuplePackAlgebra.satisfiesPackBound(
                        ALGEBRA,
                        boundedInt,
                        new Type.Tuple(
                                List.of(
                                        new Type.TupleElem(
                                                boundedInt, Capability.CONST_SHARED, true))),
                        Type.ANY));
        assertFalse(
                TuplePackAlgebra.satisfiesPackBound(
                        ALGEBRA,
                        boundedInt,
                        new Type.Tuple(
                                List.of(
                                        new Type.TupleElem(
                                                unbounded, Capability.CONST_SHARED, true))),
                        Type.INT));
    }

    private static boolean assign(Type from, Type to, Type.TypeVar... solving) {
        ConstraintStore store = solving.length == 0 ? null : ALGEBRA.store(Set.of(solving), true);
        return ALGEBRA.relate(from, to, TypeAlgebra.RelateMode.ASSIGNABLE, store);
    }

    @Test
    public void tupleRelatesAndFunctionPackRelatesMatrix() {
        Type.TypeVar aPack = packVar("A", null);
        Type.TypeVar bPack = packVar("B", null);
        Type.Tuple concrete2 = tupleOf(Type.INT, Type.STRING);
        Type.Tuple concrete3 = tupleOf(Type.INT, Type.STRING, Type.BOOL);
        Type.Tuple prefixSuffixTarget =
                new Type.Tuple(
                        List.of(
                                new Type.TupleElem(Type.INT),
                                new Type.TupleElem(aPack, Capability.CONST_SHARED, true),
                                new Type.TupleElem(Type.BOOL)));

        // Concrete -> single-spread tuple with prefix + suffix solving A
        assertTrue(assign(concrete3, prefixSuffixTarget, aPack));
        assertFalse(assign(tupleOf(Type.INT), prefixSuffixTarget, aPack));
        assertFalse(assign(tupleOf(Type.STRING, Type.BOOL), prefixSuffixTarget, aPack));
        assertFalse(assign(tupleOf(Type.INT, Type.STRING), prefixSuffixTarget, aPack));
        assertFalse(assign(concrete3, prefixSuffixTarget));

        // Single-spread tuple -> concrete tuple (reverse direction solving A)
        assertTrue(assign(prefixSuffixTarget, concrete3, aPack));
        assertFalse(assign(prefixSuffixTarget, tupleOf(Type.INT), aPack));
        assertFalse(assign(prefixSuffixTarget, tupleOf(Type.STRING, Type.BOOL), aPack));
        assertFalse(assign(prefixSuffixTarget, tupleOf(Type.INT, Type.STRING), aPack));
        assertFalse(assign(prefixSuffixTarget, concrete3));

        // Structural spread mismatch & size mismatch
        assertFalse(ALGEBRA.assignable(concrete2, concrete3));
        Type.Tuple twoSpreads =
                new Type.Tuple(
                        List.of(
                                new Type.TupleElem(aPack, Capability.CONST_SHARED, true),
                                new Type.TupleElem(bPack, Capability.CONST_SHARED, true)));
        assertFalse(ALGEBRA.assignable(twoSpreads, concrete2));
        assertFalse(
                ALGEBRA.assignable(
                        twoSpreads,
                        new Type.Tuple(
                                List.of(
                                        new Type.TupleElem(Type.INT),
                                        new Type.TupleElem(
                                                bPack, Capability.CONST_SHARED, true)))));

        // Function pack relations: fromPack == toPack, fromPack < toPack, fromPack > toPack
        Type.Parameter pInt = new Type.Parameter("x", Type.INT, false);
        Type.Parameter pStr = new Type.Parameter("s", Type.STRING, false);
        Type.Parameter pOpt = new Type.Parameter("o", Type.INT, true);
        Type.Parameter pKwReq =
                new Type.Parameter(
                        "k", Type.INT, false, true, false, false, Capability.CONST_BORROWED);
        Type.Parameter pKwOpt =
                new Type.Parameter(
                        "k", Type.INT, true, true, false, false, Capability.CONST_BORROWED);
        Type.Parameter pRestInt =
                new Type.Parameter(
                        "r", Type.INT, false, false, true, false, Capability.CONST_BORROWED);
        Type.Parameter pPackA =
                new Type.Parameter(
                        "a", aPack, false, false, false, true, Capability.CONST_BORROWED);
        Type.Parameter pPackB =
                new Type.Parameter(
                        "b", bPack, false, false, false, true, Capability.CONST_BORROWED);

        Type.Function fnPack0 = new Type.Function(List.of(pPackA), Type.INT);
        Type.Function fnPack1 = new Type.Function(List.of(pInt, pPackB), Type.INT);
        Type.Function fnPack1Same = new Type.Function(List.of(pInt, pPackA), Type.INT);

        // fromPack < toPack solving aPack
        assertTrue(assign(fnPack0, fnPack1, aPack));
        assertFalse(assign(fnPack0, fnPack1));
        // fromPack > toPack solving aPack
        assertTrue(assign(fnPack1, fnPack0, aPack));
        assertFalse(assign(fnPack1, fnPack0));
        // fromPack == toPack with prefix
        assertTrue(assign(fnPack1Same, fnPack1, bPack));
        assertFalse(
                assign(
                        new Type.Function(List.of(pInt, pPackA), Type.INT),
                        new Type.Function(List.of(pOpt, pPackB), Type.INT),
                        bPack));

        // fromPack >= 0, to concrete (solving aPack) and rejection cases
        Type.Function fnFixed2 = new Type.Function(List.of(pInt, pStr), Type.INT);
        assertTrue(assign(fnPack0, fnFixed2, aPack));
        assertFalse(assign(fnPack0, fnFixed2));
        assertFalse(assign(fnPack0, new Type.Function(List.of(pRestInt), Type.INT), aPack));
        assertFalse(assign(fnPack0, new Type.Function(List.of(pKwReq), Type.INT), aPack));
        assertFalse(assign(fnPack1, new Type.Function(List.of(), Type.INT), bPack));

        // toPack >= 0, from homogeneous rest (not solving) and from fixed with kw-only
        Type.TypeVar intPack = packVar("Ints", Type.INT);
        Type.Function fnToIntPack =
                new Type.Function(
                        List.of(
                                new Type.Parameter(
                                        "xs",
                                        intPack,
                                        false,
                                        false,
                                        false,
                                        true,
                                        Capability.CONST_BORROWED)),
                        Type.INT);
        assertTrue(
                ALGEBRA.assignable(
                        new Type.Function(List.of(pRestInt, pKwOpt), Type.INT), fnToIntPack));
        assertFalse(
                ALGEBRA.assignable(
                        new Type.Function(List.of(pRestInt, pKwReq), Type.INT), fnToIntPack));
        assertFalse(assign(new Type.Function(List.of(pRestInt), Type.INT), fnPack0, aPack));
        assertFalse(assign(new Type.Function(List.of(pInt, pKwReq), Type.INT), fnPack0, aPack));
        assertTrue(assign(new Type.Function(List.of(pInt, pKwOpt), Type.INT), fnPack0, aPack));
        assertFalse(assign(new Type.Function(List.of(), Type.INT), fnPack1, bPack));

        // Additional homogeneous-rest + toPack>0 + capability + comparability matrix
        Type.Function fnToIntPack1 =
                new Type.Function(
                        List.of(
                                pInt,
                                new Type.Parameter(
                                        "xs",
                                        intPack,
                                        false,
                                        false,
                                        false,
                                        true,
                                        Capability.CONST_BORROWED)),
                        Type.INT);
        assertTrue(
                ALGEBRA.assignable(new Type.Function(List.of(pRestInt), Type.INT), fnToIntPack1));
        assertTrue(
                ALGEBRA.assignable(
                        new Type.Function(List.of(pInt, pOpt, pRestInt), Type.INT), fnToIntPack1));
        assertFalse(
                ALGEBRA.assignable(
                        new Type.Function(List.of(pInt, pStr, pRestInt), Type.INT), fnToIntPack1));
        assertFalse(
                ALGEBRA.assignable(
                        new Type.Function(List.of(pStr, pRestInt), Type.INT), fnToIntPack1));
        assertFalse(
                ALGEBRA.assignable(
                        new Type.Function(
                                List.of(
                                        new Type.Parameter(
                                                "r",
                                                Type.STRING,
                                                false,
                                                false,
                                                true,
                                                false,
                                                Capability.CONST_BORROWED)),
                                Type.INT),
                        fnToIntPack));
        // Capability mismatch: CONST_BORROWED pack -> MUT_BORROWED restParam
        Type.TypeVar boxPack = packVar("Boxes", BOX);
        Type.Function fnToBoxPack =
                new Type.Function(
                        List.of(
                                new Type.Parameter(
                                        "bs",
                                        boxPack,
                                        false,
                                        false,
                                        false,
                                        true,
                                        Capability.CONST_BORROWED)),
                        Type.INT);
        Type.Parameter pMutRestBox =
                new Type.Parameter("bs", BOX, false, false, true, false, Capability.MUT_BORROWED);
        assertFalse(
                ALGEBRA.assignable(new Type.Function(List.of(pMutRestBox), Type.INT), fnToBoxPack));

        // isComparableTuple edge cases: null/ERROR/NOTHING, TypeVar bounds, Union members
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf(Type.ERROR)));
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf(Type.NOTHING)));
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf(Type.NULL)));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(new Type.TypeVar(new Type.SymbolId("U"), "U", 0))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA,
                        tupleOf(
                                new Type.TypeVar(
                                        new Type.SymbolId("E"), "E", 0, Type.ERROR, false))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA,
                        tupleOf(
                                new Type.TypeVar(
                                        new Type.SymbolId("N"),
                                        "N",
                                        0,
                                        Type.nullable(Type.INT),
                                        false))));
        assertTrue(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA,
                        tupleOf(
                                new Type.TypeVar(
                                        new Type.SymbolId("I"), "I", 0, Type.INT, false))));
        assertTrue(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(Type.union(List.of(Type.INT, Type.DOUBLE)))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(Type.union(List.of(Type.INT, Type.STRING)))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(Type.union(List.of(Type.INT, BOX)))));

        // Variadic TypeVar directly as sub of Type.Tuple and mutable tuple invariance
        assertTrue(
                ALGEBRA.assignable(
                        aPack,
                        new Type.Tuple(
                                List.of(
                                        new Type.TupleElem(
                                                aPack, Capability.CONST_SHARED, true)))));
        Type.Tuple mutBoxTup =
                new Type.Tuple(List.of(new Type.TupleElem(BOX, Capability.MUT_SHARED, false)));
        Type.Tuple constBoxTup =
                new Type.Tuple(List.of(new Type.TupleElem(BOX, Capability.CONST_SHARED, false)));
        Type.Tuple borrowedBoxTup =
                new Type.Tuple(List.of(new Type.TupleElem(BOX, Capability.CONST_BORROWED, false)));
        assertFalse(ALGEBRA.assignable(mutBoxTup, constBoxTup));
        assertTrue(
                ALGEBRA.relate(
                        mutBoxTup, borrowedBoxTup, TypeAlgebra.RelateMode.ASSIGNABLE, null, true));
        assertTrue(
                ALGEBRA.relate(
                        mutBoxTup, constBoxTup, TypeAlgebra.RelateMode.RUNTIME_EXACT, null, false));
        assertTrue(ALGEBRA.assignable(mutBoxTup, mutBoxTup));

        // isSinglePackTupleOf negative branches
        assertFalse(TuplePackAlgebra.isSinglePackTupleOf(concrete2, aPack));
        assertFalse(TuplePackAlgebra.isSinglePackTupleOf(tupleOf(aPack), aPack));
        assertFalse(
                TuplePackAlgebra.isSinglePackTupleOf(
                        new Type.Tuple(
                                List.of(new Type.TupleElem(bPack, Capability.CONST_SHARED, true))),
                        aPack));

        // substituteTuple & substituteFunctionParams edge branches
        Map<Type.TypeVar, Type> withNull = new java.util.HashMap<>();
        withNull.put(aPack, null);
        Type.Tuple singlePackA =
                new Type.Tuple(List.of(new Type.TupleElem(aPack, Capability.MUT_SHARED, true)));
        assertEquals(0, TuplePackAlgebra.substituteTuple(ALGEBRA, singlePackA, withNull).size());
        assertEquals(
                Capability.CONST_SHARED,
                TuplePackAlgebra.substituteTuple(ALGEBRA, singlePackA, Map.of(aPack, Type.INT))
                        .elements()
                        .get(0)
                        .capability());
        assertEquals(
                fnPack1.parameters(),
                TuplePackAlgebra.substituteFunctionParams(
                        ALGEBRA, fnPack1, Map.of(aPack, Type.INT)));

        // isComparableTuple with null element and non-comparable TypeVar bound
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf((Type) null)));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA,
                        tupleOf(new Type.TypeVar(new Type.SymbolId("B"), "B", 0, BOX, false))));

        // functionPackRelates edge rejections (prefix mismatch, optional mismatch, non-var pack)
        assertFalse(
                assign(
                        new Type.Function(List.of(pStr, pPackA), Type.INT),
                        new Type.Function(List.of(pInt, pPackB), Type.INT),
                        bPack));
        assertFalse(
                assign(
                        new Type.Function(List.of(pStr, pInt, pPackA), Type.INT),
                        new Type.Function(List.of(pInt, pPackB), Type.INT),
                        bPack));
        assertFalse(
                assign(
                        new Type.Function(List.of(pInt, pRestInt), Type.INT),
                        new Type.Function(
                                List.of(
                                        pOpt,
                                        new Type.Parameter(
                                                "xs",
                                                intPack,
                                                false,
                                                false,
                                                false,
                                                true,
                                                Capability.CONST_BORROWED)),
                                Type.INT)));
        assertFalse(assign(new Type.Function(List.of(pStr), Type.INT), fnPack1, bPack));
        assertFalse(
                assign(
                        new Type.Function(List.of(pInt, pPackA), Type.INT),
                        new Type.Function(List.of(pStr), Type.INT),
                        aPack));

        // Additional TuplePackAlgebra branch coverage: non-variadic TypeVar, non-TypeVar spread,
        // invariant mutable tuple element, and ERROR/NOTHING element short-circuits
        Type.TypeVar plainTv = new Type.TypeVar(new Type.SymbolId("P"), "P", 0);
        assertFalse(ALGEBRA.assignable(plainTv, concrete2));
        Type.Tuple nonVarSpread =
                new Type.Tuple(
                        List.of(new Type.TupleElem(Type.INT, Capability.CONST_SHARED, true)));
        assertFalse(assign(concrete2, nonVarSpread, aPack));
        assertFalse(ALGEBRA.assignable(nonVarSpread, concrete2));
        assertEquals(
                nonVarSpread,
                TuplePackAlgebra.substituteTuple(ALGEBRA, nonVarSpread, Map.of(aPack, Type.INT)));
        assertFalse(
                ALGEBRA.relate(
                        new Type.Tuple(
                                List.of(
                                        new Type.TupleElem(
                                                Type.INT, Capability.MUT_SHARED, false))),
                        new Type.Tuple(
                                List.of(
                                        new Type.TupleElem(
                                                Type.ANY, Capability.MUT_SHARED, false))),
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        null,
                        false));
        assertTrue(ALGEBRA.assignable(tupleOf(Type.ERROR), tupleOf(BOX)));
        assertTrue(ALGEBRA.assignable(tupleOf(Type.NOTHING), tupleOf(BOX)));
        assertTrue(ALGEBRA.assignable(tupleOf(BOX), tupleOf(Type.ERROR)));
    }
}
