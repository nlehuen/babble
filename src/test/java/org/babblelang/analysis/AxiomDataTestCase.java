package org.babblelang.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.parser.BabbleParser;
import org.junit.jupiter.api.Test;

/**
 * Direct unit tests of {@link AxiomData}: parsing axiom declarations about fixture classes, then
 * the hierarchy lookup rules that pick the axiom governing a Java call ({@code
 * docs/design/bip019_refactoring-axioms.md} §3). The {@code .batest.md} corpus observes the outcome
 * of these rules through effect diagnostics; these tests pin the specificity order and the scope of
 * {@code exact} directly.
 */
public class AxiomDataTestCase {

    // ---------------------------------------------------------------- fixtures

    public interface Marker {
        int size();
    }

    public static class Base {
        public Base() {}

        public Base(int x) {}

        public int size() {
            return 0;
        }

        public String name(String s) {
            return s;
        }

        public String name(int i) {
            return "";
        }

        public static int make(int x) {
            return x;
        }
    }

    public static class Sub extends Base implements Marker {
        @Override
        public int size() {
            return 1;
        }

        public int extra(long v) {
            return 0;
        }
    }

    /** Inherits {@code size} and {@code extra} from {@link Sub} unchanged. */
    public static class Inheriting extends Sub {}

    /** Overrides {@link Sub#extra}, so {@code Sub}'s {@code exact} axiom does not reach it. */
    public static class Overriding extends Sub {
        @Override
        public int extra(long v) {
            return 2;
        }
    }

    private static final Map<String, Class<?>> FIXTURES =
            Map.of(
                    "fixture.Base", Base.class,
                    "fixture.Sub", Sub.class,
                    "fixture.Marker", Marker.class);

    private static final AxiomAnalyzer.ClassResolver RESOLVER =
            path -> FIXTURES.get(String.join(".", path));

    private static final String SOURCE =
            """
            axiom fixture.Base: class (
                def *: fn pure
                def name: fn (s: string?): string!
                def size: fn pure nothrow (): int
            ) static (
                def make: fn pure (x: int): int
                def new: fn shared
            )

            axiom fixture.Marker: class (
                def size: fn volatile (): int
            )

            axiom fixture.Sub: class exact notnull (
                def extra: fn mut (v: long): int
            )
            """;

    private static List<AxiomAnalyzer.ParsedAxiom> parseAll(String source, List<String> errors)
            throws Exception {
        BabbleParser.FileContext file = BabbleScriptEngine.parseSource(source, "axioms.ba");
        List<AxiomAnalyzer.ParsedAxiom> out = new ArrayList<>();
        for (BabbleParser.ExpressionContext expr : file.expression()) {
            out.add(
                    AxiomAnalyzer.parse(
                            (BabbleParser.AxiomExpressionContext) expr,
                            RESOLVER,
                            false,
                            (m, at) -> errors.add(m)));
        }
        return out;
    }

    private static AxiomData.AxiomTable table() throws Exception {
        List<String> errors = new ArrayList<>();
        AxiomData.Builder builder = new AxiomData.Builder();
        for (AxiomAnalyzer.ParsedAxiom p : parseAll(SOURCE, errors)) {
            builder.addClassAxiom(p.classAxiom());
        }
        assertEquals(List.of(), errors);
        return builder.build();
    }

    private static AxiomData.MemberAxiom lookup(
            AxiomData.AxiomTable t, Class<?> owner, String name, Method exact) {
        return AxiomData.lookupMethod(owner, name, exact, t::directMembers);
    }

    private static List<String> parseErrors(String source) throws Exception {
        List<String> errors = new ArrayList<>();
        parseAll(source, errors);
        return errors;
    }

    // ---------------------------------------------------------------- parsing

    @Test
    public void testParseClassAxiomSections() throws Exception {
        AxiomData.AxiomTable t = table();
        AxiomData.ClassAxiom base = t.directClassAxiom(Base.class);
        assertFalse(base.exact());
        assertFalse(base.nullMarked());
        AxiomData.ClassAxiom sub = t.directClassAxiom(Sub.class);
        assertTrue(sub.exact());
        assertTrue(sub.nullMarked());
        assertFalse(sub.immutable());
        assertTrue(sub.members().get(0).exact(), "members inherit the class's exact");

        List<AxiomData.MemberAxiom> members = t.directMembers(Base.class);
        assertEquals(5, members.size());
        AxiomData.MemberAxiom wildcard = members.get(0);
        assertTrue(wildcard.isWildcard());
        assertEquals(AxiomData.MemberKind.INSTANCE, wildcard.kind());
        assertFalse(wildcard.hasSignature());
        assertEquals(1, wildcard.intraClassRank());

        AxiomData.MemberAxiom name = members.get(1);
        assertEquals(List.of("Ljava/lang/String;"), name.paramDescriptors());
        assertEquals(3, name.intraClassRank());

        AxiomData.MemberAxiom make = members.get(3);
        assertEquals(AxiomData.MemberKind.STATIC, make.kind());
        assertEquals(List.of("I"), make.paramDescriptors());

        AxiomData.MemberAxiom ctor = members.get(4);
        assertTrue(ctor.isConstructor());
        assertEquals(2, ctor.intraClassRank());
        assertTrue(t.directMembers(Inheriting.class).isEmpty());
    }

