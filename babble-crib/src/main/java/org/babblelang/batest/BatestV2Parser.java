package org.babblelang.batest;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.babblelang.common.LogicalPaths;
import org.babblelang.common.TestOnly;
import org.babblelang.ir.IrSnapshot;
import org.babblelang.ir.IrTarget;
import org.babblelang.ir.IrTier;

/**
 * Constrained Markdown-fenced parser for {@code .batest.md} (v2) specification files ({@code
 * BIP029-D1}–{@code D8}, {@code BIP029-I2}).
 *
 * <p>Recognizes only two constructs outside fenced blocks: {@code ## <Case Name>} headings and
 * fenced blocks ({@code ```<kind>}). Block options are provided on the first line inside the block
 * using a language comment prefix ({@code ;; <kind> <options>} for {@code babble}, {@code hir}, and
 * {@code mir}; {@code # <kind> <options>} for {@code stdout}, {@code stderr}, and {@code error}).
 * Everything else outside fences is free Markdown documentation and excluded from Babble
 * code-character budgets.
 */
public final class BatestV2Parser {
    /** A case-level skip declaration at the top of a case's first {@code babble} block. */
    public static final Pattern SKIP_LINE = Pattern.compile("^#\\s*skip\\s+(.*)$");

    private static final Pattern SKIP_FENCE = Pattern.compile("^ {0,3}`{3,}\\s*skip\\s*$");

    private static final Pattern CASE_HEADING = Pattern.compile("^##(?:\\s+(.*))?$");
    private static final Pattern FENCE_OPEN =
            Pattern.compile("^ {0,3}(`{3,})\\s*(\\S+)(?:\\s+(.*))?$");
    private static final Pattern FENCE_OPEN_NO_KIND = Pattern.compile("^ {0,3}(`{3,})\\s*$");
    private static final Pattern OPT_LEVEL_TOKEN = Pattern.compile("^-O[012](?:,-O[012])*$");

    private BatestV2Parser() {}

    @TestOnly
    public static BatestFile parseString(String content, String sourceName) {
        return parseString(content, sourceName, BatestParser.ParseOptions.STRICT);
    }

