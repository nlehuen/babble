package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.babblelang.common.ClassShape;
import org.babblelang.effects.Effect;
import org.babblelang.runtime.jvm.CharRange;
import org.babblelang.runtime.jvm.ComparableRange;
import org.babblelang.runtime.jvm.DoubleRange;
import org.babblelang.runtime.jvm.IntRange;
import org.babblelang.runtime.jvm.LongRange;
import org.babblelang.runtime.jvm.Range;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Direct unit tests for the AST-free {@code BIP027-I5} cores: {@link ModalKindTable} (mode
 * crossing), the shallow modality of {@link Reachability.Origin}, the {@link Purity} lattice, and
 * the lowering of host registrations into axioms ({@link HostEffects.Registry}).
 */
public class ModalKindsAndPurityTestCase {

    // ---------------------------------------------------------------- ModalKindTable

    private static ModalKindTable table(Set<Class<?>> immutableClasses) {
        return new ModalKindTable(
                new ModalKindTable.Types() {
                    @Override
                    public boolean isJavaClassImmutable(Class<?> cls) {
                        return immutableClasses.contains(cls);
                    }

                    @Override
                    public Type memberType(TypeNode node, TypeNode.Member member) {
                        return Type.ERROR;
                    }

                    @Override
                    public Map<Type.TypeVar, Type> instanceEnv(Type.Instance instance) {
                        return Map.of();
                    }
                });
    }

    @Test
    public void testScalarsFrozenAndUnionsCrossEveryAxis() {
        ModalKindTable kinds = table(Set.of());
        for (Type t :
                List.of(
                        Type.INT,
                        Type.STRING,
                        Type.NULL,
                        new Type.Frozen(new Type.JavaInstance(StringBuilder.class)),
                        new Type.Union(List.of(Type.INT, Type.NULL)))) {
            Assertions.assertTrue(kinds.isDeeplyImmutable(t), t.toString());
            Assertions.assertTrue(kinds.crosses(t, ModalKindTable.Axis.PORTABILITY), t.toString());
        }
        Type mutable = new Type.JavaInstance(StringBuilder.class);
        Assertions.assertTrue(kinds.kindOf(mutable).isNever());
        Assertions.assertFalse(kinds.isDeeplyImmutable(new Type.Union(List.of(Type.INT, mutable))));
    }

    @Test
    public void testImmutableJavaClassDependsOnItsTypeArguments() {
        ModalKindTable kinds = table(Set.of(Map.Entry.class));
        Type sb = new Type.JavaInstance(StringBuilder.class);
        Assertions.assertTrue(
                kinds.isDeeplyImmutable(
                        new Type.JavaInstance(Map.Entry.class, List.of(Type.STRING, Type.INT))));
        Assertions.assertFalse(
                kinds.isDeeplyImmutable(
                        new Type.JavaInstance(Map.Entry.class, List.of(Type.STRING, sb))));
        // Raw: its type arguments are unknown.
        Assertions.assertFalse(kinds.isDeeplyImmutable(new Type.JavaInstance(Map.Entry.class)));

        // A type variable is a dependency, not a verdict: the kind crosses once it is
        // instantiated.
        Type.TypeVar k = new Type.TypeVar(new Type.SymbolId("Entry"), "K", 0);
        ModalKindTable.ModalKind kind =
                kinds.kindOf(new Type.JavaInstance(Map.Entry.class, List.of(k, Type.INT)));
        Assertions.assertFalse(kind.isNever());
        Assertions.assertEquals(Set.of(k), kind.deps());
        Assertions.assertFalse(kind.crossesUnconditionally(ModalKindTable.Axis.CONTENTION));
    }

    @Test
    public void testModalKindMeet() {
        Type.TypeVar a = new Type.TypeVar(new Type.SymbolId("P"), "A", 0);
        Type.TypeVar b = new Type.TypeVar(new Type.SymbolId("P"), "B", 1);
        ModalKindTable.ModalKind ka = ModalKindTable.ModalKind.dependingOn(Set.of(a));
        ModalKindTable.ModalKind kb = ModalKindTable.ModalKind.dependingOn(Set.of(b));
        Assertions.assertEquals(Set.of(a, b), ka.meet(kb).deps());
        Assertions.assertSame(ka, ka.meet(ModalKindTable.ModalKind.ALWAYS));
        Assertions.assertTrue(ka.meet(ModalKindTable.ModalKind.NEVER).isNever());
    }

