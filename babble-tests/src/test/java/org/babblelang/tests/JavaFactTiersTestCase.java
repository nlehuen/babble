package org.babblelang.tests;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodTypeDesc;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjuster;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntUnaryOperator;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.interop.AxiomData;
import org.babblelang.analysis.interop.AxiomDisproof;
import org.babblelang.analysis.interop.AxiomDumper;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.BytecodeEffectAnalyzer;
import org.babblelang.analysis.interop.JavaCallbackAnalyzer;
import org.babblelang.analysis.interop.JavaExactReturnAnalyzer;
import org.babblelang.analysis.interop.JavaImmutabilityAnalyzer;
import org.babblelang.analysis.model.EffectSet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Verified and trusted facts about Java, and axioms the bytecode disproves ({@code BIP054-I2}). */
public class JavaFactTiersTestCase {
    private static final String FACTS = JavaFactTiersTestCase.class.getName() + ".Facts";

    /** Bodies whose effects are certain, possible, or hidden behind a call. */
    public static class Facts {
        static int counter;
        static Object keptObject;
        public int field;
        public Facts next;

        public int alwaysWrites(int x) {
            field = x;
            return x;
        }

        public int sometimesWrites(int x) {
            if (x > 0) {
                field = x;
            }
            return x;
        }

        public int writesOnBothPaths(int x) {
            if (x > 0) {
                field = 1;
            } else {
                field = 2;
            }
            return x;
        }

        public final int writesThroughHelper(int x) {
            store(x);
            return x;
        }

        private void store(int x) {
            field = x;
        }

        public int writesThroughOpenCall(int x) {
            return alwaysWrites(x);
        }

        public int mayFailBeforeWriting(int[] xs) {
            try {
                int x = xs[0];
                field = x;
            } catch (RuntimeException e) {
                return -1;
            }
            return 0;
        }

        public static void writesParameter(Facts f) {
            f.field = 1;
        }

        public static void writesArray(int[] xs) {
            xs[0] = 1;
        }

        public static void writesSecondThroughHelper(long wide, Facts a, Facts b) {
            writesParameter(b);
        }

        public static int writesStatic(int x) {
            counter++;
            return x;
        }

        public static void keepsInStatic(Object o) {
            keptObject = o;
        }

        public static void keepsText(String s) {
            keptObject = s;
        }

        public static void keepsInParameter(Facts a, Facts b) {
            a.next = b;
        }

        public static int alwaysThrows(int x) {
            throw failure();
        }

        public static int alwaysThrowsThroughHelper(int x) {
            return alwaysThrows(x) + 1;
        }

        public static int loopsOrThrows(int x) {
            while (true) {
                if (x == 7) {
                    throw failure();
                }
            }
        }

        private static IllegalStateException failure() {
            return new IllegalStateException();
        }

        public static Object returnsNull(Object o) {
            return null;
        }

        public static Object returnsParameter(Object o) {
            return java.util.Objects.requireNonNull(o);
        }

        public static Object sometimesReturnsParameter(Object o) {
            return o instanceof String ? o : new Object();
        }

        public static int recurses(Facts f, int n) {
            if (n > 0) {
                return recurses(f, n - 1);
            }
            return n;
        }

        public static String joins(Object o) {
            return "<" + o + ">";
        }

        public static double trustedSquareRoot(double x) {
            return Math.sqrt(x);
        }

        public static int verifiedSum(int a, int b) {
            return Math.abs(a) + b;
        }
    }

    public static final class Immutable {
        public int field() {
            return 1;
        }
    }

