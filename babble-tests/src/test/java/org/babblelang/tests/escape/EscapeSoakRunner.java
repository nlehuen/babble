package org.babblelang.tests.escape;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import org.babblelang.tests.escape.EscapeFuzzer.Finding;
import org.babblelang.tests.escape.EscapeFuzzer.Layer;

/**
 * The opt-in {@code -Pescape} soak ({@code BIP032} §8.3): generates programs for {@code
 * escape.seconds}, prints a summary and writes one minimized reproducer per kind of failure to
 * {@code escape.outDir}. Exits with {@code 1} when it found something.
 *
 * <p>{@code -Descape.case=<layer>:<index>} replays one case and prints its program.
 */
public final class EscapeSoakRunner {
    private EscapeSoakRunner() {}

    public static void main(String[] args) throws Exception {
        EscapeConfig config = EscapeConfig.fromSystemProperties();
        if (System.getProperty(EscapeConfig.PROP_TIMEOUT_MS) == null) {
            // All the processors are busy, and compiling a large module takes a while.
            config = config.withCaseTimeoutMs(20_000L);
        }
        String single = System.getProperty("escape.case");
        boolean clean =
                (single != null && !single.isBlank()) ? replay(config, single) : soak(config);
        // Abandoned programs may still run on daemon threads.
        System.out.flush();
        Runtime.getRuntime().halt(clean ? 0 : 1);
    }

    private static boolean replay(EscapeConfig config, String id) throws IOException {
        int colon = id.indexOf(':');
        Layer layer = Layer.parse(id.substring(0, colon));
        long index = Long.parseLong(id.substring(colon + 1));
        EscapeFuzzer fuzzer = new EscapeFuzzer(config);
        EscapeOracle.Probe probe = fuzzer.probe(layer, index);
        System.out.println(probe.id() + "\n" + probe.preamble() + "\n" + probe.code());
        fuzzer.runCase(layer, index);
        return report(config, fuzzer);
    }

    private static boolean soak(EscapeConfig config) throws Exception {
        EscapeFuzzer fuzzer = new EscapeFuzzer(config);
        List<Layer> layers = selected(config);
        long deadline = System.nanoTime() + config.seconds() * 1_000_000_000L;
        AtomicLong next = new AtomicLong();
        int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            Callable<Void> worker =
                    () -> {
                        while (System.nanoTime() < deadline) {
                            long n = next.getAndIncrement();
                            if (config.maxCases() > 0 && n >= config.maxCases()) {
                                break;
                            }
                            fuzzer.runNext(layers);
                        }
                        return null;
                    };
            for (Future<Void> done : pool.invokeAll(Collections.nCopies(threads, worker))) {
                // A crash of the fuzzer itself is not a clean run.
                done.get();
            }
        }
        return report(config, fuzzer);
    }

    private static List<Layer> selected(EscapeConfig config) {
        String csv = System.getProperty("escape.layers");
        if (csv == null || csv.isBlank()) {
            return Layer.of(config.surfaces());
        }
        List<Layer> out = new ArrayList<>();
        for (String id : csv.split(",")) {
            out.add(Layer.parse(id.trim()));
        }
        return out;
    }

    private static boolean report(EscapeConfig config, EscapeFuzzer fuzzer) throws IOException {
        System.out.println("seed " + config.seed());
        System.out.print(fuzzer.summary());
        List<Finding> findings = fuzzer.findings();
        if (!findings.isEmpty()) {
            Files.createDirectories(config.outDir());
        }
        for (Finding f : findings) {
            Path file =
                    config.outDir()
                            .resolve(
                                    f.layer().surface().id()
                                            + "_"
                                            + f.violation().severity().name()
                                            + "_"
                                            + config.seed()
                                            + "_"
                                            + f.layer().id()
                                            + "-"
                                            + f.index()
                                            + ".batest.md");
            Files.writeString(
                    file,
                    EscapeMinimizer.toBatest(f.smallest(), f.violation(), f.replay(config.seed())));
            System.out.println("wrote " + file);
        }
        return findings.isEmpty();
    }
}
