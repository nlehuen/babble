package org.babblelang.analysis.types;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.babblelang.analysis.model.BoundedScalarType;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.IntBounds;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.Range;
import org.junit.jupiter.api.Test;

/**
 * Java-value laws of Layer 2 bounded scalar algebra ({@code BIP047-I6}): {@code is}-narrowing and
 * subtraction against bounded targets, which Babble only reaches once runtime bounded {@code is}
 * checks exist, range joins, and the {@link BoundedScalarType} invariants.
 */
public class BoundedScalarAlgebraTestCase {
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
                            return false;
                        }
                    });

    private static Type intIn(long lo, long hi) {
        return Type.bounded(Type.INT, IntBounds.of(lo, hi));
    }

    private static Type rangeOf(Type elem) {
        return new JavaInstanceType(Range.class, List.of(elem));
    }

    @Test
    public void narrowingAgainstBoundedTargetIntersectsBounds() {
        assertEquals(intIn(5, 9), ALGEBRA.narrowTarget(intIn(0, 9), intIn(5, 20)));
        assertEquals(intIn(0, 9), ALGEBRA.narrowTarget(intIn(0, 9), Type.ANY));
        // Disjoint bounds learn the target itself (the branch is unreachable).
        assertEquals(intIn(20, 30), ALGEBRA.narrowTarget(intIn(0, 9), intIn(20, 30)));
        Type union = Type.union(intIn(0, 9), Type.STRING);
        assertEquals(intIn(3, 9), ALGEBRA.narrowTarget(union, intIn(3, 100)));
    }

    @Test
    public void subtractingBoundedTargetRemovesIntervals() {
        assertEquals(intIn(0, 4), ALGEBRA.subtractType(intIn(0, 9), intIn(5, 20)));
        assertSame(Type.NOTHING, ALGEBRA.subtractType(intIn(3, 4), intIn(0, 9)));
        Type holed = Type.bounded(Type.INT, IntBounds.of(0, 9).excluding(5));
        assertEquals(holed, ALGEBRA.subtractType(holed, intIn(5, 5)));
        assertEquals(
                Type.bounded(Type.INT, IntBounds.of(0, 9).excludingRange(3, 4)),
                ALGEBRA.subtractType(intIn(0, 9), intIn(3, 4)));
        assertEquals(
                Type.STRING, ALGEBRA.subtractType(Type.union(intIn(0, 9), Type.STRING), Type.INT));
    }

    @Test
    public void rangesJoinTheirElementBounds() {
        Type joined = ALGEBRA.join(rangeOf(intIn(1, 5)), rangeOf(intIn(2, 6)));
        assertEquals(rangeOf(intIn(1, 6)), joined);
        assertNull(BoundedScalarAlgebra.joinRanges(rangeOf(intIn(1, 5)), rangeOf(Type.STRING)));
        assertNull(BoundedScalarAlgebra.joinRanges(rangeOf(intIn(1, 5)), Type.STRING));
        assertNull(BoundedScalarAlgebra.joinRanges(rangeOf(Type.DOUBLE), rangeOf(Type.DOUBLE)));
        assertEquals(
                rangeOf(Type.INT),
                BoundedScalarAlgebra.joinRanges(rangeOf(intIn(1, 5)), rangeOf(Type.INT)));
    }

    @Test
    public void boundedScalarsOverlapOnlyWhenTheirValuesDo() {
        assertTrue(ALGEBRA.overlapsErased(intIn(0, 5), intIn(5, 9)));
        assertFalse(ALGEBRA.overlapsErased(intIn(0, 4), intIn(5, 9)));
        assertTrue(ALGEBRA.overlapsErased(intIn(0, 4), Type.INT));
        assertTrue(ALGEBRA.assignable(intIn(1, 2), intIn(0, 9)));
        assertFalse(ALGEBRA.assignable(intIn(0, 9), intIn(1, 2)));
        assertTrue(ALGEBRA.assignable(Type.bounded(Type.BYTE, IntBounds.of(1, 5)), intIn(1, 9)));
        assertFalse(ALGEBRA.assignable(Type.BYTE, intIn(1, 9)));
    }

    @Test
    public void boundedScalarInvariantsAndEffectiveBounds() {
        assertSame(Type.INT, Type.bounded(Type.INT, IntBounds.full(PrimitiveKind.INT)));
        assertSame(Type.NOTHING, Type.bounded(Type.BYTE, IntBounds.of(500, 600)));
        assertSame(Type.LONG, Type.unrefined(Type.bounded(PrimitiveKind.LONG, IntBounds.of(0, 1))));
        assertThrows(
                IllegalArgumentException.class,
                () -> Type.bounded(Type.DOUBLE, IntBounds.of(0, 1)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new BoundedScalarType(
                                Type.INT, PrimitiveKind.INT, IntBounds.full(PrimitiveKind.INT)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoundedScalarType(Type.BYTE, PrimitiveKind.BYTE, IntBounds.of(0, 1000)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BoundedScalarType(Type.DOUBLE, PrimitiveKind.DOUBLE, IntBounds.of(0, 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> Type.discreteSimpleOfKind(PrimitiveKind.FLOAT));
        assertEquals(Type.CHAR, Type.discreteSimpleOfKind(PrimitiveKind.CHAR));
        assertEquals(Type.SHORT, Type.discreteSimpleOfKind(PrimitiveKind.SHORT));
        Type union = Type.union(intIn(0, 1), intIn(10, 11));
        assertEquals(IntBounds.of(0, 11).excludingRange(2, 9), Type.effectiveIntBounds(union));
        assertNull(
                Type.effectiveIntBounds(
                        Type.union(intIn(0, 1), Type.bounded(Type.LONG, IntBounds.of(5, 6)))));
        assertNull(Type.effectiveIntBounds(Type.union(intIn(0, 1), Type.STRING)));
        assertTrue(Type.containsBoundedScalar(rangeOf(intIn(0, 1))));
        assertFalse(Type.containsBoundedScalar(null));
    }
}
