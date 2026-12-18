package org.babblelang.tests.batest;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.babblelang.analysis.CompilationTarget;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.backend.wasm.WatPrinter;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestFilter;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.BatestShard;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.common.BabbleFrame;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.engine.MapModuleSource;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.babblelang.tests.NodeWasmRunner;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * 4th-mode WebAssembly 3.0 parity runner for <code>babble-tests/src/test/batest/**&#47;*.batest.md
 * </code> ({@code BIP025-I5}, {@code BIP025-D10}).
 *
 * <p>Automatically discovers every {@code .batest.md} case, lowers it to target-neutral HIR,
 * filters by {@link org.babblelang.backend.wasm.WasmPortabilityChecker}, compiles portable cases to
 * verified Wasm 3.0 ({@code wasm-js}), executes them in {@link NodeWasmRunner} (V8), and checks
 * exact behavioral parity (stdout, stderr, normalized errors) plus {@code wat} IR blocks. Runs in
 * every compiled Surefire execution: {@code compiled-tests-O0} ({@code compiler-wasm-o0}), {@code
 * compiled-tests} ({@code compiler-wasm-o1}) and, under {@code -PO2} or {@code -Pbatest}, {@code
 * compiled-tests-O2} ({@code compiler-wasm-o2}); every case is reported, and one this engine does
 * not judge must be declared in a {@code skip} block ({@code BIP067-D3}).
 */
public class WasmBatestTestCase {

    private static final BatestIrUpdater IR_UPDATER = new BatestIrUpdater();

    @AfterAll
    static void flushIrUpdatesIfEnabled() throws IOException {
        if (BatestIrUpdater.isEnabled() && IR_UPDATER.hasUpdates()) {
            Assertions.fail(IR_UPDATER.flushAll());
        }
    }

    @TestFactory
    public Stream<DynamicNode> wasmBatestSuite() throws IOException {
        BabbleScriptEngine probe =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (probe.getMode() != BabbleScriptEngine.Mode.COMPILE) {
            return Stream.empty();
        }
        if (!NodeWasmRunner.isNodeAvailable()) {
            return Stream.of(
                    DynamicTest.dynamicTest(
                            "Node.js runtime required for Wasm 4-mode parity",
                            () -> Assumptions.assumeTrue(false, "Node.js not available")));
        }

        String filterRaw = System.getProperty("batest.filter");
        BatestFilter filter = BatestFilter.parse(filterRaw);
        BatestShard shard = BatestShard.parse(System.getProperty("batest.shard"));
        BatestEngine batestEngine = BatestEngine.forWasm(BabbleCompiler.resolveOptLevel(probe));
        BatestOutcomeWriter writer =
                BatestOutcomeWriter.open(System.getProperty("batest.record"), batestEngine.id());
        Path root = BatestTestCase.BATEST_ROOT;
        if (!Files.isDirectory(root)) {
            return Stream.empty();
        }

        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted(
                                    Comparator.comparing(
                                            p -> root.relativize(p).toString().replace('\\', '/')))
                            .toList();
        }

