package org.babblelang.testrunner;

import java.awt.Desktop;
import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import org.babblelang.crib.CribMode;
import org.babblelang.runtime.wasm.WasmExecWorker;
import org.babblelang.testrunner.TestResultModel.RunSnapshot;

/**
 * CLI front end for {@code babble -test [options] [paths...]} ({@code BIP088-D2}, {@code
 * BIP088-D6}, {@code BIP088-D8}).
 */
public final class TestCli {

    public static final String USAGE =
            """
            Usage: java -jar babble.jar -test [options] [paths...]
              Discovers and runs *_test.ba suites written with std/test (BIP088).
              --root <dir>              project root (default: .)
              -I <dir>                  add module search path (repeatable)
              --modes <list>            execution modes: O1 (default), interpret, O0, O2, wasm-O1, wasm-O2, jvm, all
              --parity                  assert cross-mode parity across all requested modes
              --filter <pat>            substring filter on suite/test full name
              --tag <tag>               only run tests carrying tag
              --exclude-tag <tag>       skip tests carrying tag
              --seed <n>                deterministic seed for property tests and t.rng()
              --update-snapshots, -u    create or overwrite snapshot baselines
              --ci                      forbid --update-snapshots and fail on missing snapshots
              --workers <n>             parallel test file workers
              --timeout <ms>            per-file mode timeout in ms (default: 30000)
              --format <fmt>            pretty (default), compact, json, tap
              --json-out <file>         write JSON report to file
              --junit-xml <dir>         write Surefire-compatible JUnit XML reports to directory
              --coverage                enable coverage reporting metadata
              --no-config               ignore babble-test.json and pom.xml auto-discovery
              --watch, -w               watch directory for changes and serve live JSON + HTML UI
              --affected-only           in --watch mode, run only transitively affected *_test.ba
              --debounce <ms>           watcher debounce window in ms (default: 100)
              --host <addr>             HTTP bind address in --watch mode (default: 127.0.0.1)
              --port <n>                HTTP listen port in --watch mode (default: 7332; 0 = ephemeral)
              --open                    open the live dashboard in the default browser
              -help                     this text\
            """;

    private static final int EXIT_OK = 0;
    private static final int EXIT_FAILED = 1;
    private static final int EXIT_USAGE = 2;

    private TestCli() {}

    public static TestConfig parseArgs(String[] args) {
        Path explicitRoot = null;
        boolean noConfig = false;
        List<String> remaining = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("-help".equals(a) || "--help".equals(a) || "-h".equals(a)) {
                return null;
            }
            if ("--no-config".equals(a)) {
                noConfig = true;
            } else if ("--root".equals(a) || "-root".equals(a)) {
                explicitRoot = Path.of(requireVal(args, ++i, a)).toAbsolutePath().normalize();
            } else {
                remaining.add(a);
            }
        }

        Path root = explicitRoot != null ? explicitRoot : Path.of("").toAbsolutePath().normalize();
        TestConfig.Builder b =
                noConfig ? new TestConfig.Builder(root) : TestConfig.loadDefaults(root);

