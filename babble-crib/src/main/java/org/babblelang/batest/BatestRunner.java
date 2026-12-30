package org.babblelang.batest;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.script.ScriptContext;
import javax.script.ScriptException;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.common.TestOnly;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticCategory;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.BabbleSession;
import org.babblelang.engine.ClassPathModuleSource;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.engine.ModuleSource;
import org.babblelang.engine.StdModuleSource;
import org.babblelang.engine.TypeCheckException;
import org.babblelang.ir.IrObserver;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.babblelang.runtime.jvm.BabbleException;

/**
 * Executes a single {@link BatestFile.BatestCase} on a fresh Babble runtime and produces a
 * leak-free normalized {@link CaseOutcome} ({@code BIP009} §4, {@code BIP029-I2}).
 */
public final class BatestRunner {
    private static final String BABBLE_EXCEPTION_PREFIX = BabbleException.class.getName() + ": ";
    private static final String SCRIPT_EXCEPTION_PREFIX = ScriptException.class.getName() + ": ";
    private static final Pattern TRAILING_LOCATION =
            Pattern.compile(
                    " in \\S+? at line number \\d+(?:(?:, column| at column number| column) \\d+)?$");
    private static final Pattern LEXICAL_LINE =
            Pattern.compile("^Lexical error at line \\d+:\\d+: ");
    private static final Pattern ASSERTION_LINE =
            Pattern.compile("^Assertion failed at line -?\\d+: ");
    private static final Pattern REASON_LINE =
            Pattern.compile(" because of the (assignment|call) at line \\d+\\)");
    private static final Pattern TYPE_ID_PAIR =
            Pattern.compile(" \\(expected T\\d+, got T\\d+\\)$");

    /**
     * The operating system's reason, in its locale, that {@code FileInputStream} and friends append
     * to the path.
     */
    private static final Pattern OS_FILE_ERROR =
            Pattern.compile("^(java\\.io\\.FileNotFoundException: .*) \\([^()]*\\)$");

    /** JDK 22+ words a reflective call on a receiver of the wrong class differently from JDK 21. */
    private static final Pattern WRONG_RECEIVER =
            Pattern.compile("object of type \\S+ is not an instance of \\S+$");

    public enum Kind {
        OK,
        USER_ERROR,
        INTERNAL_CRASH
    }

    public record CaseOutcome(
            Kind kind,
            String text,
            String stdout,
            String stderr,
            String error,
            Throwable crash,
            String renderedDiagnostic,
            List<BabbleFrame> frames,
            boolean compileTimeError,
            boolean hasCompilerWarnings) {
        public CaseOutcome {
            text = text != null ? text : "";
            stdout = stdout != null ? stdout : "";
            stderr = stderr != null ? stderr : "";
            renderedDiagnostic = renderedDiagnostic != null ? renderedDiagnostic : "";
            frames = frames != null ? List.copyOf(frames) : List.of();
        }

        public CaseOutcome(
                Kind kind,
                String text,
                String stdout,
                String stderr,
                String error,
                Throwable crash) {
            this(kind, text, stdout, stderr, error, crash, "", List.of(), false, false);
        }

        public CaseOutcome(
                Kind kind,
                String text,
                String stdout,
                String stderr,
                String error,
                Throwable crash,
                String renderedDiagnostic,
                List<BabbleFrame> frames) {
            this(
                    kind,
                    text,
                    stdout,
                    stderr,
                    error,
                    crash,
                    renderedDiagnostic,
                    frames,
                    false,
                    false);
        }
    }

    public record RunResult(
            CaseOutcome outcome,
            List<IrSnapshot> capturedIr,
            int activeOptLevel,
            boolean compiledMode,
            List<EquivalentRun> equivalentRuns) {
        public RunResult {
            capturedIr = capturedIr != null ? List.copyOf(capturedIr) : List.of();
            equivalentRuns = equivalentRuns != null ? List.copyOf(equivalentRuns) : List.of();
        }

        public RunResult(
                CaseOutcome outcome,
                List<IrSnapshot> capturedIr,
                int activeOptLevel,
                boolean compiledMode) {
            this(outcome, capturedIr, activeOptLevel, compiledMode, List.of());
        }
    }

