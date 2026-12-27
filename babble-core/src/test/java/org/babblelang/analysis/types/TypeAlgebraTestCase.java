package org.babblelang.analysis.types;

import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Focused unit tests for {@link Type#anyMatch}, {@link Type#mapTypes}, and {@link TypeAlgebra}
 * ({@code BIP010-I2}).
 */
public class TypeAlgebraTestCase {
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
                            return false;
                        }

                        @Override
                        public boolean callableSatisfies(Type from, FunctionType target) {
                            return false;
                        }

                        @Override
                        public boolean isDeeplyImmutable(Type type) {
                            return type == null || Type.isCoreScalar(type) || type == Type.NULL;
                        }
                    });

    @Test
    public void catamorphismsPreserveIdentityWhenUnchanged() {
        SymbolId id = new SymbolId("f");
        TypeVar tv = new TypeVar(id, "T", 0);
        Type fn = new FunctionType(List.of(new CallableParam("x", tv, false)), Type.nullable(tv));

        Assertions.assertTrue(Type.anyMatch(fn, t -> t.equals(tv)));
        Assertions.assertFalse(Type.anyMatch(fn, t -> t == Type.DOUBLE));
        Assertions.assertSame(fn, Type.mapTypes(fn, t -> null));

        Type mapped = Type.mapTypes(fn, t -> t.equals(tv) ? Type.INT : null);
        Assertions.assertEquals(
                new FunctionType(
                        List.of(new CallableParam("x", Type.INT, false)), Type.nullable(Type.INT)),
                mapped);
    }

    @Test
    public void relateModesAndConstraintStore() {
        Assertions.assertTrue(
                ALGEBRA.relate(Type.INT, Type.DOUBLE, TypeAlgebra.RelateMode.ASSIGNABLE, null));
        Assertions.assertFalse(
                ALGEBRA.relate(Type.INT, Type.DOUBLE, TypeAlgebra.RelateMode.SUBTYPE, null));
        Assertions.assertFalse(
                ALGEBRA.relate(Type.INT, Type.DOUBLE, TypeAlgebra.RelateMode.RUNTIME_EXACT, null));

        TypeVar tv = new TypeVar(null, "T", 0);
        ConstraintStore store = ALGEBRA.store(Set.of(tv), true);
        // Contravariant function parameter: (any) -> int <: (T) -> int => T <= any
        Type fnActual =
                new FunctionType(List.of(new CallableParam("x", Type.ANY, false)), Type.INT);
        Type fnPattern = new FunctionType(List.of(new CallableParam("x", tv, false)), Type.INT);
        Assertions.assertTrue(
                ALGEBRA.relate(fnActual, fnPattern, TypeAlgebra.RelateMode.ASSIGNABLE, store));
        Assertions.assertEquals(List.of(Type.ANY), store.uppers(tv));
        Assertions.assertNull(store.lower(tv));

        // Speculative right-union rollback: the first member binds U <= any through its parameter,
        // then fails on its result; only the second member's (empty) bounds remain
        TypeVar uv = new TypeVar(null, "U", 1);
        ConstraintStore rollback = ALGEBRA.store(Set.of(uv), true);
        Type fnAnyString =
                new FunctionType(List.of(new CallableParam("x", Type.ANY, false)), Type.STRING);
        Type fnUInt = new FunctionType(List.of(new CallableParam("x", uv, false)), Type.INT);
        Assertions.assertTrue(
                ALGEBRA.relate(
                        fnAnyString,
                        Type.union(fnUInt, fnAnyString),
                        TypeAlgebra.RelateMode.ASSIGNABLE,
                        rollback));
        Assertions.assertEquals(List.of(), rollback.uppers(uv));

        // A failure that does not backtrack keeps the bounds it reached, as hints
        Assertions.assertTrue(store.addUpper(tv, Type.INT));
        Assertions.assertFalse(store.addLower(tv, Type.STRING));
        Assertions.assertEquals(Type.STRING, store.lower(tv));
    }

    @Test
    public void coercionsAreTheEvidenceOfAssignability() {
        Assertions.assertSame(Coercion.IDENTITY, ALGEBRA.coercion(Type.INT, Type.INT));
        Assertions.assertEquals(
                new Coercion.Widen(Type.INT, Type.DOUBLE), ALGEBRA.coercion(Type.INT, Type.DOUBLE));
        Assertions.assertNull(ALGEBRA.coercion(Type.DOUBLE, Type.INT));
        Assertions.assertEquals(5, ALGEBRA.wideningRank(Type.INT, Type.nullable(Type.DOUBLE)));
        // The chosen union member decides the conversion: long | double widens an int to long
        Assertions.assertEquals(
                3, ALGEBRA.wideningRank(Type.INT, Type.union(Type.LONG, Type.DOUBLE)));
        Assertions.assertEquals(
                2, ALGEBRA.wideningRank(Type.BYTE, Type.union(Type.INT, Type.LONG)));
        // A kept member raises the rank so no value is narrowed: int | double -> long | double
        Assertions.assertEquals(
                5,
                ALGEBRA.wideningRank(
                        Type.union(Type.INT, Type.DOUBLE), Type.union(Type.LONG, Type.DOUBLE)));
        Assertions.assertEquals(
                -1, ALGEBRA.wideningRank(Type.INT, Type.union(Type.INT, Type.LONG)));
        Assertions.assertEquals(-1, ALGEBRA.wideningRank(Type.INT, Type.ANY));
        Assertions.assertTrue(ALGEBRA.alwaysIs(Type.INT, Type.ANY));
        Assertions.assertFalse(ALGEBRA.alwaysIs(Type.INT, Type.DOUBLE));
    }

    @Test
    public void overlapsErasedCastAndUnionElimination() {
        Assertions.assertFalse(ALGEBRA.overlapsErased(Type.INT, Type.DOUBLE));
        Assertions.assertTrue(ALGEBRA.canCast(Type.INT, Type.DOUBLE));
        Assertions.assertFalse(ALGEBRA.canCast(Type.DOUBLE, Type.INT));

        Type union = Type.union(Type.INT, Type.STRING, Type.NULL);
        Assertions.assertEquals(Type.INT, ALGEBRA.narrowTarget(union, Type.INT));
        Assertions.assertEquals(
                Type.union(Type.STRING, Type.NULL), ALGEBRA.subtractType(union, Type.INT));
        // 1 is not a runtime subtype of double, so subtractType preserves int
        Assertions.assertEquals(union, ALGEBRA.subtractType(union, Type.DOUBLE));
    }

    @Test
    public void joinsDistinguishExpressionAndReassignment() {
        Assertions.assertEquals(Type.DOUBLE, ALGEBRA.join(Type.INT, Type.DOUBLE));
        Assertions.assertEquals(
                Type.union(Type.INT, Type.STRING), ALGEBRA.join(Type.INT, Type.STRING));
        Assertions.assertNull(ALGEBRA.reassignmentJoin(Type.INT, Type.STRING));
        Assertions.assertEquals(
                Type.nullable(Type.INT), ALGEBRA.reassignmentJoin(Type.INT, Type.NULL));
    }
}