        for (int i = 0; i < remaining.size(); i++) {
            String opt = remaining.get(i);
            switch (opt) {
                case "-I", "--search-path" ->
                        b.searchPaths.add(
                                root.resolve(requireVal(remaining, ++i, opt))
                                        .toAbsolutePath()
                                        .normalize());
                case "--modes", "--mode" ->
                        b.modes =
                                CribMode.parseList(
                                        requireVal(remaining, ++i, opt),
                                        WasmExecWorker.isNodeAvailable());
                case "--parity" -> b.parity = true;
                case "--filter", "-f" -> b.filter = requireVal(remaining, ++i, opt);
                case "--tag" -> b.tag = requireVal(remaining, ++i, opt);
                case "--exclude-tag" -> b.excludeTag = requireVal(remaining, ++i, opt);
                case "--seed" -> b.seed = parseLong(requireVal(remaining, ++i, opt), opt);
                case "--update-snapshots", "-u" -> b.updateSnapshots = true;
                case "--ci" -> b.ci = true;
                case "--coverage" -> b.coverage = true;
                case "--workers", "-j" ->
                        b.workers = parseInt(requireVal(remaining, ++i, opt), opt);
                case "--timeout" -> b.timeoutMs = parseLong(requireVal(remaining, ++i, opt), opt);
                case "--format" ->
                        b.format = requireVal(remaining, ++i, opt).toLowerCase(Locale.ROOT);
                case "--json-out" ->
                        b.reportJson = Path.of(requireVal(remaining, ++i, opt)).toAbsolutePath();
                case "--junit-xml" ->
                        b.reportJunitDir =
                                Path.of(requireVal(remaining, ++i, opt)).toAbsolutePath();
                case "--watch", "-w" -> b.watch = true;
                case "--affected-only" -> b.affectedOnly = true;
                case "--debounce" -> b.debounceMs = parseLong(requireVal(remaining, ++i, opt), opt);
                case "--host" -> b.host = requireVal(remaining, ++i, opt);
                case "--port" -> b.port = parseInt(requireVal(remaining, ++i, opt), opt);
                case "--open" -> b.openBrowser = true;
                default -> {
                    if (opt.startsWith("-")) {
                        throw new IllegalArgumentException("Unknown option: " + opt);
                    }
                    b.targetPaths.add(root.resolve(opt).toAbsolutePath().normalize());
                }
            }
        }
        return b.build();
    }

    public static int run(String[] args, PrintWriter out, PrintWriter err, boolean color) {
        TestConfig config;
        try {
            config = parseArgs(args);
        } catch (IllegalArgumentException e) {
            err.println("Error: " + e.getMessage());
            err.println(USAGE);
            err.flush();
            return EXIT_USAGE;
        }
        if (config == null) {
            out.println(USAGE);
            out.flush();
            return EXIT_OK;
        }

        if (config.watch()) {
            return runWatch(config, out, err);
        }

        try (UnitTestRunner runner = new UnitTestRunner()) {
            RunSnapshot snapshot =
                    runner.run(
                            config,
                            List.of("cli"),
                            Set.of(),
                            null,
                            UnitTestRunner.NOOP_LISTENER,
                            () -> false);
            if (config.reportJson() != null) {
                Path parent = config.reportJson().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(
                        config.reportJson(),
                        TestResultModel.toJson(snapshot),
                        StandardCharsets.UTF_8);
            }
            if (config.reportJunitDir() != null) {
                TestResultModel.writeJunitXml(snapshot, config.reportJunitDir());
            }

            switch (config.format()) {
                case "json" -> out.println(TestResultModel.toJson(snapshot));
                case "compact" -> out.print(TestResultModel.formatTerminal(snapshot, true));
                case "tap" -> out.print(UnitTestRunner.formatTap(snapshot));
                default -> out.print(TestResultModel.formatTerminal(snapshot, false));
            }
            out.flush();
            return snapshot.ok() ? EXIT_OK : EXIT_FAILED;
        } catch (IOException e) {
            err.println("Error running tests: " + e.getMessage());
            err.flush();
            return EXIT_FAILED;
        }
    }

    private static int runWatch(TestConfig config, PrintWriter out, PrintWriter err) {
        try (LiveTestServer server = new LiveTestServer(config)) {
            server.start();
            String url = "http://" + server.host() + ":" + server.port() + "/";
            out.println("Babble live test runner listening on " + url);
            out.println("  Watching: " + config.rootDir());
            out.println("  JSON API: " + url + "api/results (and " + url + "results.json)");
            out.println("  SSE feed: " + url + "api/events");
            out.println("  Press Ctrl-C to stop.");
            out.flush();

            if (config.openBrowser()) {
                tryOpenBrowser(url);
            }

            CountDownLatch stop = new CountDownLatch(1);
            Thread hook =
                    new Thread(
                            () -> {
                                server.close();
                                stop.countDown();
                            },
                            "babble-test-watch-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                stop.await();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException ignored) {
                    // JVM shutting down.
                }
            }
            return EXIT_OK;
        } catch (IOException e) {
            err.println("Error starting live test runner: " + e.getMessage());
            err.flush();
            return EXIT_FAILED;
        }
    }

    private static void tryOpenBrowser(String url) {
        try {
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
            }
        } catch (Throwable ignored) {
            // Headless environments simply skip browser launch.
        }
    }

    private static String requireVal(String[] args, int idx, String opt) {
        if (idx >= args.length) {
            throw new IllegalArgumentException(opt + " requires a value");
        }
        return args[idx];
    }

    private static String requireVal(List<String> args, int idx, String opt) {
        if (idx >= args.size()) {
            throw new IllegalArgumentException(opt + " requires a value");
        }
        return args.get(idx);
    }

    private static int parseInt(String raw, String opt) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + opt + ": " + raw);
        }
    }

    private static long parseLong(String raw, String opt) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + opt + ": " + raw);
        }
    }
}