    /**
     * The run of one {@code ;; babble equivalent} block in the same mode as its case ({@code
     * BIP029-D12}), with its final HIR when the block applies to the active optimization level.
     */
    public record EquivalentRun(
            BatestFile.Equivalence equivalence, CaseOutcome outcome, List<IrSnapshot> capturedIr) {
        public EquivalentRun {
            capturedIr = capturedIr != null ? List.copyOf(capturedIr) : List.of();
        }
    }

    private static final ClassPathModuleSource EMBEDDED_STD =
            new ClassPathModuleSource(
                    StdModuleSource.class.getClassLoader(), StdModuleSource.STD_RESOURCE_PREFIX);

    private BatestRunner() {}

    public static CaseOutcome run(BatestFile file, BatestFile.BatestCase testCase) {
        return runWithIr(file, testCase, null, null).outcome();
    }

    public static CaseOutcome run(
            BatestFile file, BatestFile.BatestCase testCase, BabbleScriptEngine.Mode mode) {
        return runWithIr(file, testCase, mode, null).outcome();
    }

    @TestOnly
    public static RunResult runWithIr(BatestFile file, BatestFile.BatestCase testCase) {
        return runWithIr(file, testCase, null, null, null, false);
    }

    @TestOnly
    public static RunResult runWithIr(
            BatestFile file, BatestFile.BatestCase testCase, boolean forcePortable) {
        return runWithIr(file, testCase, null, null, null, forcePortable);
    }

    public static RunResult runWithIr(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BabbleScriptEngine.Mode mode,
            Integer optLevelOverride) {
        return runWithIr(file, testCase, mode, optLevelOverride, null, false);
    }

    public static RunResult runWithIr(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BabbleScriptEngine.Mode mode,
            Integer optLevelOverride,
            Boolean verifyOverride) {
        return runWithIr(file, testCase, mode, optLevelOverride, verifyOverride, false);
    }

    public static RunResult runWithIr(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BabbleScriptEngine.Mode mode,
            Integer optLevelOverride,
            Boolean verifyOverride,
            boolean forcePortable) {
        RunResult main =
                execute(
                        file,
                        testCase,
                        mode,
                        optLevelOverride,
                        verifyOverride,
                        forcePortable,
                        false);
        if (testCase.equivalences().isEmpty()) {
            return main;
        }
        List<EquivalentRun> equivalentRuns = new ArrayList<>();
        for (BatestFile.Equivalence eq : testCase.equivalences()) {
            RunResult run =
                    execute(
                            file,
                            testCase.withCode(eq.code()),
                            mode,
                            optLevelOverride,
                            verifyOverride,
                            forcePortable,
                            main.compiledMode() && eq.appliesTo(main.activeOptLevel()));
            equivalentRuns.add(new EquivalentRun(eq, run.outcome(), run.capturedIr()));
        }
        return new RunResult(
                main.outcome(),
                main.capturedIr(),
                main.activeOptLevel(),
                main.compiledMode(),
                equivalentRuns);
    }

    /**
     * Runs {@code testCase} once, capturing the IR its expectations ask for, and the final HIR when
     * {@code captureFinalHir} is set or one of its equivalences applies to the active level.
     */
    private static RunResult execute(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BabbleScriptEngine.Mode mode,
            Integer optLevelOverride,
            Boolean verifyOverride,
            boolean forcePortable,
            boolean captureFinalHir) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (mode != null) {
            engine.put(BabbleScriptEngine.MODE, mode.name().toLowerCase(Locale.ROOT));
        }
        if (optLevelOverride != null) {
            engine.put(BabbleCompiler.OPT_LEVEL, optLevelOverride);
        }
        if (verifyOverride != null) {
            engine.put(BabbleCompiler.VERIFY, verifyOverride);
        }

