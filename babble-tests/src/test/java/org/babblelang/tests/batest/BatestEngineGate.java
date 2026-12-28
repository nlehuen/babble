package org.babblelang.tests.batest;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.babblelang.batest.BatestEngine;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestFilter;
import org.babblelang.batest.BatestOutcomeWriter;
import org.babblelang.batest.BatestOutcomeWriter.Status;
import org.babblelang.batest.BatestParser;

/**
 * Judges the outcome records of every engine against the {@code .batest.md} corpus and its {@code
 * skip} declarations ({@code BIP067-D6}).
 *
 * <p>It fails on a case an engine did not report, a failure, an undeclared skip, a stale skip
 * ({@code BIP067-D3}), a skip declared for another reason than the engine's own, and an engine
 * whose pass count fell below its floor in {@code engine-support.properties} ({@code BIP067-D8}).
 * With {@code -Dbatest.updateSkips=true} it rewrites the declarations instead ({@link
 * BatestSkipBlesser}, {@code BIP067-D4}); with {@code -Dbatest.updateSupportFloors=true} it raises
 * the floors.
 *
 * <p>System properties: {@code batest.engines} (comma-separated engine IDs whose records are
 * expected, required), {@code batest.outcomes} (directory searched recursively for {@code
 * outcomes-*.jsonl}), {@code batest.supportFloors} (the floors file), {@code batest.filter}
 * (restrict the corpus, as the runners do, and skip the support floors, which bound the whole
 * corpus).
 */
public final class BatestEngineGate {

    /** The key of a case across engines: its file and 1-based index. */
    record CaseKey(String file, int index) implements Comparable<CaseKey> {
        @Override
        public int compareTo(CaseKey o) {
            int c = file.compareTo(o.file);
            return c != 0 ? c : Integer.compare(index, o.index);
        }

        @Override
        public String toString() {
            return file + "#" + index;
        }
    }

    /**
     * An engine's merged verdict on one case: the worst of its records, and that record's reason
     * and, if the engine reports one, {@link BatestOutcomeWriter#CAUSE}.
     */
    record Reported(Status status, String reason, boolean typed, String cause) {
        Reported(Status status, String reason) {
            this(status, reason, false, null);
        }
    }

    /** One problem the gate found. */
    record Problem(BatestEngine engine, CaseKey key, String caseName, String message) {
        @Override
        public String toString() {
            return engine.id()
                    + " "
                    + key.file()
                    + " #"
                    + key.index()
                    + " ("
                    + caseName
                    + "): "
                    + message;
        }
    }

    /** The result of judging a corpus. */
    record Verdict(
            List<Problem> problems,
            Map<BatestEngine, Map<Status, Integer>> counts,
            Map<BatestEngine, Map<String, Integer>> skipReasons,
            Map<BatestEngine, Integer> typed,
            List<String> floorProblems) {
        boolean ok() {
            return problems.isEmpty() && floorProblems.isEmpty();
        }
    }

    private BatestEngineGate() {}