    @Test
    public void testHasValueIdentity() {
        Type sb = new Type.JavaInstance(StringBuilder.class);
        Type.TypeVar tv = new Type.TypeVar(new Type.SymbolId("Box"), "T", 0);

        TypeNode topRec =
                new TypeNode(null, "TopRec", ClassShape.Kind.VALUE_CLASS, "TopRec", null, null);
        topRec.members.put("x", new TypeNode.Member("x", 0, 0, null, null, false, null));
        topRec.members.put(
                "m", new TypeNode.Member("m", ClassShape.METHOD, 1, null, null, false, null));

        TypeNode recSelf =
                new TypeNode(null, "Node", ClassShape.Kind.VALUE_CLASS, "Node", null, null);
        recSelf.members.put("v", new TypeNode.Member("v", 0, 0, null, null, false, null));
        recSelf.members.put("next", new TypeNode.Member("next", 0, 1, null, null, false, null));

        TypeNode genRec = new TypeNode(null, "Box", ClassShape.Kind.VALUE_CLASS, "Box", null, null);
        genRec.members.put("v", new TypeNode.Member("v", 0, 0, null, null, false, null));

        ScopeNode fnScope = new ScopeNode(ScopeNode.Kind.FUNCTION, null, null, null);
        TypeNode localRec =
                new TypeNode(
                        null, "LocalRec", ClassShape.Kind.VALUE_CLASS, "LocalRec", fnScope, null);
        localRec.members.put("x", new TypeNode.Member("x", 0, 0, null, null, false, null));

        TypeNode capRec =
                new TypeNode(null, "CapRec", ClassShape.Kind.VALUE_CLASS, "CapRec", null, null);
        capRec.members.put("x", new TypeNode.Member("x", 0, 0, null, null, false, null));

        TypeNode mutCls = new TypeNode(null, "Mut", ClassShape.Kind.CLASS, "Mut", null, null);
        TypeNode objNode = new TypeNode(null, "Obj", ClassShape.Kind.OBJECT, "Obj", null, null);
        TypeNode errRec =
                new TypeNode(null, "ErrRec", ClassShape.Kind.VALUE_CLASS, "ErrRec", null, null);
        errRec.members.put("x", new TypeNode.Member("x", 0, 0, null, null, false, null));

        Type.Instance recSelfInst = new Type.Instance(recSelf);
        Type.Instance genInt = new Type.Instance(genRec, List.of(Type.INT));
        Type.Instance genFrozenSb = new Type.Instance(genRec, List.of(new Type.Frozen(sb)));
        Type.Instance genOpen = new Type.Instance(genRec, List.of(tv));

        ModalKindTable kinds =
                new ModalKindTable(
                        new ModalKindTable.Types() {
                            @Override
                            public boolean isJavaClassImmutable(Class<?> cls) {
                                return cls == Optional.class || Range.class.isAssignableFrom(cls);
                            }

                            @Override
                            public Type memberType(TypeNode node, TypeNode.Member member) {
                                if (node == topRec || node == localRec || node == capRec) {
                                    return Type.INT;
                                }
                                if (node == recSelf) {
                                    return member.name.equals("v")
                                            ? Type.INT
                                            : new Type.Union(List.of(recSelfInst, Type.NULL));
                                }
                                if (node == genRec) {
                                    return tv;
                                }
                                return Type.ERROR;
                            }

                            @Override
                            public Map<Type.TypeVar, Type> instanceEnv(Type.Instance instance) {
                                if (instance == genInt) return Map.of(tv, Type.INT);
                                if (instance == genFrozenSb) return Map.of(tv, new Type.Frozen(sb));
                                return Map.of();
                            }

                            @Override
                            public boolean capturesEnclosing(TypeNode node) {
                                return node == capRec;
                            }
                        });
        kinds.setCaching(true);

        // Positive cases: scalars, null, primitive/value ranges, frozen value types, unions,
        // top-level/recursive/generic records with value-identity components.
        for (Type t :
                List.of(
                        Type.INT,
                        Type.DOUBLE,
                        Type.STRING,
                        Type.NULL,
                        new Type.Frozen(Type.STRING),
                        new Type.Frozen(new Type.Instance(topRec)),
                        new Type.Union(List.of(new Type.Instance(topRec), Type.NULL)),
                        new Type.JavaInstance(IntRange.class),
                        new Type.JavaInstance(LongRange.class),
                        new Type.JavaInstance(CharRange.class),
                        new Type.JavaInstance(DoubleRange.class),
                        new Type.JavaInstance(Range.class, List.of(Type.STRING)),
                        new Type.JavaInstance(ComparableRange.class, List.of(Type.STRING)),
                        new Type.Instance(topRec),
                        recSelfInst,
                        genInt)) {
            Assertions.assertTrue(kinds.hasValueIdentity(t), t.toString());
        }
        // Cache hit on second lookup
        Assertions.assertTrue(kinds.hasValueIdentity(new Type.Instance(topRec)));
        Assertions.assertFalse(kinds.hasValueIdentity(new Type.Instance(localRec)));

        // Negative cases: null/ERROR/NOTHING, TypeVar, frozen mutable ref, Optional, raw Range,
        // Range of mutable, local/capturing/error records, class, object, generic with frozen/open.
        for (Type t :
                List.of(
                        Type.ERROR,
                        Type.NOTHING,
                        tv,
                        new Type.Frozen(sb),
                        new Type.Union(List.of(Type.INT, sb)),
                        new Type.JavaInstance(Optional.class, List.of(Type.INT)),
                        new Type.JavaInstance(Range.class),
                        new Type.JavaInstance(ComparableRange.class, List.of(sb)),
                        new Type.Instance(localRec),
                        new Type.Instance(capRec),
                        new Type.Instance(mutCls),
                        new Type.Instance(objNode),
                        new Type.Instance(errRec),
                        genFrozenSb,
                        genOpen)) {
            Assertions.assertFalse(kinds.hasValueIdentity(t), t.toString());
        }
        Assertions.assertFalse(kinds.hasValueIdentity(null));
    }