        Map<String, String> effectiveModules = file.modules();
        if (!testCase.caseModules().isEmpty()) {
            Map<String, String> merged = new LinkedHashMap<>(file.modules());
            merged.putAll(testCase.caseModules());
            effectiveModules = merged;
        }
        ModuleSource primary = new MapModuleSource(effectiveModules);
        ModuleSource moduleSource =
                forcePortable
                        ? new StdModuleSource(
                                primary, List.of(), EMBEDDED_STD, CompilationTarget.JVM, true, true)
                        : primary;
        engine.put(BabbleScriptEngine.MODULE_SOURCE, moduleSource);

        boolean isCompile = engine.getMode() == BabbleScriptEngine.Mode.COMPILE;
        int activeOpt = isCompile ? BabbleCompiler.resolveOptLevel(engine) : -1;
        List<IrSnapshot> capturedIr = new ArrayList<>();
        boolean finalHir =
                isCompile
                        && (captureFinalHir
                                || testCase.equivalences().stream()
                                        .anyMatch(eq -> eq.appliesTo(activeOpt)));
        if (isCompile && (finalHir || !testCase.irExpectations().isEmpty())) {
            engine.put(
                    BabbleCompiler.IR_OBSERVER,
                    new CapturingIrObserver(
                            testCase.irExpectations(), activeOpt, finalHir, capturedIr));
        }

        ScriptContext context = new SimpleScriptContext();
        context.setBindings(engine.createBindings(), ScriptContext.ENGINE_SCOPE);
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        context.setWriter(out);
        context.setErrorWriter(err);

