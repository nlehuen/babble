package org.babblelang.batest;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.babblelang.common.TestOnly;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;

/**
 * Parsed representation of a {@code .batest} (v1, {@code BIP009}) or {@code .batest.md} (v2, {@code
 * BIP029}) specification file.
 */
public record BatestFile(
        String relativePath,
        Format format,
        String preamble,
        Map<String, String> modules,
        List<BatestCase> cases,
        Map<BatestEngine, String> fileSkips) {
    public enum Format {
        V1,
        V2
    }

    public BatestFile {
        fileSkips = fileSkips != null ? Map.copyOf(fileSkips) : Map.of();
    }

    /** A file without {@code skip} declarations. */
    public BatestFile(
            String relativePath,
            Format format,
            String preamble,
            Map<String, String> modules,
            List<BatestCase> cases) {
        this(relativePath, format, preamble, modules, cases, Map.of());
    }

    /**
     * The reason {@code engine} is declared to skip {@code testCase} ({@code BIP067-D2}), from a
     * case-level or file-level {@code skip} block or from the skip of the engine it depends on
     * ({@link BatestEngine#impliedBy()}), or {@code null} when it is not declared to skip it.
     */
    public String skipReason(BatestCase testCase, BatestEngine engine) {
        for (BatestEngine e = engine; e != null; e = e.impliedBy()) {
            String reason = testCase.skips().get(e);
            if (reason == null) {
                reason = fileSkips.get(e);
            }
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    /** Legacy constructor for v1 tests. */
    @TestOnly
    public BatestFile(
            String relativePath,
            String preamble,
            Map<String, String> modules,
            List<BatestCase> cases) {
        this(relativePath, Format.V1, preamble, modules, cases);
    }

    /**
     * A backend a case runs on ({@code BIP029-D11}): the JVM (interpret, {@code -O0}, {@code -O1},
     * {@code -O2}) or WebAssembly 3.0 ({@code wasm-O1}, {@code wasm-O2}).
     */
    public enum Backend {
        JVM,
        WASM;

        /** The {@code backend:<name>} spelling. */
        public String spelling() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * The outcome blocks of one case that apply to a single backend ({@code # stdout backend:wasm},
     * ...): {@code null} where the case has none of that kind for the backend.
     */
    public record BackendExpectations(
            TextExpectation stdout, TextExpectation stderr, TextExpectation error) {
        public static final BackendExpectations NONE = new BackendExpectations(null, null, null);

        public boolean isEmpty() {
            return stdout == null && stderr == null && error == null;
        }
    }

    /**
     * Expected normalized text for one behavioral channel ({@code stdout}, {@code stderr}, or
     * {@code error}).
     *
     * @param text the whole expected text, or one alternative per line when {@code anyOf}
     * @param regex whether {@code text} (or each alternative) is a regular expression
     * @param anyOf whether this is an {@code error-any} block ({@code BIP096-D7}): the outcome must
     *     match at least one line of {@code text}
     */
    public record TextExpectation(String text, boolean regex, boolean anyOf) {
        public static final TextExpectation EMPTY = new TextExpectation("", false);

        public TextExpectation {
            text = text != null ? text : "";
        }

        public TextExpectation(String text, boolean regex) {
            this(text, regex, false);
        }

        /** The distinct expected texts: the lines of an {@code error-any} block, or the text. */
        public List<String> alternatives() {
            return anyOf ? text.lines().map(String::strip).distinct().toList() : List.of(text);
        }

        /**
         * Matches {@code actual} literally or with {@code Pattern.MULTILINE | Pattern.DOTALL}
         * ({@code BIP029-D4}), against any of the {@link #alternatives}.
         */
        public boolean matches(String actual) {
            String value = actual != null ? actual : "";
            for (String alternative : alternatives()) {
                if (matches(alternative, value)) {
                    return true;
                }
            }
            return false;
        }

        private boolean matches(String text, String value) {
            if (!regex) {
                return text.equals(value);
            }
            return Pattern.compile(text, Pattern.MULTILINE | Pattern.DOTALL)
                    .matcher(value)
                    .matches();
        }
    }

    /**
     * An opt-in exact IR golden expectation attached to a {@code .batest.md} case ({@code
     * BIP029-D4}–{@code D8}).
     *
     * @param tier IR tier ({@code hir} or {@code mir})
     * @param optLevels optimization levels where this block applies (e.g. {@code {0}}, {@code {1}},
     *     {@code {0, 1}})
     * @param target canonical target slice ({@code fn=f}, {@code fn=Vec3.dot}, {@code record=Vec3},
     *     etc.)
     * @param stage pipeline stage ({@code before}, {@code final}, or {@code after:<PassName>})
     * @param modulePath normalized virtual module path for {@code in=<mod>}, or {@code null} for
     *     the main script
     * @param expected expected canonical IR text, compared in full
     * @param headerLine 1-based line number of the opening fence header
     * @param bodyStartLine 1-based first line number of the block body (immediately after the
     *     opening fence)
     * @param bodyEndLine 1-based line number of the closing fence (exclusive end of body lines)
     */
    public record IrExpectation(
            IrTier tier,
            Set<Integer> optLevels,
            IrTarget target,
            String stage,
            String modulePath,
            String expected,
            int headerLine,
            int bodyStartLine,
            int bodyEndLine) {
        public IrExpectation {
            Objects.requireNonNull(tier, "tier");
            optLevels = Set.copyOf(optLevels);
            Objects.requireNonNull(target, "target");
            Objects.requireNonNull(stage, "stage");
            expected = expected != null ? expected : "";
        }

        public List<String> stages() {
            if (!stage.contains(",")) {
                return List.of(stage);
            }
            return List.of(stage.split(","));
        }

        public boolean matchesStage(String candidate) {
            if (!stage.contains(",")) {
                return stage.equals(candidate);
            }
            for (String s : stage.split(",")) {
                if (s.equals(candidate)) {
                    return true;
                }
            }
            return false;
        }

        public boolean appliesTo(int optLevel) {
            return optLevels.contains(optLevel);
        }

        public String describe() {
            StringBuilder sb = new StringBuilder();
            sb.append(tier.label()).append(' ');
            List<Integer> sorted = optLevels.stream().sorted().toList();
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append("-O").append(sorted.get(i));
            }
            sb.append(' ').append(target.format());
            if (!"final".equals(stage)) {
                sb.append(" stage=").append(stage);
            }
            if (modulePath != null) {
                sb.append(" in=").append(modulePath);
            }
            return sb.toString();
        }
    }

    /**
     * A {@code ;; babble equivalent} block ({@code BIP029-D12}): Babble code that must compile to
     * the same canonical HIR as its case, up to the renaming of local variables, after the
     * optimizations of each of {@code optLevels} (default {@code -O2}), and behave like it in every
     * JVM mode.
     *
     * @param code the equivalent program, compiled with the case's preamble and modules
     * @param optLevels optimization levels where the HIR of the case and of {@code code} must agree
     * @param targets slices to compare ({@code module} when the block names none)
     * @param headerLine 1-based line number of the opening fence
     */
    public record Equivalence(
            String code, Set<Integer> optLevels, List<IrTarget> targets, int headerLine) {
        public Equivalence {
            Objects.requireNonNull(code, "code");
            optLevels = Set.copyOf(optLevels);
            targets = List.copyOf(targets);
        }

        public boolean appliesTo(int optLevel) {
            return optLevels.contains(optLevel);
        }

        public String describe() {
            StringBuilder sb = new StringBuilder("babble equivalent ");
            List<Integer> sorted = optLevels.stream().sorted().toList();
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append("-O").append(sorted.get(i));
            }
            for (IrTarget target : targets) {
                sb.append(' ').append(target.format());
            }
            return sb.append(" (line ").append(headerLine).append(')').toString();
        }
    }

    /**
     * A {@code ```diagnostic} golden block ({@code BIP062-D15}), rendered with {@code format=rich},
     * {@code color=never}, and {@code showExplainHint=false}.
     */
    public record DiagnosticExpectation(
            String expected, int headerLine, int bodyStartLine, int bodyEndLine) {
        public DiagnosticExpectation {
            expected = expected != null ? expected : "";
        }

        public boolean matches(String actual) {
            return expected.equals(actual != null ? actual : "");
        }

        public boolean hasErrorDiagnostic() {
            return expected.lines()
                    .anyMatch(line -> line.startsWith("error[") || line.startsWith("error:"));
        }

        public boolean expectsWarningOnly() {
            return !expected.isEmpty() && !hasErrorDiagnostic();
        }

        public boolean hasWarnings() {
            return expected.lines()
                    .anyMatch(line -> line.startsWith("warning[") || line.startsWith("warning:"));
        }
    }

    /**
     * A {@code ```stacktrace} golden block ({@code BIP062-D15}). When {@code optLevels} is empty,
     * compares logical frames (stripping {@code [inlined]}) across all modes; when non-empty (e.g.
     * {@code # stacktrace -O1}), compares exact frames including {@code [inlined]} markers at those
     * compiled optimization levels.
     */
    public record StacktraceExpectation(
            Set<Integer> optLevels,
            String expected,
            int headerLine,
            int bodyStartLine,
            int bodyEndLine) {
        public StacktraceExpectation {
            optLevels = optLevels != null ? Set.copyOf(optLevels) : Set.of();
            expected = expected != null ? expected : "";
        }

        public boolean isExactInlined() {
            return !optLevels.isEmpty();
        }

        public boolean appliesTo(int optLevel, boolean compiledMode) {
            return optLevels.isEmpty() || (compiledMode && optLevels.contains(optLevel));
        }

        public String describe() {
            if (optLevels.isEmpty()) {
                return "stacktrace";
            }
            StringBuilder sb = new StringBuilder("stacktrace ");
            List<Integer> sorted = optLevels.stream().sorted().toList();
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append("-O").append(sorted.get(i));
            }
            return sb.toString();
        }
    }

    /** A single test case inside a {@code .batest} or {@code .batest.md} file. */
    public record BatestCase(
            int index,
            int line,
            String name,
            Format format,
            List<String> inputs,
            boolean session,
            Map<String, String> caseModules,
            String expected,
            TextExpectation expectedStdout,
            TextExpectation expectedStderr,
            TextExpectation expectedError,
            List<IrExpectation> irExpectations,
            BackendExpectations jvmOnly,
            BackendExpectations wasmOnly,
            List<Equivalence> equivalences,
            DiagnosticExpectation expectedDiagnostic,
            List<StacktraceExpectation> stacktraceExpectations,
            Map<BatestEngine, String> skips) {
        /**
         * Legacy v1 marker for regex lines (retired in v2 in favor of the {@code regex} block
         * flag).
         */
        public static final String REGEX_PREFIX = "~~ ";

        public BatestCase {
            name = name != null ? name : "";
            format = format != null ? format : Format.V1;
            inputs = List.copyOf(inputs);
            caseModules = caseModules != null ? Map.copyOf(caseModules) : Map.of();
            expected = expected != null ? expected : "";
            expectedStdout = expectedStdout != null ? expectedStdout : TextExpectation.EMPTY;
            expectedStderr = expectedStderr != null ? expectedStderr : TextExpectation.EMPTY;
            irExpectations = irExpectations != null ? List.copyOf(irExpectations) : List.of();
            jvmOnly = jvmOnly != null ? jvmOnly : BackendExpectations.NONE;
            wasmOnly = wasmOnly != null ? wasmOnly : BackendExpectations.NONE;
            equivalences = equivalences != null ? List.copyOf(equivalences) : List.of();
            stacktraceExpectations =
                    stacktraceExpectations != null
                            ? List.copyOf(stacktraceExpectations)
                            : List.of();
            skips = skips != null ? Map.copyOf(skips) : Map.of();
        }

        /** A case without case-level {@code skip} declarations. */
        public BatestCase(
                int index,
                int line,
                String name,
                Format format,
                List<String> inputs,
                boolean session,
                Map<String, String> caseModules,
                String expected,
                TextExpectation expectedStdout,
                TextExpectation expectedStderr,
                TextExpectation expectedError,
                List<IrExpectation> irExpectations,
                BackendExpectations jvmOnly,
                BackendExpectations wasmOnly,
                List<Equivalence> equivalences,
                DiagnosticExpectation expectedDiagnostic,
                List<StacktraceExpectation> stacktraceExpectations) {
            this(
                    index,
                    line,
                    name,
                    format,
                    inputs,
                    session,
                    caseModules,
                    expected,
                    expectedStdout,
                    expectedStderr,
                    expectedError,
                    irExpectations,
                    jvmOnly,
                    wasmOnly,
                    equivalences,
                    expectedDiagnostic,
                    stacktraceExpectations,
                    Map.of());
        }

        /** Backward-compatible 15-argument constructor without diagnostic/stacktrace goldens. */
        public BatestCase(
                int index,
                int line,
                String name,
                Format format,
                List<String> inputs,
                boolean session,
                Map<String, String> caseModules,
                String expected,
                TextExpectation expectedStdout,
                TextExpectation expectedStderr,
                TextExpectation expectedError,
                List<IrExpectation> irExpectations,
                BackendExpectations jvmOnly,
                BackendExpectations wasmOnly,
                List<Equivalence> equivalences) {
            this(
                    index,
                    line,
                    name,
                    format,
                    inputs,
                    session,
                    caseModules,
                    expected,
                    expectedStdout,
                    expectedStderr,
                    expectedError,
                    irExpectations,
                    jvmOnly,
                    wasmOnly,
                    equivalences,
                    null,
                    List.of());
        }

        /** A case without backend-scoped outcome blocks. */
        public BatestCase(
                int index,
                int line,
                String name,
                Format format,
                List<String> inputs,
                boolean session,
                Map<String, String> caseModules,
                String expected,
                TextExpectation expectedStdout,
                TextExpectation expectedStderr,
                TextExpectation expectedError,
                List<IrExpectation> irExpectations) {
            this(
                    index,
                    line,
                    name,
                    format,
                    inputs,
                    session,
                    caseModules,
                    expected,
                    expectedStdout,
                    expectedStderr,
                    expectedError,
                    irExpectations,
                    null,
                    null,
                    null);
        }

        /**
         * The channels ({@code stdout}, {@code stderr}, {@code error}) this case gives
         * backend-scoped blocks, where the backends are expected to differ.
         */
        public Set<String> backendScopedChannels() {
            Set<String> channels = new LinkedHashSet<>();
            if (jvmOnly.stdout() != null || wasmOnly.stdout() != null) channels.add("stdout");
            if (jvmOnly.stderr() != null || wasmOnly.stderr() != null) channels.add("stderr");
            if (jvmOnly.error() != null || wasmOnly.error() != null) channels.add("error");
            return Set.copyOf(channels);
        }

        /**
         * This case as {@code backend} sees it ({@code BIP029-D11}): each channel with
         * backend-scoped blocks takes the block for {@code backend}, or the channel's default
         * (empty output, success) when only the other backend has one; other channels keep their
         * unscoped block.
         */
        public BatestCase forBackend(Backend backend) {
            if (jvmOnly.isEmpty() && wasmOnly.isEmpty()) {
                return this;
            }
            BackendExpectations own = backend == Backend.JVM ? jvmOnly : wasmOnly;
            Set<String> scoped = backendScopedChannels();
            TextExpectation stdout =
                    scoped.contains("stdout")
                            ? Objects.requireNonNullElse(own.stdout(), TextExpectation.EMPTY)
                            : expectedStdout;
            TextExpectation stderr =
                    scoped.contains("stderr")
                            ? Objects.requireNonNullElse(own.stderr(), TextExpectation.EMPTY)
                            : expectedStderr;
            TextExpectation error = scoped.contains("error") ? own.error() : expectedError;
            return new BatestCase(
                    index,
                    line,
                    name,
                    format,
                    inputs,
                    session,
                    caseModules,
                    expected,
                    stdout,
                    stderr,
                    error,
                    irExpectations,
                    null,
                    null,
                    equivalences,
                    expectedDiagnostic,
                    stacktraceExpectations,
                    skips);
        }

        /** Legacy v1 5-argument constructor. */
        @TestOnly
        public BatestCase(
                int index, int line, List<String> inputs, boolean session, String expected) {
            this(
                    index,
                    line,
                    "",
                    Format.V1,
                    inputs,
                    session,
                    Map.of(),
                    expected,
                    TextExpectation.EMPTY,
                    TextExpectation.EMPTY,
                    null,
                    List.of());
        }

        public String code() {
            return inputs.get(0);
        }

        /** This case with {@code code} in place of its program, and nothing to compare it with. */
        public BatestCase withCode(String code) {
            return new BatestCase(
                    index,
                    line,
                    name,
                    format,
                    List.of(code),
                    session,
                    caseModules,
                    expected,
                    expectedStdout,
                    expectedStderr,
                    expectedError,
                    List.of(),
                    jvmOnly,
                    wasmOnly,
                    List.of());
        }

        @TestOnly
        public String displayName() {
            if (!name.isEmpty()) {
                return name + " (line " + line + ")";
            }
            return "case #" + index + " (line " + line + ")";
        }

        /** Legacy v1 expectation matcher (used for {@link Format#V1} cases). */
        public boolean matches(String actual) {
            if (expected.equals(actual)) {
                return true;
            }
            if (!expected.contains(REGEX_PREFIX)) {
                return false;
            }
            String[] expectedLines = expected.split("\n", -1);
            String[] actualLines = actual.split("\n", -1);
            if (expectedLines.length != actualLines.length) {
                return false;
            }
            for (int i = 0; i < expectedLines.length; i++) {
                if (!lineMatches(expectedLines[i], actualLines[i])) {
                    return false;
                }
            }
            return true;
        }

        private static boolean lineMatches(String expectedLine, String actualLine) {
            if (expectedLine.startsWith(REGEX_PREFIX)) {
                return Pattern.compile(expectedLine.substring(REGEX_PREFIX.length()))
                        .matcher(actualLine)
                        .matches();
            }
            return expectedLine.equals(actualLine);
        }
    }
}
