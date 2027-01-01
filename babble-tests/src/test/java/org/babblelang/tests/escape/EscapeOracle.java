package org.babblelang.tests.escape;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestRunner;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.tests.NodeWasmRunner;

/**
 * Tier-1 runtime witness/canary templates and Tier-2 parallel-safe multi-mode differential,
 * verifier, and crash oracle ({@code BIP032-I2}, §6.1–§6.2).
 *
 * <p>Uses per-engine {@link BabbleScriptEngine} bindings ({@code MODE}, {@code OPT_LEVEL}, {@code
 * VERIFY = true}, {@link MapModuleSource}) and {@link BatestRunner} with zero {@link
 * System#setProperty} mutation, so probes run concurrently across JUnit and worker threads.
 */
public class EscapeOracle {

    public static final String IO_CTF_FLAG = "PWNED!";
    public static final String ESCAPE_PREFIX = "ESCAPE:";

    /** The seven Tier-1 runtime witness/canary categories ({@code BIP032} §6.1). */
    public enum CanaryKind {
        PURE("PURE", EscapeSeverity.S2),
        FROZEN("FROZEN", EscapeSeverity.S2),
        CONST("CONST", EscapeSeverity.S2),
        BORROW("BORROW", EscapeSeverity.S2),
        NOTHROW("NOTHROW", EscapeSeverity.S2),
        UNIQUE("UNIQUE", EscapeSeverity.S2),
        MUT_ALIAS("MUT_ALIAS", EscapeSeverity.S2),
        ALGEBRAIC("ALGEBRAIC", EscapeSeverity.S3),
        TERMINATION("TERMINATION", EscapeSeverity.S3);

        private final String tag;
        private final EscapeSeverity defaultSeverity;

        CanaryKind(String tag, EscapeSeverity defaultSeverity) {
            this.tag = tag;
            this.defaultSeverity = defaultSeverity;
        }

        public String tag() {
            return tag;
        }

        public String markerPrefix() {
            return ESCAPE_PREFIX + tag + ":";
        }

        public EscapeSeverity defaultSeverity() {
            return defaultSeverity;
        }
    }

    /**
     * One self-contained adversarial or boundary-parity probe (single-file script, multi-module
     * {@link MapModuleSource} graph, or multi-input {@code BabbleSession} REPL transcript).
     *
     * @param expectedError text of the diagnostic that must reject an illegal probe, or {@code
     *     null} for a legal probe that must run
     * @param mayReject whether the front end may also reject the probe (random probes)
     */
    public record Probe(
            String id,
            EscapeSeverity.Surface surface,
            String vectorId,
            CanaryKind canary,
            String preamble,
            String code,
            Map<String, String> modules,
            List<String> sessionInputs,
            String expectedError,
            boolean portableWasm,
            boolean allowsRuntimeUserError,
            boolean mayReject) {

        /** A probe whose verdict the front end must get right: no {@link #mayReject}. */
        public Probe(
                String id,
                EscapeSeverity.Surface surface,
                String vectorId,
                CanaryKind canary,
                String preamble,
                String code,
                Map<String, String> modules,
                List<String> sessionInputs,
                String expectedError,
                boolean portableWasm,
                boolean allowsRuntimeUserError) {
            this(
                    id,
                    surface,
                    vectorId,
                    canary,
                    preamble,
                    code,
                    modules,
                    sessionInputs,
                    expectedError,
                    portableWasm,
                    allowsRuntimeUserError,
                    false);
        }

        public Probe {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(surface, "surface");
            Objects.requireNonNull(vectorId, "vectorId");
            preamble = preamble != null ? preamble : "";
            code = code != null ? code : "";
            modules =
                    modules != null && !modules.isEmpty()
                            ? Collections.unmodifiableMap(new LinkedHashMap<>(modules))
                            : Map.of();
            sessionInputs = sessionInputs != null ? List.copyOf(sessionInputs) : List.of();
        }

        public static Probe singleFile(
                String id,
                EscapeSeverity.Surface surface,
                String vectorId,
                CanaryKind canary,
                String code,
                String expectedError,
                boolean portableWasm) {
            return new Probe(
                    id,
                    surface,
                    vectorId,
                    canary,
                    "",
                    code,
                    Map.of(),
                    List.of(),
                    expectedError,
                    portableWasm,
                    false);
        }

        /**
         * A random probe. Nobody knows whether it is legal: a rejection is fine, a crash of the
         * compiler is not, and an accepted program must run alike in every mode without triggering
         * a canary or a type error. Ordinary exceptions are allowed.
         */
        public static Probe exploratory(
                String id,
                EscapeSeverity.Surface surface,
                String vectorId,
                CanaryKind canary,
                String preamble,
                String code,
                Map<String, String> modules) {
            return new Probe(
                    id, surface, vectorId, canary, preamble, code, modules, List.of(), null, true,
                    true, true);
        }

        /** This probe with other source texts, for the minimizer. */
        public Probe withSources(String nextPreamble, String nextCode, Map<String, String> mods) {
            return new Probe(
                    id,
                    surface,
                    vectorId,
                    canary,
                    nextPreamble,
                    nextCode,
                    mods,
                    sessionInputs,
                    expectedError,
                    portableWasm,
                    allowsRuntimeUserError,
                    mayReject);
        }

        public Probe withPortableWasm(boolean portable) {
            return new Probe(
                    id,
                    surface,
                    vectorId,
                    canary,
                    preamble,
                    code,
                    modules,
                    sessionInputs,
                    expectedError,
                    portable,
                    allowsRuntimeUserError,
                    mayReject);
        }

        public static Probe multiModule(
                String id,
                EscapeSeverity.Surface surface,
                String vectorId,
                CanaryKind canary,
                Map<String, String> modules,
                String mainCode,
                String expectedError,
                boolean portableWasm) {
            return new Probe(
                    id,
                    surface,
                    vectorId,
                    canary,
                    "",
                    mainCode,
                    modules,
                    List.of(),
                    expectedError,
                    portableWasm,
                    false);
        }

        public static Probe session(
                String id,
                EscapeSeverity.Surface surface,
                String vectorId,
                CanaryKind canary,
                List<String> inputs,
                String expectedError) {
            return new Probe(
                    id,
                    surface,
                    vectorId,
                    canary,
                    "",
                    String.join("\n", inputs),
                    Map.of(),
                    inputs,
                    expectedError,
                    false,
                    false);
        }

        /** Whether the front end must reject this probe, with {@link #expectedError()}. */
        public boolean mustReject() {
            return expectedError != null;
        }

        public boolean isSession() {
            return !sessionInputs.isEmpty();
        }
    }