    @Test
    public void testParseDiagnostics() throws Exception {
        assertEquals(
                List.of("Unknown class in axiom: fixture.Nope"),
                parseErrors("axiom fixture.Nope.size: fn pure (): int"));
        assertEquals(
                List.of("Unknown class in axiom: fixture.Nope"),
                parseErrors("axiom fixture.Nope: class ()"));
        assertTrue(
                parseErrors("axiom fixture.Base.size: fn pure mut (): int")
                        .contains(
                                "pure cannot be combined with mut or volatile in axiom: "
                                        + Base.class.getName()
                                        + ".size"));
        assertTrue(
                parseErrors("axiom fixture.Base.size: fn io nothrow (): int")
                        .contains(
                                "io cannot be combined with other effect modifiers in axiom: "
                                        + Base.class.getName()
                                        + ".size"));
        assertEquals(
                List.of(
                        "Constructor axiom new must be declared in static (...): "
                                + Base.class.getName()),
                parseErrors("axiom fixture.Base: class (\n    def new: fn shared\n)"));
        assertEquals(
                List.of("Axiom about a Babble name requires a signature: helper"),
                parseErrors("axiom helper: fn pure"));
    }

    @Test
    public void testReturnBoundModifiers() {
        assertNull(AxiomData.ReturnBound.NONE.keyword());
        assertEquals("nonneg", AxiomData.ReturnBound.NONNEG.keyword());
        assertEquals(
                IntBounds.positive(PrimitiveKind.LONG),
                AxiomData.ReturnBound.POSITIVE.toIntBounds(PrimitiveKind.LONG));
        assertEquals(
                IntBounds.nonZero(PrimitiveKind.INT),
                AxiomData.ReturnBound.NONZERO.toIntBounds(PrimitiveKind.INT));
        assertNull(AxiomData.ReturnBound.NONNEG.toIntBounds(PrimitiveKind.DOUBLE));
        assertNull(AxiomData.ReturnBound.NONE.toIntBounds(PrimitiveKind.INT));
        // Every bound keyword has a slot in the canonical effect-word order.
        for (AxiomData.ReturnBound b : AxiomData.ReturnBound.values()) {
            if (b.keyword() != null) {
                assertTrue(AxiomData.EFFECT_WORD_ORDER.contains(b.keyword()), b.keyword());
            }
        }
    }

    @Test
    public void testJvmDescriptors() {
        assertEquals("I", AxiomData.jvmDescriptor(int.class));
        assertEquals("[Ljava/lang/String;", AxiomData.jvmDescriptor(String[].class));
        assertEquals("Ljava/util/Map$Entry;", AxiomData.jvmDescriptor(Map.Entry.class));
    }

    // ---------------------------------------------------------------- hierarchy lookup

    @Test
    public void testSupertypesOrder() {
        assertEquals(
                List.of(Sub.class, Base.class, Object.class, Marker.class),
                AxiomData.supertypesOf(Sub.class));
        // Object's methods apply to interface receivers too.
        assertEquals(List.of(Marker.class, Object.class), AxiomData.supertypesOf(Marker.class));
        assertEquals(List.of(), AxiomData.supertypesOf(null));
    }

    @Test
    public void testNamedSignatureBeatsWildcardWithinAClass() throws Exception {
        AxiomData.AxiomTable t = table();
        Method size = Base.class.getMethod("size");
        AxiomData.MemberAxiom m = lookup(t, Base.class, "size", size);
        assertEquals("size", m.name());
        EffectChecker.JavaCallProfile profile = m.toProfile(size);
        assertEquals(Purity.PURE, profile.purity());
        assertTrue(profile.explicitNothrow());

        // No named axiom: the wildcard applies.
        assertTrue(
                lookup(t, Base.class, "hashCode", Base.class.getMethod("hashCode")).isWildcard());

        // The named axiom's signature does not match the int overload: wildcard again.
        assertEquals(
                "name",
                lookup(t, Base.class, "name", Base.class.getMethod("name", String.class)).name());
        assertTrue(
                lookup(t, Base.class, "name", Base.class.getMethod("name", int.class))
                        .isWildcard());

        // The instance wildcard does not cover static methods; the static section does.
        AxiomData.MemberAxiom make =
                lookup(t, Base.class, "make", Base.class.getMethod("make", int.class));
        assertEquals("make", make.name());
        assertEquals(AxiomData.MemberKind.STATIC, make.kind());

        assertNull(lookup(t, null, "size", null));
        assertNull(lookup(t, Base.class, null, null));
    }

