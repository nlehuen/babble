package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.runtime.jvm.Range;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Java-value law and boundary tests for {@link ValueEqualityOverlap} and AST-free {@code BIP066}
 * core guards ({@code BIP066-I1}–{@code I5}).
 */
public class ValueEqualityOverlapTestCase {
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
    public void errorNothingAndNullBoundaries() {
        Assertions.assertTrue(ValueEqualityOverlap.canEqualNull(null));
        Assertions.assertTrue(ValueEqualityOverlap.canEqualNull(Type.ERROR));
        Assertions.assertTrue(ValueEqualityOverlap.canEqualNull(Type.NOTHING));
        Assertions.assertTrue(ValueEqualityOverlap.canEqualNull(Type.NULL));
        Assertions.assertTrue(ValueEqualityOverlap.canEqualNull(Type.nullable(Type.INT)));
        Assertions.assertFalse(ValueEqualityOverlap.canEqualNull(Type.INT));

        for (Type sentinel : List.of(Type.ERROR, Type.NOTHING)) {
            Assertions.assertTrue(ValueEqualityOverlap.overlapsValue(ALGEBRA, sentinel, Type.INT));
            Assertions.assertTrue(ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.INT, sentinel));
            Assertions.assertTrue(
                    ValueEqualityOverlap.overlapsEquality(ALGEBRA, sentinel, Type.STRING));
            Assertions.assertTrue(
                    ValueEqualityOverlap.overlapsEquality(ALGEBRA, Type.STRING, sentinel));
            Assertions.assertTrue(
                    ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, sentinel, Type.BOOL));
            Assertions.assertTrue(
                    ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, Type.BOOL, sentinel));
        }
        Assertions.assertTrue(ValueEqualityOverlap.overlapsValue(ALGEBRA, null, Type.INT));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsEquality(ALGEBRA, Type.INT, null));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, null, Type.INT));
    }

    @Test
    public void valueEqualityVsBoxedJavaEqualityAcrossScalarsAndUnions() {
        // Babble == promotes across numeric scalars, whereas boxed Java Object.equals does not.
        Assertions.assertTrue(ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.INT, Type.LONG));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsEquality(ALGEBRA, Type.INT, Type.LONG));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, Type.INT, Type.LONG));
        Assertions.assertTrue(
                ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, Type.INT, Type.INT));

        // Disjoint non-nullable types never overlap; making BOTH nullable overlaps only at null.
        Assertions.assertFalse(ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.INT, Type.STRING));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.nullable(Type.INT), Type.STRING));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.INT, Type.nullable(Type.STRING)));
        Assertions.assertTrue(
                ValueEqualityOverlap.overlapsValue(
                        ALGEBRA, Type.nullable(Type.INT), Type.nullable(Type.STRING)));
        Assertions.assertTrue(
                ValueEqualityOverlap.overlapsEquality(
                        ALGEBRA, Type.nullable(Type.INT), Type.nullable(Type.STRING)));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsEquality(
                        ALGEBRA, Type.nullable(Type.INT), Type.STRING));
        Assertions.assertTrue(
                ValueEqualityOverlap.overlapsJavaEquality(
                        ALGEBRA, Type.nullable(Type.INT), Type.nullable(Type.STRING)));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsJavaEquality(
                        ALGEBRA, Type.nullable(Type.INT), Type.STRING));
        Assertions.assertTrue(
                ValueEqualityOverlap.overlapsJavaEquality(
                        ALGEBRA, Type.NULL, Type.nullable(Type.INT)));
        Assertions.assertTrue(
                ValueEqualityOverlap.overlapsJavaEquality(
                        ALGEBRA, Type.nullable(Type.INT), Type.NULL));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, Type.NULL, Type.INT));
        Assertions.assertFalse(
                ValueEqualityOverlap.overlapsJavaEquality(ALGEBRA, Type.INT, Type.NULL));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.NULL, Type.NULL));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.NULL, Type.INT));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsValue(ALGEBRA, Type.INT, Type.NULL));
    }

    @Test
    public void parameterizedContainerAndTupleOverlapLaws() {
        Type optInt = new JavaInstanceType(Optional.class, List.of(Type.INT));
        Type optStr = new JavaInstanceType(Optional.class, List.of(Type.STRING));
        Type optInt2 = new JavaInstanceType(Optional.class, List.of(Type.INT));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, optInt, optStr));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsEquality(ALGEBRA, optInt, optInt2));

        Type listInt = new JavaInstanceType(ArrayList.class, List.of(Type.INT));
        Type setInt = new JavaInstanceType(HashSet.class, List.of(Type.INT));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, listInt, setInt));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, setInt, listInt));

        Type mapSI = new JavaInstanceType(HashMap.class, List.of(Type.STRING, Type.INT));
        Type mapSS = new JavaInstanceType(HashMap.class, List.of(Type.STRING, Type.STRING));
        Type mapII = new JavaInstanceType(HashMap.class, List.of(Type.INT, Type.INT));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, mapSI, mapSS));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, mapSI, mapII));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsEquality(ALGEBRA, mapSI, mapSI));

        Type entrySI = new JavaInstanceType(Map.Entry.class, List.of(Type.STRING, Type.INT));
        Type entrySB = new JavaInstanceType(Map.Entry.class, List.of(Type.STRING, Type.BOOL));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, entrySI, entrySB));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsEquality(ALGEBRA, entrySI, entrySI));

        Type rangeInt = new JavaInstanceType(Range.class, List.of(Type.INT));
        Type rangeStr = new JavaInstanceType(Range.class, List.of(Type.STRING));
        Assertions.assertFalse(ValueEqualityOverlap.overlapsEquality(ALGEBRA, rangeInt, rangeStr));
        Assertions.assertTrue(ValueEqualityOverlap.overlapsEquality(ALGEBRA, rangeInt, rangeInt));
    }
}
