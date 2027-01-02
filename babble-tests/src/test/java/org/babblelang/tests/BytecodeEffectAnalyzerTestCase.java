package org.babblelang.tests;

import java.lang.reflect.Method;
import org.babblelang.analysis.CuratedAxiomValidation;
import org.babblelang.analysis.interop.BytecodeEffectAnalyzer;
import org.babblelang.analysis.model.EffectSet;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** Tests for RM007 (BIP007-I3): opt-in ASM {@link BytecodeEffectAnalyzer}. */
public class BytecodeEffectAnalyzerTestCase {

    public static final class SampleHelpers {
        public static final int CONST_OFFSET = 10;
        public static int mutableCounter = 0;

        public static int pureAdd(int a, int b) {
            return a + b + CONST_OFFSET;
        }

        public static double trigHypot(double a, double b) {
            return Math.sqrt(a * a + b * b);
        }

        public static int intDiv(int a, int b) {
            return a / b;
        }

        public static int readsMutableStatic(int x) {
            return x + mutableCounter;
        }

        public static int writesMutableStatic(int x) {
            mutableCounter = x;
            return x;
        }

        public static synchronized int syncAdd(int a, int b) {
            return a + b;
        }

        public static int openDispatch(Object o) {
            return o.hashCode();
        }

        public static int loopSum(int n) {
            int s = 0;
            for (int i = 0; i < n; i++) {
                s += i;
            }
            return s;
        }

        public static int callsHelper(int a, int b) {
            return pureAdd(a, b) * 2;
        }
    }

    @Test
    public void testBytecodeAnalysisClassifiesClosedHelpers() throws Exception {
        Method pureAdd = SampleHelpers.class.getMethod("pureAdd", int.class, int.class);
        BytecodeEffectAnalyzer.Result rAdd = BytecodeEffectAnalyzer.analyze(pureAdd);
        Assertions.assertTrue(rAdd.effects().isPure());
        Assertions.assertTrue(rAdd.effects().isDeterministic());
        Assertions.assertTrue(rAdd.effects().isNothrow());
        Assertions.assertTrue(rAdd.effects().terminating());
        String suggestion = BytecodeEffectAnalyzer.suggestAxiom(pureAdd);
        Assertions.assertNotNull(suggestion);
        Assertions.assertTrue(suggestion.startsWith("axiom "), suggestion);
        Assertions.assertTrue(suggestion.contains("pure"), suggestion);
        Assertions.assertFalse(suggestion.contains("deterministic"), suggestion);
        Assertions.assertTrue(suggestion.contains("nothrow"), suggestion);

        // Seeded Math.sqrt intrinsic + transitive pure helper call
        EffectSet rTrig =
                BytecodeEffectAnalyzer.analyze(
                                SampleHelpers.class.getMethod(
                                        "trigHypot", double.class, double.class))
                        .effects();
        Assertions.assertTrue(rTrig.isPure());
        Assertions.assertTrue(rTrig.isDeterministic());
        Assertions.assertTrue(rTrig.isNothrow());

        EffectSet rTrans =
                BytecodeEffectAnalyzer.analyze(
                                SampleHelpers.class.getMethod("callsHelper", int.class, int.class))
                        .effects();
        Assertions.assertTrue(rTrans.isPure());
        Assertions.assertTrue(rTrans.isDeterministic());
        Assertions.assertTrue(rTrans.isNothrow());

        // Integer division drops nothrow but stays pure deterministic
        EffectSet rDiv =
                BytecodeEffectAnalyzer.analyze(
                                SampleHelpers.class.getMethod("intDiv", int.class, int.class))
                        .effects();
        Assertions.assertTrue(rDiv.isPure());
        Assertions.assertTrue(rDiv.isDeterministic());
        Assertions.assertFalse(rDiv.isNothrow());

        // Reading non-final static drops deterministic
        EffectSet rRead =
                BytecodeEffectAnalyzer.analyze(
                                SampleHelpers.class.getMethod("readsMutableStatic", int.class))
                        .effects();
        Assertions.assertTrue(rRead.isPure());
        Assertions.assertFalse(rRead.isDeterministic());

        // Writing static field drops pure, hermetic, deterministic
        EffectSet rWrite =
                BytecodeEffectAnalyzer.analyze(
                                SampleHelpers.class.getMethod("writesMutableStatic", int.class))
                        .effects();
        Assertions.assertFalse(rWrite.isPure());
        Assertions.assertFalse(rWrite.isHermetic());
        Assertions.assertFalse(rWrite.isDeterministic());

        // Synchronized drops pure/deterministic/nothrow
        EffectSet rSync =
                BytecodeEffectAnalyzer.analyze(
                                SampleHelpers.class.getMethod("syncAdd", int.class, int.class))
                        .effects();
        Assertions.assertFalse(rSync.isPure());
        Assertions.assertFalse(rSync.isDeterministic());

        // Open virtual dispatch without curated axiom drops pure/deterministic/nothrow;
        // with curated Object.hashCode it resolves through the curated axiom to pure volatile
        // (BIP019 §5.2).
        BytecodeEffectAnalyzer.Result rOpenEmpty =
                BytecodeEffectAnalyzer.analyze(
                        SampleHelpers.class.getMethod("openDispatch", Object.class),
                        org.babblelang.analysis.interop.AxiomRegistry.EMPTY);
        Assertions.assertFalse(rOpenEmpty.effects().isPure());
        Assertions.assertTrue(
                rOpenEmpty.reasons().stream().anyMatch(s -> s.contains("open dispatch")));
        BytecodeEffectAnalyzer.Result rOpenCurated =
                BytecodeEffectAnalyzer.analyze(
                        SampleHelpers.class.getMethod("openDispatch", Object.class),
                        org.babblelang.analysis.interop.AxiomRegistry.standard());
        Assertions.assertTrue(rOpenCurated.effects().isPure());
        Assertions.assertFalse(rOpenCurated.effects().isDeterministic());

        // Loop drops @TERMINATING while staying pure deterministic nothrow
        EffectSet rLoop =
                BytecodeEffectAnalyzer.analyze(SampleHelpers.class.getMethod("loopSum", int.class))
                        .effects();
        Assertions.assertTrue(rLoop.isPure());
        Assertions.assertTrue(rLoop.isDeterministic());
        Assertions.assertTrue(rLoop.isNothrow());
        Assertions.assertFalse(rLoop.terminating());
    }