        Map<String, String> sourceTexts = new LinkedHashMap<>(effectiveModules);
        List<Diagnostic> capturedDiags = new ArrayList<>();
        List<String> suppressedSummaries = new ArrayList<>();
        context.setAttribute(
                EngineDiagnostics.DIAGNOSTIC_CAPTURE, capturedDiags, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(
                EngineDiagnostics.SUPPRESS_ERROR_WRITER, Boolean.TRUE, ScriptContext.ENGINE_SCOPE);
        context.setAttribute(
                EngineDiagnostics.SUPPRESSED_SUMMARY_CAPTURE,
                suppressedSummaries,
                ScriptContext.ENGINE_SCOPE);

        SourceLookup stdLookup =
                EngineDiagnostics.standardLibrarySourceLookup(CompilationTarget.JVM, forcePortable);
        SourceLookup currentLookup = SourceLookup.EMPTY;
        boolean hasCompilerWarnings = false;
        List<String> diagChunks = new ArrayList<>();

        try {
            if (testCase.session()) {
                BabbleSession session = engine.newSession(context);
                if (!file.preamble().isEmpty()
                        && BabbleSession.classify(file.preamble()) != BabbleSession.Input.EMPTY) {
                    currentLookup = updateLookup(sourceTexts, file.preamble(), stdLookup, context);
                    session.eval(file.preamble());
                    hasCompilerWarnings |= BatestBlockParsers.hasCompilerWarnings(capturedDiags);
                    flushDiagnosticChunk(
                            capturedDiags, suppressedSummaries, currentLookup, diagChunks);
                }
                for (String input : testCase.inputs()) {
                    currentLookup = updateLookup(sourceTexts, input, stdLookup, context);
                    session.eval(input);
                    hasCompilerWarnings |= BatestBlockParsers.hasCompilerWarnings(capturedDiags);
                    flushDiagnosticChunk(
                            capturedDiags, suppressedSummaries, currentLookup, diagChunks);
                }
            } else {
                String source =
                        file.preamble().isEmpty()
                                ? testCase.code()
                                : file.preamble() + "\n" + testCase.code();
                currentLookup = updateLookup(sourceTexts, source, stdLookup, context);
                engine.eval(source, context);
                hasCompilerWarnings |= BatestBlockParsers.hasCompilerWarnings(capturedDiags);
                flushDiagnosticChunk(capturedDiags, suppressedSummaries, currentLookup, diagChunks);
            }
            String normOut = normalizeStdout(out.toString());
            String normErr = normalizeStdout(err.toString());
            String renderedDiag = String.join("\n\n", diagChunks);
            CaseOutcome outcome =
                    new CaseOutcome(
                            Kind.OK,
                            combine(List.of(), out.toString(), null),
                            normOut,
                            normErr,
                            null,
                            null,
                            renderedDiag,
                            List.of(),
                            false,
                            hasCompilerWarnings);
            return new RunResult(outcome, capturedIr, activeOpt, isCompile);
        } catch (org.babblelang.engine.ExecutionInterruptedError interrupted) {
            throw interrupted;
        } catch (Throwable t) {
            hasCompilerWarnings |= BatestBlockParsers.hasCompilerWarnings(capturedDiags);
            CaseOutcome base = classifyFailure(t, List.of(), out.toString());
            String normErr = normalizeStdout(err.toString());
            boolean compileTimeError =
                    (t instanceof TypeCheckException)
                            || (t instanceof DiagnosticScriptException dse
                                    && dse.frames().isEmpty()
                                    && dse.diagnostics().stream()
                                            .noneMatch(d ->
                                                    d.code().category()
                                                            == DiagnosticCategory.RUNTIME));
            boolean hasRuntimeErrorOrTraceChannel =
                    testCase.expectedError() != null
                            || testCase.jvmOnly().error() != null
                            || testCase.wasmOnly().error() != null
                            || !testCase.stacktraceExpectations().isEmpty();
            List<Diagnostic> diags;
            if (compileTimeError) {
                diags = BatestBlockParsers.combineCompileDiagnostics(capturedDiags, t);
            } else if (!hasRuntimeErrorOrTraceChannel) {
                diags = extractRuntimeDiagnostics(t, capturedDiags);
            } else {
                diags = List.copyOf(capturedDiags);
            }
            String chunk =
                    BatestBlockParsers.renderRichPlain(diags, currentLookup, suppressedSummaries);
            if (!chunk.isEmpty()) {
                diagChunks.add(chunk);
            }
            capturedDiags.clear();
            suppressedSummaries.clear();
            List<BabbleFrame> frames = extractFrames(t);
            String renderedDiag = String.join("\n\n", diagChunks);
            CaseOutcome outcome =
                    new CaseOutcome(
                            base.kind(),
                            base.text(),
                            base.stdout(),
                            normErr,
                            base.error(),
                            base.crash(),
                            renderedDiag,
                            frames,
                            compileTimeError,
                            hasCompilerWarnings);
            return new RunResult(outcome, capturedIr, activeOpt, isCompile);
        }
    }

    private static SourceLookup updateLookup(
            Map<String, String> sourceTexts,
            String input,
            SourceLookup stdLookup,
            ScriptContext context) {
        sourceTexts.put("<input>", input);
        SourceLookup lookup = SourceLookup.ofMap(sourceTexts).orElse(stdLookup);
        context.setAttribute(EngineDiagnostics.SOURCE_LOOKUP, lookup, ScriptContext.ENGINE_SCOPE);
        return lookup;
    }

    private static void flushDiagnosticChunk(
            List<Diagnostic> capturedDiags,
            List<String> suppressedSummaries,
            SourceLookup lookup,
            List<String> diagChunks) {
        String chunk =
                BatestBlockParsers.renderRichPlain(capturedDiags, lookup, suppressedSummaries);
        if (!chunk.isEmpty()) {
            diagChunks.add(chunk);
        }
        capturedDiags.clear();
        suppressedSummaries.clear();
    }

    /**
     * Evaluates behavioral expectations for either v1 ({@code .batest}) or v2 ({@code .batest.md})
     * cases.
     *
     * @return {@code null} if all behavioral expectations match, otherwise a descriptive mismatch
     *     message
     */
    public static String evaluateBehavioral(BatestFile.BatestCase testCase, CaseOutcome outcome) {
        return evaluateBehavioral(testCase, outcome, BatestFile.Backend.JVM);
    }

