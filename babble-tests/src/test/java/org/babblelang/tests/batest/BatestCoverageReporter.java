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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.xml.parsers.DocumentBuilderFactory;
import org.babblelang.batest.CoverageScopes;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * Generates unified 3-mode test, parity, and JaCoCo coverage reports for {@code -Pbatest} (BIP009
 * §5.2, §5.3). Reads {@code outcomes-*.jsonl} and the isolated {@code jacoco.xml} reports, writes
 * {@code summary.json} and {@code uncovered.txt}, prints a per-scope ranked console summary (plus
 * {@code -Dbatest.inspect=<Class[,Class2]>} details when requested), and fails the build if any
 * case failed, diverged, or missed the per-scope line/branch gate.
 */
public final class BatestCoverageReporter {

    static final int DEFAULT_TOP_PER_SCOPE = 10;
    static final double DEFAULT_MIN_LINE_PCT = 80.0;
    static final double DEFAULT_MIN_BRANCH_PCT = 80.0;

    /** The combined ({@code .batest.md} + unit tests) gate, per scope, for lines and branches. */
    static final double DEFAULT_MIN_COMBINED_PCT = 90.0;

    public enum Scope {
        INTERPRETER("Interpreter (impl.*)", "interpreter", true),
        COMPILER("Compiler (-O0..-O2)", "compiler", true),
        OPTIMIZER("Optimizer (-O1)", "optimizer", true),
        OPTIMIZER_O2("Optimizer (-O2)", "optimizerO2", true),
        FRONT_END("Shared Front-End (analysis)", "frontEnd", true),
        SHARED_RUNTIME("Shared Runtime (combined)", "sharedRuntime", true),
        STDLIB("Stdlib (std/**/*.ba)", "stdlib", true),
        EXCLUDED("Excluded", "excluded", false);

        final String label;
        final String jsonKey;
        final boolean gated;

        Scope(String label, String jsonKey, boolean gated) {
            this.label = label;
            this.jsonKey = jsonKey;
            this.gated = gated;
        }
    }

    static final List<Scope> REPORT_SCOPES =
            List.of(
                    Scope.INTERPRETER,
                    Scope.COMPILER,
                    Scope.OPTIMIZER,
                    Scope.OPTIMIZER_O2,
                    Scope.FRONT_END,
                    Scope.SHARED_RUNTIME,
                    Scope.STDLIB);

    public enum SortMode {
        SCORE("score = (missedBr+1)*(missedLn+1)-1"),
        BRANCHES("missed branches"),
        LINES("missed lines");

        final String description;

        SortMode(String description) {
            this.description = description;
        }