    @Test
    public void testOptInEngineIntegration() throws Exception {
        String script =
                """
                def H = import("org.babblelang.tests").BytecodeEffectAnalyzerTestCase.SampleHelpers
                def f = fn nothrow (a: int, b: int): int -> ( H.pureAdd(a, b) )
                f(3, 4)
                """;
        BabbleScriptEngineFactory factory = new BabbleScriptEngineFactory();

        // On by default (BIP019 §5.1) -> succeeds automatically!
        BabbleScriptEngine defaultEngine = (BabbleScriptEngine) factory.getScriptEngine();
        Assertions.assertTrue(defaultEngine.isBytecodeEffectAnalysisEnabled());
        Assertions.assertEquals(17, defaultEngine.eval(script));
        defaultEngine.put("babble.mode", "compile");
        Assertions.assertEquals(17, defaultEngine.eval(script));

        // Explicitly disabled -> rejected because H.pureAdd is unannotated!
        BabbleScriptEngine disabled = (BabbleScriptEngine) factory.getScriptEngine();
        disabled.enableBytecodeEffectAnalysis(false);
        Assertions.assertFalse(disabled.isBytecodeEffectAnalysisEnabled());
        Assertions.assertThrows(Exception.class, () -> disabled.eval(script));
    }

    public static final class StatefulBox {
        public int value;
        public Object ref;

        public StatefulBox(int v) {
            this.value = v;
        }

        public int getValue() {
            return value;
        }

        public void setValue(int v) {
            this.value = v;
        }

        public void storeRef(Object o) {
            this.ref = o;
        }

        public StatefulBox freshCopy() {
            return new StatefulBox(this.value);
        }
    }