    /**
     * Evaluates behavioral expectations as {@code backend} sees them ({@code BIP029-D11}): its
     * {@code backend:} blocks replace the unscoped ones. On Wasm, a case whose backend-scoped
     * blocks no longer differ in practice (the Wasm outcome also satisfies the JVM's) fails, so a
     * fixed divergence cannot stay declared.
     *
     * @return {@code null} if all behavioral expectations match, otherwise a descriptive mismatch
     *     message
     */
    public static String evaluateBehavioral(
            BatestFile.BatestCase testCase, CaseOutcome outcome, BatestFile.Backend backend) {
        String own = evaluateExpectations(testCase.forBackend(backend), outcome);
        if (own != null
                || backend != BatestFile.Backend.WASM
                || testCase.backendScopedChannels().isEmpty()) {
            return own;
        }
        if (evaluateExpectations(testCase.forBackend(BatestFile.Backend.JVM), outcome) == null) {
            return "Backend-specific expectations no longer differ: merge the backend: blocks"
                    + " into one";
        }
        return null;
    }

    private static String evaluateExpectations(
            BatestFile.BatestCase testCase, CaseOutcome outcome) {
        if (outcome.kind() == Kind.INTERNAL_CRASH) {
            return "INTERNAL_CRASH";
        }
        // Independent stdout, stderr, diagnostic-warning, and error/Kind checks (BIP029-D3,
        // BIP029-D4).
        List<String> failures = new ArrayList<>();
        if (outcome.hasCompilerWarnings() && testCase.expectedDiagnostic() == null) {
            failures.add(
                    "unexpected compiler warning(s) without a 'diagnostic' block:\n"
                            + outcome.renderedDiagnostic());
        }
        boolean expectsErrorViaDiagOrTrace =
                testCase.expectedError() == null
                        && ((testCase.expectedDiagnostic() != null
                                        && !testCase.expectedDiagnostic().expectsWarningOnly())
                                || !testCase.stacktraceExpectations().isEmpty());
        if (testCase.expectedError() == null && !expectsErrorViaDiagOrTrace) {
            if (outcome.kind() != Kind.OK) {
                failures.add(
                        "expected success (no error block) but failed with error: <"
                                + outcome.error()
                                + ">");
            }
        } else if (expectsErrorViaDiagOrTrace) {
            if (outcome.kind() != Kind.USER_ERROR) {
                failures.add(
                        "expected error (diagnostic/stacktrace block) but succeeded (stdout: <"
                                + outcome.stdout()
                                + ">)");
            }
        } else {
            if (outcome.kind() != Kind.USER_ERROR) {
                failures.add(
                        "expected runtime error: "
                                + (testCase.expectedError().anyOf() ? "any of <" : "<")
                                + testCase.expectedError().text()
                                + "> but succeeded (stdout: <"
                                + outcome.stdout()
                                + ">)");
            } else if (outcome.compileTimeError()) {
                failures.add(
                        "error block is reserved for runtime errors, but case failed at compile"
                                + " time:\n"
                                + outcome.renderedDiagnostic());
            } else if (!testCase.expectedError().matches(outcome.error())) {
                failures.add(
                        "error mismatch ==> expected: "
                                + (testCase.expectedError().anyOf() ? "any of <" : "<")
                                + testCase.expectedError().text()
                                + "> but was: <"
                                + outcome.error()
                                + ">");
            }
        }
        if (!testCase.expectedStdout().matches(outcome.stdout())) {
            failures.add(
                    "stdout mismatch ==> expected: <"
                            + testCase.expectedStdout().text()
                            + "> but was: <"
                            + outcome.stdout()
                            + ">");
        }
        if (!testCase.expectedStderr().matches(outcome.stderr())) {
            failures.add(
                    "stderr mismatch ==> expected: <"
                            + testCase.expectedStderr().text()
                            + "> but was: <"
                            + outcome.stderr()
                            + ">");
        }
        return failures.isEmpty() ? null : String.join("\n", failures);
    }

