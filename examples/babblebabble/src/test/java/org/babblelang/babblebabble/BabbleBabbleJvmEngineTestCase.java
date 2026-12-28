package org.babblelang.babblebabble;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.babblelang.babblebabble.BabbleBabbleEngines.Entry;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestOutcomeWriter.Status;
import org.babblelang.batest.BatestRunner;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * The {@code interpreter-babble-jvm-o2} engine ({@code BIP067-I4}): every {@code .batest.md} case
 * of the shard ({@code -Dbatest.shard=N/M}) run by babblebabble, compiled at {@code -O2}, on the
 * JVM, recorded into {@code -Dbatest.record=<dir>} for {@code BatestEngineGate}, which judges the
 * records against the specs' skip declarations. Without {@code -Dbatest.record} it does nothing.
 */
public class BabbleBabbleJvmEngineTestCase {
    private static final BatestEngine ENGINE = BatestEngine.INTERPRETER_BABBLE_JVM_O2;

    /** A case babblebabble has not finished in this long fails (reported as a timeout). */
    private static final long TIMEOUT_MS = Long.getLong("batest.caseTimeoutMs", 20_000L);

    @Test
    public void recordsEveryCase() throws Exception {
        BatestOutcomeWriter writer =
                BatestOutcomeWriter.open(System.getProperty("batest.record"), ENGINE.id());
        Assumptions.assumeTrue(writer != null, "-Dbatest.record=<dir> records this engine");
        List<Entry> corpus = BabbleBabbleEngines.corpus();
        // Warm up the self-hosted interpreter before per-case timeouts start so cold
        // initialization on slow CI runners is not charged to the first case in shard 0.
        var warmup = new BabbleScriptEngineFactory().getScriptEngine();
        warmup.put(BabbleScriptEngine.MODE, BabbleScriptEngine.Mode.BABBLEBABBLE);
        warmup.eval("1");
        ExecutorService runner = newRunner();
        int pass = 0;
        int fail = 0;
        int skip = 0;
        for (Entry entry : corpus) {
            if (BabbleBabbleEngines.mustNotRun(entry, ENGINE)) {
                BabbleBabbleEngines.record(
                        writer, ENGINE, entry, Status.SKIP, BabbleBabbleEngines.DECLARED);
                skip++;
                continue;
            }
            String reason =
                    BabbleBabbleEngines.skipReason(entry, BabbleBabbleEngines.reference(entry));
            if (reason != null) {
                BabbleBabbleEngines.record(writer, ENGINE, entry, Status.SKIP, reason);
                skip++;
                continue;
            }
            long start = System.nanoTime();
            Future<BatestRunner.CaseOutcome> run =
                    runner.submit(
                            () ->
                                    BatestRunner.run(
                                            entry.file(),
                                            entry.testCase(),
                                            BabbleScriptEngine.Mode.BABBLEBABBLE));
            BatestRunner.CaseOutcome outcome;
            try {
                outcome = run.get(TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // The worker may never return: abandon it and its thread
                run.cancel(true);
                runner.shutdownNow();
                runner = newRunner();
                BabbleBabbleEngines.record(
                        writer, ENGINE, entry, Status.FAIL, "timeout after " + TIMEOUT_MS + " ms");
                fail++;
                continue;
            }
            double ms = (System.nanoTime() - start) / 1e6;
            BabbleBabbleEngines.record(writer, ENGINE, entry, outcome, ms);
            if (BabbleBabbleEngines.evaluate(entry, outcome) == null) {
                pass++;
            } else {
                fail++;
            }
        }
        runner.shutdownNow();
        System.out.printf(
                java.util.Locale.ROOT,
                "%s: %d cases, %d pass, %d fail, %d skip -> %s%n",
                ENGINE.id(),
                corpus.size(),
                pass,
                fail,
                skip,
                writer.file());
    }

    private static ExecutorService newRunner() {
        return Executors.newSingleThreadExecutor(
                r -> {
                    // babblebabble recurses on the host stack: give it room
                    Thread t = new Thread(null, r, "babblebabble-case", 512L * 1024 * 1024);
                    t.setDaemon(true);
                    return t;
                });
    }
}
