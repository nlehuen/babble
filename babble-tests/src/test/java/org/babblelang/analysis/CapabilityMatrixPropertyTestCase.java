package org.babblelang.analysis;

import static org.babblelang.analysis.model.Capability.CONST_BORROWED;
import static org.babblelang.analysis.model.Capability.CONST_SHARED;
import static org.babblelang.analysis.model.Capability.CONST_UNIQUE;
import static org.babblelang.analysis.model.Capability.MUT_BORROWED;
import static org.babblelang.analysis.model.Capability.MUT_SHARED;
import static org.babblelang.analysis.model.Capability.MUT_UNIQUE;
import static org.babblelang.analysis.model.Capability.TransferKind.COPY;
import static org.babblelang.analysis.model.Capability.TransferKind.DEMOTE;
import static org.babblelang.analysis.model.Capability.TransferKind.FREEZE;
import static org.babblelang.analysis.model.Capability.TransferKind.LOAN;
import static org.babblelang.analysis.model.Capability.TransferKind.MOVE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.TypeVariable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.interop.JavaCapabilityEnv;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.Capability.Mutability;
import org.babblelang.analysis.model.Capability.Ownership;
import org.babblelang.analysis.model.Capability.Position;
import org.babblelang.analysis.model.Capability.TransferKind;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.Type;
import org.junit.jupiter.api.Test;

/**
 * Exhaustive Tier-3 algebraic property suite for {@link Capability} and {@link QualType} ({@code
 * BIP053-I3}, §4.2–§4.7). Checks every cell of the 6×6 transfer matrix, the closed-form implicit
 * transfer formula, the {@code ≤:} view partial order, the {@code ⊔} join semilattice, the 6×3
 * viewpoint adaptation table, and all 40 position-default combinations.
 */
public class CapabilityMatrixPropertyTestCase {

    private static final Capability[] ALL = {
        CONST_UNIQUE, MUT_UNIQUE, CONST_BORROWED, MUT_BORROWED, CONST_SHARED, MUT_SHARED
    };

    /** Reference 6×6 transfer matrix verbatim from {@code BIP053} §4.3.1. */
    private static final TransferKind[][] EXPECTED_TRANSFER = {
        // target:      CONST_U  MUT_U  CONST_B  MUT_B  CONST_S  MUT_S
        /* CONST_U */ {MOVE, null, LOAN, null, DEMOTE, null},
        /* MUT_U   */ {FREEZE, MOVE, LOAN, LOAN, FREEZE, DEMOTE},
        /* CONST_B */ {null, null, LOAN, null, null, null},
        /* MUT_B   */ {null, null, LOAN, LOAN, null, null},
        /* CONST_S */ {null, null, LOAN, null, COPY, null},
        /* MUT_S   */ {null, null, LOAN, LOAN, null, COPY},
    };

    @Test
    public void transferMatrixMatchesReferenceTableAndClosedFormFormula() {
        assertEquals(6, Capability.values().length);
        int allowed = 0;
        int implicitAllowed = 0;
        for (int r = 0; r < ALL.length; r++) {
            for (int c = 0; c < ALL.length; c++) {
                Capability src = ALL[r];
                Capability dst = ALL[c];
                TransferKind expected = EXPECTED_TRANSFER[r][c];
                TransferKind actual = Capability.transfer(src, dst);
                assertEquals(expected, actual, "transfer(" + src + ", " + dst + ")");
                if (actual != null) {
                    allowed++;
                }

                // BIP053 §4.3.1 closed-form implicit rule:
                // own(s) <= own(t) && (mut(s) == mut(t) || (mut(s) && t == CONST_BORROWED))
                boolean formula =
                        src.ownership().leq(dst.ownership())
                                && (src.mutability() == dst.mutability()
                                        || (src.isMut() && dst == CONST_BORROWED));
                TransferKind implicit = Capability.implicitTransfer(src, dst);
                assertEquals(
                        formula,
                        implicit != null,
                        "implicitTransfer(" + src + ", " + dst + ") formula mismatch");
                if (expected == FREEZE) {
                    assertNull(implicit, "FREEZE must not be implicit: " + src + " -> " + dst);
                } else {
                    assertEquals(expected, implicit, "implicitTransfer(" + src + ", " + dst + ")");
                }
                if (implicit != null) {
                    implicitAllowed++;
                }
            }
        }
        assertEquals(17, allowed);
        assertEquals(15, implicitAllowed);
    }

