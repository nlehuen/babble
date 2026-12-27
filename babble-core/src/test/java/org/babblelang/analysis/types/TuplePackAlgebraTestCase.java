package org.babblelang.analysis.types;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.TupleElem;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.common.ClassShape;
import org.babblelang.runtime.jvm.Tuple;
import org.junit.jupiter.api.Test;

/**
 * Direct Java-value law tests for {@link TuplePackAlgebra} ({@code BIP059-I1}, {@code BIP059-I2}).
 */
public class TuplePackAlgebraTestCase {

    private static final TypeDescriptor BOX_DESC =
            new TypeDescriptor("test#Box", ClassShape.Kind.CLASS, "Box", List.of(), false);
    private static final InstanceType BOX = new InstanceType(BOX_DESC);

    private static final TypeAlgebra ALGEBRA =
            new TypeAlgebra(
                    new TypeAlgebra.Env() {
                        @Override
                        public List<TypeVar> typeParameters(TypeDescriptor node) {
                            return List.of();
                        }

                        @Override
                        public Type parentType(TypeDescriptor node, int index) {
                            return Type.ERROR;
                        }

                        @Override
                        public FunctionType samFunctionType(JavaInstanceType java) {
                            return null;
                        }

                        @Override
                        public boolean checkingEffects() {
                            return true;
                        }

                        @Override
                        public boolean callableSatisfies(Type from, FunctionType target) {
                            return false;
                        }

                        @Override
                        public boolean isDeeplyImmutable(Type type) {
                            return type == null
                                    || Type.isCoreScalar(type)
                                    || type == Type.NULL
                                    || (type instanceof TupleType t
                                            && t.isConcrete()
                                            && t.elements().stream()
                                                    .allMatch(e -> isDeeplyImmutable(e.type())));
                        }
                    });

    private static TypeVar packVar(String name, Type bound) {
        return new TypeVar(new SymbolId(name), name, 0, bound, true);
    }

    private static TupleType tupleOf(Type... types) {
        List<TupleElem> elems = new java.util.ArrayList<>(types.length);
        for (Type t : types) {
            elems.add(new TupleElem(t));
        }
        return new TupleType(elems);
    }

    @Test
    public void substituteTupleAndFunctionParamsCoverPackSplicingAndCapabilities() {
        TypeVar args = packVar("Args", null);
        TypeVar rest = packVar("Rest", null);
        TypeVar tVar = new TypeVar(new SymbolId("T"), "T", 0);

        assertSame(
                TupleType.EMPTY,
                TuplePackAlgebra.substituteTuple(ALGEBRA, TupleType.EMPTY, Map.of(args, Type.INT)));
        TupleType plain = tupleOf(Type.INT, Type.STRING);
        assertSame(plain, TuplePackAlgebra.substituteTuple(ALGEBRA, plain, Map.of()));
        assertSame(
                plain,
                TuplePackAlgebra.substituteTuple(ALGEBRA, plain, Map.of(args, TupleType.EMPTY)));

        // Splicing concrete tuple with mutable capability into spread pack element
        TupleType packTup =
                new TupleType(List.of(new TupleElem(args, Capability.MUT_SHARED, true)));
        TupleType boundTup =
                new TupleType(
                        List.of(
                                new TupleElem(Type.INT, Capability.CONST_SHARED, false),
                                new TupleElem(BOX, Capability.CONST_SHARED, false)));
        TupleType subbed =
                TuplePackAlgebra.substituteTuple(ALGEBRA, packTup, Map.of(args, boundTup));
        assertEquals(2, subbed.size());
        assertEquals(Capability.CONST_SHARED, subbed.elements().get(0).capability());
        assertEquals(Capability.MUT_SHARED, subbed.elements().get(1).capability());

        // Pack bound to another variadic TypeVar, to a single non-tuple type, and nested tuple
        // spread
        TupleType subOther = TuplePackAlgebra.substituteTuple(ALGEBRA, packTup, Map.of(args, rest));
        assertTrue(subOther.elements().get(0).spread());
        assertEquals(rest, subOther.elements().get(0).type());

        TupleType subSingle = TuplePackAlgebra.substituteTuple(ALGEBRA, packTup, Map.of(args, BOX));
        assertFalse(subSingle.elements().get(0).spread());
        assertEquals(Capability.MUT_SHARED, subSingle.elements().get(0).capability());

        TupleType nestedSpread =
                new TupleType(
                        List.of(
                                new TupleElem(
                                        new TupleType(
                                                List.of(
                                                        new TupleElem(
                                                                tVar,
                                                                Capability.CONST_SHARED,
                                                                false))),
                                        Capability.CONST_SHARED,
                                        true)));
        TupleType subNested =
                TuplePackAlgebra.substituteTuple(ALGEBRA, nestedSpread, Map.of(tVar, Type.INT));
        assertEquals(1, subNested.size());
        assertEquals(Type.INT, subNested.elements().get(0).type());

        // substituteFunctionParams: empty bindings, spread tuple element, variadic TypeVar,
        // non-tuple
        CallableParam pPack =
                new CallableParam("xs", args, false, false, false, true, Capability.CONST_SHARED);
        FunctionType fn = new FunctionType(List.of(pPack), Type.INT);
        assertSame(
                fn.parameters(), TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of()));