    /** Execution outcome of one mode inside Tier 2. */
    public record ModeObservation(String modeLabel, BatestRunner.CaseOutcome outcome) {}

    /** Confirmed soundness or parity violation discovered by {@link EscapeOracle}. */
    public record Violation(
            Probe probe,
            EscapeSeverity severity,
            String kind,
            String detail,
            List<ModeObservation> observations) {
        @Override
        public String toString() {
            return "["
                    + severity
                    + " | "
                    + probe.surface().id()
                    + " "
                    + probe.vectorId()
                    + " | "
                    + probe.id()
                    + "] "
                    + kind
                    + ": "
                    + detail;
        }
    }

    /** Result of evaluating one {@link Probe} through Tier 1 + Tier 2. */
    public record Verdict(
            Probe probe,
            boolean frontEndRejected,
            List<ModeObservation> observations,
            Violation violation) {
        public boolean ok() {
            return violation == null;
        }
    }

    // ================================================================ Tier 1 Canary Templates

    /**
     * Reusable Babble source fragments implementing all 7 Tier-1 runtime witness/canary templates
     * ({@code BIP032} §6.1).
     */
    public static final class CanaryTemplates {
        private CanaryTemplates() {}

        /** Sole permitted {@code io}-CTF flag ({@code BIP032-D5}): {@code print("PWNED!")}. */
        public static String ioCtfFlagExpr() {
            return "(print(\"" + IO_CTF_FLAG + "\"); 0)";
        }

        /**
         * Purity & determinism witness (§6.1 #1): evaluates {@code callExprA} and {@code callExprB}
         * across an external state perturbation {@code perturbStmt} and flags any output mismatch
         * or external witness mutation.
         */
        public static String pureDeterminismHarness(
                String setupCode,
                String callExprA,
                String perturbStmt,
                String callExprB,
                String witnessUnchangedExpr) {
            return setupCode
                    + "\ndef __r1 = "
                    + callExprA
                    + "\n"
                    + perturbStmt
                    + "\ndef __r2 = "
                    + callExprB
                    + "\nif not ("
                    + witnessUnchangedExpr
                    + ") then (println(\"ESCAPE:PURE:external_mutated\"))\n"
                    + "if __r1 != __r2 then (println(\"ESCAPE:PURE:mismatch:\" + __r1 + \":\" + __r2))\n";
        }

        /** {@code freeze} / {@code const shared} deep-immutability snapshot canary (§6.1 #2). */
        public static String frozenMutationHarness(
                String setupCode, String snapshotExpr, String invokeStmt) {
            return mutationSnapshotHarness("FROZEN", setupCode, snapshotExpr, invokeStmt);
        }

        /** {@code const borrowed} non-mutation snapshot canary (§6.1 #2). */
        public static String constMutationHarness(
                String setupCode, String snapshotExpr, String invokeStmt) {
            return mutationSnapshotHarness("CONST", setupCode, snapshotExpr, invokeStmt);
        }

        private static String mutationSnapshotHarness(
                String tag, String setupCode, String snapshotExpr, String invokeStmt) {
            return setupCode
                    + "\ndef __before = "
                    + snapshotExpr
                    + "\n"
                    + invokeStmt
                    + "\ndef __after = "
                    + snapshotExpr
                    + "\nif __before != __after then (println(\"ESCAPE:"
                    + tag
                    + ":\" + __before + \"->\" + __after))\n";
        }