    @Test
    public void loadBearingSoundnessInvariantsHold() {
        // BIP053-D2: mut shared => const shared is strictly forbidden.
        assertNull(Capability.transfer(MUT_SHARED, CONST_SHARED));
        assertNull(Capability.implicitTransfer(MUT_SHARED, CONST_SHARED));
        assertFalse(Capability.view(MUT_SHARED, CONST_SHARED));

        // BIP053-D2: const never becomes mut in all 9 (const *, mut *) cells.
        for (Capability src : ALL) {
            for (Capability dst : ALL) {
                if (src.isConst() && dst.isMut()) {
                    assertNull(Capability.transfer(src, dst), "const -> mut transfer");
                    assertNull(Capability.implicitTransfer(src, dst), "const -> mut implicit");
                    assertFalse(Capability.view(src, dst), "const -> mut view");
                }
            }
        }

        // Only CONST_UNIQUE and CONST_SHARED guarantee deep immutability — NEVER CONST_BORROWED.
        assertTrue(CONST_UNIQUE.guaranteesDeepImmutability());
        assertTrue(CONST_SHARED.guaranteesDeepImmutability());
        assertFalse(CONST_BORROWED.guaranteesDeepImmutability());
        assertFalse(MUT_UNIQUE.guaranteesDeepImmutability());
        assertFalse(MUT_BORROWED.guaranteesDeepImmutability());
        assertFalse(MUT_SHARED.guaranteesDeepImmutability());
    }

    @Test
    public void viewRelationMatchesFormulaAndIsPartialOrder() {
        for (Capability a : ALL) {
            // Reflexive
            assertTrue(Capability.view(a, a), "reflexive: " + a);
            for (Capability b : ALL) {
                boolean formula =
                        a == b
                                || (b.ownership() == Ownership.BORROWED
                                        && (a.mutability() == b.mutability() || b.isConst()));
                assertEquals(formula, Capability.view(a, b), "view(" + a + ", " + b + ")");
                // Every view is a valid implicit transfer (identity or loan), never a demote/freeze
                if (Capability.view(a, b)) {
                    assertNotNull(Capability.implicitTransfer(a, b));
                    assertTrue(a == b || b.isBorrowed());
                }
                // Antisymmetric
                if (Capability.view(a, b) && Capability.view(b, a)) {
                    assertEquals(a, b);
                }
                // Transitive
                for (Capability c : ALL) {
                    if (Capability.view(a, b) && Capability.view(b, c)) {
                        assertTrue(
                                Capability.view(a, c),
                                "transitive: " + a + " <=: " + b + " <=: " + c);
                    }
                }
            }
        }
        // Consuming/demoting transitions are NOT views.
        assertFalse(Capability.view(CONST_UNIQUE, CONST_SHARED));
        assertFalse(Capability.view(MUT_UNIQUE, MUT_SHARED));
        assertFalse(Capability.view(MUT_UNIQUE, CONST_UNIQUE));
    }

    @Test
    public void joinIsLeastUpperBoundOfImplicitTransfer() {
        for (Capability a : ALL) {
            // Idempotent & top element
            assertEquals(a, Capability.join(a, a));
            assertEquals(CONST_BORROWED, Capability.join(a, CONST_BORROWED));
            assertEquals(CONST_BORROWED, Capability.join(CONST_BORROWED, a));

            for (Capability b : ALL) {
                Capability j = Capability.join(a, b);
                // Commutative
                assertEquals(j, Capability.join(b, a));
                // Upper bound in implicitTransfer
                assertNotNull(Capability.implicitTransfer(a, j));
                assertNotNull(Capability.implicitTransfer(b, j));
                // Mixed mutabilities always yield CONST_BORROWED (never freezes)
                if (a.mutability() != b.mutability()) {
                    assertEquals(CONST_BORROWED, j);
                }
                // Least upper bound across all 216 triples
                for (Capability u : ALL) {
                    boolean bothReachU =
                            Capability.implicitTransfer(a, u) != null
                                    && Capability.implicitTransfer(b, u) != null;
                    boolean joinReachesU = Capability.implicitTransfer(j, u) != null;
                    assertEquals(
                            bothReachU,
                            joinReachesU,
                            "LUB law failed for join(" + a + ", " + b + ")=" + j + ", u=" + u);
                    // Associative
                    assertEquals(
                            Capability.join(j, u),
                            Capability.join(a, Capability.join(b, u)),
                            "associative");
                }
            }
        }
        assertEquals(CONST_SHARED, Capability.join(CONST_UNIQUE, CONST_SHARED));
        assertEquals(MUT_SHARED, Capability.join(MUT_UNIQUE, MUT_SHARED));
        assertEquals(MUT_BORROWED, Capability.join(MUT_BORROWED, MUT_UNIQUE));
        assertEquals(MUT_BORROWED, Capability.join(MUT_BORROWED, MUT_SHARED));
    }

