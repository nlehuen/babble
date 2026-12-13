package org.babblelang.tests.batest;

import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.script.SimpleScriptContext;
import org.babblelang.Main;
import org.babblelang.backend.nativecpp.CosmoToolchain;
import org.babblelang.backend.nativecpp.CppProgramLinker;
import org.babblelang.backend.nativecpp.NativeAotCompiler;
import org.babblelang.backend.nativecpp.NativeCompileOptions;
import org.babblelang.batest.BatestBlockParsers;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.batest.BatestRunner;
import org.babblelang.batest.IrAssertionChecker;
import org.babblelang.common.BabbleFrame;
import org.babblelang.diagnostics.Diagnostic;
import org.babblelang.diagnostics.DiagnosticRenderer;
import org.babblelang.diagnostics.SourceLookup;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.babblelang.engine.DiagnosticScriptException;
import org.babblelang.engine.EngineDiagnostics;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTier;
import org.babblelang.tests.RepoPaths;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/**
 * Executes {@code .batest.md} specifications that target the Native C++17 backend ({@code
 * BIP050-I1}) across {@code -O0}, {@code -O1}, and {@code -O2}, verifying compiled binary {@code
 * stdout}/{@code stderr}/{@code error}, {@code BIP062} {@code [inlined]} stack traces, and {@code
 * ```cpp} IR golden assertions.
 */
public class NativeCppBatestTestCase {
    private static final Path BATEST_ROOT = RepoPaths.resolve("babble-tests/src/test/batest");
    private static final Pattern FRAME_LINE =
            Pattern.compile("^    at (.+) \\(([^:()]+)(?::(\\d+))?\\)( \\[inlined\\])?$");

    @TestFactory
    public Stream<DynamicNode> nativeCppLoweringSpecs() throws Exception {
        BabbleScriptEngine probe =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        if (probe.getMode() != BabbleScriptEngine.Mode.COMPILE) {
            return Stream.empty();
        }
        int engineOpt = org.babblelang.compiler.BabbleCompiler.resolveOptLevel(probe);
        List<Integer> optsToRun = engineOpt == 1 ? List.of(0, 1, 2) : List.of(engineOpt);

        List<Path> paths;
        try (Stream<Path> walk = Files.walk(BATEST_ROOT)) {
            paths =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted()
                            .toList();
        }
        List<BatestFile> cppFiles = new ArrayList<>();
        for (Path p : paths) {
            String rel = BATEST_ROOT.relativize(p).toString().replace('\\', '/');
            BatestFile bf = BatestParser.parse(p, rel);
            boolean hasCpp =
                    rel.equals("compiler/native_cpp_lowering.batest.md")
                            || bf.cases().stream()
                                    .anyMatch(c ->
                                            c.irExpectations().stream()
                                                    .anyMatch(e -> e.tier() == IrTier.CPP));
            if (hasCpp) {
                cppFiles.add(bf);
            }
        }
        Assertions.assertFalse(
                cppFiles.isEmpty(), "Expected compiler/native_cpp_lowering.batest.md");

        List<DynamicNode> containers = new ArrayList<>();
        for (BatestFile file : cppFiles) {
            for (int opt : optsToRun) {
                List<DynamicTest> tests = new ArrayList<>();
                for (BatestFile.BatestCase tc : file.cases()) {
                    final int activeOpt = opt;
                    tests.add(
                            DynamicTest.dynamicTest(
                                    tc.displayName() + " [native -O" + activeOpt + "]",
                                    () -> runCaseOnNative(file, tc, activeOpt)));
                }
                containers.add(
                        DynamicContainer.dynamicContainer(
                                file.relativePath() + " [native -O" + opt + "]", tests));
            }
        }
        return containers.stream();
    }