    // ---------------------------------------------------------------- Shallow modality

    @Test
    public void testShallowModalityKeepsTheShellFreshAndFlattensOnEscape() {
        Reachability.Origin fresh = Reachability.Origin.ofUnique("xs", "xs", false);
        Assertions.assertTrue(fresh.unique);
        Assertions.assertTrue(fresh.localFresh());
        Assertions.assertTrue(fresh.owned());
        Assertions.assertFalse(fresh.hasElementTaint());

        // Storing a parameter's value into the fresh container: the shell stays owned, the element
        // is tracked.
        Reachability.Origin param = Reachability.Origin.ofParam(1, "p", false);
        Reachability.Origin filled = fresh.absorbElement(param);
        Assertions.assertFalse(filled.unique);
        Assertions.assertTrue(filled.localFresh());
        Assertions.assertTrue(filled.owned());
        Assertions.assertTrue(filled.params.isEmpty(), "the shell itself reaches no parameter");
        Assertions.assertTrue(filled.elements().params().get(1));

        // Reading, escaping, or joining with an unowned value flattens the elements into direct
        // provenance.
        Reachability.Origin flat = filled.flattenElements();
        Assertions.assertFalse(flat.localFresh());
        Assertions.assertTrue(flat.params.get(1));
        Reachability.Origin joined = filled.join(param);
        Assertions.assertFalse(joined.owned());
        Assertions.assertTrue(joined.params.get(1));

        // Two fresh shells join into a fresh shell whose elements reach both.
        Reachability.Origin other =
                Reachability.Origin.ofUnique("xs", "xs", false)
                        .absorbElement(Reachability.Origin.ofParam(2, "q", false));
        Reachability.Origin both = filled.join(other);
        Assertions.assertTrue(both.localFresh());
        BitSet expected = new BitSet();
        expected.set(1);
        expected.set(2);
        Assertions.assertEquals(expected, both.elements().params());
        Assertions.assertEquals(both, filled.join(other));
    }

    // ---------------------------------------------------------------- Purity lattice

    @Test
    public void testPurityLattice() {
        EffectSet pure =
                EffectSet.ofDeclared(
                        EnumSet.of(Effect.PURE, Effect.HERMETIC, Effect.DETERMINISTIC),
                        false,
                        true,
                        true);
        EffectSet vol =
                EffectSet.ofDeclared(EnumSet.of(Effect.PURE, Effect.HERMETIC), false, true, true);
        Assertions.assertEquals(Purity.PURE, Purity.of(pure, false));
        Assertions.assertEquals(
                Purity.CONTEXTUALLY_PURE, Purity.of(pure, new boolean[] {false, true}));
        Assertions.assertEquals(Purity.SIDE_EFFECT_FREE, Purity.of(vol, false));
        Assertions.assertEquals(Purity.CONTEXTUALLY_SIDE_EFFECT_FREE, Purity.of(vol, true));
        Assertions.assertEquals(Purity.IMPURE, Purity.of(EffectSet.IO_DECLARED, false));
        Assertions.assertEquals(Purity.IMPURE, Purity.of(EffectSet.EMPTY, false));

        Assertions.assertEquals(
                Purity.CONTEXTUALLY_SIDE_EFFECT_FREE,
                Purity.SIDE_EFFECT_FREE.join(Purity.CONTEXTUALLY_PURE));
        for (Purity p : Purity.values()) {
            Assertions.assertEquals(p, p.join(Purity.PURE));
            Assertions.assertEquals(Purity.IMPURE, p.join(Purity.IMPURE));
            Assertions.assertTrue(Purity.PURE.atLeastAsPureAs(p));
            Assertions.assertTrue(p.atLeastAsPureAs(Purity.IMPURE));
        }
        Assertions.assertFalse(Purity.SIDE_EFFECT_FREE.atLeastAsPureAs(Purity.CONTEXTUALLY_PURE));
        Assertions.assertTrue(
                Purity.PURE.mutatesNothing() && Purity.SIDE_EFFECT_FREE.mutatesNothing());
        Assertions.assertFalse(Purity.CONTEXTUALLY_PURE.mutatesNothing());
        Assertions.assertTrue(Purity.CONTEXTUALLY_PURE.isDeterministic());
        Assertions.assertFalse(Purity.SIDE_EFFECT_FREE.isDeterministic());
    }

