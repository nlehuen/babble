package org.babblelang.babblebabble;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.babblebabble.BabbleBabbleEngines.Entry;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestOutcomeWriter.Status;
import org.babblelang.batest.BatestRunner;
import org.babblelang.compiler.Babblec;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code interpreter-babble-wasm-o2} engine ({@code BIP067-I4}): every {@code .batest.md} case
 * of the shard ({@code -Dbatest.shard=N/M}) run by the babblebabble playground compiled at {@code
 * -O2} to Wasm, in Node.js, recorded into {@code -Dbatest.record=<dir>} for {@code
 * BatestEngineGate}. Without {@code -Dbatest.record} it does nothing.
 *
 * <p>One Node process runs a batch of cases, each in a fresh instance of one compiled module
 * ({@code babblebabble-batest-driver.mjs}). A guest that crashes the host (V8 can die on unbounded
 * recursion) or outlives the timeout ends its batch. A crash is
 * retried as the first case of a fresh process, where it fails only if it crashes again; a
 * timeout fails at once. The next batch resumes after a failed case.
 */
public class BabbleBabbleWasmEngineTestCase {
    private static final BatestEngine ENGINE = BatestEngine.INTERPRETER_BABBLE_WASM_O2;

    /** A case babblebabble has not finished in this long fails (reported as a timeout). */
    private static final long TIMEOUT_MS = Long.getLong("batest.caseTimeoutMs", 20_000L);

    /** The standard library sources the driver serves as {@code std/<name>.ba}. */
    private static final Path STD_DIR =
            BabbleBabblePaths.resolve("babble-core/src/main/resources/org/babblelang/std");

    private static final Pattern ERROR_CODE = Pattern.compile("^error\\[E\\d+\\]:\\s*");

    @Test
    public void recordsEveryCase(@TempDir Path tmp) throws Exception {
        BatestOutcomeWriter writer =
                BatestOutcomeWriter.open(System.getProperty("batest.record"), ENGINE.id());
        Assumptions.assumeTrue(writer != null, "-Dbatest.record=<dir> records this engine");
        // Node 22's V8 crashes on the playground's deeper guest programs: Node 24 is the minimum
        Assumptions.assumeTrue(BabbleBabbleWasmTestCase.isNodeAvailable(), "Node.js 24 or later");
        Path wasm = tmp.resolve("playground.wasm");
        Babblec.compileWasm(
                BabbleBabbleWasmTestCase.PLAYGROUND_ENTRY,
                BabbleBabbleWasmTestCase.PLAYGROUND_ENTRY.getParent(),
                wasm,
                CompilationTarget.WASM_JS,
                new SimpleScriptContext(),
                2,
                false,
                List.of(BabbleBabblePaths.resolve("babble-syntax/src/main/babble")),
                null);
        Path mjs = tmp.resolve("playground.mjs");
        Path driver = tmp.resolve("babblebabble-batest-driver.mjs");
        try (InputStream in =
                BabbleBabbleWasmEngineTestCase.class.getResourceAsStream(
                        "/babblebabble-batest-driver.mjs")) {
            Files.write(driver, in.readAllBytes());
        }

        List<Entry> runnable = new ArrayList<>();
        int skip = 0;
        for (Entry entry : BabbleBabbleEngines.corpus()) {
            String reason;
            if (BabbleBabbleEngines.mustNotRun(entry, ENGINE)) {
                reason = BabbleBabbleEngines.DECLARED;
            } else if (entry.testCase().session()) {
                reason = "session case (no Wasm REPL)";
            } else {
                reason =
                        BabbleBabbleEngines.skipReason(
                                entry, BabbleBabbleEngines.reference(entry));
            }
            if (reason != null) {
                BabbleBabbleEngines.record(writer, ENGINE, entry, Status.SKIP, reason);
                skip++;
            } else {
                runnable.add(entry);
            }
        }

        int[] counts = new int[2];
        int next = 0;
        while (next < runnable.size()) {
            next = runBatch(runnable, next, driver, mjs, wasm, tmp, writer, counts);
        }
        System.out.printf(
                Locale.ROOT,
                "%s: %d run, %d pass, %d fail, %d skip -> %s%n",
                ENGINE.id(),
                runnable.size(),
                counts[0],
                counts[1],
                skip,
                writer.file());
    }