    @Test
    public void testSuperclassAxiomBeatsUnrelatedInterface() throws Exception {
        AxiomData.AxiomTable t = table();
        // Sub has no size axiom; Base (a class) wins over Marker (an interface).
        AxiomData.MemberAxiom m = lookup(t, Sub.class, "size", Sub.class.getMethod("size"));
        assertSame(Base.class, m.ownerClass());
        assertEquals("size", m.name());

        // Through the interface type alone, Marker's axiom is the most specific.
        AxiomData.MemberAxiom viaMarker = lookup(t, Marker.class, "size", null);
        assertSame(Marker.class, viaMarker.ownerClass());
        assertTrue(viaMarker.effects().isVolatile());
    }

    @Test
    public void testExactAxiomsDoNotReachOverridingSubclasses() throws Exception {
        AxiomData.AxiomTable t = table();
        Method subExtra = Sub.class.getMethod("extra", long.class);
        AxiomData.MemberAxiom own = lookup(t, Sub.class, "extra", subExtra);
        assertSame(Sub.class, own.ownerClass());
        assertTrue(own.mutReceiver());

        // Inherited unchanged: the method is still Sub's, so its exact axiom applies.
        Method inherited = Inheriting.class.getMethod("extra", long.class);
        assertSame(Sub.class, inherited.getDeclaringClass());
        assertSame(Sub.class, lookup(t, Inheriting.class, "extra", inherited).ownerClass());

        // Overridden: Sub's exact axiom is skipped and Base's (non-exact) wildcard applies.
        Method overridden = Overriding.class.getMethod("extra", long.class);
        AxiomData.MemberAxiom fallback = lookup(t, Overriding.class, "extra", overridden);
        assertSame(Base.class, fallback.ownerClass());
        assertTrue(fallback.isWildcard());

        // By name only, a subclass never sees an exact axiom of its superclass.
        assertTrue(lookup(t, Inheriting.class, "extra", null).isWildcard());
    }

    @Test
    public void testConstructorsAreNeverInherited() throws Exception {
        AxiomData.AxiomTable t = table();
        assertTrue(
                AxiomData.lookupConstructor(
                                Base.class, Base.class.getConstructor(int.class), t::directMembers)
                        .isConstructor());
        assertNotNull(AxiomData.lookupConstructor(Base.class, null, t::directMembers));
        assertNull(
                AxiomData.lookupConstructor(
                        Sub.class, Sub.class.getConstructor(), t::directMembers));
        assertNull(AxiomData.lookupConstructor(null, null, t::directMembers));
    }

    @Test
    public void testInheritedContractsForBabbleOverrides() throws Exception {
        AxiomData.AxiomTable t = table();
        AxiomData.MemberAxiom size =
                AxiomData.lookupInheritedContract(
                        List.of(Marker.class), "size", 0, t::directMembers);
        assertSame(Marker.class, size.ownerClass());
        assertNull(
                AxiomData.lookupInheritedContract(
                        List.of(Marker.class), "size", 1, t::directMembers),
                "arity mismatch");
        // Wildcards, static members, and exact axioms are not contracts.
        assertNull(
                AxiomData.lookupInheritedContract(
                        List.of(Base.class), "hashCode", 0, t::directMembers));
        assertNull(
                AxiomData.lookupInheritedContract(
                        List.of(Base.class), "make", 1, t::directMembers));
        assertNull(
                AxiomData.lookupInheritedContract(
                        List.of(Sub.class), "extra", 1, t::directMembers));
        assertNull(AxiomData.lookupInheritedContract(List.of(), "size", 0, t::directMembers));
    }

    @Test
    public void testClassFlagsRespectExact() throws Exception {
        AxiomData.AxiomTable t = table();
        assertTrue(
                AxiomData.lookupClassFlag(
                        Sub.class, t::directClassAxiom, AxiomData.ClassAxiom::nullMarked));
        assertFalse(
                AxiomData.lookupClassFlag(
                        Inheriting.class, t::directClassAxiom, AxiomData.ClassAxiom::nullMarked),
                "exact class flags stop at the class itself");
        assertFalse(
                AxiomData.lookupClassFlag(
                        Base.class, t::directClassAxiom, AxiomData.ClassAxiom::nullMarked));
        assertFalse(
                AxiomData.lookupClassFlag(
                        null, t::directClassAxiom, AxiomData.ClassAxiom::nullMarked));
    }