    static BatestFile parseString(
            String content, String sourceName, BatestParser.ParseOptions options) {
        boolean enforceBudgets = options == null || options.enforceBudgets();
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        int lineCount = lines.length;
        if (lineCount > 0 && normalized.endsWith("\n") && lines[lineCount - 1].isEmpty()) {
            lineCount--;
        }
        // Skip declarations are metadata, not specification text: neither `;; skip` lines nor a
        // `skip` block (with the blank line after it) count toward the budget (BIP067-D2).
        for (int i = 0; i < lines.length; i++) {
            if (SKIP_LINE.matcher(lines[i]).matches()) {
                lineCount--;
            } else if (SKIP_FENCE.matcher(lines[i]).matches()) {
                int start = i;
                while (i + 1 < lines.length && !lines[i + 1].strip().startsWith("```")) {
                    i++;
                }
                i++;
                if (i + 1 < lines.length && lines[i + 1].isBlank()) {
                    i++;
                }
                lineCount -= Math.min(i, lines.length - 1) - start + 1;
            }
        }
        if (enforceBudgets && lineCount > BatestParser.MAX_FILE_LINES) {
            throw new IllegalArgumentException(
                    "The file "
                            + sourceName
                            + " is too big with "
                            + lineCount
                            + " lines: maximum is "
                            + BatestParser.MAX_FILE_LINES
                            + " lines. Please split it into chunks that are < "
                            + BatestParser.MAX_FILE_LINES
                            + " lines. Please ensure test cases are logically grouped into chunks and name each chunk in a descriptive fashion (not foo_1.batest.md, foo_2.batest.md, etc.).");
        }

        String preamble = null;
        int preambleLine = -1;
        Map<String, String> fileModules = new LinkedHashMap<>();
        Map<BatestEngine, String> fileSkips = new EnumMap<>(BatestEngine.class);

        List<BatestFile.BatestCase> cases = new ArrayList<>();
        Set<String> seenCaseNames = new HashSet<>();
        CaseBuilder activeCase = null;

        for (int i = 0; i < lines.length; i++) {
            int lineNum = i + 1;
            String line = lines[i];

            Matcher fenceOpen = FENCE_OPEN.matcher(line);
            if (fenceOpen.matches()) {
                int fenceLen = fenceOpen.group(1).length();
                String kind = fenceOpen.group(2);
                String rest = fenceOpen.group(3) != null ? fenceOpen.group(3).trim() : "";

                int bodyStartLine = lineNum + 1;
                List<String> bodyLines = new ArrayList<>();
                int closeLine = -1;
                for (int j = i + 1; j < lines.length; j++) {
                    if (isClosingFence(lines[j], fenceLen)) {
                        closeLine = j + 1;
                        i = j;
                        break;
                    }
                    bodyLines.add(lines[j]);
                }
                if (closeLine < 0) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": unclosed fenced block '" + kind + "'");
                }

                String commentTok = commentTokenFor(kind);
                if (commentTok == null) {
                    if (activeCase == null) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + lineNum
                                        + ": only 'babble' blocks with '# babble preamble' or '# babble module=<path>' are allowed before the first '##' case heading (got '"
                                        + kind
                                        + "')");
                    }
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + lineNum
                                    + ": unknown fenced block kind '"
                                    + kind
                                    + "' (expected babble, stdout, stderr, error, hir, wat, jvm, cpp, or skip)");
                }
                if (!rest.isEmpty()) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + lineNum
                                    + ": options on the opening fence line ('"
                                    + kind
                                    + " "
                                    + rest
                                    + "') are not allowed: put them on the first line of the block as '"
                                    + commentTok
                                    + " "
                                    + kind
                                    + " "
                                    + rest
                                    + "'");
                }

                List<String> tokens = List.of();
                int optionsLine = lineNum;
                int effectiveBodyStartLine = bodyStartLine;
                List<String> effectiveBodyLines = bodyLines;
                if (!bodyLines.isEmpty()) {
                    String firstLine = bodyLines.get(0);
                    String directivePrefix = commentTok + " " + kind + " ";
                    if (firstLine.startsWith(directivePrefix)) {
                        String optionText = firstLine.substring(directivePrefix.length()).trim();
                        optionsLine = bodyStartLine;
                        tokens = tokenizeInfo(optionText, sourceName, optionsLine);
                        effectiveBodyLines = bodyLines.subList(1, bodyLines.size());
                        effectiveBodyStartLine = bodyStartLine + 1;
                    } else {
                        String wrongTok = ";;".equals(commentTok) ? "#" : ";;";
                        String wrongPrefix = wrongTok + " " + kind + " ";
                        if (firstLine.startsWith(wrongPrefix)
                                && (";;".equals(commentTok)
                                        || "//".equals(commentTok)
                                        || "babble".equals(kind)
                                        || "regex"
                                                .equals(
                                                        firstLine
                                                                .substring(wrongPrefix.length())
                                                                .trim()))) {
                            throw new IllegalArgumentException(
                                    sourceName
                                            + ":"
                                            + bodyStartLine
                                            + ": wrong comment token '"
                                            + wrongTok
                                            + "' for '"
                                            + kind
                                            + "' block options: use '"
                                            + commentTok
                                            + " "
                                            + kind
                                            + " "
                                            + firstLine.substring(wrongPrefix.length()).trim()
                                            + "'");
                        }
                    }
                }

                String rawBody = String.join("\n", effectiveBodyLines);

                if (activeCase == null && "skip".equals(kind)) {
                    if (!tokens.isEmpty()) {
                        throw new IllegalArgumentException(
                                sourceName + ":" + optionsLine + ": 'skip' blocks take no options");
                    }
                    parseSkips(
                            effectiveBodyLines,
                            effectiveBodyStartLine,
                            fileSkips,
                            Map.of(),
                            sourceName,
                            lineNum);
                    continue;
                }
                if (activeCase == null) {
                    if (!"babble".equals(kind)) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + lineNum
                                        + ": only 'babble' blocks with '# babble preamble' or '# babble module=<path>' are allowed before the first '##' case heading (got '"
                                        + kind
                                        + "')");
                    }
                    BabbleAttrs attrs = parseBabbleAttrs(tokens, sourceName, optionsLine, true);
                    String code = rawBody.strip();
                    if (attrs.preamble) {
                        if (preamble != null) {
                            throw new IllegalArgumentException(
                                    sourceName
                                            + ":"
                                            + lineNum
                                            + ": duplicate 'babble preamble' block (first declared at line "
                                            + preambleLine
                                            + ")");
                        }
                        preamble = code;
                        preambleLine = lineNum;
                        checkBudget(
                                sourceName,
                                lineNum,
                                "preamble",
                                code,
                                BatestParser.MAX_PREAMBLE_CODE_CHARS,
                                attrs.large || !enforceBudgets);
                    } else if (attrs.modulePath != null) {
                        if (fileModules.containsKey(attrs.modulePath)) {
                            throw new IllegalArgumentException(
                                    sourceName
                                            + ":"
                                            + lineNum
                                            + ": duplicate virtual module '"
                                            + attrs.modulePath
                                            + "'");
                        }
                        checkBudget(
                                sourceName,
                                lineNum,
                                "virtual module '" + attrs.modulePath + "'",
                                code,
                                BatestParser.MAX_PREAMBLE_CODE_CHARS,
                                attrs.large || !enforceBudgets);
                        fileModules.put(attrs.modulePath, code);
                    } else {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + lineNum
                                        + ": top-level 'babble' block before first '##' heading must start with '# babble preamble' or '# babble module=<path>'");
                    }
                } else {
                    handleCaseBlock(
                            activeCase,
                            kind,
                            tokens,
                            rawBody,
                            sourceName,
                            lineNum,
                            optionsLine,
                            effectiveBodyStartLine,
                            closeLine,
                            enforceBudgets);
                }
                continue;
            }

            if (FENCE_OPEN_NO_KIND.matcher(line).matches()) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + lineNum
                                + ": fenced block is missing a kind (expected babble, stdout, stderr, error, hir, wat, jvm, cpp, or skip)");
            }

            Matcher heading = CASE_HEADING.matcher(line);
            if (heading.matches()) {
                String title = heading.group(1) != null ? heading.group(1).trim() : "";
                if (title.isEmpty()) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": empty '##' case heading");
                }
                if (!seenCaseNames.add(title)) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": duplicate case name '" + title + "'");
                }
                if (activeCase != null) {
                    cases.add(activeCase.build(sourceName, enforceBudgets));
                }
                activeCase = new CaseBuilder(cases.size() + 1, lineNum, title, fileSkips);
            }
            // All other lines outside fences (#, ###, prose, blank lines) are free documentation.
        }

        if (activeCase != null) {
            cases.add(activeCase.build(sourceName, enforceBudgets));
        }
        if (cases.isEmpty()) {
            throw new IllegalArgumentException(
                    sourceName + ": expected at least one '##' test case");
        }
        return new BatestFile(
                sourceName,
                BatestFile.Format.V2,
                preamble != null ? preamble : "",
                Map.copyOf(fileModules),
                List.copyOf(cases),
                fileSkips);
    }

    /**
     * Parses the lines of a {@code skip} block ({@code BIP067-D2}): {@code <engine-or-group>[,
     * ...]: <reason>} per line, into {@code into}. An engine already declared in {@code into} or in
     * {@code fileLevel} is an error, and so is an unknown engine or a missing reason.
     */
    private static void parseSkips(
            List<String> bodyLines,
            int bodyStartLine,
            Map<BatestEngine, String> into,
            Map<BatestEngine, String> fileLevel,
            String sourceName,
            int headerLine) {
        boolean any = false;
        for (int k = 0; k < bodyLines.size(); k++) {
            String text = bodyLines.get(k).strip();
            if (text.isEmpty()) {
                continue;
            }
            int at = bodyStartLine + k;
            int colon = text.indexOf(':');
            String reason = colon < 0 ? "" : text.substring(colon + 1).strip();
            if (colon <= 0 || reason.isEmpty()) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + at
                                + ": expected '<engine>[, <engine>...]: <reason>' in a 'skip' block,"
                                + " got '"
                                + text
                                + "'");
            }
            for (String name : text.substring(0, colon).split(",")) {
                Set<BatestEngine> engines = BatestEngine.parse(name);
                if (engines == null) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + at
                                    + ": unknown engine '"
                                    + name.strip()
                                    + "' in a 'skip' block (expected one of "
                                    + BatestEngine.knownNames()
                                    + ")");
                }
                for (BatestEngine engine : engines) {
                    if (fileLevel.containsKey(engine)) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + at
                                        + ": engine '"
                                        + engine.id()
                                        + "' is already skipped for the whole file");
                    }
                    if (into.putIfAbsent(engine, reason) != null) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + at
                                        + ": engine '"
                                        + engine.id()
                                        + "' is declared to skip twice");
                    }
                    any = true;
                }
            }
        }
        if (!any) {
            throw new IllegalArgumentException(
                    sourceName + ":" + headerLine + ": empty 'skip' block");
        }
    }

    private static String commentTokenFor(String kind) {
        return switch (kind) {
            case "hir", "wat", "jvm" -> ";;";
            case "cpp" -> "//";
            case "babble", "stdout", "stderr", "error", "diagnostic", "stacktrace", "skip" -> "#";
            default -> null;
        };
    }

    private static boolean isClosingFence(String line, int minBackticks) {
        int i = 0;
        while (i < line.length() && i < 3 && line.charAt(i) == ' ') {
            i++;
        }
        int ticks = 0;
        while (i < line.length() && line.charAt(i) == '`') {
            ticks++;
            i++;
        }
        if (ticks < minBackticks) {
            return false;
        }
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c != ' ' && c != '\t') {
                return false;
            }
            i++;
        }
        return true;
    }

    private static void handleCaseBlock(
            CaseBuilder c,
            String kind,
            List<String> tokens,
            String rawBody,
            String sourceName,
            int headerLine,
            int optionsLine,
            int bodyStartLine,
            int closeLine,
            boolean enforceBudgets) {
        switch (kind) {
            case "skip" -> {
                if (!tokens.isEmpty()) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + optionsLine + ": 'skip' blocks take no options");
                }
                parseSkips(
                        List.of(rawBody.split("\n", -1)),
                        bodyStartLine,
                        c.skips,
                        c.fileSkips,
                        sourceName,
                        headerLine);
            }
            case "babble" -> {
                if (tokens.contains("equivalent")) {
                    c.equivalences.add(
                            parseEquivalence(
                                    tokens,
                                    rawBody.strip(),
                                    sourceName,
                                    headerLine,
                                    optionsLine,
                                    enforceBudgets));
                    return;
                }
                BabbleAttrs attrs = parseBabbleAttrs(tokens, sourceName, optionsLine, false);
                String code = rawBody.strip();
                if (attrs.modulePath == null && c.inputs.isEmpty()) {
                    List<String> declarations = new ArrayList<>();
                    for (String line : rawBody.split("\n", -1)) {
                        Matcher skip = SKIP_LINE.matcher(line);
                        if (!skip.matches()) {
                            break;
                        }
                        declarations.add(skip.group(1));
                    }
                    if (!declarations.isEmpty()) {
                        parseSkips(
                                declarations,
                                bodyStartLine,
                                c.skips,
                                c.fileSkips,
                                sourceName,
                                headerLine);
                        // Declarations are metadata, not program text: the program starts after
                        // them, so they never shift the line numbers its outcomes report
                        String[] lines = rawBody.split("\n", -1);
                        code =
                                String.join(
                                                "\n",
                                                List.of(lines)
                                                        .subList(declarations.size(), lines.length))
                                        .strip();
                    }
                }
                if (attrs.modulePath != null) {
                    if (c.caseModules.containsKey(attrs.modulePath)) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + headerLine
                                        + ": duplicate case virtual module '"
                                        + attrs.modulePath
                                        + "'");
                    }
                    checkBudget(
                            sourceName,
                            headerLine,
                            "virtual module '" + attrs.modulePath + "'",
                            code,
                            BatestParser.MAX_PREAMBLE_CODE_CHARS,
                            attrs.large || !enforceBudgets);
                    c.caseModules.put(attrs.modulePath, code);
                } else if (attrs.session) {
                    if (!c.inputs.isEmpty() && !c.session) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + headerLine
                                        + ": cannot mix 'babble' and '# babble session' blocks in the same case");
                    }
                    c.session = true;
                    if (attrs.large) {
                        c.allowLarge = true;
                    }
                    c.inputs.add(code);
                } else {
                    if (c.session) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + headerLine
                                        + ": cannot mix '# babble session' and plain 'babble' blocks in the same case");
                    }
                    if (!c.inputs.isEmpty()) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + headerLine
                                        + ": multiple 'babble' blocks in one case require '# babble session'");
                    }
                    if (attrs.large) {
                        c.allowLarge = true;
                    }
                    c.inputs.add(code);
                }
            }
            case "stdout", "stderr", "error" ->
                    addOutcomeBlock(c, kind, tokens, rawBody, sourceName, headerLine, optionsLine);
            case "diagnostic" -> {
                if (c.expectedDiagnostic != null) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + headerLine
                                    + ": duplicate 'diagnostic' block in case");
                }
                c.expectedDiagnostic =
                        BatestBlockParsers.parseDiagnosticBlock(
                                tokens,
                                rawBody,
                                sourceName,
                                headerLine,
                                optionsLine,
                                bodyStartLine,
                                closeLine);
            }
            case "stacktrace" -> {
                BatestFile.StacktraceExpectation st =
                        BatestBlockParsers.parseStacktraceBlock(
                                tokens,
                                rawBody,
                                sourceName,
                                headerLine,
                                optionsLine,
                                bodyStartLine,
                                closeLine);
                String key = st.describe();
                if (!c.seenStacktraceKeys.add(key)) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + headerLine
                                    + ": duplicate '"
                                    + key
                                    + "' block in case");
                }
                c.stacktraceExpectations.add(st);
            }
            case "hir", "wat", "jvm", "cpp" -> {
                IrTier tier = IrTier.parse(kind);
                BatestFile.IrExpectation ir =
                        parseIrBlock(
                                tier,
                                tokens,
                                rawBody,
                                sourceName,
                                headerLine,
                                optionsLine,
                                bodyStartLine,
                                closeLine);
                for (int opt : ir.optLevels()) {
                    for (String st : ir.stages()) {
                        String dedupKey =
                                tier
                                        + "|O"
                                        + opt
                                        + "|"
                                        + st
                                        + "|"
                                        + ir.modulePath()
                                        + "|"
                                        + ir.target().format();
                        if (!c.seenIrKeys.add(dedupKey)) {
                            throw new IllegalArgumentException(
                                    sourceName
                                            + ":"
                                            + headerLine
                                            + ": duplicate IR block for "
                                            + ir.describe());
                        }
                    }
                }
                c.irExpectations.add(ir);
            }
            default ->
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + headerLine
                                    + ": unknown fenced block kind '"
                                    + kind
                                    + "' (expected babble, stdout, stderr, error, hir, wat, jvm, cpp, or skip)");
        }
    }

    /** The options of a {@code stdout}, {@code stderr} or {@code error} block. */
    private record OutcomeOptions(boolean regex, BatestFile.Backend backend) {}

    private static OutcomeOptions parseOutcomeFlags(
            List<String> tokens, String kind, String sourceName, int lineNum) {
        boolean regex = false;
        BatestFile.Backend backend = null;
        for (String tok : tokens) {
            if ("regex".equals(tok) && !regex) {
                regex = true;
            } else if (tok.startsWith("backend:") && backend == null) {
                String value = tok.substring("backend:".length());
                backend =
                        switch (value) {
                            case "jvm" -> BatestFile.Backend.JVM;
                            case "wasm" -> BatestFile.Backend.WASM;
                            default ->
                                    throw new IllegalArgumentException(
                                            sourceName
                                                    + ":"
                                                    + lineNum
                                                    + ": unknown backend '"
                                                    + value
                                                    + "' on '"
                                                    + kind
                                                    + "' block (expected backend:jvm or"
                                                    + " backend:wasm; a block without backend:"
                                                    + " applies to both)");
                        };
            } else {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + lineNum
                                + ": unexpected attribute '"
                                + tok
                                + "' on '"
                                + kind
                                + "' block (only 'regex' and 'backend:<jvm|wasm>' are supported)");
            }
        }
        return new OutcomeOptions(regex, backend);
    }

    /**
     * Records a {@code stdout}, {@code stderr} or {@code error} block, unscoped or for one backend
     * ({@code BIP029-D11}): at most one block of a kind may apply to each backend.
     */
    private static void addOutcomeBlock(
            CaseBuilder c,
            String kind,
            List<String> tokens,
            String rawBody,
            String sourceName,
            int headerLine,
            int optionsLine) {
        OutcomeOptions opts = parseOutcomeFlags(tokens, kind, sourceName, optionsLine);
        String body = rawBody.strip();
        if (opts.regex()) {
            validateRegex(body, sourceName, headerLine, kind);
        }
        BatestFile.TextExpectation expectation = new BatestFile.TextExpectation(body, opts.regex());
        int k = CaseBuilder.kindIndex(kind);
        boolean unscopedTaken = c.unscoped[k] != null;
        boolean jvmTaken = c.jvmOnly[k] != null;
        boolean wasmTaken = c.wasmOnly[k] != null;
        String clash = null;
        if (opts.backend() == null) {
            if (unscopedTaken) {
                clash = "duplicate '" + kind + "' block in case";
            } else if (jvmTaken || wasmTaken) {
                clash = "'" + kind + "' block without backend: overlaps a backend-scoped one";
            }
        } else {
            boolean sameTaken = opts.backend() == BatestFile.Backend.JVM ? jvmTaken : wasmTaken;
            if (unscopedTaken) {
                clash =
                        "'"
                                + kind
                                + "' block for backend:"
                                + opts.backend().spelling()
                                + " overlaps a block without backend:";
            } else if (sameTaken) {
                clash = "duplicate '" + kind + "' block for backend:" + opts.backend().spelling();
            }
        }
        if (clash != null) {
            throw new IllegalArgumentException(sourceName + ":" + headerLine + ": " + clash);
        }
        if (opts.backend() == null) {
            c.unscoped[k] = expectation;
        } else if (opts.backend() == BatestFile.Backend.JVM) {
            c.jvmOnly[k] = expectation;
        } else {
            c.wasmOnly[k] = expectation;
        }
        if (c.jvmOnly[k] != null && c.jvmOnly[k].equals(c.wasmOnly[k])) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + headerLine
                            + ": '"
                            + kind
                            + "' blocks for backend:jvm and backend:wasm are identical: write"
                            + " one block without backend:");
        }
    }

    /**
     * Parses a {@code ;; babble equivalent [-O<levels>] [<target>...] [large="..."]} block ({@code
     * BIP029-D12}): the levels default to {@code -O2}, the targets to {@code module}.
     */
    private static BatestFile.Equivalence parseEquivalence(
            List<String> tokens,
            String code,
            String sourceName,
            int headerLine,
            int optionsLine,
            boolean enforceBudgets) {
        Set<Integer> optLevels = null;
        Set<IrTarget> targets = new LinkedHashSet<>();
        boolean large = false;
        boolean sawEquivalent = false;
        for (String tok : tokens) {
            if ("equivalent".equals(tok) && !sawEquivalent) {
                sawEquivalent = true;
            } else if (OPT_LEVEL_TOKEN.matcher(tok).matches()) {
                if (optLevels != null) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + optionsLine
                                    + ": duplicate optimization level specifier '"
                                    + tok
                                    + "'");
                }
                optLevels = new LinkedHashSet<>();
                for (String part : tok.split(",")) {
                    if (!optLevels.add(Integer.parseInt(part.substring(2)))) {
                        throw new IllegalArgumentException(
                                sourceName
                                        + ":"
                                        + optionsLine
                                        + ": duplicate optimization level in '"
                                        + tok
                                        + "'");
                    }
                }
            } else if (isTargetToken(tok)) {
                IrTarget target;
                try {
                    target = IrTarget.parse(tok);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + optionsLine + ": " + e.getMessage());
                }
                if (!targets.add(target)) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + optionsLine
                                    + ": duplicate target '"
                                    + tok
                                    + "' in 'babble equivalent' block");
                }
            } else if (tok.startsWith("large=")
                    && !unquote(tok.substring("large=".length())).isBlank()) {
                large = true;
            } else {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + optionsLine
                                + ": unexpected token '"
                                + tok
                                + "' in 'babble equivalent' options (expected -O<levels>,"
                                + " fn=, class=, record=, interface=, top-level, module, or"
                                + " large=\"<reason>\")");
            }
        }
        if (targets.contains(new IrTarget.Module()) && targets.size() > 1) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + optionsLine
                            + ": 'module' already covers every other target of a 'babble"
                            + " equivalent' block");
        }
        if (code.isEmpty()) {
            throw new IllegalArgumentException(
                    sourceName + ":" + headerLine + ": empty 'babble equivalent' block");
        }
        checkBudget(
                sourceName,
                headerLine,
                "'babble equivalent' block",
                code,
                BatestParser.MAX_CASE_CODE_CHARS,
                large || !enforceBudgets);
        return new BatestFile.Equivalence(
                code,
                optLevels != null ? optLevels : Set.of(2),
                targets.isEmpty() ? List.of(new IrTarget.Module()) : List.copyOf(targets),
                headerLine);
    }

    private static BatestFile.IrExpectation parseIrBlock(
            IrTier tier,
            List<String> tokens,
            String rawBody,
            String sourceName,
            int headerLine,
            int optionsLine,
            int bodyStartLine,
            int closeLine) {
        Set<Integer> optLevels = null;
        IrTarget target = null;
        String stage = IrSnapshot.STAGE_FINAL;
        boolean sawStage = false;
        String modulePath = null;
        BatestFile.IrMatchMode matchMode = BatestFile.IrMatchMode.EXACT;
        boolean sawMatchMode = false;

        for (String tok : tokens) {
            if (OPT_LEVEL_TOKEN.matcher(tok).matches()) {
                if (optLevels != null) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + optionsLine
                                    + ": duplicate optimization level specifier '"
                                    + tok
                                    + "'");
                }
                optLevels = new LinkedHashSet<>();
                for (String part : tok.split(",")) {
                    optLevels.add(Integer.parseInt(part.substring(2)));
                }
            } else if ("regex".equals(tok)) {
                if (sawMatchMode) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + optionsLine
                                    + ": 'regex' and 'check' are mutually exclusive on IR blocks");
                }
                sawMatchMode = true;
                matchMode = BatestFile.IrMatchMode.REGEX;
            } else if ("check".equals(tok)) {
                if (sawMatchMode) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + optionsLine
                                    + ": 'regex' and 'check' are mutually exclusive on IR blocks");
                }
                sawMatchMode = true;
                matchMode = BatestFile.IrMatchMode.CHECK;
            } else if (tok.startsWith("stage=")) {
                if (sawStage) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + optionsLine + ": duplicate 'stage=' attribute");
                }
                sawStage = true;
                String rawStages = tok.substring("stage=".length());
                String[] parts = rawStages.split(",", -1);
                List<String> valid = new ArrayList<>(parts.length);
                Set<String> seenSt = new LinkedHashSet<>();
                for (String p : parts) {
                    try {
                        String validated = IrSnapshot.validateStage(p);
                        if (!seenSt.add(validated)) {
                            throw new IllegalArgumentException(
                                    "duplicate stage '" + validated + "' in '" + tok + "'");
                        }
                        valid.add(validated);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException(
                                sourceName + ":" + optionsLine + ": " + e.getMessage());
                    }
                }
                stage = String.join(",", valid);
            } else if (tok.startsWith("in=")) {
                if (modulePath != null) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + optionsLine + ": duplicate 'in=' attribute");
                }
                String rawPath = tok.substring("in=".length());
                modulePath = LogicalPaths.normalize(rawPath);
                if (modulePath == null) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + optionsLine
                                    + ": invalid module path in 'in="
                                    + rawPath
                                    + "'");
                }
            } else if (target == null && isTargetToken(tok)) {
                try {
                    target = IrTarget.parse(tok);
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + optionsLine + ": " + e.getMessage());
                }
            } else {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + optionsLine
                                + ": unexpected token '"
                                + tok
                                + "' in '"
                                + tier.label()
                                + "' block options");
            }
        }
        if (optLevels == null || optLevels.isEmpty()) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + optionsLine
                            + ": '"
                            + tier.label()
                            + "' block requires an optimization level on its first line (e.g. ';; "
                            + tier.label()
                            + " -O1 fn=f')");
        }
        if (target == null) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + optionsLine
                            + ": '"
                            + tier.label()
                            + "' block requires a target (e.g. fn=f, fn=Type.m, record=Vec, top-level, or module)");
        }

        String body = rawBody.stripTrailing();
        if (body.startsWith("\n")) {
            body = body.strip();
        }
        if (matchMode == BatestFile.IrMatchMode.REGEX) {
            body = rawBody.strip();
            validateRegex(body, sourceName, headerLine, tier.label());
        } else if (matchMode == BatestFile.IrMatchMode.CHECK) {
            body = rawBody.strip();
            IrAssertionChecker.validateCheckPredicates(body, sourceName, bodyStartLine);
        }
        return new BatestFile.IrExpectation(
                tier,
                optLevels,
                target,
                stage,
                modulePath,
                matchMode,
                body,
                headerLine,
                bodyStartLine,
                closeLine);
    }

    private static boolean isTargetToken(String tok) {
        return "top-level".equals(tok)
                || "module".equals(tok)
                || tok.startsWith("fn=")
                || tok.startsWith("class=")
                || tok.startsWith("record=")
                || tok.startsWith("interface=");
    }

    private record BabbleAttrs(
            boolean preamble, boolean session, String modulePath, boolean large) {}

    private static BabbleAttrs parseBabbleAttrs(
            List<String> tokens, String sourceName, int lineNum, boolean fileLevel) {
        boolean preamble = false;
        boolean session = false;
        String modulePath = null;
        boolean large = false;
        for (String tok : tokens) {
            if ("preamble".equals(tok)) {
                if (!fileLevel) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + lineNum
                                    + ": 'preamble' is only valid before the first '##' case heading");
                }
                if (preamble || modulePath != null) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": conflicting 'babble' attributes");
                }
                preamble = true;
            } else if ("session".equals(tok)) {
                if (fileLevel) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + lineNum
                                    + ": 'session' is only valid inside a '##' test case");
                }
                if (session || modulePath != null) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": conflicting 'babble' attributes");
                }
                session = true;
            } else if (tok.startsWith("module=")) {
                if (modulePath != null || preamble || session) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": conflicting 'babble' attributes");
                }
                String rawPath = unquote(tok.substring("module=".length()));
                modulePath = LogicalPaths.normalize(rawPath);
                if (modulePath == null) {
                    throw new IllegalArgumentException(
                            sourceName + ":" + lineNum + ": invalid module path '" + rawPath + "'");
                }
            } else if (tok.startsWith("large=")) {
                String reason = unquote(tok.substring("large=".length())).trim();
                if (reason.isEmpty()) {
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + lineNum
                                    + ": 'large=' requires a non-empty reason (e.g. large=\"stress test\")");
                }
                large = true;
            } else if ("large".equals(tok)) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + lineNum
                                + ": 'large' requires a reason (use large=\"<reason>\")");
            } else {
                throw new IllegalArgumentException(
                        sourceName + ":" + lineNum + ": unknown 'babble' attribute '" + tok + "'");
            }
        }
        return new BabbleAttrs(preamble, session, modulePath, large);
    }

    private static List<String> tokenizeInfo(String info, String sourceName, int lineNum) {
        List<String> tokens = new ArrayList<>();
        int i = 0;
        int n = info.length();
        while (i < n) {
            while (i < n && Character.isWhitespace(info.charAt(i))) {
                i++;
            }
            if (i >= n) {
                break;
            }
            StringBuilder tok = new StringBuilder();
            boolean inQuotes = false;
            while (i < n) {
                char c = info.charAt(i);
                if (c == '"') {
                    inQuotes = !inQuotes;
                    tok.append(c);
                    i++;
                } else if (!inQuotes && Character.isWhitespace(c)) {
                    break;
                } else {
                    tok.append(c);
                    i++;
                }
            }
            if (inQuotes) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + lineNum
                                + ": unclosed quoted attribute in block options");
            }
            tokens.add(tok.toString());
        }
        return tokens;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static void validateRegex(String pattern, String sourceName, int lineNum, String kind) {
        try {
            Pattern.compile(pattern, Pattern.MULTILINE | Pattern.DOTALL);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + lineNum
                            + ": invalid regular expression in '"
                            + kind
                            + " regex' block: "
                            + e.getDescription());
        }
    }

    private static void checkBudget(
            String sourceName,
            int lineNum,
            String label,
            String code,
            int maxChars,
            boolean allowLarge) {
        int len = BatestParser.codeLength(code);
        if (!allowLarge && len >= maxChars) {
            throw new IllegalArgumentException(
                    sourceName
                            + ":"
                            + lineNum
                            + ": "
                            + label
                            + " exceeds "
                            + maxChars
                            + " code characters ("
                            + len
                            + " chars, comments excluded): shrink it or add large=\"<reason>\"");
        }
    }

    private static final class CaseBuilder {
        final int index;
        final int line;
        final String name;
        final List<String> inputs = new ArrayList<>();
        final Map<String, String> caseModules = new LinkedHashMap<>();
        final List<BatestFile.IrExpectation> irExpectations = new ArrayList<>();
        final Set<String> seenIrKeys = new HashSet<>();
        final List<BatestFile.Equivalence> equivalences = new ArrayList<>();
        BatestFile.DiagnosticExpectation expectedDiagnostic;
        final List<BatestFile.StacktraceExpectation> stacktraceExpectations = new ArrayList<>();
        final Set<String> seenStacktraceKeys = new HashSet<>();
        boolean session;
        boolean allowLarge;

        /** The outcome blocks by kind ({@link #kindIndex}): unscoped, JVM-only, Wasm-only. */
        final BatestFile.TextExpectation[] unscoped = new BatestFile.TextExpectation[3];

        final BatestFile.TextExpectation[] jvmOnly = new BatestFile.TextExpectation[3];
        final BatestFile.TextExpectation[] wasmOnly = new BatestFile.TextExpectation[3];

        static int kindIndex(String kind) {
            return switch (kind) {
                case "stdout" -> 0;
                case "stderr" -> 1;
                default -> 2;
            };
        }

        static BatestFile.BackendExpectations scoped(BatestFile.TextExpectation[] blocks) {
            return new BatestFile.BackendExpectations(blocks[0], blocks[1], blocks[2]);
        }

        final Map<BatestEngine, String> skips = new EnumMap<>(BatestEngine.class);
        final Map<BatestEngine, String> fileSkips;

        CaseBuilder(int index, int line, String name, Map<BatestEngine, String> fileSkips) {
            this.index = index;
            this.line = line;
            this.name = name;
            this.fileSkips = fileSkips;
        }

        BatestFile.BatestCase build(String sourceName, boolean enforceBudgets) {
            BatestFile.TextExpectation expectedStdout =
                    unscoped[0] != null ? unscoped[0] : BatestFile.TextExpectation.EMPTY;
            BatestFile.TextExpectation expectedStderr =
                    unscoped[1] != null ? unscoped[1] : BatestFile.TextExpectation.EMPTY;
            BatestFile.TextExpectation expectedError = unscoped[2];
            boolean expectsAnyError =
                    expectedError != null
                            || jvmOnly[2] != null
                            || wasmOnly[2] != null
                            || (expectedDiagnostic != null
                                    && !expectedDiagnostic.expectsWarningOnly())
                            || !stacktraceExpectations.isEmpty();
            if (inputs.isEmpty()) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + line
                                + ": case '"
                                + name
                                + "' is missing a 'babble' code block");
            }
            if (session && !equivalences.isEmpty()) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + equivalences.get(0).headerLine()
                                + ": 'babble equivalent' blocks are not supported on 'babble"
                                + " session' cases");
            }
            if (session && !irExpectations.isEmpty()) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + irExpectations.get(0).headerLine()
                                + ": IR golden blocks are not supported on 'babble session' cases");
            }
            int len = BatestParser.codeLength(String.join("\n", inputs));
            if (enforceBudgets && !allowLarge && len >= BatestParser.MAX_CASE_CODE_CHARS) {
                throw new IllegalArgumentException(
                        sourceName
                                + ":"
                                + line
                                + ": case '"
                                + name
                                + "' exceeds "
                                + BatestParser.MAX_CASE_CODE_CHARS
                                + " code characters ("
                                + len
                                + " chars, comments excluded): split it or add large=\"<reason>\"");
            }
            if ((sourceName.startsWith("compiler/") || sourceName.contains("/compiler/"))
                    && !expectsAnyError
                    && !session) {
                boolean hasHirO0 = false;
                boolean hasHirO1 = false;
                boolean hasHirO2 = false;
                for (BatestFile.IrExpectation ir : irExpectations) {
                    if (ir.tier() == IrTier.HIR || ir.tier() == IrTier.JVM) {
                        if (ir.appliesTo(0)) hasHirO0 = true;
                        if (ir.appliesTo(1)) hasHirO1 = true;
                        if (ir.appliesTo(2)) hasHirO2 = true;
                    }
                }
                for (BatestFile.Equivalence eq : equivalences) {
                    if (eq.appliesTo(0)) hasHirO0 = true;
                    if (eq.appliesTo(1)) hasHirO1 = true;
                    if (eq.appliesTo(2)) hasHirO2 = true;
                }
                if (!hasHirO0 || !hasHirO1 || !hasHirO2) {
                    List<String> missing = new ArrayList<>();
                    if (!hasHirO0) missing.add("hir -O0");
                    if (!hasHirO1) missing.add("hir -O1");
                    if (!hasHirO2) missing.add("hir -O2");
                    throw new IllegalArgumentException(
                            sourceName
                                    + ":"
                                    + line
                                    + ": compiler case '"
                                    + name
                                    + "' is missing required IR assertion(s): "
                                    + String.join(", ", missing)
                                    + " (a 'hir' or 'jvm' block or a 'babble equivalent' block"
                                    + " applying to each level)");
                }
            }
            String combinedSummary =
                    summarizeExpected(expectedStderr, expectedStdout, expectedError);
            return new BatestFile.BatestCase(
                    index,
                    line,
                    name,
                    BatestFile.Format.V2,
                    inputs,
                    session,
                    caseModules,
                    combinedSummary,
                    expectedStdout,
                    expectedStderr,
                    expectedError,
                    irExpectations,
                    scoped(jvmOnly),
                    scoped(wasmOnly),
                    equivalences,
                    expectedDiagnostic,
                    stacktraceExpectations,
                    skips);
        }

        private static String summarizeExpected(
                BatestFile.TextExpectation stderr,
                BatestFile.TextExpectation stdout,
                BatestFile.TextExpectation error) {
            StringBuilder sb = new StringBuilder();
            if (!stderr.text().isEmpty()) {
                sb.append(stderr.text());
            }
            if (!stdout.text().isEmpty()) {
                if (!sb.isEmpty()) sb.append('\n');
                sb.append(stdout.text());
            }
            if (error != null && !error.text().isEmpty()) {
                if (!sb.isEmpty()) sb.append('\n');
                sb.append(error.text());
            }
            return sb.toString();
        }
    }
}