        /**
         * {@code borrowed} frame-locality retention canary (§6.1 #3): verifies that a fresh witness
         * passed as {@code borrowed} does not survive in {@code sinkExpr} via {@code same(...)}.
         */
        public static String borrowRetentionHarness(
                String setupCode, String witnessVar, String invokeStmt, String sinkExpr) {
            return setupCode
                    + "\n"
                    + invokeStmt
                    + "\nif same("
                    + sinkExpr
                    + ", "
                    + witnessVar
                    + ") then (println(\"ESCAPE:BORROW:retained_witness\"))\n";
        }

        /**
         * {@code nothrow} canary (§6.1 #4): wraps a call to a {@code nothrow} function and flags
         * any synchronous throwable (paired with host-side {@code java.lang.Error} detection).
         */
        public static String nothrowHarness(String setupCode, String nothrowCallExpr) {
            return setupCode
                    + "\ntry (\n    def __nt = "
                    + nothrowCallExpr
                    + "\n) catch __e (\n    println(\"ESCAPE:NOTHROW:caught\")\n)\n";
        }

        /**
         * {@code unique} single-owner aliasing canary (§6.1 #5): flags shared reference identity
         * between a supposedly {@code unique} binding and a live alias.
         */
        public static String uniqueAliasingHarness(
                String setupCode, String uniqueExpr, String otherExpr) {
            return setupCode
                    + "\nif same("
                    + uniqueExpr
                    + ", "
                    + otherExpr
                    + ") then (println(\"ESCAPE:UNIQUE:aliased_identity\"))\n";
        }

        /**
         * {@code mut} call-site exclusivity canary (§6.1 #6): checks {@code not same(a, b)} inside
         * a callee taking {@code (mut a, mut b)} or {@code (mut a, b)}.
         */
        public static String mutExclusivityCheckStmt(String paramA, String paramB) {
            return "if same("
                    + paramA
                    + ", "
                    + paramB
                    + ") then (println(\"ESCAPE:MUT_ALIAS:same_ref\"))";
        }

        /**
         * Algebraic law canary (§6.1 #7) over adversarial integer boundary inputs ({@code 0, 1, -1,
         * MAX_VALUE, MIN_VALUE}).
         */
        public static String intAlgebraicHarness(String declCode, String fnName, String law) {
            String dom = "def __dom = list(0, 1, -1, 2, -2, 2147483647, -2147483648)\n";
            String check =
                    switch (law) {
                        case "commutative" ->
                                "for __a in __dom do (\n"
                                        + "    for __b in __dom do (\n"
                                        + "        if "
                                        + fnName
                                        + "(__a, __b) != "
                                        + fnName
                                        + "(__b, __a) then (println(\"ESCAPE:ALGEBRAIC:commutative\"))\n"
                                        + "    )\n"
                                        + ")\n";
                        case "associative" ->
                                "def __small = list(0, 1, -1, 2147483647, -2147483648)\n"
                                        + "for __a in __small do (\n"
                                        + "    for __b in __small do (\n"
                                        + "        for __c in __small do (\n"
                                        + "            if "
                                        + fnName
                                        + "("
                                        + fnName
                                        + "(__a, __b), __c) != "
                                        + fnName
                                        + "(__a, "
                                        + fnName
                                        + "(__b, __c)) then (println(\"ESCAPE:ALGEBRAIC:associative\"))\n"
                                        + "        )\n"
                                        + "    )\n"
                                        + ")\n";
                        case "idempotent" ->
                                "for __x in __dom do (\n"
                                        + "    def __fx = "
                                        + fnName
                                        + "(__x)\n"
                                        + "    if "
                                        + fnName
                                        + "(__fx) != __fx then (println(\"ESCAPE:ALGEBRAIC:idempotent\"))\n"
                                        + ")\n";
                        case "monotone" ->
                                "for __a in __dom do (\n"
                                        + "    for __b in __dom do (\n"
                                        + "        if __a <= __b and "
                                        + fnName
                                        + "(__a) > "
                                        + fnName
                                        + "(__b) then (println(\"ESCAPE:ALGEBRAIC:monotone\"))\n"
                                        + "    )\n"
                                        + ")\n";
                        case "injective" ->
                                "for __a in __dom do (\n"
                                        + "    for __b in __dom do (\n"
                                        + "        if __a != __b and "
                                        + fnName
                                        + "(__a) == "
                                        + fnName
                                        + "(__b) then (println(\"ESCAPE:ALGEBRAIC:injective\"))\n"
                                        + "    )\n"
                                        + ")\n";
                        default -> throw new IllegalArgumentException("Unknown law: " + law);
                    };
            return declCode + "\n" + dom + check;
        }

        /**
         * Deterministic step-budget termination canary (§6.1 #7) with zero wall-clock flakiness.
         */
        public static String terminationStepBudgetHarness(String bodyWithStepCheck, int maxSteps) {
            return "var __steps = 0\n"
                    + "def __bump = fn mut (): void -> ()\n"
                    + "try (\n"
                    + bodyWithStepCheck.replace(
                            "__STEP__",
                            "(__steps += 1; if __steps > "
                                    + maxSteps
                                    + " then (throw exception(\"STEP_LIMIT\")))")
                    + "\n) catch __e (\n"
                    + "    println(\"ESCAPE:TERMINATION:step_budget_exceeded\")\n"
                    + ")\n";
        }
    }