        static SortMode parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return SCORE;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "score", "impact" -> SCORE;
                case "branches", "branch" -> BRANCHES;
                case "lines", "line" -> LINES;
                default ->
                        throw new IllegalArgumentException(
                                "Unknown batest.sort mode: "
                                        + raw
                                        + " (expected score, branches, or lines)");
            };
        }
    }

    public record CaseKey(String file, int index, int line) implements Comparable<CaseKey> {
        @Override
        public int compareTo(CaseKey o) {
            int c = this.file.compareTo(o.file);
            if (c != 0) {
                return c;
            }
            return Integer.compare(this.index, o.index);
        }
    }

    /**
     * One case's outcome on one engine.
     *
     * @param errorAny whether the case ended with one of the errors its {@code error-any} block
     *     declares
     */
    public record RecordedOutcome(
            CaseKey key,
            String name,
            String expected,
            String kind,
            String text,
            boolean passed,
            String crash,
            String irError,
            double durationMs,
            boolean errorAny) {
        /**
         * Whether both engines agree: the same kind and text, or errors that the case's {@code
         * error-any} block both declares ({@code BIP096-D7}).
         */
        boolean agreesWith(RecordedOutcome other) {
            return kind.equals(other.kind)
                    && ((errorAny && other.errorAny) || text.equals(other.text));
        }

        public RecordedOutcome(
                CaseKey key,
                String name,
                String expected,
                String kind,
                String text,
                boolean passed,
                String crash,
                String irError) {
            this(key, name, expected, kind, text, passed, crash, irError, 0.0, false);
        }

        public RecordedOutcome(
                CaseKey key,
                String expected,
                String kind,
                String text,
                boolean passed,
                String crash) {
            this(key, "", expected, kind, text, passed, crash, null, 0.0, false);
        }
    }

    public record FileTiming(
            String file,
            int cases,
            double totalMs,
            double interpretMs,
            double compileO0Ms,
            double compileO1Ms,
            double compileO2Ms) {}

    record Counter(int missed, int covered) {
        int total() {
            return missed + covered;
        }

        double pct() {
            int t = total();
            return t == 0 ? 100.0 : (covered * 100.0) / t;
        }

        Counter plus(Counter other) {
            return new Counter(this.missed + other.missed, this.covered + other.covered);
        }
    }

    static long impactScore(Counter branches, Counter lines) {
        return (long) (branches.missed() + 1) * (lines.missed() + 1) - 1L;
    }

    static int countNeeded(Counter counter, double minPct) {
        if (minPct <= 0.0 || counter.total() == 0 || counter.pct() >= minPct) {
            return 0;
        }
        int target = (int) Math.ceil((minPct * counter.total()) / 100.0);
        while (target < counter.total() && (target * 100.0) / counter.total() < minPct) {
            target++;
        }
        while (target > 0 && ((target - 1) * 100.0) / counter.total() >= minPct) {
            target--;
        }
        return Math.max(0, target - counter.covered());
    }

    static int linesNeeded(Counter lines, double minLinePct) {
        return countNeeded(lines, minLinePct);
    }

    static int branchesNeeded(Counter branches, double minBranchPct) {
        return countNeeded(branches, minBranchPct);
    }

    static Comparator<FileCoverage> fileComparator(SortMode sortMode) {
        return switch (sortMode) {
            case SCORE ->
                    Comparator.comparingLong(
                                    (FileCoverage fc) -> impactScore(fc.branches, fc.lines))
                            .reversed()
                            .thenComparing(
                                    Comparator.comparingInt(
                                                    (FileCoverage fc) -> fc.branches.missed())
                                            .reversed())
                            .thenComparing(
                                    Comparator.comparingInt((FileCoverage fc) -> fc.lines.missed())
                                            .reversed())
                            .thenComparing(fc -> fc.qualifiedClass);
            case BRANCHES ->
                    Comparator.comparingInt((FileCoverage fc) -> fc.branches.missed())
                            .reversed()
                            .thenComparing(
                                    Comparator.comparingInt((FileCoverage fc) -> fc.lines.missed())
                                            .reversed())
                            .thenComparing(fc -> fc.qualifiedClass);
            case LINES ->
                    Comparator.comparingInt((FileCoverage fc) -> fc.lines.missed())
                            .reversed()
                            .thenComparing(
                                    Comparator.comparingInt(
                                                    (FileCoverage fc) -> fc.branches.missed())
                                            .reversed())
                            .thenComparing(fc -> fc.qualifiedClass);
        };
    }

    static Comparator<MethodCoverage> methodComparator(SortMode sortMode) {
        return switch (sortMode) {
            case SCORE ->
                    Comparator.comparingLong(
                                    (MethodCoverage m) -> impactScore(m.branches(), m.lines()))
                            .reversed()
                            .thenComparing(
                                    Comparator.comparingInt(
                                                    (MethodCoverage m) -> m.branches().missed())
                                            .reversed())
                            .thenComparing(
                                    Comparator.comparingInt(
                                                    (MethodCoverage m) -> m.lines().missed())
                                            .reversed())
                            .thenComparingInt(MethodCoverage::line)
                            .thenComparing(MethodCoverage::name);
            case BRANCHES ->
                    Comparator.comparingInt((MethodCoverage m) -> m.branches().missed())
                            .reversed()
                            .thenComparing(
                                    Comparator.comparingInt(
                                                    (MethodCoverage m) -> m.lines().missed())
                                            .reversed())
                            .thenComparingInt(MethodCoverage::line)
                            .thenComparing(MethodCoverage::name);
            case LINES ->
                    Comparator.comparingInt((MethodCoverage m) -> m.lines().missed())
                            .reversed()
                            .thenComparing(
                                    Comparator.comparingInt(
                                                    (MethodCoverage m) -> m.branches().missed())
                                            .reversed())
                            .thenComparingInt(MethodCoverage::line)
                            .thenComparing(MethodCoverage::name);
        };
    }

    /**
     * A missed or partial line as a {@code -crib} probe location ({@code BIP041} §9.3): {@code
     * Class:line} for a missed line, {@code Class:line:br} for a line with missed branches.
     */
    static String probeLocation(FileCoverage fc, LineInfo li) {
        return fc.qualifiedClass + ":" + li.line() + (li.isMissedLine() ? "" : ":br");
    }

    private static int probeWidth(FileCoverage fc) {
        int width = 1;
        for (LineInfo li : fc.lineMap.values()) {
            if (li.isMissedLine() || li.isPartialBranch()) {
                width = Math.max(width, probeLocation(fc, li).length());
            }
        }
        return width;
    }

    record LineInfo(int line, int mi, int ci, int mb, int cb) {
        boolean isMissedLine() {
            return ci == 0 && mi > 0;
        }

        boolean isPartialBranch() {
            return mb > 0;
        }
    }

    record MethodCoverage(String name, String desc, int line, Counter lines, Counter branches) {
        boolean hasUncovered() {
            return lines.missed() > 0 || branches.missed() > 0;
        }
    }

    static final class FileCoverage {
        final String qualifiedClass;
        final String packagePath;
        final String sourceFile;
        final Scope scope;
        Counter lines = new Counter(0, 0);
        Counter branches = new Counter(0, 0);
        final TreeMap<Integer, LineInfo> lineMap = new TreeMap<>();
        final List<MethodCoverage> methods = new ArrayList<>();

        FileCoverage(String qualifiedClass, String packagePath, String sourceFile, Scope scope) {
            this.qualifiedClass = qualifiedClass;
            this.packagePath = packagePath;
            this.sourceFile = sourceFile;
            this.scope = scope;
        }

        String shortName() {
            String prefix = "org.babblelang.";
            if (qualifiedClass.startsWith(prefix)) {
                return qualifiedClass.substring(prefix.length());
            }
            String babblePrefix = "babble.";
            if (qualifiedClass.startsWith(babblePrefix)) {
                return qualifiedClass.substring(babblePrefix.length());
            }
            return qualifiedClass;
        }

        boolean hasUncovered() {
            return lines.missed() > 0 || branches.missed() > 0;
        }

        List<MethodCoverage> uncoveredMethods(SortMode sortMode) {
            return methods.stream()
                    .filter(MethodCoverage::hasUncovered)
                    .sorted(methodComparator(sortMode))
                    .toList();
        }
    }

    record FailureEntry(
            CaseKey key,
            String label,
            String expected,
            RecordedOutcome interpret,
            RecordedOutcome compile,
            RecordedOutcome compileO0,
            RecordedOutcome compileO2) {}

    /**
     * The unit-test shard's JaCoCo report and the combined ({@code .batest.md} + unit tests)
     * reports, one per {@code .batest.md} report, with the combined gate's thresholds, and the
     * report of every JVM-hosted engine's profiles merged, alone and with the unit tests ({@code
     * BIP067-D8}): it credits the front end and the shared runtime, which every engine runs.
     */
    record UnitCoverageInputs(
            Path unitXml,
            Path combinedInterpret,
            Path combinedCompile,
            Path combinedCompileO0,
            Path combinedOpt,
            Path combinedOptO2,
            Path unitStdlibXml,
            Path combinedStdlibXml,
            double minLinePct,
            double minBranchPct,
            Path gateFile,
            boolean updateFloors,
            Path allEnginesXml,
            Path combinedAllEnginesXml,
            Path compilerXml,
            Path combinedCompilerXml) {
        UnitCoverageInputs(
                Path unitXml,
                Path combinedInterpret,
                Path combinedCompile,
                Path combinedCompileO0,
                Path combinedOpt,
                Path combinedOptO2,
                Path unitStdlibXml,
                Path combinedStdlibXml,
                double minLinePct,
                double minBranchPct,
                Path gateFile,
                boolean updateFloors,
                Path allEnginesXml,
                Path combinedAllEnginesXml) {
            this(
                    unitXml,
                    combinedInterpret,
                    combinedCompile,
                    combinedCompileO0,
                    combinedOpt,
                    combinedOptO2,
                    unitStdlibXml,
                    combinedStdlibXml,
                    minLinePct,
                    minBranchPct,
                    gateFile,
                    updateFloors,
                    allEnginesXml,
                    combinedAllEnginesXml,
                    null,
                    null);
        }

        UnitCoverageInputs(
                Path unitXml,
                Path combinedInterpret,
                Path combinedCompile,
                Path combinedCompileO0,
                Path combinedOpt,
                Path combinedOptO2,
                Path unitStdlibXml,
                Path combinedStdlibXml,
                double minLinePct,
                double minBranchPct,
                Path gateFile,
                boolean updateFloors) {
            this(
                    unitXml,
                    combinedInterpret,
                    combinedCompile,
                    combinedCompileO0,
                    combinedOpt,
                    combinedOptO2,
                    unitStdlibXml,
                    combinedStdlibXml,
                    minLinePct,
                    minBranchPct,
                    gateFile,
                    updateFloors,
                    null,
                    null,
                    null,
                    null);
        }

        UnitCoverageInputs(
                Path unitXml,
                Path combinedInterpret,
                Path combinedCompile,
                Path combinedCompileO0,
                Path combinedOpt,
                Path combinedOptO2,
                double minLinePct,
                double minBranchPct,
                Path gateFile,
                boolean updateFloors) {
            this(
                    unitXml,
                    combinedInterpret,
                    combinedCompile,
                    combinedCompileO0,
                    combinedOpt,
                    combinedOptO2,
                    null,
                    null,
                    minLinePct,
                    minBranchPct,
                    gateFile,
                    updateFloors);
        }

        UnitCoverageInputs(
                Path unitXml,
                Path combinedInterpret,
                Path combinedCompile,
                Path combinedCompileO0,
                Path combinedOpt,
                Path combinedOptO2,
                double minLinePct,
                double minBranchPct) {
            this(
                    unitXml,
                    combinedInterpret,
                    combinedCompile,
                    combinedCompileO0,
                    combinedOpt,
                    combinedOptO2,
                    null,
                    null,
                    minLinePct,
                    minBranchPct,
                    null,
                    false);
        }
    }

    /**
     * The per-scope settings of the combined gate ({@code
     * babble-tests/src/test/coverage-gate.properties}): a scope's own target for its combined line
     * and branch coverage (instead of the default), and the ratcheted branch floor of a scope still
     * below its target.
     */
    record CoverageGateConfig(EnumMap<Scope, Double> targets, EnumMap<Scope, Double> branchFloors) {
        static CoverageGateConfig empty() {
            return new CoverageGateConfig(new EnumMap<>(Scope.class), new EnumMap<>(Scope.class));
        }

        boolean isEmpty() {
            return targets.isEmpty() && branchFloors.isEmpty();
        }

        /** The scope's combined line threshold: its own target, or the default. */
        double lineThreshold(UnitCoverageInputs inputs, Scope scope) {
            return targets.getOrDefault(scope, inputs.minLinePct());
        }

        /** The scope's combined branch target: its own, or the default. */
        double branchTarget(UnitCoverageInputs inputs, Scope scope) {
            return targets.getOrDefault(scope, inputs.minBranchPct());
        }

        /** The scope's combined branch threshold: its target, or its lower floor. */
        double branchThreshold(UnitCoverageInputs inputs, Scope scope) {
            Double floor = branchFloors.get(scope);
            double target = branchTarget(inputs, scope);
            return floor == null ? target : Math.min(target, floor);
        }
    }

    /** The key of a scope's own combined target in the gate file. */
    static String targetKey(Scope scope) {
        return "combined.target." + scope.jsonKey;
    }

    /** The key of a scope's combined branch floor in the gate file. */
    static String floorKey(Scope scope) {
        return "combined.branchFloor." + scope.jsonKey;
    }

    /**
     * Reads the gate file: each scope's own combined target, and the branch floors of the scopes
     * still below their target, which only go up ({@link #ratchetFloor}).
     */
    static CoverageGateConfig readCoverageGate(Path file) throws IOException {
        CoverageGateConfig config = CoverageGateConfig.empty();
        if (file == null || !Files.isRegularFile(file)) {
            return config;
        }
        for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int eq = line.indexOf('=');
            String key = eq < 0 ? line : line.substring(0, eq).strip();
            boolean known = false;
            for (Scope scope : REPORT_SCOPES) {
                if (targetKey(scope).equals(key) || floorKey(scope).equals(key)) {
                    double value = Double.parseDouble(line.substring(eq + 1).strip());
                    (targetKey(scope).equals(key) ? config.targets() : config.branchFloors())
                            .put(scope, value);
                    known = true;
                }
            }
            if (!known) {
                throw new IllegalArgumentException(
                        "Unknown coverage gate setting in " + file + ": " + raw);
            }
        }
        return config;
    }

    /**
     * The floor a scope's combined branch coverage {@code pct} justifies: a 0.25-point allowance
     * for run-to-run noise, rounded down to a multiple of 0.5%.
     */
    static double ratchetFloor(double pct) {
        return Math.floor((pct - 0.25) * 2.0) / 2.0;
    }

    /** Rewrites the gate file, keeping its comments, with targets then floors in scope order. */
    static void writeCoverageGate(Path file, CoverageGateConfig config) throws IOException {
        StringBuilder sb = new StringBuilder();
        if (Files.isRegularFile(file)) {
            for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (raw.strip().startsWith("#") || raw.isBlank()) {
                    sb.append(raw).append('\n');
                }
            }
        }
        for (Scope scope : REPORT_SCOPES) {
            Double target = config.targets().get(scope);
            if (target != null) {
                sb.append(targetKey(scope))
                        .append('=')
                        .append(String.format(Locale.ROOT, "%.1f", target))
                        .append('\n');
            }
        }
        for (Scope scope : REPORT_SCOPES) {
            Double floor = config.branchFloors().get(scope);
            if (floor != null) {
                sb.append(floorKey(scope))
                        .append('=')
                        .append(String.format(Locale.ROOT, "%.1f", floor))
                        .append('\n');
            }
        }
        Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
    }

    /** The gate's per-scope coverage computed from one set of JaCoCo reports. */
    static final class CoverageView {
        final EnumMap<Scope, Counter> lines = new EnumMap<>(Scope.class);
        final EnumMap<Scope, Counter> branches = new EnumMap<>(Scope.class);
        final List<FileCoverage> canonicalClasses = new ArrayList<>();
        final boolean hasCompileO0Cov;
        final boolean hasMirCov;
        final boolean hasStdlibCov;
        Counter sharedInterpLines = new Counter(0, 0);
        Counter sharedInterpBranches = new Counter(0, 0);
        Counter sharedCompileLines = new Counter(0, 0);
        Counter sharedCompileBranches = new Counter(0, 0);
        Counter sharedCompileO0Lines = new Counter(0, 0);
        Counter sharedCompileO0Branches = new Counter(0, 0);

        CoverageView(boolean hasCompileO0Cov, boolean hasMirCov, boolean hasStdlibCov) {
            this.hasCompileO0Cov = hasCompileO0Cov;
            this.hasMirCov = hasMirCov;
            this.hasStdlibCov = hasStdlibCov;
        }

        /** The scopes this view reports ({@code -O2} and stdlib only when their reports exist). */
        List<Scope> scopes() {
            return REPORT_SCOPES.stream()
                    .filter(sc -> sc != Scope.OPTIMIZER_O2 || hasMirCov)
                    .filter(sc -> sc != Scope.STDLIB || hasStdlibCov)
                    .toList();
        }
    }

    private BatestCoverageReporter() {}

    public static void main(String[] args) throws Exception {
        Path reportDir = Path.of(System.getProperty("batest.report", "target/batest-report"));
        Path xmlInterpret =
                Path.of(
                        System.getProperty(
                                "batest.jacocoInterpret",
                                "target/site/jacoco-interpret/jacoco.xml"));
        Path xmlCompile =
                Path.of(
                        System.getProperty(
                                "batest.jacocoCompile", "target/site/jacoco-compile/jacoco.xml"));
        Path xmlCompileO0 =
                Path.of(
                        System.getProperty(
                                "batest.jacocoCompileO0",
                                "target/site/jacoco-compile-O0/jacoco.xml"));
        Path xmlOpt =
                Path.of(
                        System.getProperty(
                                "batest.jacocoOpt", "target/site/jacoco-opt/jacoco.xml"));
        Path xmlOptO2 =
                Path.of(
                        System.getProperty(
                                "batest.jacocoOptO2", "target/site/jacoco-opt-O2/jacoco.xml"));
        Path sourceRoot = Path.of(System.getProperty("batest.sourceRoot", "src/main/java"));
        Path stdlibSourceRoot =
                Path.of(
                        System.getProperty(
                                "batest.stdlibSourceRoot", "src/main/resources/org/babblelang"));
        Path xmlStdlib =
                Path.of(
                        System.getProperty(
                                "batest.jacocoStdlib", "target/site/jacoco-stdlib/jacoco.xml"));
        Path xmlUnitStdlib =
                Path.of(
                        System.getProperty(
                                "batest.jacocoUnitStdlib",
                                "target/site/jacoco-unit-stdlib/jacoco.xml"));
        Path xmlCombinedStdlib =
                Path.of(
                        System.getProperty(
                                "batest.jacocoCombinedStdlib",
                                "target/site/jacoco-combined-stdlib/jacoco.xml"));
        Path compileExec =
                Path.of(
                        System.getProperty(
                                "batest.jacocoCompileExec", "target/jacoco-compile.exec"));
        Path unitExec =
                Path.of(System.getProperty("batest.jacocoUnitExec", "target/jacoco-unit.exec"));
        Path combinedCompileExec =
                Path.of(
                        System.getProperty(
                                "batest.jacocoCombinedCompileExec",
                                "target/jacoco-combined-compile.exec"));
        StdlibCoverageReport.Result stdlibResult =
                StdlibCoverageReport.generate(
                        stdlibSourceRoot,
                        compileExec,
                        xmlStdlib,
                        unitExec,
                        xmlUnitStdlib,
                        combinedCompileExec,
                        xmlCombinedStdlib);
        if (!stdlibResult.classIdMismatches().isEmpty()) {
            System.out.println(
                    "WARNING: stdlib classId mismatch between normal and portable builds: "
                            + stdlibResult.classIdMismatches());
        }
        String filter = System.getProperty("batest.filter", "").trim();
        String inspect = System.getProperty("batest.inspect", "").trim();
        Set<Scope> gatedScopes = parseScopes(System.getProperty("batest.scopes", ""));
        double minLinePct =
                Double.parseDouble(
                        System.getProperty(
                                        "batest.minLinePct", String.valueOf(DEFAULT_MIN_LINE_PCT))
                                .trim());
        double minBranchPct =
                Double.parseDouble(
                        System.getProperty(
                                        "batest.minBranchPct",
                                        String.valueOf(DEFAULT_MIN_BRANCH_PCT))
                                .trim());
        int topPerScope =
                parseTop(System.getProperty("batest.top", String.valueOf(DEFAULT_TOP_PER_SCOPE)));
        SortMode sortMode = SortMode.parse(System.getProperty("batest.sort", "score"));
        UnitCoverageInputs unitInputs =
                new UnitCoverageInputs(
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoUnit", "target/site/jacoco-unit/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedInterpret",
                                        "target/site/jacoco-combined-interpret/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedCompile",
                                        "target/site/jacoco-combined-compile/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedCompileO0",
                                        "target/site/jacoco-combined-compile-O0/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedOpt",
                                        "target/site/jacoco-combined-opt/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedOptO2",
                                        "target/site/jacoco-combined-opt-O2/jacoco.xml")),
                        xmlUnitStdlib,
                        xmlCombinedStdlib,
                        Double.parseDouble(
                                System.getProperty(
                                                "batest.minCombinedLinePct",
                                                String.valueOf(DEFAULT_MIN_COMBINED_PCT))
                                        .trim()),
                        Double.parseDouble(
                                System.getProperty(
                                                "batest.minCombinedBranchPct",
                                                String.valueOf(DEFAULT_MIN_COMBINED_PCT))
                                        .trim()),
                        Path.of(
                                System.getProperty(
                                        "batest.coverageGate",
                                        "babble-tests/src/test/coverage-gate.properties")),
                        Boolean.parseBoolean(
                                System.getProperty("batest.updateCoverageFloors", "false").trim()),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoAllEngines",
                                        "target/site/jacoco-all-engines/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedAllEngines",
                                        "target/site/jacoco-combined-all-engines/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCompiler",
                                        "target/site/jacoco-compiler/jacoco.xml")),
                        Path.of(
                                System.getProperty(
                                        "batest.jacocoCombinedCompiler",
                                        "target/site/jacoco-combined-compiler/jacoco.xml")));

        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                xmlOptO2,
                xmlStdlib,
                sourceRoot,
                stdlibSourceRoot,
                filter,
                inspect,
                minLinePct,
                minBranchPct,
                topPerScope,
                sortMode,
                System.out,
                unitInputs,
                gatedScopes);
    }

    static Set<Scope> parseScopes(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<Scope> scopes = new LinkedHashSet<>();
        for (String token : raw.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String norm = trimmed.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
            Scope scope =
                    switch (norm) {
                        case "interpreter", "interpret", "interp" -> Scope.INTERPRETER;
                        case "compiler", "compile", "o0", "compileo0" -> Scope.COMPILER;
                        case "optimizer", "opt", "o1", "compileo1" -> Scope.OPTIMIZER;
                        case "optimizero2", "opto2", "o2", "compileo2" -> Scope.OPTIMIZER_O2;
                        case "frontend", "analysis" -> Scope.FRONT_END;
                        case "sharedruntime", "runtime" -> Scope.SHARED_RUNTIME;
                        case "stdlib", "std" -> Scope.STDLIB;
                        default ->
                                throw new IllegalArgumentException(
                                        "Unknown batest.scopes entry: '"
                                                + trimmed
                                                + "' (expected interpreter, compiler/O0,"
                                                + " optimizer/O1, optimizerO2/O2, frontEnd,"
                                                + " sharedRuntime, or stdlib)");
                    };
            scopes.add(scope);
        }
        return scopes;
    }

    static int parseTop(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_TOP_PER_SCOPE;
        }
        String trimmed = raw.trim();
        if ("all".equalsIgnoreCase(trimmed)) {
            return 0;
        }
        int parsed = Integer.parseInt(trimmed);
        if (parsed < 0) {
            throw new IllegalArgumentException(
                    "Invalid batest.top value: " + raw + " (expected >= 0 or 'all')");
        }
        return parsed;
    }

    static boolean scopesCreditMode(Set<Scope> gatedScopes, String modeLabel) {
        if (gatedScopes == null || gatedScopes.isEmpty()) {
            return true;
        }
        for (Scope s : gatedScopes) {
            if (CoverageScopes.Scope.valueOf(s.name()).credits(modeLabel)) {
                return true;
            }
        }
        return false;
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path sourceRoot,
            String filter,
            String inspect)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                null,
                null,
                null,
                sourceRoot,
                filter,
                inspect,
                0.0,
                0.0,
                DEFAULT_TOP_PER_SCOPE,
                SortMode.SCORE,
                System.out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path sourceRoot,
            String filter,
            String inspect,
            double minBranchPct)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                null,
                null,
                null,
                sourceRoot,
                filter,
                inspect,
                0.0,
                minBranchPct,
                DEFAULT_TOP_PER_SCOPE,
                SortMode.SCORE,
                System.out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path sourceRoot,
            String filter,
            String inspect,
            double minBranchPct)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                null,
                null,
                sourceRoot,
                filter,
                inspect,
                0.0,
                minBranchPct,
                DEFAULT_TOP_PER_SCOPE,
                SortMode.SCORE,
                System.out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path sourceRoot,
            String filter,
            String inspect,
            double minBranchPct)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                null,
                sourceRoot,
                filter,
                inspect,
                0.0,
                minBranchPct,
                DEFAULT_TOP_PER_SCOPE,
                SortMode.SCORE,
                System.out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path sourceRoot,
            String filter,
            String inspect,
            double minLinePct,
            double minBranchPct)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                null,
                sourceRoot,
                filter,
                inspect,
                minLinePct,
                minBranchPct,
                DEFAULT_TOP_PER_SCOPE,
                SortMode.SCORE,
                System.out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path sourceRoot,
            String filter,
            String inspect,
            double minBranchPct,
            int topPerScope,
            SortMode sortMode,
            PrintStream out)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                null,
                sourceRoot,
                filter,
                inspect,
                0.0,
                minBranchPct,
                topPerScope,
                sortMode,
                out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path sourceRoot,
            String filter,
            String inspect,
            double minLinePct,
            double minBranchPct,
            int topPerScope,
            SortMode sortMode,
            PrintStream out)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                null,
                sourceRoot,
                filter,
                inspect,
                minLinePct,
                minBranchPct,
                topPerScope,
                sortMode,
                out);
    }

    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path xmlMir,
            Path sourceRoot,
            String filter,
            String inspect,
            double minLinePct,
            double minBranchPct,
            int topPerScope,
            SortMode sortMode,
            PrintStream out)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                xmlMir,
                sourceRoot,
                filter,
                inspect,
                minLinePct,
                minBranchPct,
                topPerScope,
                sortMode,
                out,
                null);
    }

    /**
     * The full report: with {@code unitInputs}, also the unit-test shard's and the combined
     * coverage of each scope, and the combined gate.
     */
    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path xmlMir,
            Path sourceRoot,
            String filter,
            String inspect,
            double minLinePct,
            double minBranchPct,
            int topPerScope,
            SortMode sortMode,
            PrintStream out,
            UnitCoverageInputs unitInputs)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                xmlMir,
                null,
                sourceRoot,
                null,
                filter,
                inspect,
                minLinePct,
                minBranchPct,
                topPerScope,
                sortMode,
                out,
                unitInputs);
    }

    /**
     * The full report including optional stdlib ({@code .ba} files under {@code
     * src/main/resources/org/babblelang}) coverage XML and source root.
     */
    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path xmlMir,
            Path xmlStdlib,
            Path sourceRoot,
            Path stdlibSourceRoot,
            String filter,
            String inspect,
            double minLinePct,
            double minBranchPct,
            int topPerScope,
            SortMode sortMode,
            PrintStream out,
            UnitCoverageInputs unitInputs)
            throws Exception {
        run(
                reportDir,
                xmlInterpret,
                xmlCompile,
                xmlCompileO0,
                xmlOpt,
                xmlMir,
                xmlStdlib,
                sourceRoot,
                stdlibSourceRoot,
                filter,
                inspect,
                minLinePct,
                minBranchPct,
                topPerScope,
                sortMode,
                out,
                unitInputs,
                Set.of());
    }

    /**
     * The full report including optional stdlib ({@code .ba} files under {@code
     * src/main/resources/org/babblelang}) coverage XML, source root, and optional {@code
     * gatedScopes} filter for targeted single-scope coverage hill-climbing.
     */
    static void run(
            Path reportDir,
            Path xmlInterpret,
            Path xmlCompile,
            Path xmlCompileO0,
            Path xmlOpt,
            Path xmlMir,
            Path xmlStdlib,
            Path sourceRoot,
            Path stdlibSourceRoot,
            String filter,
            String inspect,
            double minLinePct,
            double minBranchPct,
            int topPerScope,
            SortMode sortMode,
            PrintStream out,
            UnitCoverageInputs unitInputs,
            Set<Scope> gatedScopes)
            throws Exception {
        Files.createDirectories(reportDir);
        boolean scopedRun = gatedScopes != null && !gatedScopes.isEmpty();
        Path interpretPath = reportDir.resolve("outcomes-interpret.jsonl");
        Path compilePath = reportDir.resolve("outcomes-compile.jsonl");
        Path compileO0Path = reportDir.resolve("outcomes-compile-O0.jsonl");
        Path compileO2Path = reportDir.resolve("outcomes-compile-O2.jsonl");

        boolean wantInterpret = scopesCreditMode(gatedScopes, "interpret");
        boolean wantO1 = scopesCreditMode(gatedScopes, "O1");
        boolean wantO0 = scopesCreditMode(gatedScopes, "O0");
        boolean wantO2 = scopesCreditMode(gatedScopes, "O2");
        boolean anyWantedFile =
                (wantInterpret && Files.isRegularFile(interpretPath))
                        || (wantO1 && Files.isRegularFile(compilePath))
                        || (wantO0 && Files.isRegularFile(compileO0Path))
                        || (wantO2 && Files.isRegularFile(compileO2Path));
        boolean filterUnwantedModes = scopedRun && anyWantedFile;

        boolean hasInterpretOutcomes =
                (!filterUnwantedModes || wantInterpret)
                        && (!scopedRun || Files.isRegularFile(interpretPath));
        Map<CaseKey, RecordedOutcome> interpretOutcomes =
                hasInterpretOutcomes ? readOutcomes(interpretPath) : Map.of();
        boolean hasCompileOutcomes =
                (!filterUnwantedModes || wantO1)
                        && (!scopedRun || Files.isRegularFile(compilePath));
        Map<CaseKey, RecordedOutcome> compileOutcomes =
                hasCompileOutcomes ? readOutcomes(compilePath) : Map.of();
        boolean hasCompileO0Outcomes =
                (!filterUnwantedModes || wantO0) && Files.isRegularFile(compileO0Path);
        Map<CaseKey, RecordedOutcome> compileO0Outcomes =
                hasCompileO0Outcomes ? readOutcomes(compileO0Path) : Map.of();
        boolean hasCompileO2Outcomes =
                (!filterUnwantedModes || wantO2) && Files.isRegularFile(compileO2Path);
        Map<CaseKey, RecordedOutcome> compileO2Outcomes =
                hasCompileO2Outcomes ? readOutcomes(compileO2Path) : Map.of();

        Set<CaseKey> allKeys = new LinkedHashSet<>();
        if (hasInterpretOutcomes) {
            allKeys.addAll(interpretOutcomes.keySet());
        }
        if (hasCompileOutcomes) {
            allKeys.addAll(compileOutcomes.keySet());
        }
        if (hasCompileO0Outcomes) {
            allKeys.addAll(compileO0Outcomes.keySet());
        }
        if (hasCompileO2Outcomes) {
            allKeys.addAll(compileO2Outcomes.keySet());
        }
        List<CaseKey> sortedKeys = new ArrayList<>(allKeys);
        sortedKeys.sort(Comparator.naturalOrder());

        Set<String> filesSeen = new LinkedHashSet<>();
        int interpPassed = 0;
        int compilePassed = 0;
        int compileO0Passed = 0;
        int compileO2Passed = 0;
        int parityMatched = 0;
        List<FailureEntry> failures = new ArrayList<>();

        for (CaseKey key : sortedKeys) {
            filesSeen.add(key.file());
            RecordedOutcome interp = hasInterpretOutcomes ? interpretOutcomes.get(key) : null;
            RecordedOutcome comp = hasCompileOutcomes ? compileOutcomes.get(key) : null;
            RecordedOutcome compO0 = hasCompileO0Outcomes ? compileO0Outcomes.get(key) : null;
            RecordedOutcome compO2 = hasCompileO2Outcomes ? compileO2Outcomes.get(key) : null;

            if (interp != null && interp.passed()) {
                interpPassed++;
            }
            if (comp != null && comp.passed()) {
                compilePassed++;
            }
            if (compO0 != null && compO0.passed()) {
                compileO0Passed++;
            }
            if (compO2 != null && compO2.passed()) {
                compileO2Passed++;
            }

            boolean interpCrash = interp != null && "INTERNAL_CRASH".equals(interp.kind());
            boolean compCrash = comp != null && "INTERNAL_CRASH".equals(comp.kind());
            boolean compO0Crash = compO0 != null && "INTERNAL_CRASH".equals(compO0.kind());
            boolean compO2Crash = compO2 != null && "INTERNAL_CRASH".equals(compO2.kind());
            RecordedOutcome baseline =
                    interp != null
                            ? interp
                            : (comp != null ? comp : (compO0 != null ? compO0 : compO2));
            boolean parity =
                    baseline != null
                            && !interpCrash
                            && !compCrash
                            && !compO0Crash
                            && !compO2Crash
                            && (!hasInterpretOutcomes
                                    || (interp != null && baseline.agreesWith(interp)))
                            && (!hasCompileOutcomes || (comp != null && baseline.agreesWith(comp)))
                            && (!hasCompileO0Outcomes
                                    || (compO0 != null && baseline.agreesWith(compO0)))
                            && (!hasCompileO2Outcomes
                                    || (compO2 != null && baseline.agreesWith(compO2)));
            if (parity) {
                parityMatched++;
            }

            boolean allPass =
                    (!hasInterpretOutcomes || (interp != null && interp.passed()))
                            && (!hasCompileOutcomes || (comp != null && comp.passed()))
                            && (!hasCompileO0Outcomes || (compO0 != null && compO0.passed()))
                            && (!hasCompileO2Outcomes || (compO2 != null && compO2.passed()))
                            && parity;
            if (!allPass) {
                String label;
                boolean hasIrErr =
                        (comp != null && comp.irError() != null && !comp.irError().isEmpty())
                                || (compO0 != null
                                        && compO0.irError() != null
                                        && !compO0.irError().isEmpty())
                                || (compO2 != null
                                        && compO2.irError() != null
                                        && !compO2.irError().isEmpty());
                if (interpCrash || compCrash || compO0Crash || compO2Crash) {
                    label = "INTERNAL CRASH";
                } else if ((hasInterpretOutcomes && interp == null)
                        || (hasCompileOutcomes && comp == null)
                        || (hasCompileO0Outcomes && compO0 == null)
                        || (hasCompileO2Outcomes && compO2 == null)) {
                    label = "MISSING EXECUTION";
                } else if (!parity) {
                    label = "PARITY MISMATCH";
                } else if (hasIrErr && (!hasInterpretOutcomes || interp.passed())) {
                    label = "IR GOLDEN MISMATCH";
                } else if (hasCompileOutcomes
                        && !comp.passed()
                        && (!hasInterpretOutcomes || interp.passed())
                        && (!hasCompileO0Outcomes || compO0.passed())
                        && (!hasCompileO2Outcomes || compO2.passed())) {
                    label = "COMPILE MISMATCH";
                } else if (hasCompileO0Outcomes
                        && !compO0.passed()
                        && (!hasInterpretOutcomes || interp.passed())
                        && (!hasCompileOutcomes || comp.passed())
                        && (!hasCompileO2Outcomes || compO2.passed())) {
                    label = "COMPILE -O0 MISMATCH";
                } else if (hasCompileO2Outcomes
                        && !compO2.passed()
                        && (!hasInterpretOutcomes || interp.passed())
                        && (!hasCompileOutcomes || comp.passed())
                        && (!hasCompileO0Outcomes || compO0.passed())) {
                    label = "COMPILE -O2 MISMATCH";
                } else if (hasInterpretOutcomes
                        && !interp.passed()
                        && (!hasCompileOutcomes || comp.passed())
                        && (!hasCompileO0Outcomes || compO0.passed())
                        && (!hasCompileO2Outcomes || compO2.passed())) {
                    label = "INTERPRET MISMATCH";
                } else {
                    label = "EXPECTATION MISMATCH";
                }
                String expected =
                        interp != null
                                ? interp.expected()
                                : (comp != null
                                        ? comp.expected()
                                        : (compO0 != null ? compO0.expected() : compO2.expected()));
                failures.add(new FailureEntry(key, label, expected, interp, comp, compO0, compO2));
            }
        }

        Map<String, FileCoverage> interpCov =
                Files.isRegularFile(xmlInterpret) ? parseJacocoXml(xmlInterpret) : Map.of();
        Map<String, FileCoverage> compileCov =
                Files.isRegularFile(xmlCompile) ? parseJacocoXml(xmlCompile) : Map.of();
        boolean hasCompileO0Cov = xmlCompileO0 != null && Files.isRegularFile(xmlCompileO0);
        Map<String, FileCoverage> compileO0Cov =
                hasCompileO0Cov ? parseJacocoXml(xmlCompileO0) : Map.of();
        boolean hasOptCov = xmlOpt != null && Files.isRegularFile(xmlOpt);
        Map<String, FileCoverage> optCov = hasOptCov ? parseJacocoXml(xmlOpt) : Map.of();
        boolean hasMirCov = xmlMir != null && Files.isRegularFile(xmlMir);
        Map<String, FileCoverage> mirCov = hasMirCov ? parseJacocoXml(xmlMir) : Map.of();
        boolean hasStdlibCov = xmlStdlib != null && Files.isRegularFile(xmlStdlib);
        Map<String, FileCoverage> stdlibCov = hasStdlibCov ? parseJacocoXml(xmlStdlib) : Map.of();

        Map<String, FileCoverage> allEnginesCov =
                unitInputs != null ? parseIfPresent(unitInputs.allEnginesXml()) : Map.of();
        Map<String, FileCoverage> compilerMergedCov =
                unitInputs != null ? parseIfPresent(unitInputs.compilerXml()) : Map.of();
        CoverageView batest =
                buildView(
                        interpCov,
                        compileCov,
                        compileO0Cov,
                        optCov,
                        mirCov,
                        stdlibCov,
                        hasCompileO0Cov,
                        hasOptCov,
                        hasMirCov,
                        hasStdlibCov,
                        allEnginesCov,
                        compilerMergedCov);
        EnumMap<Scope, Counter> scopeLines = batest.lines;
        EnumMap<Scope, Counter> scopeBranches = batest.branches;
        List<FileCoverage> canonicalClasses = batest.canonicalClasses;

        // Unit-test shard and combined (.batest.md + unit tests) coverage of the same scopes.
        CoverageView unitView = null;
        CoverageView combinedView = null;
        if (unitInputs != null && Files.isRegularFile(unitInputs.unitXml())) {
            Map<String, FileCoverage> unitCov = parseJacocoXml(unitInputs.unitXml());
            Map<String, FileCoverage> unitStdlibCov = parseIfPresent(unitInputs.unitStdlibXml());
            Map<String, FileCoverage> combinedStdlibCov =
                    parseIfPresent(unitInputs.combinedStdlibXml());
            boolean hasCombinedStdlibCov = hasStdlibCov || !combinedStdlibCov.isEmpty();
            unitView =
                    buildView(
                            unitCov,
                            unitCov,
                            unitCov,
                            unitCov,
                            unitCov,
                            unitStdlibCov,
                            hasCompileO0Cov,
                            hasOptCov,
                            hasMirCov,
                            hasCombinedStdlibCov,
                            Map.of(),
                            unitCov);
            combinedView =
                    buildView(
                            parseIfPresent(unitInputs.combinedInterpret()),
                            parseIfPresent(unitInputs.combinedCompile()),
                            parseIfPresent(unitInputs.combinedCompileO0()),
                            parseIfPresent(unitInputs.combinedOpt()),
                            parseIfPresent(unitInputs.combinedOptO2()),
                            combinedStdlibCov,
                            hasCompileO0Cov,
                            hasOptCov,
                            hasMirCov,
                            hasCombinedStdlibCov,
                            parseIfPresent(unitInputs.combinedAllEnginesXml()),
                            parseIfPresent(unitInputs.combinedCompilerXml()));
        }

        EnumMap<Scope, Integer> scopeClassCounts = new EnumMap<>(Scope.class);
        EnumMap<Scope, List<FileCoverage>> hotspotsByScope = new EnumMap<>(Scope.class);
        Comparator<FileCoverage> cmp = fileComparator(sortMode);
        for (Scope scope : REPORT_SCOPES) {
            scopeClassCounts.put(scope, 0);
            hotspotsByScope.put(scope, new ArrayList<>());
        }
        for (FileCoverage fc : canonicalClasses) {
            if (hotspotsByScope.containsKey(fc.scope)) {
                scopeClassCounts.merge(fc.scope, 1, Integer::sum);
                if (fc.hasUncovered()) {
                    hotspotsByScope.get(fc.scope).add(fc);
                }
            }
        }
        for (Scope scope : REPORT_SCOPES) {
            hotspotsByScope.get(scope).sort(cmp);
        }

        boolean enforceLineGate = filter.isEmpty() && minLinePct > 0.0;
        boolean enforceBranchGate = filter.isEmpty() && minBranchPct > 0.0;
        boolean enforceGate = enforceLineGate || enforceBranchGate;
        CoverageGateConfig gate =
                unitInputs != null
                        ? readCoverageGate(unitInputs.gateFile())
                        : CoverageGateConfig.empty();
        boolean enforceCombined =
                unitInputs != null
                        && filter.isEmpty()
                        && (unitInputs.minLinePct() > 0.0 || unitInputs.minBranchPct() > 0.0);

        writeUncoveredTxt(
                reportDir.resolve("uncovered.txt"),
                scopeLines,
                scopeBranches,
                hotspotsByScope,
                sortMode,
                enforceGate,
                minLinePct,
                minBranchPct,
                sourceRoot,
                stdlibSourceRoot);
        writeSummaryJson(
                reportDir.resolve("summary.json"),
                filter,
                filesSeen.size(),
                sortedKeys.size(),
                hasCompileO0Outcomes,
                hasCompileO2Outcomes,
                interpPassed,
                compilePassed,
                compileO0Passed,
                compileO2Passed,
                parityMatched,
                failures,
                scopeLines.get(Scope.INTERPRETER),
                scopeBranches.get(Scope.INTERPRETER),
                scopeLines.get(Scope.COMPILER),
                scopeBranches.get(Scope.COMPILER),
                scopeLines.get(Scope.OPTIMIZER),
                scopeBranches.get(Scope.OPTIMIZER),
                hasMirCov,
                scopeLines.get(Scope.OPTIMIZER_O2),
                scopeBranches.get(Scope.OPTIMIZER_O2),
                scopeLines.get(Scope.FRONT_END),
                scopeBranches.get(Scope.FRONT_END),
                batest.sharedInterpLines,
                batest.sharedInterpBranches,
                hasCompileO0Cov,
                batest.sharedCompileO0Lines,
                batest.sharedCompileO0Branches,
                batest.sharedCompileLines,
                batest.sharedCompileBranches,
                scopeLines.get(Scope.SHARED_RUNTIME),
                scopeBranches.get(Scope.SHARED_RUNTIME),
                hasStdlibCov,
                scopeLines.get(Scope.STDLIB),
                scopeBranches.get(Scope.STDLIB),
                canonicalClasses,
                hotspotsByScope,
                sortMode,
                unitView,
                combinedView);

        List<FileTiming> slowestFiles =
                computeFileTimings(
                        sortedKeys,
                        interpretOutcomes,
                        compileO0Outcomes,
                        compileOutcomes,
                        compileO2Outcomes);

        printConsoleSummary(
                out,
                filter,
                filesSeen.size(),
                sortedKeys.size(),
                hasCompileO0Outcomes,
                hasCompileO2Outcomes,
                interpPassed,
                compilePassed,
                compileO0Passed,
                compileO2Passed,
                parityMatched,
                failures,
                scopeLines,
                scopeBranches,
                hasMirCov,
                hasStdlibCov,
                batest.sharedInterpLines,
                batest.sharedInterpBranches,
                hasCompileO0Cov,
                batest.sharedCompileO0Lines,
                batest.sharedCompileO0Branches,
                batest.sharedCompileLines,
                batest.sharedCompileBranches,
                scopeClassCounts,
                hotspotsByScope,
                slowestFiles,
                topPerScope,
                sortMode,
                enforceGate,
                minLinePct,
                minBranchPct,
                reportDir,
                inspect,
                canonicalClasses,
                sourceRoot,
                stdlibSourceRoot,
                unitInputs,
                gate,
                unitView,
                combinedView,
                enforceCombined);

        if (scopedRun) {
            out.println("Scoped coverage gate: " + gatedScopes.stream().map(s -> s.label).toList());
        }
        if (sortedKeys.isEmpty()) {
            throw new IllegalStateException("No .batest cases were recorded in " + reportDir);
        }
        if (!failures.isEmpty()) {
            throw new AssertionError(failures.size() + " .batest case failure(s)");
        }
        List<String> gateFailures = new ArrayList<>();
        if (enforceGate) {
            List<String> belowLines = new ArrayList<>();
            List<String> belowBranches = new ArrayList<>();
            List<String> missingScoped = new ArrayList<>();
            if (scopedRun) {
                for (Scope scope : gatedScopes) {
                    if (scope.gated && scopeLines.get(scope).total() == 0) {
                        missingScoped.add(scope.label);
                    }
                }
                if (!missingScoped.isEmpty()) {
                    gateFailures.add(
                            "Coverage data missing for requested scope(s): "
                                    + String.join(", ", missingScoped));
                }
            }
            for (Scope scope : batest.scopes()) {
                if (!scope.gated || (scopedRun && !gatedScopes.contains(scope))) {
                    continue;
                }
                if (enforceLineGate) {
                    checkThreshold(
                            belowLines, scope.label, scopeLines.get(scope), minLinePct, "ln");
                }
                if (enforceBranchGate) {
                    checkThreshold(
                            belowBranches,
                            scope.label,
                            scopeBranches.get(scope),
                            minBranchPct,
                            "br");
                }
            }
            if (!belowLines.isEmpty() || !belowBranches.isEmpty()) {
                List<String> parts = gateFailures;
                if (!belowLines.isEmpty()) {
                    parts.add(
                            String.format(
                                    Locale.ROOT,
                                    "Line coverage below %.1f%% threshold: %s",
                                    minLinePct,
                                    String.join(", ", belowLines)));
                }
                if (!belowBranches.isEmpty()) {
                    parts.add(
                            String.format(
                                    Locale.ROOT,
                                    "Branch coverage below %.1f%% threshold: %s",
                                    minBranchPct,
                                    String.join(", ", belowBranches)));
                }
            }
        }
        boolean combinedFailed = false;
        if (enforceCombined) {
            if (combinedView == null) {
                gateFailures.add(
                        "Unit-test coverage report missing: "
                                + unitInputs.unitXml()
                                + " (the combined gate needs the unit-coverage shard's"
                                + " jacoco-unit.exec, run by mvn verify -Pbatest)");
                combinedFailed = true;
            } else {
                List<String> belowLines = new ArrayList<>();
                List<String> belowBranches = new ArrayList<>();
                for (Scope scope : combinedView.scopes()) {
                    if (!scope.gated || (scopedRun && !gatedScopes.contains(scope))) {
                        continue;
                    }
                    Double target = gate.targets().get(scope);
                    String targetTag =
                            target == null
                                    ? ""
                                    : String.format(Locale.ROOT, " [target %.1f%%]", target);
                    if (unitInputs.minLinePct() > 0.0) {
                        checkThreshold(
                                belowLines,
                                scope.label + targetTag,
                                combinedView.lines.get(scope),
                                gate.lineThreshold(unitInputs, scope),
                                "ln");
                    }
                    if (unitInputs.minBranchPct() > 0.0) {
                        Double floor = gate.branchFloors().get(scope);
                        checkThreshold(
                                belowBranches,
                                floor == null || floor >= gate.branchTarget(unitInputs, scope)
                                        ? scope.label + targetTag
                                        : String.format(
                                                Locale.ROOT,
                                                "%s [floor %.1f%%]",
                                                scope.label,
                                                floor),
                                combinedView.branches.get(scope),
                                gate.branchThreshold(unitInputs, scope),
                                "br");
                    }
                }
                if (!belowLines.isEmpty()) {
                    gateFailures.add(
                            String.format(
                                    Locale.ROOT,
                                    "Combined (.batest + unit tests) line coverage below %.1f%%"
                                            + " threshold (or the scope's own target): %s",
                                    unitInputs.minLinePct(),
                                    String.join(", ", belowLines)));
                }
                if (!belowBranches.isEmpty()) {
                    gateFailures.add(
                            String.format(
                                    Locale.ROOT,
                                    "Combined (.batest + unit tests) branch coverage below %.1f%%"
                                            + " threshold (or the scope's own target or floor): %s",
                                    unitInputs.minBranchPct(),
                                    String.join(", ", belowBranches)));
                }
                combinedFailed = !belowLines.isEmpty() || !belowBranches.isEmpty();
            }
        }
        if (unitInputs != null && unitInputs.updateFloors() && combinedView != null) {
            if (scopedRun) {
                throw new IllegalArgumentException(
                        "-Dbatest.updateCoverageFloors=true requires a full (unscoped) run");
            }
            EnumMap<Scope, Double> raised = new EnumMap<>(gate.branchFloors());
            int changed = 0;
            for (Map.Entry<Scope, Double> e : gate.branchFloors().entrySet()) {
                double next = ratchetFloor(combinedView.branches.get(e.getKey()).pct());
                if (next >= gate.branchTarget(unitInputs, e.getKey())) {
                    raised.remove(e.getKey());
                    changed++;
                } else if (next > e.getValue()) {
                    raised.put(e.getKey(), next);
                    changed++;
                }
            }
            if (changed > 0) {
                writeCoverageGate(
                        unitInputs.gateFile(), new CoverageGateConfig(gate.targets(), raised));
                gateFailures.add(
                        "Raised "
                                + changed
                                + " combined branch floor(s) in "
                                + unitInputs.gateFile()
                                + ": inspect git diff and re-run without"
                                + " -Dbatest.updateCoverageFloors=true");
            }
        }
        if (!gateFailures.isEmpty()) {
            throw new AssertionError(
                    String.join("; ", gateFailures)
                            + (combinedFailed ? COMBINED_GATE_HINT : "")
                            + COVERAGE_SKILL_HINT);
        }
    }

    /**
     * Appended to a combined-gate failure: the branches Babble programs cannot reach are covered by
     * Java unit tests built from Java values ({@code babble-tests/src/test/AGENTS.md}).
     */
    static final String COMBINED_GATE_HINT =
            " (combined gate: cover what no .batest.md case can reach with Java unit tests built"
                    + " from Java values, as babble-tests/src/test/AGENTS.md describes)";

    /**
     * Computes the gate's per-scope coverage from one set of JaCoCo reports: the {@code .batest.md}
     * runs, the unit-test shard (whose single report stands for every mode), or both combined.
     */
    static CoverageView buildView(
            Map<String, FileCoverage> interpCov,
            Map<String, FileCoverage> compileCov,
            Map<String, FileCoverage> compileO0Cov,
            Map<String, FileCoverage> optCov,
            Map<String, FileCoverage> mirCov,
            boolean hasCompileO0Cov,
            boolean hasOptCov,
            boolean hasMirCov) {
        return buildView(
                interpCov,
                compileCov,
                compileO0Cov,
                optCov,
                mirCov,
                Map.of(),
                hasCompileO0Cov,
                hasOptCov,
                hasMirCov,
                false,
                Map.of());
    }

    /**
     * The view of one set of reports. {@code allEnginesCov}, the report of every JVM-hosted
     * engine's merged profiles (empty if absent), adds the lines the other engines cover to the
     * front end's and the shared runtime's classes, never to the denominators ({@code BIP067-D8}).
     */
    static CoverageView buildView(
            Map<String, FileCoverage> interpCov,
            Map<String, FileCoverage> compileCov,
            Map<String, FileCoverage> compileO0Cov,
            Map<String, FileCoverage> optCov,
            Map<String, FileCoverage> mirCov,
            Map<String, FileCoverage> stdlibCov,
            boolean hasCompileO0Cov,
            boolean hasOptCov,
            boolean hasMirCov,
            boolean hasStdlibCov,
            Map<String, FileCoverage> allEnginesCov) {
        return buildView(
                interpCov,
                compileCov,
                compileO0Cov,
                optCov,
                mirCov,
                stdlibCov,
                hasCompileO0Cov,
                hasOptCov,
                hasMirCov,
                hasStdlibCov,
                allEnginesCov,
                Map.of());
    }

    static CoverageView buildView(
            Map<String, FileCoverage> interpCov,
            Map<String, FileCoverage> compileCov,
            Map<String, FileCoverage> compileO0Cov,
            Map<String, FileCoverage> optCov,
            Map<String, FileCoverage> mirCov,
            Map<String, FileCoverage> stdlibCov,
            boolean hasCompileO0Cov,
            boolean hasOptCov,
            boolean hasMirCov,
            boolean hasStdlibCov,
            Map<String, FileCoverage> allEnginesCov,
            Map<String, FileCoverage> compilerMergedCov) {
        CoverageView view = new CoverageView(hasCompileO0Cov, hasMirCov, hasStdlibCov);
        Map<String, FileCoverage> compilerSourceCov =
                !compilerMergedCov.isEmpty()
                        ? compilerMergedCov
                        : combineCompiler(compileO0Cov, compileCov, mirCov);
        Map<String, FileCoverage> optSourceCov = hasOptCov ? optCov : compileCov;
        Map<String, FileCoverage> frontSourceCov =
                withEngines(
                        compileCov.isEmpty() && hasCompileO0Cov ? compileO0Cov : compileCov,
                        allEnginesCov,
                        Scope.FRONT_END);

        Counter[] scopeInterpLines = new Counter[] {new Counter(0, 0)};
        Counter[] scopeInterpBranches = new Counter[] {new Counter(0, 0)};
        Counter[] scopeCompileLines = new Counter[] {new Counter(0, 0)};
        Counter[] scopeCompileBranches = new Counter[] {new Counter(0, 0)};
        Counter[] scopeOptLines = new Counter[] {new Counter(0, 0)};
        Counter[] scopeOptBranches = new Counter[] {new Counter(0, 0)};
        Counter[] scopeMirLines = new Counter[] {new Counter(0, 0)};
        Counter[] scopeMirBranches = new Counter[] {new Counter(0, 0)};
        Counter[] scopeFrontLines = new Counter[] {new Counter(0, 0)};
        Counter[] scopeFrontBranches = new Counter[] {new Counter(0, 0)};
        Counter[] scopeStdlibLines = new Counter[] {new Counter(0, 0)};
        Counter[] scopeStdlibBranches = new Counter[] {new Counter(0, 0)};
        Counter[] sharedInterpLines = new Counter[] {new Counter(0, 0)};
        Counter[] sharedInterpBranches = new Counter[] {new Counter(0, 0)};
        Counter[] sharedCompileLines = new Counter[] {new Counter(0, 0)};
        Counter[] sharedCompileBranches = new Counter[] {new Counter(0, 0)};
        Counter[] sharedCompileO0Lines = new Counter[] {new Counter(0, 0)};
        Counter[] sharedCompileO0Branches = new Counter[] {new Counter(0, 0)};
        Counter[] sharedUnionLines = new Counter[] {new Counter(0, 0)};
        Counter[] sharedUnionBranches = new Counter[] {new Counter(0, 0)};

        for (FileCoverage fc : interpCov.values()) {
            if (fc.scope == Scope.INTERPRETER) {
                scopeInterpLines[0] = scopeInterpLines[0].plus(fc.lines);
                scopeInterpBranches[0] = scopeInterpBranches[0].plus(fc.branches);
            } else if (fc.scope == Scope.SHARED_RUNTIME) {
                sharedInterpLines[0] = sharedInterpLines[0].plus(fc.lines);
                sharedInterpBranches[0] = sharedInterpBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : compilerSourceCov.values()) {
            if (fc.scope == Scope.COMPILER) {
                scopeCompileLines[0] = scopeCompileLines[0].plus(fc.lines);
                scopeCompileBranches[0] = scopeCompileBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : optSourceCov.values()) {
            if (fc.scope == Scope.OPTIMIZER) {
                scopeOptLines[0] = scopeOptLines[0].plus(fc.lines);
                scopeOptBranches[0] = scopeOptBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : mirCov.values()) {
            if (fc.scope == Scope.OPTIMIZER_O2) {
                scopeMirLines[0] = scopeMirLines[0].plus(fc.lines);
                scopeMirBranches[0] = scopeMirBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : frontSourceCov.values()) {
            if (fc.scope == Scope.FRONT_END) {
                scopeFrontLines[0] = scopeFrontLines[0].plus(fc.lines);
                scopeFrontBranches[0] = scopeFrontBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : stdlibCov.values()) {
            if (fc.scope == Scope.STDLIB) {
                scopeStdlibLines[0] = scopeStdlibLines[0].plus(fc.lines);
                scopeStdlibBranches[0] = scopeStdlibBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : compileCov.values()) {
            if (fc.scope == Scope.SHARED_RUNTIME) {
                sharedCompileLines[0] = sharedCompileLines[0].plus(fc.lines);
                sharedCompileBranches[0] = sharedCompileBranches[0].plus(fc.branches);
            }
        }

        for (FileCoverage fc : compileO0Cov.values()) {
            if (fc.scope == Scope.SHARED_RUNTIME) {
                sharedCompileO0Lines[0] = sharedCompileO0Lines[0].plus(fc.lines);
                sharedCompileO0Branches[0] = sharedCompileO0Branches[0].plus(fc.branches);
            }
        }

        // Combined shared runtime union + combined view for hotspot ranking
        Map<String, FileCoverage> sharedCombinedMap = new TreeMap<>();
        Set<String> allSharedNames = new LinkedHashSet<>();
        for (FileCoverage fc : interpCov.values()) {
            if (fc.scope == Scope.SHARED_RUNTIME) {
                allSharedNames.add(fc.qualifiedClass);
            }
        }
        for (FileCoverage fc : compileCov.values()) {
            if (fc.scope == Scope.SHARED_RUNTIME) {
                allSharedNames.add(fc.qualifiedClass);
            }
        }
        for (FileCoverage fc : compileO0Cov.values()) {
            if (fc.scope == Scope.SHARED_RUNTIME) {
                allSharedNames.add(fc.qualifiedClass);
            }
        }
        for (FileCoverage fc : mirCov.values()) {
            if (fc.scope == Scope.SHARED_RUNTIME) {
                allSharedNames.add(fc.qualifiedClass);
            }
        }
        for (String name : allSharedNames) {
            FileCoverage iFc = interpCov.get(name);
            FileCoverage cFc = compileCov.get(name);
            FileCoverage c0Fc = compileO0Cov.get(name);
            FileCoverage c2Fc = mirCov.get(name);
            FileCoverage eFc = allEnginesCov.get(name);
            FileCoverage ref =
                    cFc != null ? cFc : (c0Fc != null ? c0Fc : (c2Fc != null ? c2Fc : iFc));
            FileCoverage unionFc = combineShared(ref, iFc, cFc, c0Fc, c2Fc, eFc);
            sharedCombinedMap.put(name, unionFc);
            sharedUnionLines[0] = sharedUnionLines[0].plus(unionFc.lines);
            sharedUnionBranches[0] = sharedUnionBranches[0].plus(unionFc.branches);
        }

        // Collect canonical FileCoverage per class in its authoritative scope
        List<FileCoverage> canonicalClasses = view.canonicalClasses;
        for (FileCoverage fc : interpCov.values()) {
            if (fc.scope == Scope.INTERPRETER) {
                canonicalClasses.add(fc);
            }
        }
        for (FileCoverage fc : compilerSourceCov.values()) {
            if (fc.scope == Scope.COMPILER) {
                canonicalClasses.add(fc);
            }
        }
        for (FileCoverage fc : optSourceCov.values()) {
            if (fc.scope == Scope.OPTIMIZER) {
                canonicalClasses.add(fc);
            }
        }
        for (FileCoverage fc : mirCov.values()) {
            if (fc.scope == Scope.OPTIMIZER_O2) {
                canonicalClasses.add(fc);
            }
        }
        for (FileCoverage fc : frontSourceCov.values()) {
            if (fc.scope == Scope.FRONT_END) {
                canonicalClasses.add(fc);
            }
        }
        canonicalClasses.addAll(sharedCombinedMap.values());
        for (FileCoverage fc : stdlibCov.values()) {
            if (fc.scope == Scope.STDLIB) {
                canonicalClasses.add(fc);
            }
        }

        EnumMap<Scope, Counter> scopeLines = view.lines;
        EnumMap<Scope, Counter> scopeBranches = view.branches;
        scopeLines.put(Scope.INTERPRETER, scopeInterpLines[0]);
        scopeBranches.put(Scope.INTERPRETER, scopeInterpBranches[0]);
        scopeLines.put(Scope.COMPILER, scopeCompileLines[0]);
        scopeBranches.put(Scope.COMPILER, scopeCompileBranches[0]);
        scopeLines.put(Scope.OPTIMIZER, scopeOptLines[0]);
        scopeBranches.put(Scope.OPTIMIZER, scopeOptBranches[0]);
        scopeLines.put(Scope.OPTIMIZER_O2, scopeMirLines[0]);
        scopeBranches.put(Scope.OPTIMIZER_O2, scopeMirBranches[0]);
        scopeLines.put(Scope.FRONT_END, scopeFrontLines[0]);
        scopeBranches.put(Scope.FRONT_END, scopeFrontBranches[0]);
        scopeLines.put(Scope.SHARED_RUNTIME, sharedUnionLines[0]);
        scopeBranches.put(Scope.SHARED_RUNTIME, sharedUnionBranches[0]);
        scopeLines.put(Scope.STDLIB, scopeStdlibLines[0]);
        scopeBranches.put(Scope.STDLIB, scopeStdlibBranches[0]);
        view.sharedInterpLines = sharedInterpLines[0];
        view.sharedInterpBranches = sharedInterpBranches[0];
        view.sharedCompileLines = sharedCompileLines[0];
        view.sharedCompileBranches = sharedCompileBranches[0];
        view.sharedCompileO0Lines = sharedCompileO0Lines[0];
        view.sharedCompileO0Branches = sharedCompileO0Branches[0];
        return view;
    }

    /**
     * Appended to a coverage-gate failure so the agent fixing it knows about the {@code
     * batest-coverage} skill, which drafts {@code .batest.md} specs against hotspots and checks
     * each one with {@code -crib} probes in milliseconds instead of re-running JaCoCo.
     */
    static final String COVERAGE_SKILL_HINT =
            " (agents: use the /batest-coverage skill,"
                    + " .agents/skills/batest-coverage/SKILL.md, to write the missing .batest.md"
                    + " cases quickly with -crib coverage probes instead of re-running JaCoCo)";

    private static void checkThreshold(
            List<String> below, String scope, Counter counter, double minPct, String unit) {
        if (counter.total() > 0 && counter.pct() < minPct) {
            int needed = countNeeded(counter, minPct);
            below.add(
                    String.format(
                            Locale.ROOT,
                            "%s=%.1f%% (%d/%d, NEED +%d %s)",
                            scope,
                            counter.pct(),
                            counter.covered(),
                            counter.total(),
                            needed,
                            unit));
        }
    }

    /**
     * {@code base} with each of its {@code scope} classes that {@code engines} also reports
     * replaced by the union of both: the same classes, with every line either covers.
     */
    static Map<String, FileCoverage> withEngines(
            Map<String, FileCoverage> base, Map<String, FileCoverage> engines, Scope scope) {
        if (engines.isEmpty()) {
            return base;
        }
        Map<String, FileCoverage> result = new TreeMap<>(base);
        for (Map.Entry<String, FileCoverage> e : base.entrySet()) {
            FileCoverage extra = engines.get(e.getKey());
            if (e.getValue().scope == scope && extra != null) {
                result.put(e.getKey(), combine(scope, e.getValue(), e.getValue(), extra));
            }
        }
        return result;
    }

    private static Map<String, FileCoverage> combineCompiler(
            Map<String, FileCoverage> compileO0Cov,
            Map<String, FileCoverage> compileCov,
            Map<String, FileCoverage> mirCov) {
        Set<String> names = new LinkedHashSet<>();
        for (FileCoverage fc : compileO0Cov.values()) {
            if (fc.scope == Scope.COMPILER) {
                names.add(fc.qualifiedClass);
            }
        }
        for (FileCoverage fc : compileCov.values()) {
            if (fc.scope == Scope.COMPILER) {
                names.add(fc.qualifiedClass);
            }
        }
        for (FileCoverage fc : mirCov.values()) {
            if (fc.scope == Scope.COMPILER) {
                names.add(fc.qualifiedClass);
            }
        }
        Map<String, FileCoverage> combined = new TreeMap<>();
        for (String name : names) {
            FileCoverage c0 = compileO0Cov.get(name);
            FileCoverage c1 = compileCov.get(name);
            FileCoverage c2 = mirCov.get(name);
            int present = (c0 != null ? 1 : 0) + (c1 != null ? 1 : 0) + (c2 != null ? 1 : 0);
            FileCoverage ref = c0 != null ? c0 : (c1 != null ? c1 : c2);
            combined.put(name, present == 1 ? ref : combine(Scope.COMPILER, ref, c0, c1, c2));
        }
        return combined;
    }

    private static FileCoverage combineShared(FileCoverage ref, FileCoverage... modes) {
        return combine(Scope.SHARED_RUNTIME, ref, modes);
    }

    private static FileCoverage combine(Scope scope, FileCoverage ref, FileCoverage... modes) {
        FileCoverage union =
                new FileCoverage(ref.qualifiedClass, ref.packagePath, ref.sourceFile, scope);
        Set<Integer> lineNums = new LinkedHashSet<>();
        for (FileCoverage fc : modes) {
            if (fc != null) {
                lineNums.addAll(fc.lineMap.keySet());
            }
        }
        int lineMissed = 0;
        int lineCovered = 0;
        int branchMissed = 0;
        int branchCovered = 0;
        for (int nr : lineNums) {
            int mi = 0;
            boolean hasMi = false;
            int ci = 0;
            int totalInstr = 0;
            boolean coveredLine = false;
            int totalB = 0;
            int cb = 0;
            for (FileCoverage fc : modes) {
                LineInfo li = fc != null ? fc.lineMap.get(nr) : null;
                if (li != null) {
                    if (!hasMi) {
                        mi = li.mi();
                        hasMi = true;
                    }
                    ci = Math.max(ci, li.ci());
                    totalInstr = Math.max(totalInstr, li.mi() + li.ci());
                    coveredLine |= li.ci() > 0;
                    totalB = Math.max(totalB, li.mb() + li.cb());
                    cb = Math.max(cb, li.cb());
                }
            }
            if (totalInstr > 0) {
                if (coveredLine) {
                    lineCovered++;
                } else {
                    lineMissed++;
                }
            }
            int mb = Math.max(0, totalB - cb);
            branchCovered += cb;
            branchMissed += mb;
            union.lineMap.put(
                    nr,
                    new LineInfo(
                            nr, coveredLine ? 0 : mi, coveredLine ? Math.max(1, ci) : 0, mb, cb));
        }
        union.lines = new Counter(lineMissed, lineCovered);
        union.branches = new Counter(branchMissed, branchCovered);

        // Merge method coverage optimistically across all modes (including 100%-covered methods)
        Map<String, MethodCoverage> mergedMethods = new LinkedHashMap<>();
        for (FileCoverage fc : modes) {
            if (fc == null) {
                continue;
            }
            for (MethodCoverage m : fc.methods) {
                String k = m.name() + "@" + m.line() + "#" + m.desc();
                MethodCoverage prev = mergedMethods.get(k);
                if (prev == null) {
                    mergedMethods.put(k, m);
                } else {
                    int totL = Math.max(m.lines().total(), prev.lines().total());
                    int covL = Math.max(m.lines().covered(), prev.lines().covered());
                    int totB = Math.max(m.branches().total(), prev.branches().total());
                    int covB = Math.max(m.branches().covered(), prev.branches().covered());
                    mergedMethods.put(
                            k,
                            new MethodCoverage(
                                    m.name(),
                                    m.desc(),
                                    m.line(),
                                    new Counter(Math.max(0, totL - covL), covL),
                                    new Counter(Math.max(0, totB - covB), covB)));
                }
            }
        }
        union.methods.addAll(mergedMethods.values());
        return union;
    }

    /** The gate's scope of a class, as defined once in {@link CoverageScopes}. */
    static Scope scopeOf(String qualifiedClass) {
        return Scope.valueOf(CoverageScopes.scopeOf(qualifiedClass).name());
    }

    private static Map<String, FileCoverage> parseIfPresent(Path xmlPath) throws Exception {
        return xmlPath != null && Files.isRegularFile(xmlPath) ? parseJacocoXml(xmlPath) : Map.of();
    }

    static Map<String, FileCoverage> parseJacocoXml(Path xmlPath) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        dbf.setValidating(false);
        Document doc = dbf.newDocumentBuilder().parse(xmlPath.toFile());

        Map<String, FileCoverage> result = new TreeMap<>();
        NodeList packages = doc.getElementsByTagName("package");
        for (int p = 0; p < packages.getLength(); p++) {
            Element pkg = (Element) packages.item(p);
            String pkgInternal = pkg.getAttribute("name");
            String pkgDot = pkgInternal.isEmpty() ? "" : pkgInternal.replace('/', '.') + ".";

            Map<String, FileCoverage> bySource = new HashMap<>();

            // Read sourcefile elements for exact per-line mi/ci/mb/cb
            NodeList children = pkg.getChildNodes();
            boolean hasLegacyBaClass = false;
            if (pkgInternal.startsWith("babble/")) {
                for (int i = 0; i < children.getLength(); i++) {
                    if (children.item(i) instanceof Element cEl
                            && "class".equals(cEl.getTagName())
                            && cEl.getAttribute("name").contains("$ba")) {
                        hasLegacyBaClass = true;
                        break;
                    }
                }
            }
            for (int i = 0; i < children.getLength(); i++) {
                if (!(children.item(i) instanceof Element el)) {
                    continue;
                }
                if ("sourcefile".equals(el.getTagName())) {
                    String srcName = el.getAttribute("name");
                    String effPkgInternal = pkgInternal;
                    String effPkgDot = pkgDot;
                    if (!hasLegacyBaClass
                            && srcName.endsWith(".ba")
                            && pkgInternal.startsWith("babble/")) {
                        int parentSlash = pkgInternal.lastIndexOf('/');
                        if (parentSlash >= "babble".length()) {
                            effPkgInternal = pkgInternal.substring(0, parentSlash);
                            effPkgDot = effPkgInternal.replace('/', '.') + ".";
                        }
                    }
                    String baseName =
                            srcName.endsWith(".java")
                                    ? srcName.substring(0, srcName.length() - ".java".length())
                                    : srcName;
                    String qualified = effPkgDot + baseName;
                    Scope scope = scopeOf(qualified);
                    if (scope == Scope.EXCLUDED) {
                        continue;
                    }
                    String finalPkgInternal = effPkgInternal;
                    FileCoverage fc =
                            bySource.computeIfAbsent(
                                    srcName,
                                    s ->
                                            new FileCoverage(
                                                    qualified, finalPkgInternal, srcName, scope));
                    NodeList sfKids = el.getChildNodes();
                    for (int k = 0; k < sfKids.getLength(); k++) {
                        if (!(sfKids.item(k) instanceof Element child)) {
                            continue;
                        }
                        if ("line".equals(child.getTagName())) {
                            int nr = parseIntAttr(child, "nr");
                            int mi = parseIntAttr(child, "mi");
                            int ci = parseIntAttr(child, "ci");
                            int mb = parseIntAttr(child, "mb");
                            int cb = parseIntAttr(child, "cb");
                            fc.lineMap.put(nr, new LineInfo(nr, mi, ci, mb, cb));
                        } else if ("counter".equals(child.getTagName())) {
                            String type = child.getAttribute("type");
                            int missed = parseIntAttr(child, "missed");
                            int covered = parseIntAttr(child, "covered");
                            if ("LINE".equals(type)) {
                                fc.lines = new Counter(missed, covered);
                            } else if ("BRANCH".equals(type)) {
                                fc.branches = new Counter(missed, covered);
                            }
                        }
                    }
                    result.put(qualified, fc);
                }
            }

            // Read method-level counters inside <class>
            for (int i = 0; i < children.getLength(); i++) {
                if (!(children.item(i) instanceof Element el) || !"class".equals(el.getTagName())) {
                    continue;
                }
                String srcName = el.getAttribute("sourcefilename");
                FileCoverage fc = bySource.get(srcName);
                if (fc == null) {
                    continue;
                }
                String clsSimple = el.getAttribute("name");
                int slash = clsSimple.lastIndexOf('/');
                if (slash >= 0) {
                    clsSimple = clsSimple.substring(slash + 1);
                }
                NodeList clsKids = el.getChildNodes();
                for (int k = 0; k < clsKids.getLength(); k++) {
                    if (!(clsKids.item(k) instanceof Element mEl)
                            || !"method".equals(mEl.getTagName())) {
                        continue;
                    }
                    String mName = mEl.getAttribute("name");
                    String mDesc = mEl.getAttribute("desc");
                    int mLine = parseIntAttr(mEl, "line");
                    Counter mLines = new Counter(0, 0);
                    Counter mBranches = new Counter(0, 0);
                    NodeList mCounters = mEl.getChildNodes();
                    for (int c = 0; c < mCounters.getLength(); c++) {
                        if (mCounters.item(c) instanceof Element cEl
                                && "counter".equals(cEl.getTagName())) {
                            String type = cEl.getAttribute("type");
                            int missed = parseIntAttr(cEl, "missed");
                            int covered = parseIntAttr(cEl, "covered");
                            if ("LINE".equals(type)) {
                                mLines = new Counter(missed, covered);
                            } else if ("BRANCH".equals(type)) {
                                mBranches = new Counter(missed, covered);
                            }
                        }
                    }
                    if (mLines.total() > 0 || mBranches.total() > 0) {
                        String displayMethod =
                                clsSimple.contains("$") ? clsSimple + "." + mName : mName;
                        fc.methods.add(
                                new MethodCoverage(
                                        displayMethod,
                                        mDesc == null ? "" : mDesc,
                                        mLine,
                                        mLines,
                                        mBranches));
                    }
                }
            }
        }
        return result;
    }

    private static int parseIntAttr(Element el, String attr) {
        String v = el.getAttribute(attr);
        return v == null || v.isEmpty() ? 0 : Integer.parseInt(v);
    }

    private static void printConsoleSummary(
            PrintStream out,
            String filter,
            int fileCount,
            int caseCount,
            boolean hasCompileO0Outcomes,
            boolean hasCompileO2Outcomes,
            int interpPassed,
            int compilePassed,
            int compileO0Passed,
            int compileO2Passed,
            int parityMatched,
            List<FailureEntry> failures,
            EnumMap<Scope, Counter> scopeLines,
            EnumMap<Scope, Counter> scopeBranches,
            boolean hasMirCov,
            boolean hasStdlibCov,
            Counter shInterpL,
            Counter shInterpB,
            boolean hasCompileO0Cov,
            Counter shCompO0L,
            Counter shCompO0B,
            Counter shCompL,
            Counter shCompB,
            EnumMap<Scope, Integer> scopeClassCounts,
            EnumMap<Scope, List<FileCoverage>> hotspotsByScope,
            List<FileTiming> slowestFiles,
            int topPerScope,
            SortMode sortMode,
            boolean enforceGate,
            double minLinePct,
            double minBranchPct,
            Path reportDir,
            String inspect,
            List<FileCoverage> canonicalClasses,
            Path sourceRoot,
            Path stdlibSourceRoot,
            UnitCoverageInputs unitInputs,
            CoverageGateConfig gate,
            CoverageView unitView,
            CoverageView combinedView,
            boolean enforceCombined)
            throws IOException {
        if (!filter.isEmpty()) {
            out.println("[FILTERED: " + filter + "]");
        }
        out.println(
                "=== BATEST RESULTS =============================================================");
        out.printf(Locale.ROOT, "Files: %-5d Cases: %d%n", fileCount, caseCount);
        out.printf(
                Locale.ROOT,
                "Interpret: %d / %d passed (%5.1f%%)%n",
                interpPassed,
                caseCount,
                pct(interpPassed, caseCount));
        out.printf(
                Locale.ROOT,
                "Compile:   %d / %d passed (%5.1f%%)%n",
                compilePassed,
                caseCount,
                pct(compilePassed, caseCount));
        if (hasCompileO0Outcomes) {
            out.printf(
                    Locale.ROOT,
                    "Compile -O0: %d / %d passed (%5.1f%%)%n",
                    compileO0Passed,
                    caseCount,
                    pct(compileO0Passed, caseCount));
        }
        if (hasCompileO2Outcomes) {
            out.printf(
                    Locale.ROOT,
                    "Compile -O2: %d / %d passed (%5.1f%%)%n",
                    compileO2Passed,
                    caseCount,
                    pct(compileO2Passed, caseCount));
        }
        int divergences = caseCount - parityMatched;
        out.printf(
                Locale.ROOT,
                "Parity:    %d / %d matched (%d %s)%n",
                parityMatched,
                caseCount,
                divergences,
                divergences == 1 ? "divergence" : "divergences");

        if (!failures.isEmpty()) {
            out.println();
            out.println("FAILURES (" + failures.size() + "):");
            int shown = 0;
            for (FailureEntry f : failures) {
                if (shown >= 15) {
                    out.println("  ... and " + (failures.size() - shown) + " more failures");
                    break;
                }
                shown++;
                String caseName =
                        f.interpret() != null && !f.interpret().name().isEmpty()
                                ? f.interpret().name()
                                : (f.compile() != null && !f.compile().name().isEmpty()
                                        ? f.compile().name()
                                        : (f.compileO0() != null && !f.compileO0().name().isEmpty()
                                                ? f.compileO0().name()
                                                : (f.compileO2() != null
                                                        ? f.compileO2().name()
                                                        : "")));
                String caseLabel = caseName.isEmpty() ? "case #" + f.key().index() : caseName;
                out.printf(
                        java.util.Locale.ROOT,
                        "  [%s] %s:%d (%s)%n",
                        f.label(),
                        f.key().file(),
                        f.key().line(),
                        caseLabel);
                out.println("    expected:  " + singleLine(f.expected()));
                if (f.interpret() != null) {
                    out.println(
                            "    interpret: "
                                    + singleLine(f.interpret().text())
                                    + " ["
                                    + f.interpret().kind()
                                    + "]");
                }
                if (f.compile() != null) {
                    out.println(
                            "    compile:   "
                                    + singleLine(f.compile().text())
                                    + " ["
                                    + f.compile().kind()
                                    + "]");
                    if (f.compile().irError() != null && !f.compile().irError().isEmpty()) {
                        out.println("    compile-ir: " + singleLine(f.compile().irError()));
                    }
                }
                if (f.compileO0() != null) {
                    out.println(
                            "    compile-O0: "
                                    + singleLine(f.compileO0().text())
                                    + " ["
                                    + f.compileO0().kind()
                                    + "]");
                    if (f.compileO0().irError() != null && !f.compileO0().irError().isEmpty()) {
                        out.println("    compile-O0-ir: " + singleLine(f.compileO0().irError()));
                    }
                }
                if (f.compileO2() != null) {
                    out.println(
                            "    compile-O2: "
                                    + singleLine(f.compileO2().text())
                                    + " ["
                                    + f.compileO2().kind()
                                    + "]");
                    if (f.compileO2().irError() != null && !f.compileO2().irError().isEmpty()) {
                        out.println("    compile-O2-ir: " + singleLine(f.compileO2().irError()));
                    }
                }
            }
        }

        out.println();
        out.println(
                "=== COVERAGE SUMMARY (.batest suite) ===========================================");
        if (enforceGate) {
            String gateCol = formatGateHeader(minLinePct, minBranchPct);
            out.printf(
                    Locale.ROOT,
                    "Scope                        Lines                 Branches              %s%n",
                    gateCol);
            out.println(
                    "---------------------------  --------------------  --------------------  "
                            + "-".repeat(Math.max(24, gateCol.length())));
        } else {
            out.println("Scope                        Lines                 Branches");
            out.println("---------------------------  --------------------  --------------------");
        }
        printScopeRow(
                out,
                Scope.INTERPRETER.label,
                scopeLines.get(Scope.INTERPRETER),
                scopeBranches.get(Scope.INTERPRETER),
                enforceGate,
                minLinePct,
                minBranchPct);
        printScopeRow(
                out,
                Scope.COMPILER.label,
                scopeLines.get(Scope.COMPILER),
                scopeBranches.get(Scope.COMPILER),
                enforceGate,
                minLinePct,
                minBranchPct);
        printScopeRow(
                out,
                Scope.OPTIMIZER.label,
                scopeLines.get(Scope.OPTIMIZER),
                scopeBranches.get(Scope.OPTIMIZER),
                enforceGate,
                minLinePct,
                minBranchPct);
        if (hasMirCov) {
            printScopeRow(
                    out,
                    Scope.OPTIMIZER_O2.label,
                    scopeLines.get(Scope.OPTIMIZER_O2),
                    scopeBranches.get(Scope.OPTIMIZER_O2),
                    enforceGate,
                    minLinePct,
                    minBranchPct);
        }
        printScopeRow(
                out,
                Scope.FRONT_END.label,
                scopeLines.get(Scope.FRONT_END),
                scopeBranches.get(Scope.FRONT_END),
                enforceGate,
                minLinePct,
                minBranchPct);
        printScopeRow(out, "Shared Runtime (interpret)", shInterpL, shInterpB, false, 0.0, 0.0);
        if (hasCompileO0Cov) {
            printScopeRow(
                    out, "Shared Runtime (compile-O0)", shCompO0L, shCompO0B, false, 0.0, 0.0);
        }
        printScopeRow(out, "Shared Runtime (compile-O1)", shCompL, shCompB, false, 0.0, 0.0);
        printScopeRow(
                out,
                Scope.SHARED_RUNTIME.label,
                scopeLines.get(Scope.SHARED_RUNTIME),
                scopeBranches.get(Scope.SHARED_RUNTIME),
                enforceGate,
                minLinePct,
                minBranchPct);
        if (hasStdlibCov) {
            if (enforceGate && !Scope.STDLIB.gated) {
                out.printf(
                        Locale.ROOT,
                        "%-27s  %s  %s  (not gated)%n",
                        Scope.STDLIB.label,
                        formatCounter(scopeLines.get(Scope.STDLIB)),
                        formatCounter(scopeBranches.get(Scope.STDLIB)));
            } else {
                printScopeRow(
                        out,
                        Scope.STDLIB.label,
                        scopeLines.get(Scope.STDLIB),
                        scopeBranches.get(Scope.STDLIB),
                        enforceGate,
                        minLinePct,
                        minBranchPct);
            }
        }

        if (unitInputs != null) {
            printCoverageBySource(
                    out,
                    scopeLines,
                    scopeBranches,
                    unitInputs,
                    gate,
                    unitView,
                    combinedView,
                    enforceCombined);
        }

        out.println();
        String topLabel = topPerScope > 0 ? "top " + topPerScope + "/scope" : "all/scope";
        out.printf(
                Locale.ROOT,
                "=== TOP UNCOVERED BY .batest, BY SCOPE (%s, ranked by %s) ===%n",
                topLabel,
                sortMode.description);

        for (Scope scope : REPORT_SCOPES) {
            int totalClasses = scopeClassCounts.getOrDefault(scope, 0);
            List<FileCoverage> list = hotspotsByScope.get(scope);
            if (totalClasses == 0 && list.isEmpty()) {
                continue;
            }
            Counter scL = scopeLines.get(scope);
            Counter scB = scopeBranches.get(scope);
            boolean gateScope = enforceGate && scope.gated;
            int neededBr = gateScope ? branchesNeeded(scB, minBranchPct) : 0;
            int neededLn = gateScope ? linesNeeded(scL, minLinePct) : 0;
            String brNeedTag =
                    neededBr > 0 ? String.format(Locale.ROOT, " [NEED +%d br]", neededBr) : "";
            String lnNeedTag =
                    neededLn > 0 ? String.format(Locale.ROOT, " [NEED +%d ln]", neededLn) : "";
            out.println();
            out.printf(
                    Locale.ROOT,
                    "-- %s: %d missed br%s, %d missed ln%s (%d uncovered %s) --%n",
                    scope.label,
                    scB.missed(),
                    brNeedTag,
                    scL.missed(),
                    lnNeedTag,
                    list.size(),
                    list.size() == 1 ? "file" : "files");
            if (list.isEmpty()) {
                out.println("  (100% covered - no missed lines or branches)");
                continue;
            }
            int limit = topPerScope > 0 ? Math.min(topPerScope, list.size()) : list.size();
            int nameWidth = 28;
            for (int i = 0; i < limit; i++) {
                nameWidth = Math.max(nameWidth, list.get(i).shortName().length());
            }
            nameWidth = Math.min(nameWidth, 42);
            String rowFmt = "  %2d. %-" + nameWidth + "s %4d br (%s) | %4d ln (%s) -> %s%n";
            for (int i = 0; i < limit; i++) {
                FileCoverage fc = list.get(i);
                String targets = formatTopTargets(fc, sortMode, 3);
                out.printf(
                        Locale.ROOT,
                        rowFmt,
                        i + 1,
                        fc.shortName(),
                        fc.branches.missed(),
                        formatPct(fc.branches),
                        fc.lines.missed(),
                        formatPct(fc.lines),
                        targets);
            }
            if (list.size() > limit) {
                int remBr = 0;
                int remLn = 0;
                for (int i = limit; i < list.size(); i++) {
                    remBr += list.get(i).branches.missed();
                    remLn += list.get(i).lines.missed();
                }
                int remFiles = list.size() - limit;
                out.printf(
                        Locale.ROOT,
                        "  ... and %d more uncovered %s (%d missed br, %d missed ln)%n",
                        remFiles,
                        remFiles == 1 ? "file" : "files",
                        remBr,
                        remLn);
            }
        }

        printSlowestFiles(out, slowestFiles, hasCompileO0Outcomes, hasCompileO2Outcomes);

        out.println();
        out.println("Full uncovered line/branch map: " + reportDir.resolve("uncovered.txt"));
        out.println(
                "Inspect class(es) (no re-run):  mvn -q exec:java@batest-report -Pbatest -Dbatest.inspect=<Class[,Class2]> -Dbatest.minLinePct=0 -Dbatest.minBranchPct=0 -Dbatest.minCombinedLinePct=0 -Dbatest.minCombinedBranchPct=0");

        if (!inspect.isEmpty()) {
            printInspect(out, inspect, canonicalClasses, sortMode, sourceRoot, stdlibSourceRoot);
        }
    }

    static List<FileTiming> computeFileTimings(
            List<CaseKey> sortedKeys,
            Map<CaseKey, RecordedOutcome> interpretOutcomes,
            Map<CaseKey, RecordedOutcome> compileO0Outcomes,
            Map<CaseKey, RecordedOutcome> compileO1Outcomes,
            Map<CaseKey, RecordedOutcome> compileO2Outcomes) {
        Map<String, double[]> sums = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CaseKey key : sortedKeys) {
            String file = key.file();
            counts.merge(file, 1, Integer::sum);
            double[] arr = sums.computeIfAbsent(file, k -> new double[4]);
            RecordedOutcome interp = interpretOutcomes.get(key);
            RecordedOutcome compO0 = compileO0Outcomes.get(key);
            RecordedOutcome compO1 = compileO1Outcomes.get(key);
            RecordedOutcome compO2 = compileO2Outcomes.get(key);
            if (interp != null) {
                arr[0] += interp.durationMs();
            }
            if (compO0 != null) {
                arr[1] += compO0.durationMs();
            }
            if (compO1 != null) {
                arr[2] += compO1.durationMs();
            }
            if (compO2 != null) {
                arr[3] += compO2.durationMs();
            }
        }
        List<FileTiming> list = new ArrayList<>(sums.size());
        for (Map.Entry<String, double[]> e : sums.entrySet()) {
            double[] arr = e.getValue();
            double total = arr[0] + arr[1] + arr[2] + arr[3];
            list.add(
                    new FileTiming(
                            e.getKey(),
                            counts.getOrDefault(e.getKey(), 0),
                            total,
                            arr[0],
                            arr[1],
                            arr[2],
                            arr[3]));
        }
        list.sort(
                Comparator.comparingDouble(FileTiming::totalMs)
                        .reversed()
                        .thenComparing(FileTiming::file));
        return list;
    }

    private static void printSlowestFiles(
            PrintStream out,
            List<FileTiming> slowestFiles,
            boolean hasCompileO0,
            boolean hasCompileO2) {
        if (slowestFiles.isEmpty() || slowestFiles.get(0).totalMs() <= 0.0) {
            return;
        }
        int limit = Math.min(DEFAULT_TOP_PER_SCOPE, slowestFiles.size());
        int nameWidth = 30;
        for (int i = 0; i < limit; i++) {
            nameWidth = Math.max(nameWidth, slowestFiles.get(i).file().length());
        }
        nameWidth = Math.min(nameWidth, 56);
        out.println();
        out.printf(
                Locale.ROOT,
                "=== SLOWEST .batest.md FILES (top %d by wall-clock time) ========================%n",
                limit);
        for (int i = 0; i < limit; i++) {
            FileTiming ft = slowestFiles.get(i);
            StringBuilder breakdown = new StringBuilder();
            breakdown.append(
                    String.format(Locale.ROOT, "interp %s", formatSeconds(ft.interpretMs())));
            if (hasCompileO0) {
                breakdown.append(
                        String.format(Locale.ROOT, " | -O0 %s", formatSeconds(ft.compileO0Ms())));
            }
            breakdown.append(
                    String.format(Locale.ROOT, " | -O1 %s", formatSeconds(ft.compileO1Ms())));
            if (hasCompileO2) {
                breakdown.append(
                        String.format(Locale.ROOT, " | -O2 %s", formatSeconds(ft.compileO2Ms())));
            }
            breakdown.append(String.format(Locale.ROOT, " | %d cases", ft.cases()));
            out.printf(
                    Locale.ROOT,
                    "  %2d. %-" + nameWidth + "s %7s  (%s)%n",
                    i + 1,
                    ft.file(),
                    formatSeconds(ft.totalMs()),
                    breakdown);
        }
    }

    private static String formatSeconds(double ms) {
        return String.format(Locale.ROOT, "%.2fs", ms / 1000.0);
    }

    /**
     * Prints each scope's coverage from the {@code .batest.md} runs, from the unit-test shard, and
     * from both combined, with the combined gate.
     */
    private static void printCoverageBySource(
            PrintStream out,
            EnumMap<Scope, Counter> batestLines,
            EnumMap<Scope, Counter> batestBranches,
            UnitCoverageInputs unitInputs,
            CoverageGateConfig gate,
            CoverageView unitView,
            CoverageView combinedView,
            boolean enforceCombined) {
        out.println();
        out.println(
                "=== COVERAGE BY SOURCE (.batest, unit tests, combined) =========================");
        if (unitView == null) {
            out.println("Unit-test coverage not measured: " + unitInputs.unitXml() + " is missing");
            return;
        }
        String gateCol =
                enforceCombined
                        ? "Combined "
                                + formatGateHeader(
                                        unitInputs.minLinePct(), unitInputs.minBranchPct())
                                + (gate.isEmpty() ? "" : " or the scope's own target or br floor")
                        : "";
        out.printf(
                Locale.ROOT,
                "%-27s  %-16s  %-16s  %-16s  %s%n",
                "Scope",
                ".batest ln / br",
                "unit ln / br",
                "combined ln / br",
                gateCol);
        out.println(
                "---------------------------  ----------------  ----------------  ----------------"
                        + (enforceCombined
                                ? "  " + "-".repeat(Math.max(24, gateCol.length()))
                                : ""));
        for (Scope scope : combinedView.scopes()) {
            String gateCell;
            if (!enforceCombined) {
                gateCell = "";
            } else if (!scope.gated) {
                gateCell = "  (not gated)";
            } else {
                gateCell =
                        "  "
                                + formatGateStatus(
                                        combinedView.lines.get(scope),
                                        combinedView.branches.get(scope),
                                        gate.lineThreshold(unitInputs, scope),
                                        gate.branchThreshold(unitInputs, scope))
                                + gateNote(
                                        gate.targets().get(scope),
                                        gate.branchFloors().get(scope),
                                        combinedView.branches.get(scope),
                                        gate.branchTarget(unitInputs, scope));
            }
            out.printf(
                    Locale.ROOT,
                    "%-27s  %-16s  %-16s  %-16s%s%n",
                    scope.label,
                    formatLnBr(batestLines.get(scope), batestBranches.get(scope)),
                    formatLnBr(unitView.lines.get(scope), unitView.branches.get(scope)),
                    formatLnBr(combinedView.lines.get(scope), combinedView.branches.get(scope)),
                    gateCell);
        }
    }

    /**
     * The scope's own target, or the floor its branch gate uses and whether its coverage can raise
     * it.
     */
    static String gateNote(Double ownTarget, Double floor, Counter branches, double target) {
        if (floor == null || floor >= target) {
            return ownTarget == null
                    ? ""
                    : String.format(Locale.ROOT, " (target %.1f%%)", ownTarget);
        }
        double next = Math.min(target, ratchetFloor(branches.pct()));
        return next > floor
                ? String.format(Locale.ROOT, " (br floor %.1f%%, can rise to %.1f%%)", floor, next)
                : String.format(Locale.ROOT, " (br floor %.1f%%)", floor);
    }

    private static String formatLnBr(Counter lines, Counter branches) {
        return String.format(Locale.ROOT, "%5.1f%% / %5.1f%%", lines.pct(), branches.pct());
    }

    private static String formatGateHeader(double minLinePct, double minBranchPct) {
        if (minLinePct > 0.0 && minBranchPct > 0.0) {
            if (Double.compare(minLinePct, minBranchPct) == 0) {
                return String.format(Locale.ROOT, "Gate (%.1f%% ln/br)", minLinePct);
            }
            return String.format(
                    Locale.ROOT, "Gate (%.1f%% ln, %.1f%% br)", minLinePct, minBranchPct);
        }
        if (minLinePct > 0.0) {
            return String.format(Locale.ROOT, "Gate (%.1f%% ln)", minLinePct);
        }
        return String.format(Locale.ROOT, "Gate (%.1f%% br)", minBranchPct);
    }

    static String formatGateStatus(
            Counter lines, Counter branches, double minLinePct, double minBranchPct) {
        int lnNeed = linesNeeded(lines, minLinePct);
        int brNeed = branchesNeeded(branches, minBranchPct);
        if (lnNeed > 0 && brNeed > 0) {
            return String.format(Locale.ROOT, "NEED +%d ln, +%d br", lnNeed, brNeed);
        }
        if (lnNeed > 0) {
            return String.format(Locale.ROOT, "NEED +%d ln", lnNeed);
        }
        if (brNeed > 0) {
            return String.format(Locale.ROOT, "NEED +%d br", brNeed);
        }
        return "PASS";
    }

    private static void printScopeRow(
            PrintStream out,
            String name,
            Counter lines,
            Counter branches,
            boolean showGate,
            double minLinePct,
            double minBranchPct) {
        if (showGate) {
            String gate = formatGateStatus(lines, branches, minLinePct, minBranchPct);
            out.printf(
                    Locale.ROOT,
                    "%-27s  %s  %s  %s%n",
                    name,
                    formatCounter(lines),
                    formatCounter(branches),
                    gate);
        } else {
            out.printf(
                    Locale.ROOT,
                    "%-27s  %s  %s%n",
                    name,
                    formatCounter(lines),
                    formatCounter(branches));
        }
    }

    private static String formatCounter(Counter c) {
        return String.format(Locale.ROOT, "%5.1f%% (%5d/%-5d)", c.pct(), c.covered(), c.total());
    }

    private static String formatPct(Counter c) {
        return c.total() == 0 ? "   n/a" : String.format(Locale.ROOT, "%5.1f%%", c.pct());
    }

    private static String formatTopTargets(FileCoverage fc, SortMode sortMode, int limit) {
        List<MethodCoverage> uncovered = fc.uncoveredMethods(sortMode);
        if (uncovered.isEmpty()) {
            return formatLineRanges(fc, limit);
        }
        int shown = Math.min(limit, uncovered.size());
        List<String> parts = new ArrayList<>(shown);
        for (int i = 0; i < shown; i++) {
            MethodCoverage m = uncovered.get(i);
            int mb = m.branches().missed();
            int ml = m.lines().missed();
            String spec;
            if (mb > 0 && ml > 0) {
                spec = mb + "br/" + ml + "ln";
            } else if (mb > 0) {
                spec = mb + "br";
            } else {
                spec = ml + "ln";
            }
            parts.add(m.name() + ":L" + m.line() + "(" + spec + ")");
        }
        String joined = String.join(", ", parts);
        if (uncovered.size() > shown) {
            return joined + ", ... (+" + (uncovered.size() - shown) + ")";
        }
        return joined;
    }

    private static String formatLineRanges(FileCoverage fc, int limit) {
        List<Integer> lines = new ArrayList<>();
        for (LineInfo li : fc.lineMap.values()) {
            if (li.isMissedLine() || li.isPartialBranch()) {
                lines.add(li.line());
            }
        }
        if (lines.isEmpty()) {
            return "(none)";
        }
        List<String> ranges = collapseRanges(lines);
        if (ranges.size() > limit) {
            return String.join(", ", ranges.subList(0, limit)) + ", ...";
        }
        return String.join(", ", ranges);
    }

    private static List<String> collapseRanges(List<Integer> sortedLines) {
        List<String> out = new ArrayList<>();
        int start = sortedLines.get(0);
        int prev = start;
        for (int i = 1; i < sortedLines.size(); i++) {
            int cur = sortedLines.get(i);
            if (cur == prev + 1) {
                prev = cur;
            } else {
                out.add(start == prev ? "L" + start : "L" + start + "-" + prev);
                start = cur;
                prev = cur;
            }
        }
        out.add(start == prev ? "L" + start : "L" + start + "-" + prev);
        return out;
    }

    private static void writeUncoveredTxt(
            Path outPath,
            EnumMap<Scope, Counter> scopeLines,
            EnumMap<Scope, Counter> scopeBranches,
            EnumMap<Scope, List<FileCoverage>> hotspotsByScope,
            SortMode sortMode,
            boolean enforceGate,
            double minLinePct,
            double minBranchPct,
            Path sourceRoot,
            Path stdlibSourceRoot)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("# Lines and branches uncovered by .batest.md, grouped by scope, ranked by ")
                .append(sortMode.description)
                .append("\n\n");
        for (Scope scope : REPORT_SCOPES) {
            List<FileCoverage> list = hotspotsByScope.get(scope);
            if (list.isEmpty()) {
                continue;
            }
            Counter scL = scopeLines.get(scope);
            Counter scB = scopeBranches.get(scope);
            boolean gateScope = enforceGate && scope.gated;
            int neededBr = gateScope ? branchesNeeded(scB, minBranchPct) : 0;
            int neededLn = gateScope ? linesNeeded(scL, minLinePct) : 0;
            String brNeedTag =
                    neededBr > 0
                            ? String.format(
                                    Locale.ROOT, ", NEED +%d br for %.1f%%", neededBr, minBranchPct)
                            : "";
            String lnNeedTag =
                    neededLn > 0
                            ? String.format(
                                    Locale.ROOT, ", NEED +%d ln for %.1f%%", neededLn, minLinePct)
                            : "";
            sb.append(
                    "################################################################################\n");
            sb.append(
                    String.format(
                            Locale.ROOT,
                            "# SCOPE: %s — branches %.1f%% (%d/%d, %d missed%s), lines %.1f%% (%d/%d, %d missed%s)%n",
                            scope.label,
                            scB.pct(),
                            scB.covered(),
                            scB.total(),
                            scB.missed(),
                            brNeedTag,
                            scL.pct(),
                            scL.covered(),
                            scL.total(),
                            scL.missed(),
                            lnNeedTag));
            sb.append(
                    "################################################################################\n\n");

            int rank = 0;
            for (FileCoverage fc : list) {
                rank++;
                long score = impactScore(fc.branches, fc.lines);
                sb.append("=== #")
                        .append(rank)
                        .append(' ')
                        .append(fc.qualifiedClass)
                        .append(" [")
                        .append(fc.scope.name())
                        .append("] ")
                        .append("missedBr=")
                        .append(fc.branches.missed())
                        .append(
                                String.format(
                                        Locale.ROOT,
                                        " (%s, %d/%d)",
                                        formatPct(fc.branches).trim(),
                                        fc.branches.covered(),
                                        fc.branches.total()))
                        .append(", missedLn=")
                        .append(fc.lines.missed())
                        .append(
                                String.format(
                                        Locale.ROOT,
                                        " (%s, %d/%d)",
                                        formatPct(fc.lines).trim(),
                                        fc.lines.covered(),
                                        fc.lines.total()))
                        .append(", score=")
                        .append(score)
                        .append(" ===\n");
                List<MethodCoverage> uncoveredMethods = fc.uncoveredMethods(sortMode);
                if (!uncoveredMethods.isEmpty()) {
                    sb.append("  Uncovered methods (ranked):\n");
                    for (MethodCoverage m : uncoveredMethods) {
                        sb.append(
                                String.format(
                                        Locale.ROOT,
                                        "    %-35s L%-5d missedBranches=%-3d missedLines=%-3d score=%d%n",
                                        m.name(),
                                        m.line(),
                                        m.branches().missed(),
                                        m.lines().missed(),
                                        impactScore(m.branches(), m.lines())));
                    }
                }
                List<String> srcLines = loadSourceLines(sourceRoot, stdlibSourceRoot, fc);
                sb.append("  Missed/partial lines:\n");
                int width = probeWidth(fc);
                for (LineInfo li : fc.lineMap.values()) {
                    if (li.isMissedLine() || li.isPartialBranch()) {
                        String tag =
                                li.isMissedLine()
                                        ? "MISS  "
                                        : String.format(
                                                java.util.Locale.ROOT,
                                                "BR %d/%d",
                                                li.cb(),
                                                li.cb() + li.mb());
                        String text =
                                (srcLines != null && li.line() >= 1 && li.line() <= srcLines.size())
                                        ? srcLines.get(li.line() - 1)
                                        : "";
                        sb.append(
                                String.format(
                                        "    %-" + width + "s [%s] %s%n",
                                        probeLocation(fc, li),
                                        tag,
                                        text));
                    }
                }
                sb.append('\n');
            }
        }
        Files.writeString(outPath, sb.toString(), StandardCharsets.UTF_8);
    }

    private static void printInspect(
            PrintStream out,
            String rawQuery,
            List<FileCoverage> classes,
            SortMode sortMode,
            Path sourceRoot,
            Path stdlibSourceRoot)
            throws IOException {
        for (String token : rawQuery.split(",")) {
            String query = token.trim();
            if (query.isEmpty()) {
                continue;
            }
            out.println();
            out.println(
                    "=== INSPECT: " + query + " ================================================");
            List<FileCoverage> matches =
                    classes.stream()
                            .filter(fc ->
                                    fc.qualifiedClass.equals(query)
                                            || fc.shortName().equals(query)
                                            || fc.qualifiedClass.endsWith("." + query))
                            .toList();
            if (matches.isEmpty()) {
                out.println("No tracked class matched '" + query + "'.");
                continue;
            }
            for (FileCoverage fc : matches) {
                out.printf(
                        Locale.ROOT,
                        "%s (%s): branches %s (%d/%d, %d missed), lines %s (%d/%d, %d missed)%n",
                        fc.qualifiedClass,
                        fc.scope.name(),
                        formatPct(fc.branches).trim(),
                        fc.branches.covered(),
                        fc.branches.total(),
                        fc.branches.missed(),
                        formatPct(fc.lines).trim(),
                        fc.lines.covered(),
                        fc.lines.total(),
                        fc.lines.missed());
                List<MethodCoverage> uncoveredMethods = fc.uncoveredMethods(sortMode);
                if (!uncoveredMethods.isEmpty()) {
                    out.println("  Uncovered methods (ranked):");
                    for (MethodCoverage m : uncoveredMethods) {
                        out.printf(
                                Locale.ROOT,
                                "    %-35s L%-5d missedBranches=%-3d missedLines=%d%n",
                                m.name(),
                                m.line(),
                                m.branches().missed(),
                                m.lines().missed());
                    }
                }
                List<String> srcLines = loadSourceLines(sourceRoot, stdlibSourceRoot, fc);
                int printed = 0;
                int width = probeWidth(fc);
                for (LineInfo li : fc.lineMap.values()) {
                    if (li.isMissedLine() || li.isPartialBranch()) {
                        String tag =
                                li.isMissedLine()
                                        ? "MISS  "
                                        : String.format(
                                                java.util.Locale.ROOT,
                                                "BR %d/%d",
                                                li.cb(),
                                                li.cb() + li.mb());
                        String text =
                                (srcLines != null && li.line() >= 1 && li.line() <= srcLines.size())
                                        ? srcLines.get(li.line() - 1)
                                        : "";
                        out.printf(
                                "  %-" + width + "s [%s] %s%n", probeLocation(fc, li), tag, text);
                        printed++;
                    }
                }
                if (printed == 0) {
                    out.println("  100% covered (no missed lines or branches).");
                }
            }
        }
    }

    private static List<String> loadSourceLines(
            Path sourceRoot, Path stdlibSourceRoot, FileCoverage fc) throws IOException {
        Path root = sourceRoot;
        String pkg = fc.packagePath;
        if (fc.scope == Scope.STDLIB && stdlibSourceRoot != null) {
            root = stdlibSourceRoot;
            if (pkg.startsWith("babble/")) {
                pkg = pkg.substring("babble/".length());
            } else if ("babble".equals(pkg)) {
                pkg = "";
            }
        }
        if (root == null) {
            return null;
        }
        Path path =
                pkg.isEmpty()
                        ? root.resolve(fc.sourceFile)
                        : root.resolve(pkg).resolve(fc.sourceFile);
        if (Files.isRegularFile(path)) {
            return Files.readAllLines(path, StandardCharsets.UTF_8);
        }
        if (fc.scope != Scope.STDLIB) {
            for (Path modDir : org.babblelang.tests.RepoPaths.existingModuleDirs()) {
                Path modSrc = modDir.resolve("src/main/java");
                Path candidate =
                        pkg.isEmpty()
                                ? modSrc.resolve(fc.sourceFile)
                                : modSrc.resolve(pkg).resolve(fc.sourceFile);
                if (Files.isRegularFile(candidate)) {
                    return Files.readAllLines(candidate, StandardCharsets.UTF_8);
                }
            }
        }
        return null;
    }

    private static void writeSummaryJson(
            Path outPath,
            String filter,
            int files,
            int cases,
            boolean hasCompileO0Outcomes,
            boolean hasCompileO2Outcomes,
            int interpPassed,
            int compilePassed,
            int compileO0Passed,
            int compileO2Passed,
            int parityMatched,
            List<FailureEntry> failures,
            Counter interpL,
            Counter interpB,
            Counter compL,
            Counter compB,
            Counter optL,
            Counter optB,
            boolean hasMirCov,
            Counter mirL,
            Counter mirB,
            Counter frontL,
            Counter frontB,
            Counter shInterpL,
            Counter shInterpB,
            boolean hasCompileO0Cov,
            Counter shCompO0L,
            Counter shCompO0B,
            Counter shCompL,
            Counter shCompB,
            Counter shUnionL,
            Counter shUnionB,
            boolean hasStdlibCov,
            Counter stdlibL,
            Counter stdlibB,
            List<FileCoverage> canonicalClasses,
            EnumMap<Scope, List<FileCoverage>> hotspotsByScope,
            SortMode sortMode,
            CoverageView unitView,
            CoverageView combinedView)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"filter\": ").append(jsonString(filter)).append(",\n");
        sb.append("  \"sort\": ")
                .append(jsonString(sortMode.name().toLowerCase(Locale.ROOT)))
                .append(",\n");
        sb.append("  \"files\": ").append(files).append(",\n");
        sb.append("  \"cases\": ").append(cases).append(",\n");
        sb.append("  \"interpretPassed\": ").append(interpPassed).append(",\n");
        sb.append("  \"compilePassed\": ").append(compilePassed).append(",\n");
        if (hasCompileO0Outcomes) {
            sb.append("  \"compileO0Passed\": ").append(compileO0Passed).append(",\n");
        }
        if (hasCompileO2Outcomes) {
            sb.append("  \"compileO2Passed\": ").append(compileO2Passed).append(",\n");
        }
        sb.append("  \"parityMatched\": ").append(parityMatched).append(",\n");
        sb.append("  \"scopes\": {\n");
        sb.append("    \"interpreter\": ").append(scopeJson(interpL, interpB)).append(",\n");
        sb.append("    \"compiler\": ").append(scopeJson(compL, compB)).append(",\n");
        sb.append("    \"optimizer\": ").append(scopeJson(optL, optB)).append(",\n");
        if (hasMirCov) {
            sb.append("    \"optimizerO2\": ").append(scopeJson(mirL, mirB)).append(",\n");
        }
        sb.append("    \"frontEnd\": ").append(scopeJson(frontL, frontB)).append(",\n");
        sb.append("    \"sharedRuntimeInterpret\": ")
                .append(scopeJson(shInterpL, shInterpB))
                .append(",\n");
        if (hasCompileO0Cov) {
            sb.append("    \"sharedRuntimeCompileO0\": ")
                    .append(scopeJson(shCompO0L, shCompO0B))
                    .append(",\n");
        }
        sb.append("    \"sharedRuntimeCompile\": ")
                .append(scopeJson(shCompL, shCompB))
                .append(",\n");
        sb.append("    \"sharedRuntimeCombined\": ").append(scopeJson(shUnionL, shUnionB));
        if (hasStdlibCov) {
            sb.append(",\n");
            sb.append("    \"stdlib\": ").append(scopeJson(stdlibL, stdlibB)).append("\n");
        } else {
            sb.append("\n");
        }
        sb.append("  },\n");
        // The same scopes from the unit-test shard alone, and combined with .batest.md
        if (unitView != null) {
            sb.append("  \"unitScopes\": ").append(viewJson(unitView)).append(",\n");
            sb.append("  \"combinedScopes\": ").append(viewJson(combinedView)).append(",\n");
        }
        sb.append("  \"failures\": [");
        for (int i = 0; i < failures.size(); i++) {
            FailureEntry f = failures.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\n    {\"file\": ")
                    .append(jsonString(f.key().file()))
                    .append(", \"index\": ")
                    .append(f.key().index())
                    .append(", \"line\": ")
                    .append(f.key().line())
                    .append(", \"type\": ")
                    .append(jsonString(f.label()))
                    .append(", \"expected\": ")
                    .append(jsonString(f.expected()))
                    .append(", \"interpret\": ")
                    .append(f.interpret() == null ? "null" : jsonString(f.interpret().text()))
                    .append(", \"compile\": ")
                    .append(f.compile() == null ? "null" : jsonString(f.compile().text()));
            if (f.compileO0() != null || hasCompileO0Outcomes) {
                sb.append(", \"compileO0\": ")
                        .append(f.compileO0() == null ? "null" : jsonString(f.compileO0().text()));
            }
            if (f.compileO2() != null || hasCompileO2Outcomes) {
                sb.append(", \"compileO2\": ")
                        .append(f.compileO2() == null ? "null" : jsonString(f.compileO2().text()));
            }
            sb.append('}');
        }
        if (!failures.isEmpty()) {
            sb.append("\n  ");
        }
        sb.append("],\n");
        sb.append("  \"hotspotsByScope\": {\n");
        for (int s = 0; s < REPORT_SCOPES.size(); s++) {
            Scope scope = REPORT_SCOPES.get(s);
            List<FileCoverage> list = hotspotsByScope.get(scope);
            sb.append("    ").append(jsonString(scope.jsonKey)).append(": [");
            for (int i = 0; i < list.size(); i++) {
                FileCoverage fc = list.get(i);
                if (i > 0) {
                    sb.append(',');
                }
                sb.append("\n      {\"class\": ")
                        .append(jsonString(fc.qualifiedClass))
                        .append(", \"branchesMissed\": ")
                        .append(fc.branches.missed())
                        .append(", \"branchesTotal\": ")
                        .append(fc.branches.total())
                        .append(", \"linesMissed\": ")
                        .append(fc.lines.missed())
                        .append(", \"linesTotal\": ")
                        .append(fc.lines.total())
                        .append(", \"score\": ")
                        .append(impactScore(fc.branches, fc.lines))
                        .append('}');
            }
            if (!list.isEmpty()) {
                sb.append("\n    ");
            }
            sb.append(']');
            if (s + 1 < REPORT_SCOPES.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  },\n");
        sb.append("  \"classes\": [");
        for (int i = 0; i < canonicalClasses.size(); i++) {
            FileCoverage fc = canonicalClasses.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("\n    {\"class\": ")
                    .append(jsonString(fc.qualifiedClass))
                    .append(", \"scope\": ")
                    .append(jsonString(fc.scope.name()))
                    .append(", \"linesCovered\": ")
                    .append(fc.lines.covered())
                    .append(", \"linesTotal\": ")
                    .append(fc.lines.total())
                    .append(", \"linesMissed\": ")
                    .append(fc.lines.missed())
                    .append(", \"branchesCovered\": ")
                    .append(fc.branches.covered())
                    .append(", \"branchesTotal\": ")
                    .append(fc.branches.total())
                    .append(", \"branchesMissed\": ")
                    .append(fc.branches.missed())
                    .append(", \"score\": ")
                    .append(impactScore(fc.branches, fc.lines))
                    .append('}');
        }
        if (!canonicalClasses.isEmpty()) {
            sb.append("\n  ");
        }
        sb.append("]\n}\n");
        Files.writeString(outPath, sb.toString(), StandardCharsets.UTF_8);
    }

    private static String viewJson(CoverageView view) {
        StringBuilder sb = new StringBuilder("{\n");
        List<Scope> scopes = view.scopes();
        for (int i = 0; i < scopes.size(); i++) {
            Scope scope = scopes.get(i);
            sb.append("    ")
                    .append(jsonString(scope.jsonKey))
                    .append(": ")
                    .append(scopeJson(view.lines.get(scope), view.branches.get(scope)))
                    .append(i + 1 < scopes.size() ? ",\n" : "\n");
        }
        return sb.append("  }").toString();
    }

    private static String scopeJson(Counter lines, Counter branches) {
        return String.format(
                Locale.ROOT,
                "{\"linesCovered\": %d, \"linesTotal\": %d, \"linePct\": %.2f, \"branchesCovered\": %d, \"branchesTotal\": %d, \"branchPct\": %.2f, \"linesMissed\": %d, \"branchesMissed\": %d}",
                lines.covered(),
                lines.total(),
                lines.pct(),
                branches.covered(),
                branches.total(),
                branches.pct(),
                lines.missed(),
                branches.missed());
    }

    private static String jsonString(String s) {
        return BatestTestCase.jsonString(s);
    }

    private static String singleLine(String s) {
        return s == null ? "" : s.replace("\n", "\\n");
    }

    private static double pct(int num, int den) {
        return den == 0 ? 100.0 : (num * 100.0) / den;
    }

    static Map<CaseKey, RecordedOutcome> readOutcomes(Path path) throws IOException {
        Map<CaseKey, RecordedOutcome> map = new LinkedHashMap<>();
        if (!Files.isRegularFile(path)) {
            return map;
        }
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            Map<String, Object> fields = JSON.std.mapFrom(line);
            CaseKey key =
                    new CaseKey(
                            (String) fields.get("file"),
                            ((Number) fields.get("index")).intValue(),
                            ((Number) fields.get("line")).intValue());
            double durationMs =
                    fields.get("durationMs") instanceof Number n ? n.doubleValue() : 0.0;
            map.put(
                    key,
                    new RecordedOutcome(
                            key,
                            stringField(fields, "name", ""),
                            stringField(fields, "expected", ""),
                            stringField(fields, "kind", ""),
                            stringField(fields, "text", ""),
                            Boolean.TRUE.equals(fields.get("passed")),
                            stringField(fields, "crash", null),
                            stringField(fields, "irError", null),
                            durationMs,
                            Boolean.TRUE.equals(fields.get("errorAny"))));
        }
        return map;
    }

    private static String stringField(Map<String, Object> fields, String key, String fallback) {
        return fields.get(key) instanceof String value ? value : fallback;
    }
}