    // ---------------------------------------------------------------- tables

    @Test
    public void testBuilderDetectsConflictingMembers() throws Exception {
        AxiomData.Builder builder = new AxiomData.Builder();
        List<String> errors = new ArrayList<>();
        for (AxiomAnalyzer.ParsedAxiom p : parseAll(SOURCE, errors)) {
            builder.addClassAxiom(p.classAxiom());
        }
        assertTrue(builder.hasClassAxiom(Base.class));
        assertFalse(builder.hasClassAxiom(Inheriting.class));

        List<AxiomAnalyzer.ParsedAxiom> candidates =
                parseAll(
                        """
                        axiom fixture.Base.size: fn volatile (): int
                        axiom fixture.Base.size: fn volatile
                        axiom fixture.Base.name: fn volatile (i: int): string!
                        axiom fixture.Marker.other: fn volatile (): int
                        """,
                        errors);
        assertEquals(List.of(), errors);
        assertTrue(builder.hasMemberConflict(candidates.get(0).memberAxiom()));
        assertFalse(builder.hasMemberConflict(candidates.get(1).memberAxiom()), "no signature");
        assertFalse(builder.hasMemberConflict(candidates.get(2).memberAxiom()), "other overload");
        assertFalse(builder.hasMemberConflict(candidates.get(3).memberAxiom()), "other name");
    }

    @Test
    public void testMergeOverPrefersTheNewerTable() throws Exception {
        AxiomData.AxiomTable base = table();
        assertSame(base, base.mergeOver(AxiomData.AxiomTable.EMPTY));
        assertSame(base, AxiomData.AxiomTable.EMPTY.mergeOver(base));
        assertTrue(AxiomData.AxiomTable.EMPTY.isEmpty());

        List<String> errors = new ArrayList<>();
        AxiomData.Builder newer = new AxiomData.Builder();
        newer.addMemberAxiom(
                parseAll("axiom fixture.Base.size: fn volatile (): int", errors)
                        .get(0)
                        .memberAxiom());
        assertEquals(List.of(), errors);
        AxiomData.AxiomTable merged = base.mergeOver(newer.build());

        // Newer entries come first, so they win ties of equal specificity.
        List<AxiomData.MemberAxiom> members = merged.directMembers(Base.class);
        assertEquals(6, members.size());
        assertTrue(members.get(0).effects().isVolatile());
        AxiomData.MemberAxiom size =
                lookup(merged, Base.class, "size", Base.class.getMethod("size"));
        assertTrue(size.effects().isVolatile());
        assertSame(base.directClassAxiom(Sub.class), merged.directClassAxiom(Sub.class));
    }

    @Test
    public void testUnorderedAndAliasesElementsAxioms() throws Exception {
        assertTrue(AxiomData.CLASS_WORD_ORDER.contains("unordered"));
        assertTrue(AxiomData.EFFECT_WORD_ORDER.contains("aliasesElements"));

        List<String> errors = new ArrayList<>();
        List<AxiomAnalyzer.ParsedAxiom> parsed =
                parseAll(
                        """
                        axiom fixture.Base: class exact unordered (
                            def name: fn ... aliasesElements (s: string?): string!
                        ) static (
                            def make: fn ... fresh (x: int): int
                        )
                        """,
                        errors);
        assertEquals(List.of(), errors);
        AxiomData.ClassAxiom cls = parsed.get(0).classAxiom();
        assertTrue(cls.unordered());
        assertTrue(cls.exact());
        assertTrue(cls.members().get(0).aliasesElements());
        assertTrue(cls.members().get(0).inferredEffects());
        assertTrue(cls.members().get(1).fresh());
        assertTrue(cls.members().get(1).inferredEffects());

        AxiomData.Builder builder = new AxiomData.Builder();
        builder.addClassAxiom(cls);
        AxiomData.AxiomTable t = builder.build();
        assertTrue(
                AxiomData.lookupClassFlag(
                        Base.class, t::directClassAxiom, AxiomData.ClassAxiom::unordered));
        assertFalse(
                AxiomData.lookupClassFlag(
                        Sub.class, t::directClassAxiom, AxiomData.ClassAxiom::unordered),
                "exact unordered does not propagate to subclasses");

        assertTrue(
                parseErrors("axiom fixture.Base: class unordered unordered ()")
                        .contains("Duplicate axiom class modifier: unordered"));
        assertTrue(
                parseErrors("axiom fixture.Base.size: fn io aliasesElements (): int")
                        .contains(
                                "io cannot be combined with other effect modifiers in axiom: "
                                        + Base.class.getName()
                                        + ".size"));
    }
}
