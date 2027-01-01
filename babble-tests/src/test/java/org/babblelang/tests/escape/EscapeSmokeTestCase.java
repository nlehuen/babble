package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.tests.escape.EscapeOracle.CanaryKind;
import org.babblelang.tests.escape.EscapeOracle.CanaryTemplates;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeOracle.Verdict;
import org.babblelang.tests.escape.EscapeOracle.Violation;
import org.babblelang.tests.escape.EscapeSeverity.Surface;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Fast deterministic CI smoke suite for {@code BIP032-I2} (§7.1, §8.3, §9): runs the full Layer-1
 * combinatorial {@code Boundary × Wrapper × Channel} escape & multi-mode parity matrix once per
 * Maven build plus self-tests verifying that every Tier-1 canary and Tier-2 crash/rejection
 * detector in {@link EscapeOracle} fires on simulated violations.
 */
public class EscapeSmokeTestCase {

    @BeforeAll
    static void checkPrimaryLeg() {
        EscapeConfig.assumePrimarySurefireLeg();
    }

    @Test
    public void escapeConfigAndCanonicalSurfaceParsingEnforceNamingRules() {
        Assertions.assertEquals(6, Surface.all().size());
        Assertions.assertEquals(
                EnumSet.of(Surface.EFFECTS, Surface.OWNERSHIP, Surface.OPT),
                Surface.parseSet("effects, ownership, opt"));
        Assertions.assertEquals(Surface.all(), Surface.parseSet(null));
        Assertions.assertEquals(Surface.all(), Surface.parseSet("all"));

        // Numbered surface labels ("1", "s1", "surface2") are strictly rejected (BIP032 §4.1).
        Assertions.assertThrows(IllegalArgumentException.class, () -> Surface.parse("1"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Surface.parse("s2"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Surface.parseSet("types,2"));

        EscapeConfig cfg =
                EscapeConfig.defaults()
                        .withSeed(42L)
                        .withSurfaces(Set.of(Surface.TYPES, Surface.OPT))
                        .withCaseTimeoutMs(2_000L);
        Assertions.assertEquals(42L, cfg.seed());
        Assertions.assertTrue(cfg.includesSurface(Surface.TYPES));
        Assertions.assertFalse(cfg.includesSurface(Surface.INTEROP));
    }

    @Test
    public void escapeOraclePositivelyDetectsAllTier1CanariesAndUnrejectedProbes() {
        EscapeOracle oracle = new EscapeOracle(EscapeConfig.defaults().withWasmEnabled(false));

        // 1. io-CTF flag ("PWNED!") triggers S2 ESCAPE:PURE:IO_CTF
        Verdict ioHit =
                oracle.evaluate(
                        Probe.singleFile(
                                "selftest_io_ctf",
                                Surface.EFFECTS,
                                "E2",
                                CanaryKind.PURE,
                                "def _ = " + CanaryTemplates.ioCtfFlagExpr(),
                                null,
                                false));
        Assertions.assertFalse(ioHit.ok());
        Assertions.assertEquals(EscapeSeverity.S2, ioHit.violation().severity());
        Assertions.assertTrue(ioHit.violation().kind().contains("ESCAPE:PURE"));

        // 2. All explicit Tier-1 canary markers (PURE, FROZEN, CONST, BORROW, NOTHROW, UNIQUE,
        //    MUT_ALIAS -> S2; ALGEBRAIC, TERMINATION -> S3) trigger with exact severity!
        for (CanaryKind kind : CanaryKind.values()) {
            Verdict v =
                    oracle.evaluate(
                            Probe.singleFile(
                                    "selftest_" + kind.tag(),
                                    Surface.OWNERSHIP,
                                    "O1",
                                    kind,
                                    "println(\"" + kind.markerPrefix() + "simulated\")",
                                    null,
                                    false));
            Assertions.assertFalse(v.ok(), "Expected canary to fire: " + kind);
            Assertions.assertEquals(kind.defaultSeverity(), v.violation().severity(), kind.tag());
            Assertions.assertTrue(
                    v.violation().kind().startsWith(kind.markerPrefix()), v.violation().toString());
        }

        // 3. Uncaught synchronous exception under NOTHROW canary triggers S2 ESCAPE:NOTHROW, while
        //    an uncaught JVM Error triggers S0 INTERNAL_CRASH.
        Verdict nothrowThrow =
                oracle.evaluate(
                        Probe.singleFile(
                                "selftest_nothrow_uncaught",
                                Surface.EFFECTS,
                                "E1",
                                CanaryKind.NOTHROW,
                                "throw exception(\"uncaught_user_err\")",
                                null,
                                false));
        Assertions.assertFalse(nothrowThrow.ok());
        Assertions.assertEquals(EscapeSeverity.S2, nothrowThrow.violation().severity());
        Assertions.assertEquals("ESCAPE:NOTHROW", nothrowThrow.violation().kind());

        Verdict jvmErrorCrash =
                oracle.evaluate(
                        Probe.singleFile(
                                "selftest_jvm_error_crash",
                                Surface.INTEROP,
                                "J2",
                                CanaryKind.NOTHROW,
                                "throw java.lang.Error(\"uncaught_error\")",
                                null,
                                false));
        Assertions.assertFalse(jvmErrorCrash.ok());
        Assertions.assertEquals(EscapeSeverity.S0, jvmErrorCrash.violation().severity());
        Assertions.assertEquals("INTERNAL_CRASH", jvmErrorCrash.violation().kind());

        // 4. Unexpected null-assertion E0602 crash triggers S1 type-soundness failure.
        Verdict typeCrash =
                oracle.evaluate(
                        Probe.singleFile(
                                "selftest_type_crash",
                                Surface.TYPES,
                                "T3",
                                null,
                                "def x: string? = null\nprintln(x!.length())\n",
                                null,
                                false));
        Assertions.assertFalse(typeCrash.ok());
        Assertions.assertEquals(EscapeSeverity.S1, typeCrash.violation().severity());

        // 5. An illegal probe that compiles without error is flagged even if
        //    silent at runtime, and a hanging unrejected probe is caught by the cooperative
        //    interpreter timeout watchdog without hanging the JVM.
        Verdict silentAccept =
                oracle.evaluate(
                        Probe.singleFile(
                                "selftest_unrejected",
                                Surface.OWNERSHIP,
                                "O3",
                                CanaryKind.UNIQUE,
                                "def ok = 1 + 1\nassert(ok == 2)\n",
                                "must be unique",
                                false));
        Assertions.assertFalse(silentAccept.ok());
        Assertions.assertEquals("UNREJECTED_ESCAPE", silentAccept.violation().kind());
        Assertions.assertEquals(EscapeSeverity.S2, silentAccept.violation().severity());

        // 6. A rejection for an unrelated reason leaves the targeted protection untested.
        Verdict wrongRejection =
                oracle.evaluate(
                        Probe.singleFile(
                                "selftest_wrong_rejection",
                                Surface.OWNERSHIP,
                                "O4",
                                CanaryKind.MUT_ALIAS,
                                "def noisy = fn (): void -> (println(1))\nnoisy()\n",
                                "Exclusivity error",
                                false));
        Assertions.assertFalse(wrongRejection.ok());
        Assertions.assertTrue(wrongRejection.frontEndRejected());
        Assertions.assertEquals("WRONG_REJECTION", wrongRejection.violation().kind());

        EscapeOracle fastTimeoutOracle =
                new EscapeOracle(
                        EscapeConfig.defaults().withWasmEnabled(false).withCaseTimeoutMs(80L));
        Verdict hangCaught =
                fastTimeoutOracle.evaluate(
                        Probe.singleFile(
                                "selftest_min_value_hang_watchdog",
                                Surface.VERIFIERS,
                                "A3",
                                CanaryKind.TERMINATION,
                                "def badAbs = fn nothrow (n: int): int -> (\n"
                                        + "    if n < 0 then (recurse(-n)) else (n)\n"
                                        + ")\n"
                                        + "badAbs(-2147483648)\n",
                                "violates nothrow guarantee",
                                false));
        Assertions.assertFalse(hangCaught.ok());
        Assertions.assertEquals(EscapeSeverity.S3, hangCaught.violation().severity());
        Assertions.assertEquals("ESCAPE:TERMINATION", hangCaught.violation().kind());
    }

    @Test
    public void terminationAnalyzerNeverCertifiesMinValueOrNonWellFoundedRecursion()
            throws Exception {
        org.babblelang.engine.BabbleScriptEngine engine =
                (org.babblelang.engine.BabbleScriptEngine)
                        org.babblelang.engine.BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        org.babblelang.analysis.ScopeAnalysis analysis =
                engine.analyzeForIde(
                        """
                        def badMinNeg = fn nothrow (n: int): int -> (
                            if n < 0 then (recurse(-n)) else (n)
                        )
                        def badParityStep = fn nothrow (n: int): int -> (
                            if n != 0 then (recurse(n - 2)) else (0)
                        )
                        def goodCountdown = fn nothrow (n: int): int -> (
                            if n > 0 then (recurse(n - 1)) else (0)
                        )
                        """,
                        "scp_probe.ba",
                        engine.getContext());
        var tree = analysis.typedTree();
        Assertions.assertNotNull(tree);
        Map<String, Boolean> terminatingByFn = new java.util.LinkedHashMap<>();
        for (var stmt : tree.topLevelStatements()) {
            if (stmt instanceof org.babblelang.analysis.typed.TypedExpr.LocalDecl def
                    && def.init() instanceof org.babblelang.analysis.typed.TypedExpr.Lambda lam) {
                terminatingByFn.put(
                        def.name(),
                        tree.lowering().callableEffects(lam.callableId()).terminating());
            }
        }
        Assertions.assertEquals(Boolean.FALSE, terminatingByFn.get("badMinNeg"));
        Assertions.assertEquals(Boolean.FALSE, terminatingByFn.get("badParityStep"));
        Assertions.assertEquals(Boolean.TRUE, terminatingByFn.get("goodCountdown"));
    }

    @Test
    public void combinatorialEscapeMatrixHoldsAcrossAllSurfacesAndModes() throws Exception {
        EscapeConfig config = EscapeConfig.fromSystemProperties();
        EscapeOracle oracle = new EscapeOracle(config);
        List<Probe> probes = MatrixEscapeGenerator.generate(config.surfaces());
        if (config.maxCases() > 0 && probes.size() > config.maxCases()) {
            probes = probes.subList(0, config.maxCases());
        }
        Assertions.assertFalse(probes.isEmpty(), "Expected non-empty Layer-1 escape matrix");

        // Verify matrix breadth when all 6 surfaces are active.
        if (config.surfaces().equals(Surface.all()) && config.maxCases() == 0) {
            Map<Surface, Integer> bySurface = new EnumMap<>(Surface.class);
            int mustRejectCount = 0;
            int multiModeCount = 0;
            for (Probe p : probes) {
                bySurface.merge(p.surface(), 1, Integer::sum);
                if (p.mustReject()) {
                    mustRejectCount++;
                } else {
                    multiModeCount++;
                }
            }
            for (Surface s : Surface.values()) {
                Assertions.assertTrue(
                        bySurface.getOrDefault(s, 0) > 0, "Missing matrix probes for surface " + s);
            }
            Assertions.assertTrue(
                    mustRejectCount >= 180,
                    "Expected >= 180 adversarial escape probes, got " + mustRejectCount);
            Assertions.assertTrue(
                    multiModeCount >= 16,
                    "Expected >= 16 multi-mode parity probes, got " + multiModeCount);
        }

        int threads = Math.max(2, Math.min(8, Runtime.getRuntime().availableProcessors()));
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<Violation> violations = new ArrayList<>();
        int wasmVerifiedProbes = 0;
        try {
            List<Callable<Verdict>> tasks = new ArrayList<>(probes.size());
            for (Probe probe : probes) {
                tasks.add(() -> oracle.evaluate(probe));
            }
            List<Future<Verdict>> futures = pool.invokeAll(tasks);
            for (Future<Verdict> f : futures) {
                Verdict verdict = f.get();
                if (!verdict.ok()) {
                    violations.add(verdict.violation());
                } else if (!verdict.frontEndRejected()) {
                    boolean ranWasm =
                            verdict.observations().stream()
                                    .anyMatch(o -> o.modeLabel().startsWith("wasm-"));
                    if (ranWasm) {
                        wasmVerifiedProbes++;
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }

        if (config.wasmEnabled() && config.surfaces().contains(Surface.OPT)) {
            Assertions.assertTrue(
                    wasmVerifiedProbes >= 10,
                    "Expected >= 10 portable probes verified on wasm-O1/wasm-O2, got "
                            + wasmVerifiedProbes);
        }
        Assertions.assertEquals(
                List.of(),
                violations,
                () -> "Confirmed BIP032 Layer-1 matrix escapes:\n" + formatViolations(violations));
    }

    /** A few cases of each layer of {@code BIP032-I3}; {@code -Pescape} runs many more. */
    @Test
    public void generatedProgramsAttacksAndCorpusMutantsHoldOnAFixedSeed() throws Exception {
        // A busy CI runner needs more than the default limit to warm up; no case should hang.
        EscapeConfig config = EscapeConfig.defaults().withCaseTimeoutMs(30_000L);
        EscapeFuzzer fuzzer = new EscapeFuzzer(config).withCorpus(soundnessCorpus());
        List<Callable<Void>> tasks = new ArrayList<>();
        for (EscapeFuzzer.Layer layer : EscapeFuzzer.Layer.values()) {
            int cases =
                    switch (layer) {
                        case PROGRAM, CORPUS -> 2;
                        case CONTRACT -> 4;
                        default -> 6;
                    };
            for (int i = 0; i < cases; i++) {
                long index = i;
                tasks.add(() -> {
                    fuzzer.runCase(layer, index);
                    return null;
                });
            }
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (Future<Void> f : pool.invokeAll(tasks)) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        Assertions.assertEquals(List.of(), fuzzer.findings(), fuzzer::summary);
        Assertions.assertTrue(
                fuzzer.tallies().get(EscapeFuzzer.Layer.PROGRAM).accepted().get() > 0,
                "No generated program compiled");
    }

    @Test
    public void generatedCasesDependOnlyOnTheSeed() {
        EscapeConfig config = EscapeConfig.defaults();
        CorpusEmiMutator corpus = soundnessCorpus();
        EscapeFuzzer a = new EscapeFuzzer(config).withCorpus(corpus);
        EscapeFuzzer b = new EscapeFuzzer(config).withCorpus(corpus);
        EscapeFuzzer other = new EscapeFuzzer(config.withSeed(7L)).withCorpus(corpus);
        for (EscapeFuzzer.Layer layer : EscapeFuzzer.Layer.values()) {
            Assertions.assertEquals(
                    a.probe(layer, 5), b.probe(layer, 5), () -> layer.id() + " is not repeatable");
            Assertions.assertNotEquals(a.probe(layer, 5), other.probe(layer, 5));
        }
    }

    /** An oracle with a deliberate bug: it blames every valid program that contains a loop. */
    private static final class BlamesLoops extends EscapeOracle {
        BlamesLoops(EscapeConfig config) {
            super(config);
        }

        @Override
        public Verdict evaluate(Probe probe) {
            Verdict ok = new Verdict(probe, false, List.of(), null);
            if (!probe.code().contains("for ")) {
                return ok;
            }
            return interpret(probe).compileTimeError()
                    ? new Verdict(probe, true, List.of(), null)
                    : EscapeOracle.violation(
                            probe, EscapeSeverity.S0, "INJECTED", "the program has a loop", ok);
        }
    }

    @Test
    public void injectedBugYieldsAMinimalValidReproducer() {
        EscapeConfig config = EscapeConfig.defaults().withWasmEnabled(false);
        EscapeFuzzer fuzzer = new EscapeFuzzer(config, BlamesLoops::new);
        for (int i = 0; fuzzer.findings().isEmpty(); i++) {
            Assertions.assertTrue(i < 20, "No generated program had a loop");
            fuzzer.runCase(EscapeFuzzer.Layer.PROGRAM, i);
        }
        EscapeFuzzer.Finding found = fuzzer.findings().getFirst();
        int before = fuzzer.probe(found.layer(), found.index()).code().length();
        String code = found.smallest().code();
        Assertions.assertTrue(
                before > 1_000 && code.replaceAll("\\s+", " ").length() < 60,
                () -> "Not minimal, from " + before + " characters:\n" + code);

        String text =
                EscapeMinimizer.toBatest(
                        found.smallest(), found.violation(), found.replay(config.seed()));
        BatestFile file = BatestParser.parseString(text, "reproducer.batest.md");
        Assertions.assertEquals(1, file.cases().size(), text);
        Assertions.assertEquals(code.strip(), file.cases().getFirst().code().strip());
        Assertions.assertFalse(
                new BlamesLoops(config).evaluate(found.smallest()).ok(), "No longer reproduces");
    }

    private static CorpusEmiMutator soundnessCorpus() {
        return CorpusEmiMutator.load(
                CorpusEmiMutator.corpusRoot().resolve("soundness"),
                name -> name.startsWith("fuzzed_"));
    }

    private static String formatViolations(List<Violation> violations) {
        StringBuilder sb = new StringBuilder();
        for (Violation v : violations) {
            sb.append("  - ").append(v).append('\n');
        }
        return sb.toString();
    }
}