    // ---------------------------------------------------------------- Host registrations as axioms

    public static final class Host {
        public static int calc(int x) {
            return x + 1;
        }

        public int bump(int x) {
            return x;
        }
    }

    @Test
    public void testHostRegistrationsLowerIntoAnAxiomTable() throws Exception {
        HostEffects.Registry registry = new HostEffects.Registry();
        Assertions.assertSame(
                HostEffects.DEFAULT, registry.toHostEffects(true, true, BuiltinAxioms.standard()));

        registry.assumeMethod(Host.class, "calc", Effect.PURE, Effect.NOTHROW);
        registry.assumeConstructor(Host.class, Effect.PURE);
        registry.markIO(Host.class);
        AxiomData.AxiomTable table =
                registry.toHostEffects(true, true, BuiltinAxioms.standard()).hostAxioms();
        List<AxiomData.MemberAxiom> members = table.directMembers(Host.class);
        Assertions.assertEquals(4, members.size(), members.toString());

        Method calc = Host.class.getMethod("calc", int.class);
        AxiomData.MemberAxiom named =
                AxiomData.lookupMethod(
                        Host.class,
                        "calc",
                        calc,
                        c -> table.directMembers(c).stream().filter(m -> !m.isWildcard()).toList());
        Assertions.assertNotNull(named);
        EffectChecker.JavaCallProfile profile = named.toProfile(calc);
        Assertions.assertEquals(Purity.PURE, profile.purity());
        Assertions.assertTrue(profile.explicitNothrow());

        // The class registration is an exact wildcard: it applies to the class's own methods.
        Method bump = Host.class.getMethod("bump", int.class);
        AxiomData.MemberAxiom wildcard =
                AxiomData.lookupMethod(
                        Host.class,
                        "bump",
                        bump,
                        c ->
                                table.directMembers(c).stream()
                                        .filter(AxiomData.MemberAxiom::isWildcard)
                                        .toList());
        Assertions.assertNotNull(wildcard);
        Assertions.assertTrue(wildcard.exact());
        Assertions.assertTrue(wildcard.toProfile(bump).effects().isIO());
        Assertions.assertNotNull(
                AxiomData.lookupConstructor(
                        Host.class, Host.class.getConstructor(), table::directMembers));

        // A later registration about the same target replaces the earlier one.
        registry.assumeMethod(Host.class, "calc", Effect.VOLATILE);
        AxiomData.AxiomTable replaced =
                registry.toHostEffects(true, true, BuiltinAxioms.standard()).hostAxioms();
        AxiomData.MemberAxiom volatileCalc =
                AxiomData.lookupMethod(
                        Host.class,
                        "calc",
                        calc,
                        c ->
                                replaced.directMembers(c).stream()
                                        .filter(m -> !m.isWildcard())
                                        .toList());
        Assertions.assertEquals(Purity.SIDE_EFFECT_FREE, volatileCalc.toProfile(calc).purity());

        Assertions.assertThrows(
                IllegalArgumentException.class, () -> registry.assumeClass(Host.class, Effect.MUT));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> registry.assumeConstructor(Host.class, Effect.MUT));
        Assertions.assertThrows(
                IllegalArgumentException.class,
                () -> registry.assumeMethod(Host.class, "calc", Effect.IO, Effect.PURE));
        Assertions.assertThrows(
                IllegalArgumentException.class, () -> registry.assumeMethod(Host.class, "calc"));
    }
}