    @Test
    public void testValueLatticeInfersMutBorrowReadsAndNullness() throws Exception {
        BytecodeEffectAnalyzer.Result getRes =
                BytecodeEffectAnalyzer.analyze(StatefulBox.class.getMethod("getValue"));
        Assertions.assertTrue(getRes.effects().isPure());
        Assertions.assertTrue(getRes.effects().isDeterministic());
        Assertions.assertTrue(getRes.effects().isNothrow());
        Assertions.assertTrue(getRes.readsReceiver());
        Assertions.assertFalse(getRes.mutReceiver());
        Assertions.assertTrue(getRes.borrowReceiver());

        BytecodeEffectAnalyzer.Result setRes =
                BytecodeEffectAnalyzer.analyze(StatefulBox.class.getMethod("setValue", int.class));
        Assertions.assertTrue(setRes.effects().isHermetic());
        Assertions.assertFalse(setRes.effects().isPure());
        Assertions.assertTrue(setRes.mutReceiver());
        Assertions.assertTrue(setRes.borrowReceiver());

        BytecodeEffectAnalyzer.Result storeRes =
                BytecodeEffectAnalyzer.analyze(
                        StatefulBox.class.getMethod("storeRef", Object.class));
        Assertions.assertTrue(storeRes.effects().isHermetic());
        Assertions.assertTrue(storeRes.mutReceiver());
        Assertions.assertFalse(storeRes.borrowParams()[0]); // param stored in field -> shared!

        BytecodeEffectAnalyzer.Result copyRes =
                BytecodeEffectAnalyzer.analyze(StatefulBox.class.getMethod("freshCopy"));
        Assertions.assertTrue(copyRes.effects().isPure());
        Assertions.assertTrue(copyRes.returnNonNull());
        Assertions.assertTrue(copyRes.fresh());
        Assertions.assertTrue(copyRes.readsReceiver());
    }