        List<DynamicNode> containers = new ArrayList<>();
        for (Path path : files) {
            String rel = root.relativize(path).toString().replace('\\', '/');
            if (!filter.matchesFile(rel)) {
                continue;
            }
            String fileSkip = rel.startsWith("std/jvm/") ? "JVM-only std/jvm spec" : null;
            BatestFile batestFile = BatestParser.parse(path, rel);
            List<DynamicTest> caseTests = new ArrayList<>();
            for (BatestFile.BatestCase testCase : batestFile.cases()) {
                if (!shard.matchesCase(rel, testCase.index())
                        || !filter.matches(batestFile, testCase)) {
                    continue;
                }
                String upfrontSkip =
                        fileSkip != null
                                ? fileSkip
                                : testCase.session() ? "session case (no Wasm REPL)" : null;
                caseTests.add(
                        DynamicTest.dynamicTest(
                                testCase.displayName(),
                                path.toUri(),
                                () ->
                                        runAndRecord(
                                                batestFile,
                                                testCase,
                                                batestEngine,
                                                writer,
                                                upfrontSkip)));
            }
            if (!caseTests.isEmpty()) {
                containers.add(
                        DynamicContainer.dynamicContainer(rel, path.toUri(), caseTests.stream()));
            }
        }
        return containers.stream();
    }

    /**
     * Runs one case on this Wasm engine, records its outcome ({@code BIP067-D5}), and judges it
     * against the case's {@code skip} declarations ({@code BIP067-D3}).
     */
    private static void runAndRecord(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BatestEngine engine,
            BatestOutcomeWriter writer,
            String upfrontSkip) {
        long start = System.nanoTime();
        String declared = file.skipReason(testCase, engine);
        String skip;
        try {
            skip = upfrontSkip != null ? upfrontSkip : executeWasmCase(file, testCase);
        } catch (AssertionError | RuntimeException e) {
            if (writer != null) {
                writer.write(
                        engine,
                        file.relativePath(),
                        testCase,
                        BatestOutcomeWriter.Status.FAIL,
                        firstLine(String.valueOf(e.getMessage())),
                        (System.nanoTime() - start) / 1_000_000.0,
                        Map.of());
            }
            if (declared != null) {
                Assumptions.abort(engine.id() + " is declared to skip this case: " + declared);
            }
            throw e;
        }
        BatestOutcomeWriter.Status status =
                skip == null ? BatestOutcomeWriter.Status.PASS : BatestOutcomeWriter.Status.SKIP;
        if (writer != null) {
            writer.write(
                    engine,
                    file.relativePath(),
                    testCase,
                    status,
                    skip,
                    (System.nanoTime() - start) / 1_000_000.0,
                    Map.of());
        }
        String problem = BatestOutcomeWriter.skipProblem(engine, declared, status, skip);
        if (problem != null && !BatestOutcomeWriter.isUpdateSkipsEnabled()) {
            Assertions.fail(file.relativePath() + " :: " + testCase.displayName() + ": " + problem);
        }
        if (skip != null) {
            Assumptions.abort(skip);
        }
    }

    private static String firstLine(String text) {
        String stripped = text.strip();
        int nl = stripped.indexOf('\n');
        String line = nl < 0 ? stripped : stripped.substring(0, nl);
        return line.length() > 200 ? line.substring(0, 200) + "..." : line;
    }

    private static String executeWasmCase(BatestFile file, BatestFile.BatestCase testCase) {
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        int activeOpt = BabbleCompiler.resolveOptLevel(engine);

        Map<String, String> effectiveModules = file.modules();
        if (!testCase.caseModules().isEmpty()) {
            Map<String, String> merged = new LinkedHashMap<>(file.modules());
            merged.putAll(testCase.caseModules());
            effectiveModules = merged;
        }
        engine.put(BabbleScriptEngine.MODULE_SOURCE, new MapModuleSource(effectiveModules));

        StringWriter errWriter = new StringWriter();
        engine.getContext().setErrorWriter(errWriter);

        String source =
                file.preamble().isEmpty()
                        ? testCase.code()
                        : file.preamble() + "\n" + testCase.code();
        Map<String, String> sourceTexts = new LinkedHashMap<>(effectiveModules);
        sourceTexts.put("<input>", source);
        SourceLookup lookup =
                SourceLookup.ofMap(sourceTexts)
                        .orElse(EngineDiagnostics.standardLibrarySourceLookup());
        List<Diagnostic> capturedDiags = new ArrayList<>();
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

        // 1. Lower to target-neutral HIR (front-end compile errors are identical to JVM)
        List<BabbleScriptEngine.HirProgramModule> hirMods;
        try {
            hirMods = engine.compileSourceToHir(source, "<input>", CompilationTarget.WASM_JS);
        } catch (Throwable t) {
            List<String> warnings = BatestRunner.extractNormalizedWarnings(errWriter.toString());
            BatestRunner.CaseOutcome base = BatestRunner.classifyFailure(t, warnings, "");
            List<Diagnostic> diags =
                    t instanceof DiagnosticScriptException dse && !dse.diagnostics().isEmpty()
                            ? dse.diagnostics()
                            : capturedDiags;
            String renderedDiag =
                    diags.isEmpty()
                            ? ""
                            : DiagnosticRenderer.renderAll(
                                    diags, lookup, DiagnosticRenderer.Options.RICH_PLAIN);
            BatestRunner.CaseOutcome outcome =
                    new BatestRunner.CaseOutcome(
                            base.kind(),
                            base.text(),
                            base.stdout(),
                            base.stderr(),
                            base.error(),
                            base.crash(),
                            renderedDiag,
                            List.of());
            String behavioralError =
                    BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
            if (behavioralError != null) {
                Assertions.fail(
                        file.relativePath()
                                + " :: "
                                + testCase.displayName()
                                + " [wasm-frontend]\n"
                                + behavioralError,
                        t);
            }
            checkWasmGoldens(file, testCase, outcome, activeOpt);
            return null;
        }

        List<String> warnings = BatestRunner.extractNormalizedWarnings(errWriter.toString());

        // 2. Compile to WebAssembly 3.0 (wasm-js) — auto-skip non-portable JVM-interop cases
        List<WasmProgramLinker.ModuleInput> inputs =
                hirMods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        boolean needsDebug =
                !testCase.stacktraceExpectations().isEmpty()
                        || testCase.expectedDiagnostic() != null;
        WasmCompiler.Options opts =
                new WasmCompiler.Options(
                        CompilationTarget.WASM_JS, true, false, false, false, needsDebug, true);
        WasmCompiler.CompileResult compiled = WasmCompiler.compile(inputs, opts, "case.wasm");
        if (!compiled.ok()) {
            boolean expectsWat =
                    testCase.irExpectations().stream().anyMatch(e -> e.tier() == IrTier.WAT);
            if (expectsWat || !testCase.wasmOnly().isEmpty()) {
                Assertions.fail(
                        file.relativePath()
                                + " :: "
                                + testCase.displayName()
                                + " declares "
                                + (expectsWat ? "wat expectations" : "backend:wasm blocks")
                                + " but failed Wasm portability: "
                                + compiled.portabilityErrors());
            }
            // Non-portable (uses java.*, Java interfaces, dynamic import, etc.): the first reason
            // names the case's skip, so cases with the same blocker share one declaration
            return "not portable: " + compiled.portabilityErrors().get(0).detail();
        }

        // 3. Execute in persistent Node.js V8 worker
        NodeWasmRunner.RunOutcome run =
                NodeWasmRunner.runJs(
                        compiled.wasmBytes(),
                        compiled.jsGlue(),
                        List.of(),
                        null,
                        compiled.sourceMapJson());
        BatestRunner.CaseOutcome outcome = toCaseOutcome(run, warnings, capturedDiags, lookup);

        String behavioralError =
                BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
        if (behavioralError != null) {
            Assertions.fail(
                    file.relativePath()
                            + " :: "
                            + testCase.displayName()
                            + " [wasm-js -O"
                            + activeOpt
                            + "]\n"
                            + behavioralError);
        }
        checkWasmGoldens(file, testCase, outcome, activeOpt);

        // 4. Verify any `wat` IR blocks declared on this case (BIP025-I5, BIP029)
        List<BatestFile.IrExpectation> watExpectations =
                testCase.irExpectations().stream().filter(e -> e.tier() == IrTier.WAT).toList();
        if (!watExpectations.isEmpty()) {
            IrSnapshot watSnap =
                    new IrSnapshot(
                            IrTier.WAT,
                            null,
                            "case.wasm",
                            activeOpt,
                            IrSnapshot.STAGE_FINAL,
                            WatPrinter.asDumpable(compiled.module()));
            List<IrAssertionChecker.IrMismatch> mismatches =
                    IrAssertionChecker.checkAll(watExpectations, List.of(watSnap), activeOpt);
            if (BatestIrUpdater.isEnabled()) {
                // -Dbatest.updateIr=true blesses `wat` goldens like `hir` ones (BIP029-D9,
                // BIP029-D13).
                Path filePath = BatestTestCase.BATEST_ROOT.resolve(file.relativePath());
                List<IrAssertionChecker.IrMismatch> unblessed = new ArrayList<>();
                for (IrAssertionChecker.IrMismatch m : mismatches) {
                    if (m.actualCanonical() != null) {
                        IR_UPDATER.record(filePath, m.expectation(), m.actualCanonical());
                    } else {
                        unblessed.add(m);
                    }
                }
                mismatches = unblessed;
            }
            if (!mismatches.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                sb.append(file.relativePath())
                        .append(" :: ")
                        .append(testCase.displayName())
                        .append(" [wat -O")
                        .append(activeOpt)
                        .append("]\n");
                for (IrAssertionChecker.IrMismatch m : mismatches) {
                    sb.append(m.message()).append('\n');
                }
                Assertions.fail(sb.toString());
            }
        }
        return null;
    }

    private static void checkWasmGoldens(
            BatestFile file,
            BatestFile.BatestCase testCase,
            BatestRunner.CaseOutcome outcome,
            int activeOpt) {
        if (testCase.expectedDiagnostic() == null && testCase.stacktraceExpectations().isEmpty()) {
            return;
        }
        // On Wasm, verify logical stacktrace blocks and front-end/warning diagnostic blocks.
        List<BatestBlockParsers.GoldenMismatch> mismatches = new ArrayList<>();
        if (testCase.expectedDiagnostic() != null && !outcome.renderedDiagnostic().isEmpty()) {
            String actual = outcome.renderedDiagnostic().strip();
            if (!testCase.expectedDiagnostic().matches(actual)) {
                mismatches.add(
                        new BatestBlockParsers.GoldenMismatch(
                                true,
                                testCase.expectedDiagnostic().bodyStartLine(),
                                testCase.expectedDiagnostic().bodyEndLine(),
                                !testCase.expectedDiagnostic().regex(),
                                actual,
                                "diagnostic mismatch (line "
                                        + testCase.expectedDiagnostic().headerLine()
                                        + ") ==> expected:\n"
                                        + testCase.expectedDiagnostic().expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        for (BatestFile.StacktraceExpectation stExp : testCase.stacktraceExpectations()) {
            if (!stExp.appliesTo(activeOpt, true)) {
                continue;
            }
            String actual =
                    BatestBlockParsers.formatStacktrace(outcome.frames(), stExp.isExactInlined());
            if (!stExp.expected().equals(actual)) {
                mismatches.add(
                        new BatestBlockParsers.GoldenMismatch(
                                false,
                                stExp.bodyStartLine(),
                                stExp.bodyEndLine(),
                                true,
                                actual,
                                "stacktrace mismatch ("
                                        + stExp.describe()
                                        + ", line "
                                        + stExp.headerLine()
                                        + ") ==> expected:\n"
                                        + stExp.expected()
                                        + "\n--- actual ---\n"
                                        + actual));
            }
        }
        if (!mismatches.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append(file.relativePath())
                    .append(" :: ")
                    .append(testCase.displayName())
                    .append(" [wasm-js -O")
                    .append(activeOpt)
                    .append("]\n");
            for (BatestBlockParsers.GoldenMismatch m : mismatches) {
                sb.append(m.message()).append('\n');
            }
            Assertions.fail(sb.toString());
        }
    }

    private static BatestRunner.CaseOutcome toCaseOutcome(
            NodeWasmRunner.RunOutcome run,
            List<String> warnings,
            List<Diagnostic> capturedDiags,
            SourceLookup lookup) {
        String normOut = BatestRunner.normalizeStdout(run.stdout());
        List<String> allErrLines = new ArrayList<>(warnings);
        if (run.stderr() != null && !run.stderr().isBlank()) {
            String cleanStderr = run.stderr().replace("\r\n", "\n").replace('\r', '\n').strip();
            if (!cleanStderr.isEmpty()) {
                allErrLines.add(cleanStderr);
            }
        }
        String normErr = String.join("\n", allErrLines);
        String renderedDiag =
                capturedDiags.isEmpty()
                        ? ""
                        : DiagnosticRenderer.renderAll(
                                capturedDiags, lookup, DiagnosticRenderer.Options.RICH_PLAIN);
        if (run.ok()) {
            return new BatestRunner.CaseOutcome(
                    BatestRunner.Kind.OK,
                    normOut,
                    normOut,
                    normErr,
                    null,
                    null,
                    renderedDiag,
                    List.of());
        }
        String rawErr = run.error() != null ? run.error() : "Uncaught Babble exception";
        String normalizedErr;
        if (rawErr.contains("Maximum call stack size exceeded")) {
            normalizedErr = "Stack overflow";
        } else {
            normalizedErr =
                    BatestRunner.normalizeMessage(
                            rawErr.replaceAll("mem:(?:case\\.ba|<input>)#[^, )]+", "T#"));
        }
        List<BabbleFrame> frames = run.frames() != null ? run.frames() : List.of();
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR,
                normalizedErr,
                normOut,
                normErr,
                normalizedErr,
                null,
                renderedDiag,
                frames);
    }
}