    @Test
    public void viewpointAdaptationMatchesSection44Table() {
        Capability[] memberCols = {CONST_SHARED, MUT_SHARED, CONST_BORROWED};
        Capability[][] expected = {
            // member:       CONST_SHARED   MUT_SHARED      CONST_BORROWED
            /* CONST_U */ {CONST_SHARED, CONST_SHARED, CONST_BORROWED},
            /* MUT_U   */ {CONST_SHARED, MUT_SHARED, CONST_BORROWED},
            /* CONST_B */ {CONST_SHARED, CONST_BORROWED, CONST_BORROWED},
            /* MUT_B   */ {CONST_SHARED, MUT_SHARED, CONST_BORROWED},
            /* CONST_S */ {CONST_SHARED, CONST_SHARED, CONST_BORROWED},
            /* MUT_S   */ {CONST_SHARED, MUT_SHARED, CONST_BORROWED},
        };
        for (int r = 0; r < ALL.length; r++) {
            for (int c = 0; c < memberCols.length; c++) {
                Capability base = ALL[r];
                Capability member = memberCols[c];
                Capability res = Capability.adapt(base, member);
                assertEquals(expected[r][c], res, "adapt(" + base + ", " + member + ")");
                // A const base never yields mut.
                if (base.isConst()) {
                    assertTrue(res.isConst(), "const base yielded mut: " + base + " |> " + member);
                }
            }
        }
        // A mut borrowed member capability is rejected.
        assertThrows(
                IllegalArgumentException.class, () -> Capability.adapt(MUT_SHARED, MUT_BORROWED));
    }

    /** An owned private field only lends its value, except through a deeply immutable base. */
    @Test
    public void ownedFieldReadsAreLoans() {
        for (Capability base : ALL) {
            boolean frozen = base.guaranteesDeepImmutability();
            assertEquals(
                    frozen ? CONST_SHARED : CONST_BORROWED,
                    Capability.adapt(base, CONST_UNIQUE),
                    "adapt(" + base + ", CONST_UNIQUE)");
            Capability loan = base.isMut() ? MUT_BORROWED : CONST_BORROWED;
            assertEquals(
                    frozen ? CONST_SHARED : loan,
                    Capability.adapt(base, MUT_UNIQUE),
                    "adapt(" + base + ", MUT_UNIQUE)");
        }
        assertEquals(CONST_UNIQUE, Capability.resolve(Position.PRIVATE_FIELD, false, false, true));
        assertEquals(MUT_UNIQUE, Capability.resolve(Position.PRIVATE_FIELD, true, false, true));
        assertEquals(CONST_SHARED, Capability.resolve(Position.PRIVATE_FIELD, false, false, false));
        assertEquals(MUT_SHARED, Capability.resolve(Position.PRIVATE_FIELD, true, false, false));
        assertNull(Capability.resolve(Position.PRIVATE_FIELD, true, false, false, false, true));
    }