    public static CaseOutcome classifyFailure(Throwable t, List<String> warnings, String stdout) {
        String normOut = normalizeStdout(stdout);
        String normErr = String.join("\n", warnings);
        if (t instanceof StackOverflowError || t.getCause() instanceof StackOverflowError) {
            return new CaseOutcome(
                    Kind.USER_ERROR,
                    combine(warnings, stdout, "Stack overflow"),
                    normOut,
                    normErr,
                    "Stack overflow",
                    null);
        }
        if (t instanceof BootstrapMethodError bme) {
            BabbleException babble = findCause(bme, BabbleException.class);
            if (babble != null) {
                String normalized =
                        normalizeMessage(
                                babble.getMessage() != null
                                        ? babble.getMessage()
                                        : babble.toString());
                return new CaseOutcome(
                        Kind.USER_ERROR,
                        combine(warnings, stdout, normalized),
                        normOut,
                        normErr,
                        normalized,
                        null);
            }
            return new CaseOutcome(
                    Kind.INTERNAL_CRASH, bme.toString(), normOut, normErr, null, bme);
        }
        if (t instanceof BabbleException babble) {
            String normalized =
                    normalizeMessage(
                            babble.getMessage() != null ? babble.getMessage() : babble.toString());
            return new CaseOutcome(
                    Kind.USER_ERROR,
                    combine(warnings, stdout, normalized),
                    normOut,
                    normErr,
                    normalized,
                    null);
        }
        if (t instanceof ScriptException se) {
            Throwable cause = se.getCause();
            if (cause != null && !(cause instanceof BabbleException)) {
                return new CaseOutcome(
                        Kind.INTERNAL_CRASH, se.toString(), normOut, normErr, null, cause);
            }
            String msg = se.getMessage();
            boolean isUserError =
                    se instanceof TypeCheckException
                            || cause instanceof BabbleException
                            || (msg != null
                                    && (msg.startsWith(BABBLE_EXCEPTION_PREFIX)
                                            || msg.startsWith(
                                                    "org.babblelang.runtime.tensor.TensorShapeException: ")
                                            || msg.startsWith(
                                                    "java.lang.ArrayIndexOutOfBoundsException")
                                            || msg.startsWith(
                                                    "java.lang.NegativeArraySizeException")
                                            || msg.startsWith("java.lang.ArrayStoreException")));
            if (!isUserError) {
                return new CaseOutcome(
                        Kind.INTERNAL_CRASH, se.toString(), normOut, normErr, null, se);
            }
            String normalized = normalizeMessage(msg);
            return new CaseOutcome(
                    Kind.USER_ERROR,
                    combine(warnings, stdout, normalized),
                    normOut,
                    normErr,
                    normalized,
                    null);
        }
        return new CaseOutcome(Kind.INTERNAL_CRASH, t.toString(), normOut, normErr, null, t);
    }

    private static final class CapturingIrObserver implements IrObserver {
        private final List<BatestFile.IrExpectation> expectations;
        private final int activeOpt;
        private final boolean finalHir;
        private final List<IrSnapshot> sink;

        CapturingIrObserver(
                List<BatestFile.IrExpectation> expectations,
                int activeOpt,
                boolean finalHir,
                List<IrSnapshot> sink) {
            this.expectations = expectations;
            this.activeOpt = activeOpt;
            this.finalHir = finalHir;
            this.sink = sink;
        }