        TupleType mixedPack =
                new TupleType(
                        List.of(
                                new TupleElem(Type.INT),
                                new TupleElem(rest, Capability.CONST_SHARED, true)));
        List<CallableParam> expMixed =
                TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of(args, mixedPack));
        assertEquals(2, expMixed.size());
        assertFalse(expMixed.get(0).packRest());
        assertTrue(expMixed.get(1).packRest());
        assertEquals(rest, expMixed.get(1).type());

        List<CallableParam> expOtherVar =
                TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of(args, rest));
        assertEquals(rest, expOtherVar.get(0).type());

        List<CallableParam> expScalar =
                TuplePackAlgebra.substituteFunctionParams(ALGEBRA, fn, Map.of(args, Type.INT));
        assertEquals(Type.INT, expScalar.get(0).type());
    }

    @Test
    public void projectToJavaComparableAndOverlapsErasedTuple() {
        TupleType cmp = tupleOf(Type.INT, Type.STRING);
        TupleType nonCmp = tupleOf(Type.INT, BOX);
        assertEquals(Type.ANY, TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Object.class));
        assertEquals(
                new JavaInstanceType(Tuple.class),
                TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Tuple.class));
        assertNotNull(TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Iterable.class));
        assertNotNull(TuplePackAlgebra.projectToJava(ALGEBRA, cmp, Comparable.class));
        assertNull(TuplePackAlgebra.projectToJava(ALGEBRA, nonCmp, Comparable.class));
        assertNull(TuplePackAlgebra.projectToJava(ALGEBRA, cmp, String.class));
        assertEquals(Capability.CONST_SHARED, TuplePackAlgebra.elementUnionCap(TupleType.EMPTY));

        TypeVar unbounded = packVar("U", null);
        TypeVar boundedInt = packVar("N", Type.INT);
        TupleType openTup =
                new TupleType(List.of(new TupleElem(unbounded, Capability.CONST_SHARED, true)));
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
                        new TupleType(
                                List.of(new TupleElem(boundedInt, Capability.CONST_SHARED, true))),
                        Type.ANY));
        assertFalse(
                TuplePackAlgebra.satisfiesPackBound(
                        ALGEBRA,
                        boundedInt,
                        new TupleType(
                                List.of(new TupleElem(unbounded, Capability.CONST_SHARED, true))),
                        Type.INT));
    }

    private static boolean assign(Type from, Type to, TypeVar... solving) {
        ConstraintStore store = solving.length == 0 ? null : ALGEBRA.store(Set.of(solving), true);
        return ALGEBRA.relate(from, to, TypeAlgebra.RelateMode.ASSIGNABLE, store);
    }

    @Test
    public void tupleRelatesAndFunctionPackRelatesMatrix() {
        TypeVar aPack = packVar("A", null);
        TypeVar bPack = packVar("B", null);
        TupleType concrete2 = tupleOf(Type.INT, Type.STRING);
        TupleType concrete3 = tupleOf(Type.INT, Type.STRING, Type.BOOL);
        TupleType prefixSuffixTarget =
                new TupleType(
                        List.of(
                                new TupleElem(Type.INT),
                                new TupleElem(aPack, Capability.CONST_SHARED, true),
                                new TupleElem(Type.BOOL)));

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
        TupleType twoSpreads =
                new TupleType(
                        List.of(
                                new TupleElem(aPack, Capability.CONST_SHARED, true),
                                new TupleElem(bPack, Capability.CONST_SHARED, true)));
        assertFalse(ALGEBRA.assignable(twoSpreads, concrete2));
        assertFalse(
                ALGEBRA.assignable(
                        twoSpreads,
                        new TupleType(
                                List.of(
                                        new TupleElem(Type.INT),
                                        new TupleElem(bPack, Capability.CONST_SHARED, true)))));

        // Function pack relations: fromPack == toPack, fromPack < toPack, fromPack > toPack
        CallableParam pInt = new CallableParam("x", Type.INT, false);
        CallableParam pStr = new CallableParam("s", Type.STRING, false);
        CallableParam pOpt = new CallableParam("o", Type.INT, true);
        CallableParam pKwReq =
                new CallableParam(
                        "k", Type.INT, false, true, false, false, Capability.CONST_BORROWED);
        CallableParam pKwOpt =
                new CallableParam(
                        "k", Type.INT, true, true, false, false, Capability.CONST_BORROWED);
        CallableParam pRestInt =
                new CallableParam(
                        "r", Type.INT, false, false, true, false, Capability.CONST_BORROWED);
        CallableParam pPackA =
                new CallableParam("a", aPack, false, false, false, true, Capability.CONST_BORROWED);
        CallableParam pPackB =
                new CallableParam("b", bPack, false, false, false, true, Capability.CONST_BORROWED);

        FunctionType fnPack0 = new FunctionType(List.of(pPackA), Type.INT);
        FunctionType fnPack1 = new FunctionType(List.of(pInt, pPackB), Type.INT);
        FunctionType fnPack1Same = new FunctionType(List.of(pInt, pPackA), Type.INT);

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
                        new FunctionType(List.of(pInt, pPackA), Type.INT),
                        new FunctionType(List.of(pOpt, pPackB), Type.INT),
                        bPack));

        // fromPack >= 0, to concrete (solving aPack) and rejection cases
        FunctionType fnFixed2 = new FunctionType(List.of(pInt, pStr), Type.INT);
        assertTrue(assign(fnPack0, fnFixed2, aPack));
        assertFalse(assign(fnPack0, fnFixed2));
        assertFalse(assign(fnPack0, new FunctionType(List.of(pRestInt), Type.INT), aPack));
        assertFalse(assign(fnPack0, new FunctionType(List.of(pKwReq), Type.INT), aPack));
        assertFalse(assign(fnPack1, new FunctionType(List.of(), Type.INT), bPack));

        // toPack >= 0, from homogeneous rest (not solving) and from fixed with kw-only
        TypeVar intPack = packVar("Ints", Type.INT);
        FunctionType fnToIntPack =
                new FunctionType(
                        List.of(
                                new CallableParam(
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
                        new FunctionType(List.of(pRestInt, pKwOpt), Type.INT), fnToIntPack));
        assertFalse(
                ALGEBRA.assignable(
                        new FunctionType(List.of(pRestInt, pKwReq), Type.INT), fnToIntPack));
        assertFalse(assign(new FunctionType(List.of(pRestInt), Type.INT), fnPack0, aPack));
        assertFalse(assign(new FunctionType(List.of(pInt, pKwReq), Type.INT), fnPack0, aPack));
        assertTrue(assign(new FunctionType(List.of(pInt, pKwOpt), Type.INT), fnPack0, aPack));
        assertFalse(assign(new FunctionType(List.of(), Type.INT), fnPack1, bPack));

        // Additional homogeneous-rest + toPack>0 + capability + comparability matrix
        FunctionType fnToIntPack1 =
                new FunctionType(
                        List.of(
                                pInt,
                                new CallableParam(
                                        "xs",
                                        intPack,
                                        false,
                                        false,
                                        false,
                                        true,
                                        Capability.CONST_BORROWED)),
                        Type.INT);
        assertTrue(ALGEBRA.assignable(new FunctionType(List.of(pRestInt), Type.INT), fnToIntPack1));
        assertTrue(
                ALGEBRA.assignable(
                        new FunctionType(List.of(pInt, pOpt, pRestInt), Type.INT), fnToIntPack1));
        assertFalse(
                ALGEBRA.assignable(
                        new FunctionType(List.of(pInt, pStr, pRestInt), Type.INT), fnToIntPack1));
        assertFalse(
                ALGEBRA.assignable(
                        new FunctionType(List.of(pStr, pRestInt), Type.INT), fnToIntPack1));
        assertFalse(
                ALGEBRA.assignable(
                        new FunctionType(
                                List.of(
                                        new CallableParam(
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
        TypeVar boxPack = packVar("Boxes", BOX);
        FunctionType fnToBoxPack =
                new FunctionType(
                        List.of(
                                new CallableParam(
                                        "bs",
                                        boxPack,
                                        false,
                                        false,
                                        false,
                                        true,
                                        Capability.CONST_BORROWED)),
                        Type.INT);
        CallableParam pMutRestBox =
                new CallableParam("bs", BOX, false, false, true, false, Capability.MUT_BORROWED);
        assertFalse(
                ALGEBRA.assignable(new FunctionType(List.of(pMutRestBox), Type.INT), fnToBoxPack));

        // isComparableTuple edge cases: null/ERROR/NOTHING, TypeVar bounds, Union members
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf(Type.ERROR)));
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf(Type.NOTHING)));
        assertFalse(TuplePackAlgebra.isComparableTuple(ALGEBRA, tupleOf(Type.NULL)));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(new TypeVar(new SymbolId("U"), "U", 0))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA,
                        tupleOf(new TypeVar(new SymbolId("E"), "E", 0, Type.ERROR, false))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA,
                        tupleOf(
                                new TypeVar(
                                        new SymbolId("N"),
                                        "N",
                                        0,
                                        Type.nullable(Type.INT),
                                        false))));
        assertTrue(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(new TypeVar(new SymbolId("I"), "I", 0, Type.INT, false))));
        assertTrue(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(Type.union(List.of(Type.INT, Type.DOUBLE)))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(Type.union(List.of(Type.INT, Type.STRING)))));
        assertFalse(
                TuplePackAlgebra.isComparableTuple(
                        ALGEBRA, tupleOf(Type.union(List.of(Type.INT, BOX)))));

        // Variadic TypeVar directly as sub of TupleType and mutable tuple invariance
        assertTrue(
                ALGEBRA.assignable(
                        aPack,
                        new TupleType(
                                List.of(new TupleElem(aPack, Capability.CONST_SHARED, true)))));
        TupleType mutBoxTup =
                new TupleType(List.of(new TupleElem(BOX, Capability.MUT_SHARED, false)));
        TupleType constBoxTup =
                new TupleType(List.of(new TupleElem(BOX, Capability.CONST_SHARED, false)));
        TupleType borrowedBoxTup =
                new TupleType(List.of(new TupleElem(BOX, Capability.CONST_BORROWED, false)));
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
                        new TupleType(List.of(new TupleElem(bPack, Capability.CONST_SHARED, true))),
                        aPack));

        // substituteTuple & substituteFunctionParams edge branches
        Map<TypeVar, Type> withNull = new java.util.HashMap<>();
        withNull.put(aPack, null);
        TupleType singlePackA =
                new TupleType(List.of(new TupleElem(aPack, Capability.MUT_SHARED, true)));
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
                        ALGEBRA, tupleOf(new TypeVar(new SymbolId("B"), "B", 0, BOX, false))));

        // functionPackRelates edge rejections (prefix mismatch, optional mismatch, non-var pack)
        assertFalse(
                assign(
                        new FunctionType(List.of(pStr, pPackA), Type.INT),
                        new FunctionType(List.of(pInt, pPackB), Type.INT),
                        bPack));
        assertFalse(
                assign(
                        new FunctionType(List.of(pStr, pInt, pPackA), Type.INT),
                        new FunctionType(List.of(pInt, pPackB), Type.INT),
                        bPack));
        assertFalse(
                assign(
                        new FunctionType(List.of(pInt, pRestInt), Type.INT),
                        new FunctionType(
                                List.of(
                                        pOpt,
                                        new CallableParam(
                                                "xs",
                                                intPack,
                                                false,
                                                false,
                                                false,
                                                true,
                                                Capability.CONST_BORROWED)),
                                Type.INT)));
        assertFalse(assign(new FunctionType(List.of(pStr), Type.INT), fnPack1, bPack));
        assertFalse(
                assign(
                        new FunctionType(List.of(pInt, pPackA), Type.INT),
                        new FunctionType(List.of(pStr), Type.INT),
                        aPack));

        // Additional TuplePackAlgebra branch coverage: non-variadic TypeVar, non-TypeVar spread,
        // invariant mutable tuple element, and ERROR/NOTHING element short-circuits
        TypeVar plainTv = new TypeVar(new SymbolId("P"), "P", 0);
        assertFalse(ALGEBRA.assignable(plainTv, concrete2));
        TupleType nonVarSpread =
                new TupleType(List.of(new TupleElem(Type.INT, Capability.CONST_SHARED, true)));
        assertFalse(assign(concrete2, nonVarSpread, aPack));
        assertFalse(ALGEBRA.assignable(nonVarSpread, concrete2));
        assertEquals(
                nonVarSpread,
                TuplePackAlgebra.substituteTuple(ALGEBRA, nonVarSpread, Map.of(aPack, Type.INT)));
        assertFalse(
                ALGEBRA.relate(
                        new TupleType(
                                List.of(new TupleElem(Type.INT, Capability.MUT_SHARED, false))),
                        new TupleType(
                                List.of(new TupleElem(Type.ANY, Capability.MUT_SHARED, false))),
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        null,
                        false));
        assertTrue(ALGEBRA.assignable(tupleOf(Type.ERROR), tupleOf(BOX)));
        assertTrue(ALGEBRA.assignable(tupleOf(Type.NOTHING), tupleOf(BOX)));
        assertTrue(ALGEBRA.assignable(tupleOf(BOX), tupleOf(Type.ERROR)));
    }
}