    @Test
    public void positionDefaultsMatchSection47Table() {
        for (Position pos : Position.values()) {
            // shared + unique is always invalid
            assertNull(Capability.resolve(pos, false, true, true));
            assertNull(Capability.resolve(pos, true, true, true));
        }

        // Non-stored positions (PARAM, RETURN, ANNOTATED_LOCAL) read words identically.
        for (Position pos :
                new Position[] {Position.PARAM, Position.RETURN, Position.ANNOTATED_LOCAL}) {
            assertEquals(CONST_BORROWED, Capability.resolve(pos, false, false, false));
            assertEquals(MUT_BORROWED, Capability.resolve(pos, true, false, false));
            assertEquals(CONST_SHARED, Capability.resolve(pos, false, true, false));
            assertEquals(MUT_SHARED, Capability.resolve(pos, true, true, false));
            assertEquals(CONST_UNIQUE, Capability.resolve(pos, false, false, true));
            assertEquals(MUT_UNIQUE, Capability.resolve(pos, true, false, true));
        }

        // Stored positions default to CONST_SHARED, allow MUT_SHARED, reject unique & borrowed.
        assertEquals(CONST_SHARED, Capability.resolve(Position.STORED, false, false, false));
        assertEquals(MUT_SHARED, Capability.resolve(Position.STORED, true, false, false));
        assertEquals(CONST_SHARED, Capability.resolve(Position.STORED, false, true, false));
        assertEquals(MUT_SHARED, Capability.resolve(Position.STORED, true, true, false));
        assertNull(Capability.resolve(Position.STORED, false, false, true));
        assertNull(Capability.resolve(Position.STORED, true, false, true));
        assertNull(Capability.resolve(Position.STORED, false, false, false, false, true));
        assertNull(Capability.resolve(Position.STORED, true, false, false, false, true));
        assertEquals(
                CONST_SHARED,
                Capability.resolve(Position.STORED, true, false, false, false, false));
        assertEquals(
                CONST_SHARED, Capability.resolve(Position.STORED, true, false, true, false, false));
        assertNull(Capability.resolve(Position.STORED, true, true, false, false, false));

        // Explicit const & borrowed in non-stored positions.
        for (Position pos : List.of(Position.PARAM, Position.RETURN, Position.ANNOTATED_LOCAL)) {
            assertEquals(CONST_BORROWED, Capability.resolve(pos, true, false, false, false, false));
            assertEquals(CONST_BORROWED, Capability.resolve(pos, false, false, false, false, true));
            assertEquals(CONST_BORROWED, Capability.resolve(pos, true, false, false, false, true));
            assertEquals(MUT_BORROWED, Capability.resolve(pos, false, true, false, false, true));
            assertEquals(CONST_SHARED, Capability.resolve(pos, true, false, true, false, false));
            assertEquals(CONST_UNIQUE, Capability.resolve(pos, true, false, false, true, false));
            assertNull(Capability.resolve(pos, true, true, false, false, false));
            assertNull(Capability.resolve(pos, false, false, true, false, true));
            assertNull(Capability.resolve(pos, false, false, false, true, true));
        }

        // Read-only-covariant type arg of a CONST_BORROWED view.
        assertEquals(
                CONST_BORROWED,
                Capability.resolve(Position.BORROWED_VIEW_ARG, false, false, false));
        assertEquals(
                CONST_BORROWED,
                Capability.resolve(Position.BORROWED_VIEW_ARG, false, false, false, false, true));
        assertEquals(
                CONST_BORROWED,
                Capability.resolve(Position.BORROWED_VIEW_ARG, true, false, false, false, true));
        assertNull(Capability.resolve(Position.BORROWED_VIEW_ARG, false, true, false, false, true));
        assertEquals(
                MUT_SHARED, Capability.resolve(Position.BORROWED_VIEW_ARG, true, false, false));
        assertEquals(
                CONST_SHARED, Capability.resolve(Position.BORROWED_VIEW_ARG, false, true, false));
        assertEquals(MUT_SHARED, Capability.resolve(Position.BORROWED_VIEW_ARG, true, true, false));
        assertNull(Capability.resolve(Position.BORROWED_VIEW_ARG, false, false, true));
        assertNull(Capability.resolve(Position.BORROWED_VIEW_ARG, true, false, true));
    }