    @Test
    public void testAxiomDumperProducesCanonicalOutput() {
        String dump =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        StatefulBox.class, org.babblelang.analysis.interop.AxiomRegistry.EMPTY);
        Assertions.assertTrue(
                dump.contains(
                        "axiom org.babblelang.tests.BytecodeEffectAnalyzerTestCase.StatefulBox: class ("),
                dump);
        Assertions.assertTrue(dump.contains("def getValue: fn nothrow (): int"), dump);
        Assertions.assertTrue(
                dump.contains("def setValue: fn mut nothrow shallow (p0: int): void"), dump);
        Assertions.assertTrue(
                dump.contains("def storeRef: fn mut nothrow shallow (p0: shared any?): void"),
                dump);
        Assertions.assertTrue(dump.contains("def freshCopy: fn nothrow fresh ():"), dump);
        // Output parses back cleanly and obeys §3.4 canonical order:
        Assertions.assertEquals(
                java.util.List.of(),
                CuratedAxiomValidation.checkCanonicalOrder(dump, "StatefulBox"));
    }

    @Test
    public void testGoldenDumpsForMathAndArrayList() throws Exception {
        String mathDump =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        Math.class, org.babblelang.analysis.interop.AxiomRegistry.standard());
        Assertions.assertTrue(
                mathDump.startsWith(
                        "# verified: immutable\naxiom java.lang.Math: class immutable static (\n"),
                mathDump);
        Assertions.assertTrue(
                mathDump.contains("def abs: fn nothrow idempotent foldable (p0: double): double"),
                mathDump);
        Assertions.assertTrue(
                mathDump.contains("def sqrt: fn nothrow foldable (p0: double): double"), mathDump);
        Assertions.assertTrue(
                mathDump.contains("def addExact: fn (p0: int, p1: int): int"), mathDump);
        Assertions.assertTrue(
                mathDump.contains("def ceilDiv: fn (p0: int, p1: int): int"), mathDump);
        Assertions.assertEquals(
                java.util.List.of(), CuratedAxiomValidation.checkCanonicalOrder(mathDump, "Math"));

        String listDump =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        java.util.ArrayList.class,
                        org.babblelang.analysis.interop.AxiomRegistry.standard());
        Assertions.assertTrue(
                listDump.startsWith("axiom java.util.ArrayList of E: class notnull (\n"), listDump);
        Assertions.assertTrue(listDump.contains("def clear: fn mut shallow (): void"), listDump);
        // Not nothrow: the curated Collection contract covers stale subList views (BIP032 J2)
        Assertions.assertTrue(listDump.contains("def isEmpty: fn (): bool"), listDump);
        Assertions.assertTrue(
                listDump.contains("def iterator: fn view (): java.util.Iterator! of any?"),
                listDump);
        Assertions.assertEquals(
                java.util.List.of(),
                CuratedAxiomValidation.checkCanonicalOrder(listDump, "ArrayList"));
    }

    /**
     * JDK 22+ constructors read Throwable.jfrTracing for JFR: the curated Throwable and Error
     * constructors keep exceptions nothrow on every JDK.
     */
    @Test
    public void testExceptionConstructorsIgnoreJfrTracing() {
        org.babblelang.analysis.BuiltinAxioms axioms =
                org.babblelang.analysis.BuiltinAxioms.standard();
        String arithmetic =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        ArithmeticException.class, axioms.registry());
        Assertions.assertTrue(arithmetic.contains("def new: fn nothrow fresh ()"), arithmetic);
        Assertions.assertTrue(
                arithmetic.contains("def new: fn nothrow (p0: shared string?)"), arithmetic);
        String linkage =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        LinkageError.class, axioms.registry());
        Assertions.assertTrue(
                linkage.contains("def new: fn nothrow (p0: shared string?)"), linkage);
        Assertions.assertTrue(
                linkage.contains(
                        "def new: fn nothrow (p0: shared string?, p1: shared java.lang.Throwable?)"),
                linkage);
        Assertions.assertFalse(arithmetic.contains("jfrTracing"), arithmetic);
        Assertions.assertFalse(linkage.contains("jfrTracing"), linkage);
    }

    @Test
    @ResourceLock(Resources.GLOBAL)
    public void testDumpAxiomsAndReportSwitches() throws Exception {
        String oldDump = System.getProperty("babble.dumpAxioms");
        String oldReport = System.getProperty("babble.axioms.report");
        java.io.PrintStream oldErr = System.err;
        java.io.ByteArrayOutputStream errBytes = new java.io.ByteArrayOutputStream();
        try {
            System.setProperty(
                    "babble.dumpAxioms",
                    "org.babblelang.tests.BytecodeEffectAnalyzerTestCase$StatefulBox");
            System.setProperty("babble.axioms.report", "true");
            System.setErr(new java.io.PrintStream(errBytes));

            org.babblelang.analysis.BuiltinAxioms custom =
                    org.babblelang.analysis.BuiltinAxioms.fromSource(
                            "axiom org.babblelang.tests.BytecodeEffectAnalyzerTestCase.StatefulBox: class (\n"
                                    + "    def getValue: fn (): int\n"
                                    + ")\n",
                            "test.ba");
            BabbleScriptEngine engine =
                    (BabbleScriptEngine) new BabbleScriptEngineFactory().getScriptEngine();
            engine.setBuiltinAxioms(custom);
            engine.put("babble.mode", "compile");
            Object res =
                    engine.eval(
                            """
                            def B = import("org.babblelang.tests").BytecodeEffectAnalyzerTestCase.StatefulBox
                            def f = fn (): int -> ( B(42).getValue() )
                            f()
                            """);
            Assertions.assertEquals(42, res);
            String err = errBytes.toString(java.nio.charset.StandardCharsets.UTF_8);
            Assertions.assertTrue(
                    err.contains(
                            "axiom org.babblelang.tests.BytecodeEffectAnalyzerTestCase.StatefulBox: class"),
                    err);
            Assertions.assertTrue(err.contains("Axiom report:"), err);
        } finally {
            System.setErr(oldErr);
            if (oldDump == null) System.clearProperty("babble.dumpAxioms");
            else System.setProperty("babble.dumpAxioms", oldDump);
            if (oldReport == null) System.clearProperty("babble.axioms.report");
            else System.setProperty("babble.axioms.report", oldReport);
        }
    }

    @Test
    public void testJavaBaseSimulationCompletesDeterministically() throws Exception {
        // BIP019 §2.2 / §5.1: analyzing core java.base classes with BytecodeEffectAnalyzer is
        // deterministic,
        // bounded, and never throws across repeated runs in different orders.
        java.util.List<Class<?>> classes =
                java.util.List.of(
                        Math.class,
                        StrictMath.class,
                        Integer.class,
                        Long.class,
                        Double.class,
                        Float.class,
                        String.class,
                        java.util.Objects.class,
                        java.util.ArrayList.class,
                        java.util.HashMap.class);
        java.util.Map<String, String> firstPass = new java.util.LinkedHashMap<>();
        for (Class<?> c : classes) {
            firstPass.put(
                    c.getName(),
                    org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                            c, org.babblelang.analysis.interop.AxiomRegistry.standard()));
        }
        // Reverse order must produce byte-for-byte identical dumps (determinism §5.1).
        for (int i = classes.size() - 1; i >= 0; i--) {
            Class<?> c = classes.get(i);
            String second =
                    org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                            c, org.babblelang.analysis.interop.AxiomRegistry.standard());
            Assertions.assertEquals(
                    firstPass.get(c.getName()),
                    second,
                    "Non-deterministic dump for " + c.getName());
        }
    }

    @Test
    public void testInferredEffectsOverlayAndRedundancyCheck() throws Exception {
        // BIP030: StringWriter.getBuffer has `fn ...: java.lang.StringBuffer!`; bytecode infers
        // `pure nothrow view`, curated nullness overlays `returnNonNull == true`, and bytecode
        // alone
        // cannot prove the `buf` field non-null so AxiomDumper prints `;; curated nullness,
        // inferred effects`.
        org.babblelang.analysis.BuiltinAxioms std =
                org.babblelang.analysis.BuiltinAxioms.standard();
        Method getBuffer = java.io.StringWriter.class.getMethod("getBuffer");
        BytecodeEffectAnalyzer.Result res =
                BytecodeEffectAnalyzer.analyze(getBuffer, std.registry());
        Assertions.assertTrue(res.effects().isPure());
        Assertions.assertTrue(res.effects().isNothrow());
        Assertions.assertTrue(res.view());
        Assertions.assertTrue(res.returnNonNull());

        org.babblelang.analysis.BuiltinAxioms swNonNull =
                org.babblelang.analysis.BuiltinAxioms.fromSource(
                        """
                        axiom java.io.StringWriter: class (
                            def getBuffer: fn ...: java.lang.StringBuffer!
                        )
                        """,
                        "sw_nonnull.ba");
        String swDump =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        java.io.StringWriter.class, swNonNull.registry());
        Assertions.assertTrue(
                swDump.contains(
                        "# curated nullness, inferred effects\n"
                                + "    # verified (only on an object built in the same function): no io, deterministic, nothrow, terminating, threadsafe, receiver not mutated, receiver not kept, result views the receiver\n"
                                + "    # trusted (only on an object built in the same function): non-null result\n"
                                + "    def getBuffer: fn nothrow view (): java.lang.StringBuffer!"),
                swDump);
        Assertions.assertEquals(
                java.util.List.of(),
                CuratedAxiomValidation.checkCanonicalOrder(swDump, "StringWriter"));

        // BIP030-D6: isAtLeastAsStrongAs must check curated nullness even for `io` and `...`
        // axioms.
        // 1. `fn ...: StatefulBox!` on freshCopy() IS proved non-null by bytecode (`new`) -> `;;
        // curated, inferred the same`.
        // 2. `fn io (): java.lang.StringBuffer!` on StringWriter.getBuffer() is NOT proved non-null
        // by bytecode -> `;; curated` (not `inferred the same`).
        org.babblelang.analysis.BuiltinAxioms freshCurated =
                org.babblelang.analysis.BuiltinAxioms.fromSource(
                        """
                        axiom org.babblelang.tests.BytecodeEffectAnalyzerTestCase.StatefulBox: class (
                            def freshCopy: fn ...: org.babblelang.tests.BytecodeEffectAnalyzerTestCase.StatefulBox!
                        )
                        """,
                        "fresh.ba");
        String freshDump =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        StatefulBox.class, freshCurated.registry());
        Assertions.assertTrue(
                freshDump.contains(
                        "# curated, inferred the same\n"
                                + "    # verified: no io, deterministic, nothrow, terminating, threadsafe, receiver not mutated, receiver not kept, fresh result, non-null result\n"
                                + "    def freshCopy: fn nothrow fresh ():"),
                freshDump);

        org.babblelang.analysis.BuiltinAxioms ioNonNull =
                org.babblelang.analysis.BuiltinAxioms.fromSource(
                        """
                        axiom java.io.StringWriter: class (
                            def getBuffer: fn io (): java.lang.StringBuffer!
                        )
                        """,
                        "io_nonnull.ba");
        String ioDump =
                org.babblelang.analysis.interop.AxiomDumper.dumpClass(
                        java.io.StringWriter.class, ioNonNull.registry());
        Assertions.assertTrue(
                ioDump.contains(
                        "# curated\n"
                                + "    # trusted (a subclass may override it): non-null result\n"
                                + "    def getBuffer: fn io (): java.lang.StringBuffer!"),
                ioDump);
        Assertions.assertFalse(
                ioDump.contains(
                        "# curated, inferred the same\n    # trusted (a subclass may override it): non-null result\n    def getBuffer:"),
                ioDump);
    }

    public static final class NothrowUpgradeHelpers {
        public static int constDivInt(int x) {
            return x / 3;
        }

        public static int constRemInt(int x) {
            return x % -5;
        }

        public static long constDivLong(long x) {
            return x / 7L;
        }

        public static int orNonZeroDiv(int x, int y) {
            return x / (y | 1);
        }

        public static int branchNonZeroMerge(int x, boolean flag) {
            int d = flag ? 2 : 3;
            return x / d;
        }

        public static int branchZeroMerge(int x, boolean flag) {
            int d = flag ? 2 : 0;
            return x / d;
        }

        public static String asStringOrNull(Object o) {
            if (o instanceof String) {
                return (String) o;
            }
            return null;
        }

        public static String earlyExitInstanceOf(Object o) {
            if (!(o instanceof String)) {
                return null;
            }
            return (String) o;
        }

        public static String reassignedBeforeCast(Object o, Object other) {
            if (o instanceof String) {
                o = other;
                return (String) o;
            }
            return null;
        }

        public static String unguardedCast(Object o) {
            return (String) o;
        }

        public static String disjunctionCast(Object a, Object b) {
            if (a instanceof String || b instanceof String) {
                return (String) a;
            }
            return null;
        }

        public static int caughtDivOrDefault(int a, int b) {
            try {
                return a / b;
            } catch (Throwable t) {
                return 0;
            }
        }

        public static int caughtSideEffectAndDiv(int a, int b) {
            try {
                SampleHelpers.mutableCounter = a;
                return a / b;
            } catch (Throwable t) {
                return 0;
            }
        }

        public static int caughtVolatileDiv(int a, int b) {
            try {
                return (a + SampleHelpers.mutableCounter) / b;
            } catch (Throwable t) {
                return 0;
            }
        }

        public static int caughtMutAndDiv(StatefulBox box, int b) {
            try {
                box.setValue(box.value / b);
                return 1;
            } catch (Throwable t) {
                return 0;
            }
        }

        public static int rethrownCatchAll(int a, int b) {
            try {
                return a / b;
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }

        public static int specificCatchNotCatchAll(int a, int b) {
            try {
                return a / b;
            } catch (ArithmeticException e) {
                return 0;
            }
        }

        public static int nestedCatchAll(int a, int b, int c) {
            try {
                return a / b;
            } catch (Throwable t) {
                try {
                    return a / c;
                } catch (Throwable t2) {
                    return 0;
                }
            }
        }
    }

    @Test
    public void testConstantNonZeroDivisorsPreserveNothrow() throws Exception {
        for (String name : java.util.List.of("constDivInt", "constRemInt")) {
            EffectSet eff =
                    BytecodeEffectAnalyzer.analyze(
                                    NothrowUpgradeHelpers.class.getMethod(name, int.class))
                            .effects();
            Assertions.assertTrue(eff.isPure(), name);
            Assertions.assertTrue(eff.isDeterministic(), name);
            Assertions.assertTrue(eff.isNothrow(), name);
        }
        EffectSet divLong =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod("constDivLong", long.class))
                        .effects();
        Assertions.assertTrue(divLong.isNothrow());

        EffectSet orDiv =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "orNonZeroDiv", int.class, int.class))
                        .effects();
        Assertions.assertTrue(orDiv.isNothrow());

        EffectSet mergeNonZero =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "branchNonZeroMerge", int.class, boolean.class))
                        .effects();
        Assertions.assertTrue(mergeNonZero.isNothrow());

        EffectSet mergeZero =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "branchZeroMerge", int.class, boolean.class))
                        .effects();
        Assertions.assertFalse(mergeZero.isNothrow());
    }

    @Test
    public void testInstanceOfGuardedCheckcastPreservesNothrow() throws Exception {
        EffectSet ifCast =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "asStringOrNull", Object.class))
                        .effects();
        Assertions.assertTrue(ifCast.isPure());
        Assertions.assertTrue(ifCast.isNothrow());

        EffectSet earlyExit =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "earlyExitInstanceOf", Object.class))
                        .effects();
        Assertions.assertTrue(earlyExit.isPure());
        Assertions.assertTrue(earlyExit.isNothrow());

        EffectSet reassigned =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "reassignedBeforeCast", Object.class, Object.class))
                        .effects();
        Assertions.assertFalse(reassigned.isNothrow());

        EffectSet unguarded =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "unguardedCast", Object.class))
                        .effects();
        Assertions.assertFalse(unguarded.isNothrow());

        EffectSet disj =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "disjunctionCast", Object.class, Object.class))
                        .effects();
        Assertions.assertFalse(disj.isNothrow());
    }

    @Test
    public void testCatchAllTryCatchRestoresNothrowWhilePreservingEffects() throws Exception {
        EffectSet caughtPure =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "caughtDivOrDefault", int.class, int.class))
                        .effects();
        Assertions.assertTrue(caughtPure.isPure());
        Assertions.assertTrue(caughtPure.isDeterministic());
        Assertions.assertTrue(caughtPure.isNothrow());

        EffectSet caughtIo =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "caughtSideEffectAndDiv", int.class, int.class))
                        .effects();
        Assertions.assertFalse(caughtIo.isHermetic());
        Assertions.assertFalse(caughtIo.isNothrow());

        EffectSet caughtVolatile =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "caughtVolatileDiv", int.class, int.class))
                        .effects();
        Assertions.assertTrue(caughtVolatile.isPure());
        Assertions.assertFalse(caughtVolatile.isDeterministic());
        Assertions.assertTrue(caughtVolatile.isNothrow());

        BytecodeEffectAnalyzer.Result caughtMut =
                BytecodeEffectAnalyzer.analyze(
                        NothrowUpgradeHelpers.class.getMethod(
                                "caughtMutAndDiv", StatefulBox.class, int.class));
        Assertions.assertTrue(caughtMut.effects().isHermetic());
        Assertions.assertFalse(caughtMut.effects().isPure());
        Assertions.assertTrue(caughtMut.mutParams()[0]);
        Assertions.assertTrue(caughtMut.effects().isNothrow());

        EffectSet rethrown =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "rethrownCatchAll", int.class, int.class))
                        .effects();
        Assertions.assertFalse(rethrown.isNothrow());

        EffectSet specific =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "specificCatchNotCatchAll", int.class, int.class))
                        .effects();
        Assertions.assertFalse(specific.isNothrow());

        EffectSet nested =
                BytecodeEffectAnalyzer.analyze(
                                NothrowUpgradeHelpers.class.getMethod(
                                        "nestedCatchAll", int.class, int.class, int.class))
                        .effects();
        Assertions.assertTrue(nested.isPure());
        Assertions.assertTrue(nested.isNothrow());
    }
}