        @Override
        public boolean wants(IrTier tier, int optLevel, String stage) {
            if (optLevel != activeOpt) {
                return false;
            }
            if (finalHir && tier == IrTier.HIR && IrSnapshot.STAGE_FINAL.equals(stage)) {
                return true;
            }
            for (BatestFile.IrExpectation exp : expectations) {
                if (exp.tier() == tier && exp.appliesTo(optLevel) && exp.matchesStage(stage)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public void onSnapshot(IrSnapshot snapshot) {
            sink.add(snapshot);
        }
    }

    private static List<Diagnostic> extractRuntimeDiagnostics(
            Throwable t, List<Diagnostic> captured) {
        Set<Diagnostic> combined = new LinkedHashSet<>();
        if (captured != null) {
            combined.addAll(captured);
        }
        if (t instanceof DiagnosticScriptException dse && !dse.diagnostics().isEmpty()) {
            combined.addAll(dse.diagnostics());
        } else if (t instanceof BabbleException || t instanceof ScriptException) {
            Throwable root =
                    t instanceof ScriptException && t.getCause() != null ? t.getCause() : t;
            combined.add(EngineDiagnostics.runtimeDiagnostic(root, SourceSpan.UNKNOWN));
        }
        return List.copyOf(combined);
    }

    private static List<BabbleFrame> extractFrames(Throwable t) {
        if (t instanceof DiagnosticScriptException dse) {
            return dse.frames();
        }
        return List.of();
    }

    private static <T extends Throwable> T findCause(Throwable t, Class<T> type) {
        Throwable cur = t;
        while (cur != null) {
            if (type.isInstance(cur)) {
                return type.cast(cur);
            }
            cur = cur.getCause();
        }
        return null;
    }

    public static List<String> extractNormalizedWarnings(String errorText) {
        if (errorText == null || errorText.isEmpty()) {
            return List.of();
        }
        String normalized = errorText.replace("\r\n", "\n").replace('\r', '\n');
        List<String> warnings = new ArrayList<>();
        for (String line : normalized.split("\n")) {
            if (line.startsWith("Warning: ")) {
                warnings.add(stripTrailingLocation(line).strip());
            }
        }
        return warnings;
    }

    public static String normalizeStdout(String stdout) {
        if (stdout == null || stdout.isEmpty()) {
            return "";
        }
        return stdout.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    /** Applies BIP009-D5 normalization rules to a raw Babble error string. */
    public static String normalizeMessage(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replace("\r\n", "\n").replace('\r', '\n').strip();
        boolean stripped;
        do {
            stripped = false;
            if (text.startsWith(SCRIPT_EXCEPTION_PREFIX)) {
                text = text.substring(SCRIPT_EXCEPTION_PREFIX.length());
                stripped = true;
            }
            if (text.startsWith(BABBLE_EXCEPTION_PREFIX)) {
                text = text.substring(BABBLE_EXCEPTION_PREFIX.length());
                stripped = true;
            }
            String tensorPrefix = "org.babblelang.runtime.tensor.TensorShapeException: ";
            if (text.startsWith(tensorPrefix)) {
                text = text.substring(tensorPrefix.length());
                stripped = true;
            }
        } while (stripped);

        text = stripTrailingLocation(text);
        text = LEXICAL_LINE.matcher(text).replaceFirst("Lexical error: ");
        text = ASSERTION_LINE.matcher(text).replaceFirst("Assertion failed: ");
        text = REASON_LINE.matcher(text).replaceAll(" because of the $1)");
        text = TYPE_ID_PAIR.matcher(text).replaceFirst(" (expected T#, got T#)");
        text = OS_FILE_ERROR.matcher(text).replaceFirst("$1 (<OS error>)");
        text =
                WRONG_RECEIVER
                        .matcher(text)
                        .replaceFirst("object is not an instance of declaring class");
        return text.strip();
    }

    private static String stripTrailingLocation(String text) {
        String current = text.strip();
        while (true) {
            String next = TRAILING_LOCATION.matcher(current).replaceFirst("");
            if (next.equals(current)) {
                return current;
            }
            current = next.stripTrailing();
        }
    }

    private static String combine(List<String> warnings, String stdout, String errorLine) {
        StringBuilder sb = new StringBuilder();
        for (String warning : warnings) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(warning);
        }
        String normalizedOut =
                stdout == null ? "" : stdout.replace("\r\n", "\n").replace('\r', '\n');
        if (!normalizedOut.isBlank()) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(normalizedOut.stripTrailing());
        }
        if (errorLine != null && !errorLine.isEmpty()) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append(errorLine);
        }
        return sb.toString().strip();
    }
}