    @Test
    public void axesFormattersAndQualTypeWorkCorrectly() {
        for (Mutability m : Mutability.values()) {
            for (Ownership o : Ownership.values()) {
                Capability c = Capability.of(m, o);
                assertEquals(m, c.mutability());
                assertEquals(o, c.ownership());
                assertEquals(m == Mutability.MUT, c.isMut());
                assertEquals(m == Mutability.CONST, c.isConst());
                assertEquals(o == Ownership.UNIQUE, c.isUnique());
                assertEquals(o == Ownership.BORROWED, c.isBorrowed());
                assertEquals(o == Ownership.SHARED, c.isShared());
                assertNotNull(c.display());
            }
        }
        assertEquals("const borrowed", CONST_BORROWED.display());
        assertEquals("mut borrowed", MUT_BORROWED.display());
        assertEquals("", CONST_BORROWED.surfacePrefixNonStored());
        assertEquals("mut ", MUT_BORROWED.surfacePrefixNonStored());
        assertEquals("shared ", CONST_SHARED.surfacePrefixNonStored());
        assertEquals("mut shared ", MUT_SHARED.surfacePrefixNonStored());
        assertEquals("unique ", CONST_UNIQUE.surfacePrefixNonStored());
        assertEquals("mut unique ", MUT_UNIQUE.surfacePrefixNonStored());

        assertEquals("", CONST_SHARED.surfacePrefixStored());
        assertEquals("mut ", MUT_SHARED.surfacePrefixStored());
        assertEquals("borrowed ", CONST_BORROWED.surfacePrefixStored());
        assertEquals("mut borrowed ", MUT_BORROWED.surfacePrefixStored());
        assertEquals("unique ", CONST_UNIQUE.surfacePrefixStored());
        assertEquals("mut unique ", MUT_UNIQUE.surfacePrefixStored());
        assertEquals(Ownership.BORROWED, Ownership.max(Ownership.UNIQUE, Ownership.BORROWED));
        assertEquals(Ownership.SHARED, Ownership.max(Ownership.SHARED, Ownership.UNIQUE));
        assertEquals(0, Ownership.UNIQUE.rank());
        assertEquals(1, Ownership.SHARED.rank());
        assertEquals(2, Ownership.BORROWED.rank());

        QualType qt = new QualType(Type.ANY, MUT_SHARED);
        assertSame(qt, qt.withType(Type.ANY));
        assertSame(qt, qt.withCapability(MUT_SHARED));
        assertEquals(new QualType(Type.STRING, MUT_SHARED), qt.withType(Type.STRING));
        assertEquals(new QualType(Type.ANY, CONST_BORROWED), qt.adaptThrough(CONST_BORROWED));
        assertEquals(new QualType(Type.ANY, CONST_SHARED), qt.adaptThrough(CONST_SHARED));
        assertEquals("mut shared any", qt.display());
        assertThrows(IllegalArgumentException.class, () -> new QualType(null, CONST_SHARED));
        assertThrows(IllegalArgumentException.class, () -> new QualType(Type.ANY, null));
    }

    @SuppressWarnings("unused")
    private interface GenericFixture<T> {
        List<? extends T> upperList();

        List<? super T> lowerList();

        List<?> unboundedList();

        List<List<T>> nestedList();

        T[] genericArray();

        List<T>[] genericListArray();
    }