    /** Reads every {@code outcomes-*.jsonl} under {@code dir}, merged by engine and case. */
    static Map<BatestEngine, Map<CaseKey, Reported>> readOutcomes(Path dir) throws IOException {
        Map<BatestEngine, Map<CaseKey, Reported>> byEngine = new EnumMap<>(BatestEngine.class);
        if (!Files.isDirectory(dir)) {
            return byEngine;
        }
        List<Path> files;
        try (Stream<Path> walk = Files.walk(dir)) {
            files =
                    walk.filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString();
                                return n.startsWith("outcomes-") && n.endsWith(".jsonl");
                            })
                            .sorted()
                            .toList();
        }
        for (Path file : files) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                Map<String, Object> json = JSON.std.mapFrom(line);
                Object engineId = json.get("engine");
                if (engineId == null) {
                    continue; // a record written before BIP067
                }
                BatestEngine engine = BatestEngine.byId(engineId.toString());
                String relative = json.get("file").toString();
                if (relative.endsWith(" [portable]")) {
                    relative = relative.substring(0, relative.length() - " [portable]".length());
                }
                CaseKey key = new CaseKey(relative, ((Number) json.get("index")).intValue());
                Status status = Status.parse(json.get("status").toString());
                Object reason = json.get("reason");
                Object cause = json.get(BatestOutcomeWriter.CAUSE);
                Reported reported =
                        new Reported(
                                status,
                                reason == null ? null : reason.toString(),
                                Boolean.TRUE.equals(json.get("typed")),
                                cause == null ? null : cause.toString());
                byEngine.computeIfAbsent(engine, e -> new TreeMap<>())
                        .merge(key, reported, BatestEngineGate::worse);
            }
        }
        return byEngine;
    }

    /** The worse of two verdicts on one case (a fail beats a skip, which beats a pass). */
    static Reported worse(Reported a, Reported b) {
        return severity(b.status()) > severity(a.status()) ? b : a;
    }

    private static int severity(Status status) {
        return switch (status) {
            case PASS -> 0;
            case SKIP -> 1;
            case FAIL -> 2;
        };
    }

    /** Parses the corpus: every case of every {@code .batest.md} file {@code filter} keeps. */
    static Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> readCorpus(
            Path root, BatestFilter filter) throws IOException {
        Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> corpus = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(root)) {
            files =
                    walk.filter(Files::isRegularFile)
                            .filter(BatestTestCase::isBatestFile)
                            .sorted(Comparator.comparing(Path::toString))
                            .toList();
        }
        for (Path path : files) {
            String rel = root.relativize(path).toString().replace('\\', '/');
            if (!filter.matchesFile(rel)) {
                continue;
            }
            BatestFile file = BatestParser.parse(path, rel);
            for (BatestFile.BatestCase c : file.cases()) {
                if (filter.matches(file, c)) {
                    corpus.put(new CaseKey(rel, c.index()), Map.entry(file, c));
                }
            }
        }
        return corpus;
    }

    /** Judges {@code engines}' records against the corpus and the support floors. */
    static Verdict judge(
            Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> corpus,
            Map<BatestEngine, Map<CaseKey, Reported>> outcomes,
            Set<BatestEngine> engines,
            Properties floors) {
        List<Problem> problems = new ArrayList<>();
        Map<BatestEngine, Map<Status, Integer>> counts = new EnumMap<>(BatestEngine.class);
        Map<BatestEngine, Map<String, Integer>> skipReasons = new EnumMap<>(BatestEngine.class);
        Map<BatestEngine, Integer> typed = new EnumMap<>(BatestEngine.class);
        for (BatestEngine engine : engines) {
            Map<CaseKey, Reported> reported = outcomes.getOrDefault(engine, Map.of());
            Map<Status, Integer> engineCounts = new EnumMap<>(Status.class);
            Map<String, Integer> reasons = new TreeMap<>();
            for (var entry : corpus.entrySet()) {
                CaseKey key = entry.getKey();
                BatestFile file = entry.getValue().getKey();
                BatestFile.BatestCase c = entry.getValue().getValue();
                Reported r = reported.get(key);
                if (r == null) {
                    problems.add(new Problem(engine, key, c.name(), "unreported case"));
                    continue;
                }
                engineCounts.merge(r.status(), 1, Integer::sum);
                if (r.status() == Status.PASS && r.typed()) {
                    typed.merge(engine, 1, Integer::sum);
                }
                if (r.status() == Status.SKIP) {
                    reasons.merge(String.valueOf(r.reason()), 1, Integer::sum);
                }
                String declared = file.skipReason(c, engine);
                String problem =
                        BatestOutcomeWriter.skipProblem(
                                engine, declared, r.status(), r.reason(), r.cause());
                if (problem == null && declared == null && r.status() == Status.FAIL) {
                    problem = "failure: " + r.reason();
                }
                if (problem != null) {
                    problems.add(new Problem(engine, key, c.name(), problem));
                }
            }
            addUnusedReasons(engine, corpus, reported, problems);
            for (CaseKey key : reported.keySet()) {
                if (!corpus.containsKey(key)) {
                    problems.add(
                            new Problem(engine, key, "?", "record for a case the corpus lacks"));
                }
            }
            counts.put(engine, engineCounts);
            skipReasons.put(engine, reasons);
        }
        List<String> floorProblems = new ArrayList<>();
        for (BatestEngine engine : engines) {
            String floor = floors.getProperty("pass." + engine.id());
            int passed = counts.get(engine).getOrDefault(Status.PASS, 0);
            if (floor != null && passed < Integer.parseInt(floor.trim())) {
                floorProblems.add(
                        engine.id()
                                + " passes "
                                + passed
                                + " cases, fewer than its floor pass."
                                + engine.id()
                                + "="
                                + floor.trim());
            }
            String typedFloor = floors.getProperty("typed." + engine.id());
            int typedCount = typed.getOrDefault(engine, 0);
            if (typedFloor != null && typedCount < Integer.parseInt(typedFloor.trim())) {
                floorProblems.add(
                        engine.id()
                                + " has "
                                + typedCount
                                + " well-typed passes, fewer than its floor typed."
                                + engine.id()
                                + "="
                                + typedFloor.trim());
            }
        }
        return new Verdict(problems, counts, skipReasons, typed, floorProblems);
    }

    /**
     * Adds a problem for each reason of a file-level skip of {@code engine} that is the cause of no
     * case. A file is not judged when a case is filtered out or has no cause.
     */
    private static void addUnusedReasons(
            BatestEngine engine,
            Map<CaseKey, Map.Entry<BatestFile, BatestFile.BatestCase>> corpus,
            Map<CaseKey, Reported> reported,
            List<Problem> problems) {
        Map<String, BatestFile> files = new LinkedHashMap<>();
        corpus.values().forEach(e -> files.putIfAbsent(e.getKey().relativePath(), e.getKey()));
        for (BatestFile file : files.values()) {
            String declared = file.fileSkips().get(engine);
            if (declared == null) {
                continue;
            }
            Set<String> causes = new LinkedHashSet<>();
            for (BatestFile.BatestCase c : file.cases()) {
                Reported r = reported.get(new CaseKey(file.relativePath(), c.index()));
                causes.add(r == null ? null : r.cause());
            }
            if (causes.contains(null)) {
                continue;
            }
            for (String reason : declared.split("; ")) {
                if (causes.stream().noneMatch(c -> BatestOutcomeWriter.namesCause(reason, c))) {
                    problems.add(
                            new Problem(
                                    engine,
                                    new CaseKey(file.relativePath(), 0),
                                    "file skip",
                                    "wrong skip reason: no case of the file is skipped for '"
                                            + reason
                                            + "'"));
                }
            }
        }
    }

    /** Prints the per-engine matrix and every problem. */
    static void print(Verdict verdict, PrintStream out) {
        out.println("BIP067 engine matrix");
        out.printf(Locale.ROOT, "  %-28s %7s %7s %7s%n", "engine", "pass", "fail", "skip");
        for (var e : verdict.counts().entrySet()) {
            Map<Status, Integer> c = e.getValue();
            out.printf(
                    Locale.ROOT,
                    "  %-28s %7d %7d %7d%n",
                    e.getKey().id(),
                    c.getOrDefault(Status.PASS, 0),
                    c.getOrDefault(Status.FAIL, 0),
                    c.getOrDefault(Status.SKIP, 0));
        }
        for (var e : verdict.skipReasons().entrySet()) {
            if (e.getValue().isEmpty()) {
                continue;
            }
            out.println("  top skip reasons of " + e.getKey().id() + ":");
            e.getValue().entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(8)
                    .forEach(r ->
                            out.printf(Locale.ROOT, "    %6d  %s%n", r.getValue(), r.getKey()));
        }
        int shown = 0;
        for (Problem p : verdict.problems()) {
            if (shown++ == 200) {
                out.println("  ... and " + (verdict.problems().size() - 200) + " more problems");
                break;
            }
            out.println("PROBLEM " + p);
        }
        verdict.floorProblems().forEach(p -> out.println("FLOOR " + p));
    }

    /** Raises each engine's floor to its measured pass count, never lowering one. */
    static boolean raiseFloors(Verdict verdict, Properties floors) {
        boolean changed = false;
        for (var e : verdict.counts().entrySet()) {
            String key = "pass." + e.getKey().id();
            int passed = e.getValue().getOrDefault(Status.PASS, 0);
            String old = floors.getProperty(key);
            if (old == null || Integer.parseInt(old.trim()) < passed) {
                floors.setProperty(key, Integer.toString(passed));
                changed = true;
            }
            Integer typed = verdict.typed().get(e.getKey());
            String typedKey = "typed." + e.getKey().id();
            String oldTyped = floors.getProperty(typedKey);
            if (typed != null && (oldTyped == null || Integer.parseInt(oldTyped.trim()) < typed)) {
                floors.setProperty(typedKey, Integer.toString(typed));
                changed = true;
            }
        }
        return changed;
    }

    /** Writes {@code floors} back to {@code file}, keeping its leading comment block. */
    static void writeFloors(Path file, Properties floors) throws IOException {
        List<String> header = new ArrayList<>();
        if (Files.isRegularFile(file)) {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.startsWith("#") && !line.isBlank()) {
                    break;
                }
                header.add(line);
            }
        }
        List<String> lines = new ArrayList<>(header);
        floors.stringPropertyNames().stream()
                .sorted()
                .forEach(k -> lines.add(k + "=" + floors.getProperty(k).trim()));
        Files.writeString(file, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
    }

    static Properties loadFloors(Path file) throws IOException {
        Properties floors = new Properties();
        if (Files.isRegularFile(file)) {
            try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                floors.load(reader);
            }
        }
        return floors;
    }

    static Set<BatestEngine> parseEngines(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(
                    "-Dbatest.engines=<id,...> is required (one of "
                            + BatestEngine.knownNames()
                            + ")");
        }
        Set<BatestEngine> engines = java.util.EnumSet.noneOf(BatestEngine.class);
        for (String name : raw.split(",")) {
            Set<BatestEngine> parsed = BatestEngine.parse(name);
            if (parsed == null) {
                throw new IllegalArgumentException("Unknown batest engine: " + name.strip());
            }
            engines.addAll(parsed);
        }
        return engines;
    }

    public static void main(String[] args) throws Exception {
        Set<BatestEngine> engines = parseEngines(System.getProperty("batest.engines"));
        Path outcomesDir = Path.of(System.getProperty("batest.outcomes", "target/batest-report"));
        Path floorsFile =
                Path.of(
                        System.getProperty(
                                "batest.supportFloors", "src/test/engine-support.properties"));
        BatestFilter filter = BatestFilter.parse(System.getProperty("batest.filter"));
        Path root = BatestTestCase.BATEST_ROOT;

        boolean raise = Boolean.getBoolean("batest.updateSupportFloors");
        if (raise && filter.isActive()) {
            throw new IllegalArgumentException(
                    "-Dbatest.updateSupportFloors=true needs the whole corpus: drop -Dbatest.filter");
        }
        var corpus = readCorpus(root, filter);
        var outcomes = readOutcomes(outcomesDir);
        if (filter.isActive()) {
            // Records of the cases the filter leaves out are not this run's to judge
            outcomes.values().forEach(byCase -> byCase.keySet().retainAll(corpus.keySet()));
        }
        // A filtered run judges part of the corpus, whose pass counts the floors do not bound
        Properties floors = filter.isActive() ? new Properties() : loadFloors(floorsFile);
        Verdict verdict = judge(corpus, outcomes, engines, floors);
        print(verdict, System.out);

        Map<String, Object> summary = new LinkedHashMap<>();
        verdict.counts()
                .forEach((engine, c) ->
                        summary.put(
                                engine.id(),
                                c.entrySet().stream()
                                        .collect(
                                                Collectors.toMap(
                                                        x -> x.getKey().id(),
                                                        Map.Entry::getValue,
                                                        (a, b) -> a,
                                                        TreeMap::new))));
        Files.createDirectories(outcomesDir);
        Files.writeString(
                outcomesDir.resolve("engines.json"),
                JSON.std.asString(summary),
                StandardCharsets.UTF_8);

        boolean blessed = false;
        if (BatestOutcomeWriter.isUpdateSkipsEnabled()) {
            int rewritten = BatestSkipBlesser.bless(root, corpus, outcomes, engines);
            System.out.println("Blessed skip declarations in " + rewritten + " file(s).");
            blessed = true;
        }
        if (raise && raiseFloors(verdict, floors)) {
            writeFloors(floorsFile, floors);
            System.out.println("Raised engine support floors in " + floorsFile);
            blessed = true;
        }
        if (blessed) {
            System.out.println(
                    "Blessing done: review the diff and rerun without the update flags.");
            System.exit(1);
        }
        if (!verdict.ok()) {
            System.out.println(
                    "BIP067 engine gate failed: "
                            + verdict.problems().size()
                            + " case problem(s), "
                            + verdict.floorProblems().size()
                            + " floor problem(s).");
            System.exit(1);
        }
        System.out.println("BIP067 engine gate passed.");
    }
}
