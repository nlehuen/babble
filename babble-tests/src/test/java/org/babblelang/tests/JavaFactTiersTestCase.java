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
import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.BuiltinAxioms;
import org.babblelang.analysis.interop.AxiomDisproof;
import org.babblelang.analysis.interop.AxiomDumper;
import org.babblelang.analysis.interop.AxiomRegistry;
import org.babblelang.analysis.interop.BytecodeEffectAnalyzer;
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

    /** An axiom may call it immutable, but an array field proves nothing. */
    public static final class Immutable {
        final int[] data = {1};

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

    @Test
    public void unprovedClassFactsAreTrusted() {
        BuiltinAxioms axioms =
                BuiltinAxioms.fromSource(
                        "axiom "
                                + Immutable.class.getName().replace('$', '.')
                                + ": class immutable ()",
                        "t.ba");
        Assertions.assertTrue(
                AxiomDumper.dumpClass(Immutable.class, axioms.registry())
                        .startsWith("# trusted: immutable\naxiom "));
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