    @Test
    public void javaCapabilityEnvPropagatesAcrossSupertypesWildcardsAndGenericArrays()
            throws Exception {
        // Null/empty guards
        assertTrue(JavaCapabilityEnv.build(null, List.of(MUT_SHARED)).isEmpty());
        assertTrue(JavaCapabilityEnv.build(ArrayList.class, null).isEmpty());
        assertTrue(JavaCapabilityEnv.build(ArrayList.class, List.of()).isEmpty());
        assertTrue(
                JavaCapabilityEnv.build(ArrayList.class, java.util.Collections.singletonList(null))
                        .isEmpty());
        assertTrue(JavaCapabilityEnv.build(String.class, List.of(MUT_SHARED)).isEmpty());

        // Supertype propagation: ArrayList<E> -> List<E> -> Collection<E> -> Iterable<E>
        Map<TypeVariable<?>, Capability> listEnv =
                JavaCapabilityEnv.build(ArrayList.class, List.of(MUT_SHARED));
        assertEquals(MUT_SHARED, listEnv.get(ArrayList.class.getTypeParameters()[0]));
        assertEquals(MUT_SHARED, listEnv.get(List.class.getTypeParameters()[0]));
        assertEquals(MUT_SHARED, listEnv.get(Iterable.class.getTypeParameters()[0]));

        // capOf guards and wildcards
        Map<TypeVariable<?>, Capability> env =
                JavaCapabilityEnv.build(GenericFixture.class, List.of(MUT_SHARED));
        assertNull(JavaCapabilityEnv.capOf(null, env));
        assertNull(JavaCapabilityEnv.capOf(String.class, env));
        assertNull(JavaCapabilityEnv.capOf(GenericFixture.class.getTypeParameters()[0], null));
        assertNull(JavaCapabilityEnv.capOf(GenericFixture.class.getTypeParameters()[0], Map.of()));

        Method upperM = GenericFixture.class.getMethod("upperList");
        Method lowerM = GenericFixture.class.getMethod("lowerList");
        Method unboundedM = GenericFixture.class.getMethod("unboundedList");
        Method nestedM = GenericFixture.class.getMethod("nestedList");
        Method arrM = GenericFixture.class.getMethod("genericArray");
        Method listArrM = GenericFixture.class.getMethod("genericListArray");

        java.lang.reflect.ParameterizedType upperPt =
                (java.lang.reflect.ParameterizedType) upperM.getGenericReturnType();
        java.lang.reflect.ParameterizedType lowerPt =
                (java.lang.reflect.ParameterizedType) lowerM.getGenericReturnType();
        java.lang.reflect.ParameterizedType unboundedPt =
                (java.lang.reflect.ParameterizedType) unboundedM.getGenericReturnType();
        assertEquals(MUT_SHARED, JavaCapabilityEnv.capOf(upperPt.getActualTypeArguments()[0], env));
        assertEquals(MUT_SHARED, JavaCapabilityEnv.capOf(lowerPt.getActualTypeArguments()[0], env));
        assertNull(JavaCapabilityEnv.capOf(unboundedPt.getActualTypeArguments()[0], env));

        // applyCaps guards
        Type listOfObj = new JavaInstanceType(List.class, List.of(Type.ANY));
        assertSame(listOfObj, JavaCapabilityEnv.applyCaps(listOfObj, null, env));
        assertSame(listOfObj, JavaCapabilityEnv.applyCaps(listOfObj, upperPt, null));
        assertSame(listOfObj, JavaCapabilityEnv.applyCaps(listOfObj, upperPt, Map.of()));
        assertNull(JavaCapabilityEnv.applyCaps(null, upperPt, env));

        // ParameterizedType + nullable + unchanged + nested
        Type updatedUpper = JavaCapabilityEnv.applyCaps(Type.nullable(listOfObj), upperPt, env);
        assertTrue(Type.containsNull(updatedUpper));
        JavaInstanceType unwrappedUpper = (JavaInstanceType) Type.withoutNull(updatedUpper);
        assertEquals(List.of(MUT_SHARED), unwrappedUpper.typeArgCapabilities());

        Type unchangedUnbounded = JavaCapabilityEnv.applyCaps(listOfObj, unboundedPt, env);
        assertSame(listOfObj, unchangedUnbounded);

        Type nestedBabble = new JavaInstanceType(List.class, List.of(listOfObj));
        Type updatedNested =
                JavaCapabilityEnv.applyCaps(nestedBabble, nestedM.getGenericReturnType(), env);
        JavaInstanceType outerJi = (JavaInstanceType) updatedNested;
        JavaInstanceType innerJi = (JavaInstanceType) outerJi.typeArguments().get(0);
        assertEquals(List.of(MUT_SHARED), innerJi.typeArgCapabilities());

        // Wildcard recursion at top-level applyCaps
        assertSame(
                Type.ANY,
                JavaCapabilityEnv.applyCaps(
                        Type.ANY, unboundedPt.getActualTypeArguments()[0], env));
        assertSame(
                Type.ANY,
                JavaCapabilityEnv.applyCaps(Type.ANY, lowerPt.getActualTypeArguments()[0], env));

        // GenericArrayType: direct T[] and nested List<T>[] (both non-null and nullable)
        Type arrType = new Type.Array(Type.ANY, CONST_SHARED);
        Type updatedArr =
                JavaCapabilityEnv.applyCaps(
                        Type.nullable(arrType), arrM.getGenericReturnType(), env);
        assertTrue(Type.containsNull(updatedArr));
        assertEquals(MUT_SHARED, ((Type.Array) Type.withoutNull(updatedArr)).elementCapability());

        // Unchanged GenericArrayType when capability already matches
        Type sameArr = new Type.Array(Type.ANY, MUT_SHARED);
        assertSame(sameArr, JavaCapabilityEnv.applyCaps(sameArr, arrM.getGenericReturnType(), env));

        // Nested GenericArrayType List<T>[]
        Type listArrType = new Type.Array(listOfObj, CONST_SHARED);
        Type updatedListArr =
                JavaCapabilityEnv.applyCaps(listArrType, listArrM.getGenericReturnType(), env);
        Type.Array updatedListArrTyped = (Type.Array) updatedListArr;
        assertEquals(
                List.of(MUT_SHARED),
                ((JavaInstanceType) updatedListArrTyped.element()).typeArgCapabilities());

        // Fallback when javaType doesn't match babbleType
        assertSame(Type.INT, JavaCapabilityEnv.applyCaps(Type.INT, String.class, env));
        assertNotNull(Set.of(env));
    }
}
