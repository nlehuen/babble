package org.babblelang.analysis;

import java.lang.reflect.Method;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.babblelang.analysis.effects.AliasHeap;
import org.babblelang.analysis.effects.AliasHeapModel;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.HostEffects;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.JavaCallProfile;
import org.babblelang.analysis.model.JavaInstanceType;
import org.babblelang.analysis.model.Purity;
import org.babblelang.analysis.model.SymbolId;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.model.TypeVar;
import org.babblelang.analysis.types.ModalKindTable;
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
 * crossing), the shallow modality of {@link AliasHeap}, the {@link Purity} lattice, and the
 * lowering of host registrations into axioms ({@link HostEffects.Registry}).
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
                    public Type memberType(TypeDescriptor node, TypeDescriptor.Member member) {
                        return Type.ERROR;
                    }

                    @Override
                    public Map<TypeVar, Type> instanceEnv(InstanceType instance) {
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
                        new Type.Union(List.of(Type.INT, Type.NULL)))) {
            Assertions.assertTrue(kinds.isDeeplyImmutable(t), t.toString());
            Assertions.assertTrue(kinds.crosses(t, ModalKindTable.Axis.PORTABILITY), t.toString());
        }
        Type mutable = new JavaInstanceType(StringBuilder.class);
        Assertions.assertTrue(kinds.kindOf(mutable).isNever());
        Assertions.assertFalse(kinds.isDeeplyImmutable(new Type.Union(List.of(Type.INT, mutable))));
    }

    @Test
    public void testImmutableJavaClassDependsOnItsTypeArguments() {
        ModalKindTable kinds = table(Set.of(Map.Entry.class));
        Type sb = new JavaInstanceType(StringBuilder.class);
        Assertions.assertTrue(
                kinds.isDeeplyImmutable(
                        new JavaInstanceType(Map.Entry.class, List.of(Type.STRING, Type.INT))));
        Assertions.assertFalse(
                kinds.isDeeplyImmutable(
                        new JavaInstanceType(Map.Entry.class, List.of(Type.STRING, sb))));
        // Raw: its type arguments are unknown.
        Assertions.assertFalse(kinds.isDeeplyImmutable(new JavaInstanceType(Map.Entry.class)));

        // A type variable is a dependency, not a verdict: the kind crosses once it is
        // instantiated.
        TypeVar k = new TypeVar(new SymbolId("Entry"), "K", 0);
        ModalKindTable.ModalKind kind =
                kinds.kindOf(new JavaInstanceType(Map.Entry.class, List.of(k, Type.INT)));
        Assertions.assertFalse(kind.isNever());
        Assertions.assertEquals(Set.of(k), kind.deps());
        Assertions.assertFalse(kind.crossesUnconditionally(ModalKindTable.Axis.CONTENTION));
    }

    @Test
    public void testModalKindMeet() {
        TypeVar a = new TypeVar(new SymbolId("P"), "A", 0);
        TypeVar b = new TypeVar(new SymbolId("P"), "B", 1);
        ModalKindTable.ModalKind ka = ModalKindTable.ModalKind.dependingOn(Set.of(a));
        ModalKindTable.ModalKind kb = ModalKindTable.ModalKind.dependingOn(Set.of(b));
        Assertions.assertEquals(Set.of(a, b), ka.meet(kb).deps());
        Assertions.assertSame(ka, ka.meet(ModalKindTable.ModalKind.ALWAYS));
        Assertions.assertTrue(ka.meet(ModalKindTable.ModalKind.NEVER).isNever());
    }

    @Test
    public void testHasValueIdentity() {
        Type sb = new JavaInstanceType(StringBuilder.class);
        TypeVar tv = new TypeVar(new SymbolId("Box"), "T", 0);

        TypeDescriptor topRec =
                new TypeDescriptor(
                        "TopRec", ClassShape.Kind.VALUE_CLASS, "TopRec", List.of(), true);
        topRec.members.put("x", new TypeDescriptor.Member("x", 0, 0, false, false));
        topRec.members.put("m", new TypeDescriptor.Member("m", ClassShape.METHOD, 1, false, false));

        TypeDescriptor recSelf =
                new TypeDescriptor("Node", ClassShape.Kind.VALUE_CLASS, "Node", List.of(), true);
        recSelf.members.put("v", new TypeDescriptor.Member("v", 0, 0, false, false));
        recSelf.members.put("next", new TypeDescriptor.Member("next", 0, 1, false, false));

        TypeDescriptor genRec =
                new TypeDescriptor("Box", ClassShape.Kind.VALUE_CLASS, "Box", List.of("T"), true);
        genRec.members.put("v", new TypeDescriptor.Member("v", 0, 0, false, false));

        TypeDescriptor localRec =
                new TypeDescriptor(
                        "LocalRec",
                        ClassShape.Kind.VALUE_CLASS,
                        "LocalRec",
                        List.of(),
                        true,
                        false);
        localRec.members.put("x", new TypeDescriptor.Member("x", 0, 0, false, false));

        TypeDescriptor capRec =
                new TypeDescriptor(
                        "CapRec", ClassShape.Kind.VALUE_CLASS, "CapRec", List.of(), true);
        capRec.members.put("x", new TypeDescriptor.Member("x", 0, 0, false, false));

        TypeDescriptor mutCls =
                new TypeDescriptor("Mut", ClassShape.Kind.CLASS, "Mut", List.of(), true);
        TypeDescriptor errRec =
                new TypeDescriptor(
                        "ErrRec", ClassShape.Kind.VALUE_CLASS, "ErrRec", List.of(), true);
        errRec.members.put("x", new TypeDescriptor.Member("x", 0, 0, false, false));

        InstanceType recSelfInst = new InstanceType(recSelf);
        InstanceType genInt = new InstanceType(genRec, List.of(Type.INT));
        InstanceType genSb = new InstanceType(genRec, List.of(sb));
        InstanceType genOpen = new InstanceType(genRec, List.of(tv));

        ModalKindTable kinds =
                new ModalKindTable(
                        new ModalKindTable.Types() {
                            @Override
                            public boolean isJavaClassImmutable(Class<?> cls) {
                                return cls == Optional.class || Range.class.isAssignableFrom(cls);
                            }

                            @Override
                            public Type memberType(
                                    TypeDescriptor node, TypeDescriptor.Member member) {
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
                            public Map<TypeVar, Type> instanceEnv(InstanceType instance) {
                                if (instance == genInt) return Map.of(tv, Type.INT);
                                if (instance == genSb) return Map.of(tv, sb);
                                return Map.of();
                            }

                            @Override
                            public boolean capturesEnclosing(TypeDescriptor node) {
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
                        new Type.Union(List.of(new InstanceType(topRec), Type.NULL)),
                        new JavaInstanceType(IntRange.class),
                        new JavaInstanceType(LongRange.class),
                        new JavaInstanceType(CharRange.class),
                        new JavaInstanceType(DoubleRange.class),
                        new JavaInstanceType(Range.class, List.of(Type.STRING)),
                        new JavaInstanceType(ComparableRange.class, List.of(Type.STRING)),
                        new InstanceType(topRec),
                        recSelfInst,
                        genInt)) {
            Assertions.assertTrue(kinds.hasValueIdentity(t), t.toString());
        }
        // Cache hit on second lookup
        Assertions.assertTrue(kinds.hasValueIdentity(new InstanceType(topRec)));
        Assertions.assertFalse(kinds.hasValueIdentity(new InstanceType(localRec)));

        // Negative cases: null/ERROR/NOTHING, TypeVar, frozen mutable ref, Optional, raw Range,
        // Range of mutable, local/capturing/error records, class, object, generic with frozen/open.
        for (Type t :
                List.of(
                        Type.ERROR,
                        Type.NOTHING,
                        tv,
                        new Type.Union(List.of(Type.INT, sb)),
                        new JavaInstanceType(Optional.class, List.of(Type.INT)),
                        new JavaInstanceType(Range.class),
                        new JavaInstanceType(ComparableRange.class, List.of(sb)),
                        new InstanceType(localRec),
                        new InstanceType(capRec),
                        new InstanceType(mutCls),
                        new InstanceType(errRec),
                        genSb,
                        genOpen)) {
            Assertions.assertFalse(kinds.hasValueIdentity(t), t.toString());
        }
        Assertions.assertFalse(kinds.hasValueIdentity(null));
    }

    // ---------------------------------------------------------------- Shallow modality

    @Test
    public void testShallowModalityKeepsTheShellFreshAndFlattensOnEscape() {
        AliasHeap h = AliasHeap.EMPTY.seedParam(1, false).seedParam(2, false);
        AliasHeapModel.AllocResult alloc =
                h.allocate(1, false, AliasHeapModel.Ownership.UNIQUE, null);
        h = alloc.heap();
        AliasHeapModel.ValueRef fresh = AliasHeapModel.ValueRef.of(alloc.allocatedNode());
        Assertions.assertTrue(h.isDeeplyUnique(fresh, Set.of()));
        Assertions.assertTrue(h.isOwnedShell(fresh));

        // Storing a parameter's value into the fresh container: the shell stays LOCAL_FRESH,
        // the element reaches param 1.
        AliasHeapModel.ValueRef param1 =
                AliasHeapModel.ValueRef.of(new AliasHeapModel.NodeId.Param(1));
        h = h.writeElement(fresh, null, param1, false, Set.of());
        Assertions.assertFalse(h.isDeeplyUnique(fresh, Set.of()));
        Assertions.assertTrue(h.isLocalFreshShell(fresh));
        Assertions.assertTrue(h.isOwnedShell(fresh));
        Assertions.assertTrue(
                h.owners(fresh.nodes(), true).params().isEmpty(),
                "the shell itself reaches no parameter");
        Assertions.assertTrue(h.exposes(fresh).params().get(1));

        // Deep reachability / escaping exposes the stored parameter.
        Assertions.assertTrue(h.owners(fresh.nodes(), false).params().get(1));
        AliasHeapModel.ValueRef joined = AliasHeapModel.ValueRef.join(fresh, param1);
        Assertions.assertFalse(h.isOwnedShell(joined));
        Assertions.assertTrue(h.owners(joined.nodes(), true).params().get(1));

        // Two fresh shells joined over the heap reach both parameters via elements.
        AliasHeap h2 = AliasHeap.EMPTY.seedParam(1, false).seedParam(2, false);
        AliasHeapModel.AllocResult alloc2 =
                h2.allocate(1, false, AliasHeapModel.Ownership.UNIQUE, null);
        h2 = alloc2.heap();
        AliasHeapModel.ValueRef fresh2 = AliasHeapModel.ValueRef.of(alloc2.allocatedNode());
        h2 =
                h2.writeElement(
                        fresh2,
                        null,
                        AliasHeapModel.ValueRef.of(new AliasHeapModel.NodeId.Param(2)),
                        false,
                        Set.of());
        AliasHeap both = AliasHeap.join(h, h2);
        Assertions.assertTrue(both.isOwnedShell(fresh));
        BitSet expected = new BitSet();
        expected.set(1);
        expected.set(2);
        Assertions.assertEquals(expected, both.exposes(fresh).params());
        Assertions.assertEquals(both, AliasHeap.join(h, h2));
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
                HostEffects.DEFAULT, registry.toHostEffects(true, true, AxiomRegistry.standard()));

        registry.assumeMethod(Host.class, "calc", Effect.PURE, Effect.NOTHROW);
        registry.assumeConstructor(Host.class, Effect.PURE);
        registry.markIO(Host.class);
        AxiomData.AxiomTable table =
                registry.toHostEffects(true, true, AxiomRegistry.standard()).hostAxioms();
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
        JavaCallProfile profile = named.toProfile(calc);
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
                registry.toHostEffects(true, true, AxiomRegistry.standard()).hostAxioms();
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