    private static List<String> disproved(String member, String axiom) {
        BuiltinAxioms axioms =
                BuiltinAxioms.fromSource("axiom " + FACTS + "." + member + ": " + axiom, "t.ba");
        List<String> out = new ArrayList<>();
        axioms.registry()
                .loadPackage("org.babblelang.tests")
                .directMembers(Facts.class)
                .forEach(m -> out.addAll(AxiomDisproof.check(m, AxiomRegistry.standard(), null)));
        return out;
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "alwaysWrites | fn nothrow: int | without mut receiver, but it always runs putfield @.field",
                "writesThroughHelper | fn nothrow: int | without mut receiver, but it always runs putfield @.field in @.store",
                "writesParameter | fn nothrow: void | without mut parameter 1, but it always runs putfield @.field",
                "writesArray | fn: void | without mut parameter 1, but it always runs iastore",
                "writesSecondThroughHelper | fn: void | without mut parameter 3, but it always runs putfield @.field in @.writesParameter",
                "writesStatic | fn nothrow: int | without io, but it always runs putstatic @.counter",
                "keepsInStatic | fn nothrow: void | without io, but it always runs putstatic @.keptObject",
                "alwaysThrows | fn nothrow: int | nothrow, but it always throws (athrow)",
                "alwaysThrowsThroughHelper | fn nothrow: int | nothrow, but it always throws (athrow in @.alwaysThrows)",
                "returnsNull | fn nothrow: any! | non-null, but every path returns null",
                "returnsNull | fn ...: any! | non-null, but every path returns null",
                "returnsParameter | fn fresh: any! | fresh, but every path returns parameter 1",
            })
    public void certainEffectsDisproveAnAxiom(String member, String axiom, String reason) {
        List<String> found = disproved(member, axiom);
        String binary = Facts.class.getName();
        String expected =
                "axiom "
                        + binary
                        + "."
                        + member
                        + " is disproved by the bytecode: declared "
                        + reason.replace("@", binary);
        Assertions.assertTrue(found.contains(expected), found.toString());
    }

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                // Possible effects only.
                "sometimesWrites | fn nothrow: int",
                "mayFailBeforeWriting | fn nothrow: int",
                "loopsOrThrows | fn nothrow: int",
                "sometimesReturnsParameter | fn fresh: any!",
                "recurses | fn nothrow: int",
                // Each branch writes, but no single instruction runs on every path.
                "writesOnBothPaths | fn nothrow: int",
                // A subclass may override the callee.
                "writesThroughOpenCall | fn nothrow: int",
                // The axiom admits the effect.
                "alwaysWrites | fn mut: int",
                "writesStatic | fn io: int",
                "alwaysWrites | fn ...: int",
                "alwaysThrows | fn: int",
            })
    public void possibleOrAdmittedEffectsDisproveNothing(String member, String axiom) {
        Assertions.assertEquals(List.of(), disproved(member, axiom));
    }

    @Test
    public void keepingAnArgumentNeedsShared() {
        String kept = ", but it always runs putfield ";
        List<String> found = disproved("keepsInParameter", "fn: void");
        Assertions.assertEquals(2, found.size(), found.toString());
        Assertions.assertTrue(
                found.get(1).contains("without shared parameter 2" + kept), found.toString());
        Assertions.assertTrue(
                disproved("keepsInStatic", "fn: void")
                        .get(1)
                        .contains("without shared parameter 1"));
        // Keeping a string is harmless: only the write to the static field counts.
        Assertions.assertEquals(1, disproved("keepsText", "fn: void").size());
    }

    private static String member(Class<?> cls, AxiomRegistry axioms, String name) {
        String dump = AxiomDumper.dumpClass(cls, axioms);
        int def = dump.indexOf("    def " + name + ":");
        Assertions.assertTrue(def >= 0, dump);
        int start = dump.lastIndexOf("\n    def ", def - 2);
        String before = dump.substring(start < 0 ? dump.indexOf('\n') : start + 1, def);
        return start < 0 ? before : before.substring(before.indexOf('\n') + 1);
    }

    @Test
    public void factsProvedWithoutAxiomsAreVerified() {
        AxiomRegistry std = AxiomRegistry.standard();
        Assertions.assertTrue(
                member(Facts.class, std, "verifiedSum")
                        .endsWith(
                                "    # verified: no io, deterministic, nothrow, terminating, threadsafe\n"));
        // Math.sqrt is native: what rests on its axiom is trusted, although it is inferred.
        Assertions.assertTrue(
                member(Facts.class, std, "trustedSquareRoot")
                        .endsWith(
                                "    # trusted: no io, deterministic, nothrow, terminating, threadsafe\n"));
        // What an axiom adds to the proof stays trusted.
        String length = member(String.class, std, "length");
        Assertions.assertTrue(length.contains("# verified: no io, deterministic"), length);
        Assertions.assertTrue(
                length.contains("# trusted: nothrow, bounded result, foldable"), length);
    }

    @Test
    public void overridableAndInterfaceFactsSayWhenTheyHold() {
        AxiomRegistry std = AxiomRegistry.standard();
        String open = member(Facts.class, std, "sometimesWrites");
        Assertions.assertTrue(
                open.contains("# verified (only on an object built in the same function): "), open);
        Assertions.assertFalse(open.contains("# trusted"), open);
        String closed = member(Facts.class, std, "writesThroughHelper");
        Assertions.assertTrue(closed.contains("# verified: "), closed);
        String iface = member(java.util.Comparator.class, std, "compare");
        Assertions.assertTrue(iface.contains("# trusted (a subclass may override it): "), iface);
    }

    public record VerifiedRecord(int x, long y) {}

    public record TrustedDayRecord(java.time.DayOfWeek day, int count) {}

    public static final class CyclicImmutable {
        public final int head;
        public final CyclicImmutable tail;

        public CyclicImmutable(int head, CyclicImmutable tail) {
            this.head = head;
            this.tail = tail;
        }
    }

    public static final class NonFinalCache {
        private int cache;

        public int get() {
            return cache++;
        }
    }

    public static final class PublicMutableField {
        public int value;
    }

    public static final class AlwaysMutatesReceiver {
        public int value;

        public void bump() {
            value = 1;
        }
    }

    public static final class ArrayFieldClass {
        public final int[] items;

        public ArrayFieldClass(int[] items) {
            this.items = items;
        }
    }

    @SuppressWarnings("rawtypes")
    public static final class RawGenericFieldClass {
        public final Optional opt;

        public RawGenericFieldClass(Optional opt) {
            this.opt = opt;
        }
    }

    public static final class MutableTypeArgField {
        public final Optional<int[]> opt;

        public MutableTypeArgField(Optional<int[]> opt) {
            this.opt = opt;
        }
    }

    public static class GenericBase<U> {
        public final U value;

        public GenericBase(U value) {
            this.value = value;
        }
    }

    public static final class BadSub extends GenericBase<int[]> {
        public BadSub(int[] value) {
            super(value);
        }
    }

    public static final class LeaksThisInCtor {
        static LeaksThisInCtor LAST;
        public final int x;

        public LeaksThisInCtor(int x) {
            this.x = x;
            LAST = this;
        }
    }

    public static final class CallbackCases {
        static Runnable KEPT;

        public static void stores(Runnable r) {
            KEPT = r;
        }

        public static Runnable returns(Runnable r) {
            return r;
        }

        public static IntUnaryOperator wrapsAndReturns(IntUnaryOperator f) {
            return x -> f.applyAsInt(x) + 1;
        }

        public static int runsNow(IntUnaryOperator f) {
            return f.applyAsInt(42);
        }
    }

    public static class ExactReturnCases {
        public static List<Integer> freshList() {
            return new ArrayList<>();
        }

        public static List<Integer> maybeList(boolean flag) {
            return flag ? new ArrayList<>() : null;
        }

        public static List<Integer> mixedLists(boolean flag) {
            return flag ? new ArrayList<>() : new java.util.LinkedList<>();
        }

        public ExactReturnCases fluent() {
            return this;
        }
    }

    public static final class ExactReturnSub extends ExactReturnCases {}

    @Test
    public void classFactsAreVerifiedWhenStructurallyImmutable() {
        BuiltinAxioms axioms =
                BuiltinAxioms.fromSource(
                        "axiom "
                                + Immutable.class.getName().replace('$', '.')
                                + ": class immutable ()",
                        "t.ba");
        Assertions.assertTrue(
                AxiomDumper.dumpClass(Immutable.class, axioms.registry())
                        .startsWith("# verified: immutable\naxiom "));
        Assertions.assertTrue(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(VerifiedRecord.class, null));
        Assertions.assertTrue(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(CyclicImmutable.class, null));
        Assertions.assertTrue(JavaImmutabilityAnalyzer.isVerifiedImmutable(Integer.class, null));
        Assertions.assertTrue(JavaImmutabilityAnalyzer.isVerifiedImmutable(Optional.class, null));
        Assertions.assertTrue(JavaImmutabilityAnalyzer.isVerifiedImmutable(LocalDate.class, null));

        // DayOfWeek-field record is immutable with standard axioms (trusted), not verified empty.
        Assertions.assertFalse(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(TrustedDayRecord.class, null));
        Assertions.assertTrue(
                JavaImmutabilityAnalyzer.isImmutable(
                        TrustedDayRecord.class,
                        AxiomRegistry.standard(),
                        AxiomData.AxiomTable.EMPTY,
                        null));
        Assertions.assertTrue(
                AxiomDumper.dumpClass(TrustedDayRecord.class, AxiomRegistry.standard())
                        .startsWith("# trusted: immutable\naxiom "));

        // Unsound candidates must be rejected by structural immutability.
        Assertions.assertFalse(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(NonFinalCache.class, null));
        Assertions.assertFalse(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(ArrayFieldClass.class, null));
        Assertions.assertFalse(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(RawGenericFieldClass.class, null));
        Assertions.assertFalse(
                JavaImmutabilityAnalyzer.isImmutable(
                        MutableTypeArgField.class,
                        AxiomRegistry.standard(),
                        AxiomData.AxiomTable.EMPTY,
                        null));
        Assertions.assertFalse(JavaImmutabilityAnalyzer.isVerifiedImmutable(BadSub.class, null));
        Assertions.assertFalse(
                JavaImmutabilityAnalyzer.isVerifiedImmutable(LeaksThisInCtor.class, null));

        // Disproved class immutable axioms (BIP054-D5).
        BuiltinAxioms pubMut =
                BuiltinAxioms.fromSource(
                        "axiom "
                                + PublicMutableField.class.getName().replace('$', '.')
                                + ": class immutable ()",
                        "t.ba");
        AxiomData.ClassAxiom pubMutAx =
                pubMut.registry()
                        .loadPackage("org.babblelang.tests")
                        .directClassAxiom(PublicMutableField.class);
        Assertions.assertFalse(
                AxiomDisproof.checkClass(pubMutAx, AxiomRegistry.standard(), null).isEmpty());

        BuiltinAxioms alwaysMut =
                BuiltinAxioms.fromSource(
                        "axiom "
                                + AlwaysMutatesReceiver.class.getName().replace('$', '.')
                                + ": class immutable ()",
                        "t.ba");
        AxiomData.ClassAxiom alwaysMutAx =
                alwaysMut
                        .registry()
                        .loadPackage("org.babblelang.tests")
                        .directClassAxiom(AlwaysMutatesReceiver.class);
        Assertions.assertFalse(
                AxiomDisproof.checkClass(alwaysMutAx, AxiomRegistry.standard(), null).isEmpty());
    }

    @Test
    public void callbackLifetimesAndCallingDisproof() throws Exception {
        AxiomRegistry empty = AxiomRegistry.EMPTY;
        Assertions.assertEquals(
                Set.of(0),
                JavaCallbackAnalyzer.duringCallSamParams(
                        Optional.class.getMethod("map", Function.class), empty, null));
        Assertions.assertEquals(
                Set.of(0),
                JavaCallbackAnalyzer.duringCallSamParams(
                        LocalDate.class.getMethod("with", TemporalAdjuster.class), empty, null));
        Assertions.assertEquals(
                Set.of(0),
                JavaCallbackAnalyzer.duringCallSamParams(
                        String.class.getMethod("transform", Function.class), empty, null));
        Assertions.assertEquals(
                Set.of(1),
                JavaCallbackAnalyzer.duringCallSamParams(
                        Arrays.class.getMethod("setAll", int[].class, IntUnaryOperator.class),
                        empty,
                        null));
        Assertions.assertEquals(
                Set.of(0),
                JavaCallbackAnalyzer.duringCallSamParams(
                        CallbackCases.class.getMethod("runsNow", IntUnaryOperator.class),
                        empty,
                        null));

        // Retained, wrapped, returned, or parallel callbacks are NOT during-call.
        Assertions.assertEquals(
                Set.of(),
                JavaCallbackAnalyzer.duringCallSamParams(
                        IntUnaryOperator.class.getMethod("andThen", IntUnaryOperator.class),
                        empty,
                        null));
        Assertions.assertEquals(
                Set.of(),
                JavaCallbackAnalyzer.duringCallSamParams(
                        Arrays.class.getMethod(
                                "parallelSetAll", int[].class, IntUnaryOperator.class),
                        empty,
                        null));
        Assertions.assertEquals(
                Set.of(),
                JavaCallbackAnalyzer.duringCallSamParams(
                        Thread.class.getConstructor(Runnable.class), empty, null));
        Assertions.assertEquals(
                Set.of(),
                JavaCallbackAnalyzer.duringCallSamParams(
                        CallbackCases.class.getMethod("stores", Runnable.class), empty, null));
        Assertions.assertEquals(
                Set.of(),
                JavaCallbackAnalyzer.duringCallSamParams(
                        CallbackCases.class.getMethod("returns", Runnable.class), empty, null));
        Assertions.assertEquals(
                Set.of(),
                JavaCallbackAnalyzer.duringCallSamParams(
                        CallbackCases.class.getMethod("wrapsAndReturns", IntUnaryOperator.class),
                        empty,
                        null));

        // AxiomDumper labels Optional.map callback fact as verified.
        String optMap = member(Optional.class, AxiomRegistry.standard(), "map");
        Assertions.assertTrue(optMap.contains("callbacks run during the call"), optMap);
        Assertions.assertTrue(optMap.contains("# verified:"), optMap);

        // AxiomDisproof catches false calling axioms even with io.
        String cbName = CallbackCases.class.getName().replace('$', '.');
        for (String[] pair :
                new String[][] {
                    {"stores", "fn io calling r (r: java.lang.Runnable!): void"},
                    {"returns", "fn calling r (r: java.lang.Runnable!): java.lang.Runnable!"},
                    {
                        "wrapsAndReturns",
                        "fn calling f (f: java.util.function.IntUnaryOperator!): java.util.function.IntUnaryOperator!"
                    }
                }) {
            BuiltinAxioms bad =
                    BuiltinAxioms.fromSource(
                            "axiom " + cbName + "." + pair[0] + ": " + pair[1], "t.ba");
            List<String> msgs = new ArrayList<>();
            bad.registry()
                    .loadPackage("org.babblelang.tests")
                    .directMembers(CallbackCases.class)
                    .forEach(m ->
                            msgs.addAll(AxiomDisproof.check(m, AxiomRegistry.standard(), null)));
            Assertions.assertFalse(msgs.isEmpty(), pair[0] + " should be disproved");
        }
    }

    @Test
    public void exactReturnClassesAreProvenWhenUnique() throws Exception {
        Assertions.assertEquals(
                ArrayList.class,
                JavaExactReturnAnalyzer.exactReturnClass(
                        ExactReturnCases.class.getMethod("freshList"), false, null, null, null));
        Assertions.assertEquals(
                ArrayList.class,
                JavaExactReturnAnalyzer.exactReturnClass(
                        ExactReturnCases.class.getMethod("maybeList", boolean.class),
                        false,
                        null,
                        null,
                        null));
        Assertions.assertNull(
                JavaExactReturnAnalyzer.exactReturnClass(
                        ExactReturnCases.class.getMethod("mixedLists", boolean.class),
                        false,
                        null,
                        null,
                        null));
        Assertions.assertEquals(
                ExactReturnSub.class,
                JavaExactReturnAnalyzer.exactReturnClass(
                        ExactReturnCases.class.getMethod("fluent"),
                        true,
                        ExactReturnSub.class,
                        null,
                        null));
        Assertions.assertNull(
                JavaExactReturnAnalyzer.exactReturnClass(
                        ExactReturnCases.class.getMethod("fluent"), false, null, null, null));
    }

    @Test
    public void joiningAnObjectIntoAStringRunsItsToString() throws Exception {
        // javac 19+ calls String.valueOf(o), whose axiom is trusted.
        String joins = member(Facts.class, AxiomRegistry.standard(), "joins");
        Assertions.assertTrue(joins.contains("# trusted: no io"), joins);
        // Older class files leave o.toString() to StringConcatFactory.
        AxiomRegistry none = AxiomRegistry.EMPTY;
        Assertions.assertFalse(concatenates(Object.class, none).effects().isHermetic());
        Assertions.assertTrue(concatenates(String.class, none).effects().isHermetic());
        Assertions.assertTrue(concatenates(Integer.class, none).effects().isHermetic());
        Assertions.assertTrue(concatenates(int.class, none).effects().isHermetic());
        // With the axioms, both spellings get the same contract.
        AxiomRegistry std = AxiomRegistry.standard();
        EffectSet trusted = concatenates(Object.class, std).effects();
        Assertions.assertTrue(trusted.isHermetic());
        Assertions.assertFalse(trusted.isDeterministic());
        Assertions.assertFalse(trusted.isNothrow());
        Assertions.assertTrue(concatenates(String.class, std).effects().isDeterministic());
    }

    /** What is inferred of a method that concatenates its parameter as is. */
    private static BytecodeEffectAnalyzer.Result concatenates(
            Class<?> operand, AxiomRegistry axioms) throws Exception {
        ClassDesc type = operand.describeConstable().orElseThrow();
        ClassDesc owner = ClassDesc.of("Joins");
        DirectMethodHandleDesc concat =
                ConstantDescs.ofCallsiteBootstrap(
                        ClassDesc.of("java.lang.invoke.StringConcatFactory"),
                        "makeConcat",
                        ConstantDescs.CD_CallSite);
        MethodTypeDesc signature = MethodTypeDesc.of(ConstantDescs.CD_String, type);
        byte[] bytes =
                ClassFile.of()
                        .build(
                                owner,
                                cls ->
                                        cls.withMethodBody(
                                                "join",
                                                signature,
                                                ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                                code ->
                                                        code.loadLocal(TypeKind.from(type), 0)
                                                                .invokedynamic(
                                                                        DynamicCallSiteDesc.of(
                                                                                concat, "join",
                                                                                signature))
                                                                .areturn()));
        ClassLoader loader =
                new ClassLoader(JavaFactTiersTestCase.class.getClassLoader()) {
                    @Override
                    protected Class<?> findClass(String name) {
                        return defineClass(name, bytes, 0, bytes.length);
                    }

                    @Override
                    public InputStream getResourceAsStream(String name) {
                        return name.equals("Joins.class")
                                ? new ByteArrayInputStream(bytes)
                                : super.getResourceAsStream(name);
                    }
                };
        return BytecodeEffectAnalyzer.analyze(
                loader.loadClass("Joins").getMethod("join", operand), axioms, loader);
    }
}