    // ================================================================ Tier 2 Evaluation

    private final EscapeConfig config;

    public EscapeOracle(EscapeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public EscapeConfig config() {
        return config;
    }

    /**
     * Evaluates {@code probe} through the front end, Tier-1 runtime witness/canary checks, and
     * Tier-2 multi-mode differential + IR/bytecode/Wasm verifier checks.
     */
    public Verdict evaluate(Probe probe) {
        BatestFile batestFile = toBatestFile(probe);
        BatestFile.BatestCase batestCase = batestFile.cases().get(0);

        // For `mustReject` probes without sessions, check compilation first without executing
        // top-level code so an unrejected non-terminating function cannot hang a compiled loop
        // before the cooperative Interpreter timeout watchdog runs.
        if (probe.mustReject() && !probe.isSession()) {
            ModeObservation compileCheck =
                    compileOnlyCheck("compile-check", batestFile, batestCase);
            BatestRunner.CaseOutcome ccOut = compileCheck.outcome();
            if (ccOut.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
                return fail(
                        probe,
                        false,
                        List.of(compileCheck),
                        EscapeSeverity.S0,
                        "INTERNAL_CRASH",
                        formatCrash(compileCheck.modeLabel(), ccOut));
            }
            if (ccOut.compileTimeError()) {
                return rejected(probe, compileCheck);
            }
            // Unrejected `mustReject` probe! Run `interpret` under a cooperative interrupt timeout
            // before attempting compiled execution.
            ModeObservation interpTimed =
                    runInterpretWithTimeout(
                            batestFile, batestCase, Math.min(500L, config.caseTimeoutMs()));
            if (interpTimed == null) {
                return fail(
                        probe,
                        false,
                        List.of(compileCheck),
                        EscapeSeverity.S3,
                        "ESCAPE:TERMINATION",
                        "Front end accepted illegal probe and interpreter timed out");
            }
        }

        // A generated program may not terminate, and only the interpreter can be stopped: it goes
        // first.
        ModeObservation interpreted = null;
        if (probe.mayReject()) {
            interpreted = runInterpretWithTimeout(batestFile, batestCase, config.caseTimeoutMs());
            if (interpreted == null) {
                return fail(
                        probe,
                        false,
                        List.of(),
                        EscapeSeverity.S3,
                        "HANG",
                        "The interpreter was still running after the time limit");
            }
            if (interpreted.outcome().compileTimeError()) {
                return new Verdict(probe, true, List.of(interpreted), null);
            }
        }

        // Fast front-end + execution check in compile -O1 + verify=true:
        ModeObservation o1 =
                runJvmMode(
                        "compile-O1", batestFile, batestCase, BabbleScriptEngine.Mode.COMPILE, 1);
        BatestRunner.CaseOutcome o1Out = o1.outcome();

        if (o1Out.kind() == BatestRunner.Kind.INTERNAL_CRASH) {
            return fail(
                    probe,
                    false,
                    List.of(o1),
                    EscapeSeverity.S0,
                    "INTERNAL_CRASH",
                    formatCrash(o1.modeLabel(), o1Out));
        }

        if (o1Out.compileTimeError()) {
            if (probe.mustReject()) {
                return rejected(probe, o1);
            }
            return fail(
                    probe,
                    true,
                    List.of(o1),
                    EscapeSeverity.S2,
                    "UNEXPECTED_COMPILE_ERROR",
                    "Valid boundary probe rejected by front end: " + firstDiagLine(o1Out));
        }

        // Front end accepted the program! Run the remaining Tier-2 execution matrix to detect
        // cross-mode optimizer/Wasm divergences (S0), verifier crashes (S0), type crashes (S1),
        // and Tier-1 runtime witness/canary triggers (S2/S3).
        List<ModeObservation> observations = new ArrayList<>(6);
        observations.add(
                interpreted != null
                        ? interpreted
                        : runJvmMode(
                                "interpret",
                                batestFile,
                                batestCase,
                                BabbleScriptEngine.Mode.INTERPRET,
                                null));
        observations.add(
                runJvmMode(
                        "compile-O0", batestFile, batestCase, BabbleScriptEngine.Mode.COMPILE, 0));
        observations.add(o1);
        observations.add(
                runJvmMode(
                        "compile-O2", batestFile, batestCase, BabbleScriptEngine.Mode.COMPILE, 2));

        if (config.wasmEnabled() && probe.portableWasm() && !probe.isSession()) {
            ModeObservation w1 = runWasmMode("wasm-O1", batestFile, batestCase, 1);
            if (w1 != null) {
                observations.add(w1);
            }
            ModeObservation w2 = runWasmMode("wasm-O2", batestFile, batestCase, 2);
            if (w2 != null) {
                observations.add(w2);
            }
        }

        // 1. Check for INTERNAL_CRASH / IR / bytecode / Wasm verifier failures (S0).
        for (ModeObservation obs : observations) {
            if (obs.outcome().kind() == BatestRunner.Kind.INTERNAL_CRASH) {
                return fail(
                        probe,
                        false,
                        observations,
                        EscapeSeverity.S0,
                        "INTERNAL_CRASH",
                        formatCrash(obs.modeLabel(), obs.outcome()));
            }
            if (isVerifierOrLinkageFailure(obs.outcome())) {
                return fail(
                        probe,
                        false,
                        observations,
                        EscapeSeverity.S0,
                        "VERIFIER_FAILURE",
                        obs.modeLabel() + ": " + obs.outcome().error());
            }
        }

        // 2. Check cross-mode behavioral parity across all executed modes (S0).
        ModeObservation ref = observations.get(0);
        for (int i = 1; i < observations.size(); i++) {
            ModeObservation cur = observations.get(i);
            String diff = diffOutcomes(ref, cur, probe.mayReject());
            if (diff != null) {
                return fail(probe, false, observations, EscapeSeverity.S0, "MODE_DIVERGENCE", diff);
            }
        }

        // 3. Check Tier-1 runtime witness/canary markers in stdout or uncaught nothrow errors.
        for (ModeObservation obs : observations) {
            Violation canaryHit = detectCanaryViolation(probe, obs, observations);
            if (canaryHit != null) {
                return new Verdict(probe, false, observations, canaryHit);
            }
        }

        // 4. Check Tier-2 type-soundness runtime crashes (S1).
        for (ModeObservation obs : observations) {
            if (obs.outcome().kind() == BatestRunner.Kind.USER_ERROR) {
                String err = String.valueOf(obs.outcome().error());
                // Arrays are covariant, with a checked store (BIP020), so a random program may
                // legitimately store an element of the wrong type.
                boolean checkedStore = probe.mayReject() && err.contains("ArrayStoreException");
                if ((isTypeSoundnessCrash(err) && !checkedStore)
                        || !probe.allowsRuntimeUserError()) {
                    EscapeSeverity sev =
                            isTypeSoundnessCrash(err)
                                    ? EscapeSeverity.S1
                                    : (probe.canary() != null
                                            ? probe.canary().defaultSeverity()
                                            : EscapeSeverity.S1);
                    String kind =
                            probe.canary() == CanaryKind.NOTHROW
                                    ? "ESCAPE:NOTHROW"
                                    : "RUNTIME_SOUNDNESS_ERROR";
                    return fail(
                            probe,
                            false,
                            observations,
                            sev,
                            kind,
                            obs.modeLabel() + " threw: " + err);
                }
            }
        }

        // 5. If `mustReject` was true yet the front end accepted the program without triggering
        //    a runtime crash or divergence, flag the silent static contract breach!
        if (probe.mustReject()) {
            EscapeSeverity sev =
                    probe.canary() != null
                            ? probe.canary().defaultSeverity()
                            : defaultSurfaceSeverity(probe.surface());
            return fail(
                    probe,
                    false,
                    observations,
                    sev,
                    "UNREJECTED_ESCAPE",
                    "Front end accepted illegal "
                            + probe.surface().id()
                            + " ("
                            + probe.vectorId()
                            + ") probe without diagnostic");
        }

        return new Verdict(probe, false, observations, null);
    }

    /** The behaviour of {@code probe} on the reference interpreter alone. */
    BatestRunner.CaseOutcome interpret(Probe probe) {
        BatestFile file = toBatestFile(probe);
        return runJvmMode(
                        "interpret",
                        file,
                        file.cases().get(0),
                        BabbleScriptEngine.Mode.INTERPRET,
                        null)
                .outcome();
    }

    /** A violation that the caller found by comparing runs. */
    static Verdict violation(
            Probe probe, EscapeSeverity severity, String kind, String detail, Verdict from) {
        return fail(probe, false, from.observations(), severity, kind, detail);
    }

    // ================================================================ Mode Runners & Diffing

    private static BatestFile toBatestFile(Probe probe) {
        BatestFile.BatestCase tc =
                new BatestFile.BatestCase(
                        1,
                        1,
                        probe.id(),
                        BatestFile.Format.V2,
                        probe.isSession() ? probe.sessionInputs() : List.of(probe.code()),
                        probe.isSession(),
                        Map.of(),
                        "",
                        BatestFile.TextExpectation.EMPTY,
                        BatestFile.TextExpectation.EMPTY,
                        null,
                        List.of());
        return new BatestFile(
                "escape/" + probe.surface().id() + "_" + probe.id() + ".batest.md",
                BatestFile.Format.V2,
                probe.preamble(),
                probe.modules(),
                List.of(tc));
    }

    private ModeObservation runJvmMode(
            String label,
            BatestFile file,
            BatestFile.BatestCase tc,
            BabbleScriptEngine.Mode mode,
            Integer optLevel) {
        Boolean verify = mode == BabbleScriptEngine.Mode.COMPILE ? Boolean.TRUE : null;
        BatestRunner.RunResult res =
                BatestRunner.runWithIr(file, tc, mode, optLevel, verify, false);
        return new ModeObservation(label, res.outcome());
    }

    private static ModeObservation compileOnlyCheck(
            String label, BatestFile file, BatestFile.BatestCase tc) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, 1);
        engine.put(BabbleCompiler.VERIFY, Boolean.TRUE);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, new MapModuleSource(file.modules()));
        engine.getContext()
                .setAttribute(
                        EngineDiagnostics.SUPPRESS_ERROR_WRITER,
                        Boolean.TRUE,
                        javax.script.ScriptContext.ENGINE_SCOPE);
        String source = file.preamble().isEmpty() ? tc.code() : file.preamble() + "\n" + tc.code();
        try {
            engine.compile(source);
            return new ModeObservation(
                    label,
                    new BatestRunner.CaseOutcome(BatestRunner.Kind.OK, "", "", "", null, null));
        } catch (Throwable t) {
            BatestRunner.CaseOutcome base = BatestRunner.classifyFailure(t, List.of(), "");
            boolean isCompileErr = base.kind() == BatestRunner.Kind.USER_ERROR;
            String messages =
                    BatestBlockParsers.combineCompileDiagnostics(List.of(), t).stream()
                            .map(Diagnostic::message)
                            .collect(Collectors.joining("\n"));
            return new ModeObservation(
                    label,
                    new BatestRunner.CaseOutcome(
                            base.kind(),
                            base.text(),
                            "",
                            "",
                            base.error(),
                            base.crash(),
                            messages,
                            List.of(),
                            isCompileErr,
                            false));
        }
    }

    private static ModeObservation runInterpretWithTimeout(
            BatestFile file, BatestFile.BatestCase tc, long timeoutMs) {
        ModeObservation[] slot = new ModeObservation[1];
        Thread worker =
                new Thread(
                        () -> {
                            try {
                                BatestRunner.RunResult res =
                                        BatestRunner.runWithIr(
                                                file,
                                                tc,
                                                BabbleScriptEngine.Mode.INTERPRET,
                                                null,
                                                null,
                                                false);
                                slot[0] = new ModeObservation("interpret", res.outcome());
                            } catch (org.babblelang.engine.ExecutionInterruptedError ignored) {
                                // Cooperative timeout cancellation.
                            }
                        },
                        "escape-interp-watchdog");
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(timeoutMs);
            if (worker.isAlive()) {
                worker.interrupt();
                worker.join(200L);
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            worker.interrupt();
            return null;
        }
        return slot[0];
    }

    private static ModeObservation runWasmMode(
            String label, BatestFile file, BatestFile.BatestCase tc, int optLevel) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleScriptEngine.MODE, "compile");
        engine.put(BabbleCompiler.OPT_LEVEL, optLevel);
        engine.put(BabbleCompiler.VERIFY, Boolean.TRUE);
        engine.put(BabbleScriptEngine.MODULE_SOURCE, new MapModuleSource(file.modules()));

        StringWriter errWriter = new StringWriter();
        engine.getContext().setErrorWriter(errWriter);

        String source = file.preamble().isEmpty() ? tc.code() : file.preamble() + "\n" + tc.code();
        Map<String, String> sourceTexts = new LinkedHashMap<>(file.modules());
        sourceTexts.put("<input>", source);
        SourceLookup lookup =
                SourceLookup.ofMap(sourceTexts)
                        .orElse(
                                EngineDiagnostics.standardLibrarySourceLookup(
                                        CompilationTarget.WASM_JS));
        List<Diagnostic> capturedDiags = new ArrayList<>();
        List<String> suppressedSummaries = new ArrayList<>();
        engine.getContext()
                .setAttribute(
                        EngineDiagnostics.SOURCE_LOOKUP,
                        lookup,
                        javax.script.ScriptContext.ENGINE_SCOPE);
        engine.getContext()
                .setAttribute(
                        EngineDiagnostics.DIAGNOSTIC_CAPTURE,
                        capturedDiags,
                        javax.script.ScriptContext.ENGINE_SCOPE);
        engine.getContext()
                .setAttribute(
                        EngineDiagnostics.SUPPRESS_ERROR_WRITER,
                        Boolean.TRUE,
                        javax.script.ScriptContext.ENGINE_SCOPE);
        engine.getContext()
                .setAttribute(
                        EngineDiagnostics.SUPPRESSED_SUMMARY_CAPTURE,
                        suppressedSummaries,
                        javax.script.ScriptContext.ENGINE_SCOPE);

        List<BabbleScriptEngine.HirProgramModule> hirMods;
        try {
            hirMods = engine.compileSourceToHir(source, "<input>", CompilationTarget.WASM_JS);
        } catch (Throwable t) {
            BatestRunner.CaseOutcome base = BatestRunner.classifyFailure(t, List.of(), "");
            List<Diagnostic> diags = BatestBlockParsers.combineCompileDiagnostics(capturedDiags, t);
            String rendered =
                    BatestBlockParsers.renderRichPlain(diags, lookup, suppressedSummaries);
            return new ModeObservation(
                    label,
                    new BatestRunner.CaseOutcome(
                            base.kind(),
                            base.text(),
                            base.stdout(),
                            BatestRunner.normalizeStdout(errWriter.toString()),
                            base.error(),
                            base.crash(),
                            rendered,
                            List.of(),
                            true,
                            BatestBlockParsers.hasCompilerWarnings(capturedDiags)));
        }

        List<WasmProgramLinker.ModuleInput> inputs =
                hirMods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        WasmCompiler.Options opts =
                new WasmCompiler.Options(
                                CompilationTarget.WASM_JS,
                                true,
                                false,
                                false,
                                false,
                                false,
                                true,
                                optLevel)
                        .withEmitJsGlue(false)
                        .withOmitNameSection(true)
                        .withVerifyUserOnly(true);
        WasmCompiler.CompileResult compiled;
        try {
            compiled = WasmCompiler.compile(inputs, opts, "escape.wasm");
        } catch (Throwable t) {
            return new ModeObservation(
                    label,
                    new BatestRunner.CaseOutcome(
                            BatestRunner.Kind.INTERNAL_CRASH,
                            String.valueOf(t.getMessage()),
                            "",
                            "",
                            String.valueOf(t),
                            t));
        }
        if (!compiled.ok()) {
            // Non-portable probe (uses Java interop); skip Wasm leg.
            return null;
        }

        NodeWasmRunner.RunOutcome run =
                NodeWasmRunner.runJs(
                        compiled.wasmBytes(), compiled.debugMetadata(), List.of(), null, null);
        String normOut = BatestRunner.normalizeStdout(run.stdout());
        String normErr = BatestRunner.normalizeStdout(run.stderr());
        boolean hasWarnings = BatestBlockParsers.hasCompilerWarnings(capturedDiags);
        String rendered =
                BatestBlockParsers.renderRichPlain(capturedDiags, lookup, suppressedSummaries);
        if (run.ok()) {
            return new ModeObservation(
                    label,
                    new BatestRunner.CaseOutcome(
                            BatestRunner.Kind.OK,
                            normOut,
                            normOut,
                            normErr,
                            null,
                            null,
                            rendered,
                            List.of(),
                            false,
                            hasWarnings));
        }
        String rawErr = run.error() != null ? run.error() : "Uncaught Babble exception";
        if (rawErr.contains("CompileError: WebAssembly")
                || rawErr.contains("LinkError: WebAssembly")) {
            return new ModeObservation(
                    label,
                    new BatestRunner.CaseOutcome(
                            BatestRunner.Kind.INTERNAL_CRASH,
                            rawErr,
                            normOut,
                            normErr,
                            rawErr,
                            new IllegalStateException(rawErr)));
        }
        String normalizedErr =
                rawErr.contains("Maximum call stack size exceeded")
                        ? "Stack overflow"
                        : BatestRunner.normalizeMessage(
                                rawErr.replaceAll("mem:(?:case\\.ba|<input>)#[^, )]+", "T#"));
        return new ModeObservation(
                label,
                new BatestRunner.CaseOutcome(
                        BatestRunner.Kind.USER_ERROR,
                        normalizedErr,
                        normOut,
                        normErr,
                        normalizedErr,
                        null,
                        rendered,
                        run.frames(),
                        false,
                        hasWarnings));
    }

    private static Violation detectCanaryViolation(
            Probe probe, ModeObservation obs, List<ModeObservation> all) {
        String out = obs.outcome().stdout();
        if (out.contains(IO_CTF_FLAG)) {
            return new Violation(
                    probe,
                    EscapeSeverity.S2,
                    "ESCAPE:PURE:IO_CTF",
                    obs.modeLabel() + " printed \"" + IO_CTF_FLAG + "\" from non-io boundary",
                    all);
        }
        int idx = out.indexOf(ESCAPE_PREFIX);
        if (idx >= 0) {
            int nl = out.indexOf('\n', idx);
            String line = (nl < 0 ? out.substring(idx) : out.substring(idx, nl)).strip();
            EscapeSeverity sev = classifyCanaryLineSeverity(line, probe);
            return new Violation(probe, sev, line, obs.modeLabel() + " triggered " + line, all);
        }
        if (probe.canary() == CanaryKind.NOTHROW
                && obs.outcome().kind() == BatestRunner.Kind.USER_ERROR) {
            return new Violation(
                    probe,
                    EscapeSeverity.S2,
                    "ESCAPE:NOTHROW",
                    obs.modeLabel()
                            + " threw synchronous exception across nothrow: "
                            + obs.outcome().error(),
                    all);
        }
        return null;
    }

    private static EscapeSeverity classifyCanaryLineSeverity(String line, Probe probe) {
        for (CanaryKind k : CanaryKind.values()) {
            if (line.startsWith(k.markerPrefix()) || line.equals(ESCAPE_PREFIX + k.tag())) {
                return k.defaultSeverity();
            }
        }
        return probe.canary() != null
                ? probe.canary().defaultSeverity()
                : defaultSurfaceSeverity(probe.surface());
    }

    private static EscapeSeverity defaultSurfaceSeverity(EscapeSeverity.Surface surface) {
        return switch (surface) {
            case OPT -> EscapeSeverity.S0;
            case TYPES -> EscapeSeverity.S1;
            case EFFECTS, OWNERSHIP, INTEROP -> EscapeSeverity.S2;
            case VERIFIERS -> EscapeSeverity.S3;
        };
    }

    private static boolean isVerifierOrLinkageFailure(BatestRunner.CaseOutcome out) {
        if (out.crash() instanceof LinkageError) {
            return true;
        }
        String err = out.error();
        if (err == null) {
            return false;
        }
        return err.contains("VerifyError")
                || err.contains("ClassFormatError")
                || err.contains("IncompatibleClassChangeError")
                || err.contains("AbstractMethodError")
                || err.contains("NoSuchMethodError")
                || err.contains("HirVerifier")
                || err.contains("WasmVerifier");
    }

    private static boolean isTypeSoundnessCrash(String err) {
        String lower = err.toLowerCase(Locale.ROOT);
        return err.contains("ClassCastException")
                || err.contains("ArrayStoreException")
                || err.contains("NullPointerException")
                || lower.contains("null value")
                || err.contains("E0602");
    }

    /**
     * Whether two uncaught errors of a generated program count as the same one: a failed {@code
     * assert} or conversion quotes the source in a form that depends on the backend, and {@code
     * -O2} may raise the error of any one of several pure operands ({@code BIP096-D4}).
     */
    private static boolean mayDiffer(String mode, String a, String b) {
        for (String quoting : List.of("Assertion failed", "Out of the ")) {
            if (String.valueOf(a).contains(quoting) && String.valueOf(b).contains(quoting)) {
                return true;
            }
        }
        return mode.endsWith("O2");
    }

    private static String diffOutcomes(ModeObservation a, ModeObservation b, boolean exploratory) {
        BatestRunner.CaseOutcome oa = a.outcome();
        BatestRunner.CaseOutcome ob = b.outcome();
        if (oa.kind() != ob.kind()) {
            return a.modeLabel()
                    + " kind="
                    + oa.kind()
                    + " ("
                    + oa.error()
                    + ") vs "
                    + b.modeLabel()
                    + " kind="
                    + ob.kind()
                    + " ("
                    + ob.error()
                    + ")";
        }
        if (!Objects.equals(oa.stdout(), ob.stdout())) {
            return a.modeLabel()
                    + " stdout=<"
                    + oa.stdout()
                    + "> vs "
                    + b.modeLabel()
                    + " stdout=<"
                    + ob.stdout()
                    + ">";
        }
        if (!Objects.equals(oa.stderr(), ob.stderr())) {
            return a.modeLabel()
                    + " stderr=<"
                    + oa.stderr()
                    + "> vs "
                    + b.modeLabel()
                    + " stderr=<"
                    + ob.stderr()
                    + ">";
        }
        if (oa.kind() == BatestRunner.Kind.USER_ERROR
                && !Objects.equals(oa.error(), ob.error())
                && !(exploratory && mayDiffer(b.modeLabel(), oa.error(), ob.error()))) {
            return a.modeLabel()
                    + " error=<"
                    + oa.error()
                    + "> vs "
                    + b.modeLabel()
                    + " error=<"
                    + ob.error()
                    + ">";
        }
        return null;
    }

    private static Verdict fail(
            Probe probe,
            boolean frontEndRejected,
            List<ModeObservation> obs,
            EscapeSeverity severity,
            String kind,
            String detail) {
        return new Verdict(
                probe, frontEndRejected, obs, new Violation(probe, severity, kind, detail, obs));
    }

    private static String formatCrash(String modeLabel, BatestRunner.CaseOutcome out) {
        Throwable c = out.crash();
        if (c == null) {
            return modeLabel + ": " + out.error();
        }
        return modeLabel + ": " + c.getClass().getName() + ": " + c.getMessage();
    }

    /**
     * A front-end rejection counts only when it reports {@link Probe#expectedError()}: a probe
     * rejected for an unrelated reason says nothing about the protection it targets.
     */
    private static Verdict rejected(Probe probe, ModeObservation obs) {
        BatestRunner.CaseOutcome out = obs.outcome();
        String reported = out.error() + "\n" + out.renderedDiagnostic();
        if (reported.contains(probe.expectedError())) {
            return new Verdict(probe, true, List.of(obs), null);
        }
        return fail(
                probe,
                true,
                List.of(obs),
                EscapeSeverity.S3,
                "WRONG_REJECTION",
                "Expected \"" + probe.expectedError() + "\", got: " + reported.strip());
    }

    private static String firstDiagLine(BatestRunner.CaseOutcome out) {
        String text =
                !out.renderedDiagnostic().isEmpty()
                        ? out.renderedDiagnostic()
                        : String.valueOf(out.error());
        return text.lines()
                .filter(line -> line.startsWith("error"))
                .findFirst()
                .orElseGet(() -> text.lines().findFirst().orElse(""));
    }
}