    /**
     * Runs {@code cases} from {@code from} in one Node process and records them; returns the index
     * to resume from (past the case that ended the process early, if one did).
     */
    private static int runBatch(
            List<Entry> cases,
            int from,
            Path driver,
            Path mjs,
            Path wasm,
            Path tmp,
            BatestOutcomeWriter writer,
            int[] counts)
            throws Exception {
        Path input = tmp.resolve("cases-" + from + ".jsonl");
        StringBuilder lines = new StringBuilder();
        for (int i = from; i < cases.size(); i++) {
            Entry e = cases.get(i);
            Map<String, String> modules = new LinkedHashMap<>(e.file().modules());
            modules.putAll(e.testCase().caseModules());
            String preamble = e.file().preamble();
            String code = e.testCase().code();
            String src = preamble.isEmpty() ? code : preamble + "\n" + code;
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("id", i);
            json.put("src", src);
            json.put("modules", modules);
            lines.append(JSON.std.asString(json)).append('\n');
        }
        Files.writeString(input, lines.toString(), StandardCharsets.UTF_8);
        Process node =
                BabbleBabbleWasmTestCase.nodeProcess(
                                driver.toString(),
                                mjs.toString(),
                                wasm.toString(),
                                input.toString(),
                                STD_DIR.toString())
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        int next = from;
        try (BufferedReader out =
                new BufferedReader(
                        new InputStreamReader(node.getInputStream(), StandardCharsets.UTF_8))) {
            ResultReader reader = new ResultReader(out);
            reader.start();
            while (next < cases.size()) {
                String line = reader.poll(TIMEOUT_MS);
                if (line == null || line.equals(ResultReader.EOF)) {
                    // The case crashed the process or outlived the timeout: it fails, and the next
                    // batch resumes after it
                    node.destroyForcibly();
                    if (line != null && next > from) {
                        // Retry this case first in a fresh process, where a crash is the case's own
                        return next;
                    }
                    String why =
                            line == null
                                    ? "timeout after " + TIMEOUT_MS + " ms"
                                    : "host crash (exit " + node.waitFor() + ")";
                    BabbleBabbleEngines.record(writer, ENGINE, cases.get(next), Status.FAIL, why);
                    counts[1]++;
                    return next + 1;
                }
                Map<String, Object> result = JSON.std.mapFrom(line);
                int id = ((Number) result.get("id")).intValue();
                Entry entry = cases.get(id);
                BatestRunner.CaseOutcome outcome = outcome(result);
                BabbleBabbleEngines.record(
                        writer, ENGINE, entry, outcome, ((Number) result.get("ms")).doubleValue());
                boolean passed = BabbleBabbleEngines.evaluate(entry, outcome) == null;
                counts[passed ? 0 : 1]++;
                next = id + 1;
            }
        } finally {
            node.destroyForcibly();
            node.waitFor(10, TimeUnit.SECONDS);
        }
        return next;
    }

    /** The driver's result as the outcome {@link BabbleBabbleEngines#evaluate} judges. */
    private static BatestRunner.CaseOutcome outcome(Map<String, Object> result) {
        String stdout = BatestRunner.normalizeStdout((String) result.get("out"));
        String rawErr = result.get("err") != null ? String.valueOf(result.get("err")) : "";
        String normWarn = rawErr.replace("--> <playground>:", "--> <input>:").strip();
        boolean hasWarns = normWarn.contains("warning[W");
        Object error = result.get("error");
        if (error == null) {
            return new BatestRunner.CaseOutcome(
                    BatestRunner.Kind.OK,
                    stdout,
                    stdout,
                    "",
                    null,
                    null,
                    hasWarns ? normWarn : "",
                    List.of(),
                    false,
                    hasWarns);
        }
        String rawRendered =
                String.valueOf(error).replace("--> <playground>:", "--> <input>:").strip();
        String first = rawRendered.lines().findFirst().orElse("");
        String message = BatestRunner.normalizeMessage(ERROR_CODE.matcher(first).replaceFirst(""));
        boolean isRuntimeTrace =
                rawRendered.contains("\n    at ")
                        || rawRendered.contains("thrown here")
                        || rawRendered.contains("runtime error");
        boolean isCompileErr =
                !isRuntimeTrace
                        && (rawRendered.startsWith("error[E00")
                                || rawRendered.startsWith("error[E01")
                                || rawRendered.startsWith("error[E02")
                                || rawRendered.startsWith("error[E03")
                                || rawRendered.startsWith("error[E04")
                                || rawRendered.startsWith("error[E05")
                                || rawRendered.contains("\nerror[E0"));
        return new BatestRunner.CaseOutcome(
                BatestRunner.Kind.USER_ERROR,
                message,
                stdout,
                "",
                message,
                null,
                rawRendered,
                List.of(),
                isCompileErr,
                hasWarns || rawRendered.contains("warning[W"));
    }

    /** Reads the driver's result lines on its own thread, so a stalled case can time out. */
    private static final class ResultReader extends Thread {
        private final BufferedReader in;
        private final java.util.concurrent.BlockingQueue<String> lines =
                new java.util.concurrent.LinkedBlockingQueue<>();
        static final String EOF = "\u0000eof";

        ResultReader(BufferedReader in) {
            super("babblebabble-wasm-results");
            this.in = in;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                for (String line; (line = in.readLine()) != null; ) {
                    lines.add(line);
                }
            } catch (java.io.IOException e) {
                // The process was killed: end of results
            }
            lines.add(EOF);
        }

        /** The next result line, {@link #EOF} at end of output, or {@code null} on a timeout. */
        String poll(long timeoutMs) throws InterruptedException {
            return lines.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }
    }
}