    @Test
    public void testCliCompileNativeAndEmitCpp(@TempDir Path tmp) throws Exception {
        Path script = tmp.resolve("cli_native.ba");
        Files.writeString(
                script,
                """
                def greet = fn (who: string): string -> ("Hello, " + who + "!")
                println(greet("Cosmopolitan"))
                """,
                StandardCharsets.UTF_8);

        // 1. CLI --emit-cpp default output (<stem>_cpp directory)
        StringWriter out1 = new StringWriter();
        StringWriter err1 = new StringWriter();
        int rc1 =
                Main.run(
                        new String[] {
                            "-compile", "-target", "native", "--emit-cpp", "-O2", script.toString()
                        },
                        new java.io.BufferedReader(new java.io.StringReader("")),
                        new PrintWriter(out1),
                        new PrintWriter(err1),
                        false);
        Assertions.assertEquals(0, rc1, err1.toString());
        Path dumpDir = tmp.resolve("cli_native_cpp");
        Assertions.assertTrue(Files.isRegularFile(dumpDir.resolve("program.cpp")));
        Assertions.assertTrue(Files.isRegularFile(dumpDir.resolve("babble_rt.hpp")));
        Assertions.assertTrue(Files.isRegularFile(dumpDir.resolve("compile.sh")));

        // 2. CLI -compile -target native executable
        Path exe = tmp.resolve("cli_native.com");
        StringWriter out2 = new StringWriter();
        StringWriter err2 = new StringWriter();
        int rc2 =
                Main.run(
                        new String[] {
                            "-compile",
                            "-target",
                            "native",
                            "-O2",
                            "-o",
                            exe.toString(),
                            script.toString()
                        },
                        new java.io.BufferedReader(new java.io.StringReader("")),
                        new PrintWriter(out2),
                        new PrintWriter(err2),
                        false);
        Assertions.assertEquals(0, rc2, err2.toString());
        Assertions.assertTrue(Files.isRegularFile(exe));

        Process p = new ProcessBuilder(exe.toString()).start();
        String stdout;
        try (InputStream in = p.getInputStream()) {
            stdout = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Assertions.assertEquals(0, p.waitFor());
        Assertions.assertEquals("Hello, Cosmopolitan!\n", stdout.replace("\r\n", "\n"));
    }

    private static void runCaseOnNative(
            BatestFile file, BatestFile.BatestCase testCase, int activeOpt) throws Exception {
        String source =
                file.preamble().isEmpty()
                        ? testCase.code()
                        : file.preamble() + "\n" + testCase.code();
        Map<String, String> effectiveModules = new LinkedHashMap<>(file.modules());
        effectiveModules.putAll(testCase.caseModules());

        Map<String, String> sourceTexts = new LinkedHashMap<>(effectiveModules);
        sourceTexts.put("<input>", source);
        SourceLookup lookup =
                SourceLookup.ofMap(sourceTexts)
                        .orElse(EngineDiagnostics.standardLibrarySourceLookup());

        SimpleScriptContext ctx = new SimpleScriptContext();
        StringWriter errSw = new StringWriter();
        ctx.setErrorWriter(new PrintWriter(errSw));
        List<Diagnostic> capturedDiags = new ArrayList<>();
        ctx.setAttribute(EngineDiagnostics.SOURCE_LOOKUP, lookup, SimpleScriptContext.ENGINE_SCOPE);
        ctx.setAttribute(
                EngineDiagnostics.DIAGNOSTIC_CAPTURE,
                capturedDiags,
                SimpleScriptContext.ENGINE_SCOPE);

        boolean needsDebug =
                !testCase.stacktraceExpectations().isEmpty()
                        || testCase.expectedDiagnostic() != null;
        NativeCompileOptions options = NativeCompileOptions.defaults(activeOpt, needsDebug);

        CppProgramLinker.LinkResult linked;
        try {
            linked =
                    NativeAotCompiler.compileInMemory(
                            source, "<input>", effectiveModules, ctx, options);
        } catch (Throwable t) {
            List<String> warnings = BatestRunner.extractNormalizedWarnings(errSw.toString());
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
            String err =
                    BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
            if (err != null) {
                Assertions.fail(
                        file.relativePath()
                                + " :: "
                                + testCase.displayName()
                                + " [native-frontend]\n"
                                + err,
                        t);
            }
            return;
        }

        Assertions.assertTrue(
                linked.ok(),
                () ->
                        file.relativePath()
                                + " :: "
                                + testCase.displayName()
                                + " failed native linking: "
                                + linked.errors());

        // Compile C++17 translation unit to native binary and execute
        Path tmpExe = Files.createTempFile("babble-native-batest-", ".bin");
        try {
            CosmoToolchain.compileToExecutable(
                    linked.model().fullTranslationUnit(), tmpExe, options);
            Process proc = new ProcessBuilder(tmpExe.toAbsolutePath().toString()).start();
            String rawStdout;
            String rawStderr;
            try (InputStream outIn = proc.getInputStream();
                    InputStream errIn = proc.getErrorStream()) {
                rawStdout = new String(outIn.readAllBytes(), StandardCharsets.UTF_8);
                rawStderr = new String(errIn.readAllBytes(), StandardCharsets.UTF_8);
            }
            int exitCode = proc.waitFor();
            List<String> warnings = BatestRunner.extractNormalizedWarnings(errSw.toString());
            BatestRunner.CaseOutcome outcome =
                    parseNativeRunOutcome(exitCode, rawStdout, rawStderr, warnings);

            String behavioralErr =
                    BatestRunner.evaluateBehavioral(testCase, outcome, BatestFile.Backend.WASM);
            if (behavioralErr != null) {
                Assertions.fail(
                        file.relativePath()
                                + " :: "
                                + testCase.displayName()
                                + " [native -O"
                                + activeOpt
                                + "]\n"
                                + behavioralErr
                                + "\n--- raw stderr ---\n"
                                + rawStderr);
            }

            // Check stacktrace expectations (including [inlined] frames!)
            for (BatestFile.StacktraceExpectation stExp : testCase.stacktraceExpectations()) {
                if (!stExp.appliesTo(activeOpt, true)) {
                    continue;
                }
                String actual =
                        BatestBlockParsers.formatStacktrace(
                                outcome.frames(), stExp.isExactInlined());
                Assertions.assertEquals(
                        stExp.expected(),
                        actual,
                        file.relativePath()
                                + " :: "
                                + testCase.displayName()
                                + " [native stacktrace -O"
                                + activeOpt
                                + "]");
            }

            // Check ```cpp IR blocks
            List<BatestFile.IrExpectation> cppExpectations =
                    testCase.irExpectations().stream().filter(e -> e.tier() == IrTier.CPP).toList();
            if (!cppExpectations.isEmpty()) {
                IrSnapshot cppSnap =
                        new IrSnapshot(
                                IrTier.CPP,
                                null,
                                "case.cpp",
                                activeOpt,
                                IrSnapshot.STAGE_FINAL,
                                linked.model());
                List<IrAssertionChecker.IrMismatch> mismatches =
                        IrAssertionChecker.checkAll(
                                cppExpectations, List.of(cppSnap), activeOpt, 0);
                if (!mismatches.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    sb.append(file.relativePath())
                            .append(" :: ")
                            .append(testCase.displayName())
                            .append(" [cpp -O")
                            .append(activeOpt)
                            .append("]\n");
                    for (IrAssertionChecker.IrMismatch m : mismatches) {
                        sb.append(m.message()).append('\n');
                    }
                    Assertions.fail(sb.toString());
                }
            }
        } finally {
            Files.deleteIfExists(tmpExe);
        }
    }

    private static BatestRunner.CaseOutcome parseNativeRunOutcome(
            int exitCode, String rawStdout, String rawStderr, List<String> compileWarnings) {
        String normOut = BatestRunner.normalizeStdout(rawStdout);
        String cleanStderr = rawStderr.replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
        if (exitCode == 0) {
            List<String> errs = new ArrayList<>(compileWarnings);
            if (!cleanStderr.isBlank()) {
                errs.add(cleanStderr.strip());
            }
            String normErr = String.join("\n", errs);
            return new BatestRunner.CaseOutcome(
                    BatestRunner.Kind.OK, normOut, normOut, normErr, null, null, "", List.of());
        }

        String[] lines = cleanStderr.split("\n", -1);
        String errorMsg = "Uncaught exception";
        List<BabbleFrame> frames = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (i == 0 && line.startsWith("Error: ")) {
                errorMsg = line.substring("Error: ".length());
                continue;
            }
            Matcher fm = FRAME_LINE.matcher(line);
            if (fm.matches()) {
                String sym = fm.group(1);
                String mod = fm.group(2);
                int ln = fm.group(3) != null ? Integer.parseInt(fm.group(3)) : 0;
                boolean inlined = fm.group(4) != null;
                frames.add(new BabbleFrame(mod, sym, ln, inlined));
            }
        }
        String normErr = String.join("\n", compileWarnings);
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR,
                errorMsg,
                normOut,
                normErr,
                errorMsg,
                null,
                "",
                List.copyOf(frames));
    }
}
