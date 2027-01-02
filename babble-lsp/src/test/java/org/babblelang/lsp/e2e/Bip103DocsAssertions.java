package org.babblelang.lsp.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.script.ScriptException;
import org.babblelang.format.Formatter;

/**
 * Package-private {@code BIP103} documentation hygiene, banner-leak, punctuation, hover, {@code
 * signatureHelp}, formatter-idempotence, and physical-LOC ceiling assertion engine shared by {@link
 * Bip103DocsE2EHarness} and all persisted {@code babble-lsp} E2E documentation suites.
 */
final class Bip103DocsAssertions {
    private static final Set<String> IGNORED_WALK_DIRS =
            Set.of("target", ".git", ".m2", "node_modules", "dist", ".lake");

    private static final Pattern BANNER_LINE_RE =
            Pattern.compile(
                    "^\\s*(?:[-=*_]{3,}(?:\\s+.*)?|---\\s+.*|.*\\s+---|"
                            + "(?:Internal\\s+)?Layer\\s+\\d+\\s*:.*|"
                            + "fdlibm\\s+\\S*\\.c\\b.*|#@.*)",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern RAW_DOC_DELIM_RE = Pattern.compile("/\\*\\*|\\*/");
    private static final Pattern HEADING_LINE_RE = Pattern.compile("^\\s*#{1,6}(?:\\s|$)");
    private static final Pattern INLINE_CODE_RE = Pattern.compile("``[^`\\n]+``|`[^`\\n]+`");
    private static final Pattern URL_RE = Pattern.compile("(?:https?|file|babble-std)://\\S+");
    private static final Pattern FORBIDDEN_TAG_RE =
            Pattern.compile("@(?:param|returns?|throws)\\b");
    private static final Pattern BAD_PUNCT_RE =
            Pattern.compile("[A-Za-z0-9_)\\]>\"'][ \\t]+[:;](?=\\s|$|[A-Za-z0-9_`\"'(\\[])");
    private static final Pattern BULLET_AFTER_SENTENCE_RE =
            Pattern.compile("[.!?:]\\s+[-*]\\s+\\S");

    private static final Set<String> SURVEYED_LEAKED_HEADINGS =
            Set.of(
                    "ascii and whitespace character predicates (zero unicode table overhead)",
                    "ascii character classification",
                    "utf-8 encoding and decoding",
                    "utf-8 encoding & decoding",
                    "safe nothrow scalar parsers (t?)",
                    "safe nothrow scalar parsers",
                    "splitting, trimming, affixes, and tabs",
                    "splitting, trimming, affixes & tabs",
                    "formatting and string utilities",
                    "formatting & padding",
                    "hexadecimal codec",
                    "standard rfc 4648 base64 codec",
                    "rfc 4648 §5 url-safe base64 codec (`-`/`_`, optional `=` padding, bip104-i2)",
                    "rfc 4648 §5 url-safe base64 codec",
                    "constants",
                    "elementary functions",
                    "elementary functions (strictmath for bit-exact fdlibm determinism)",
                    "rounding, ordering, and interpolation",
                    "rounding, ordering, clamping & interpolation",
                    "integer division, alignment, and bit helpers",
                    "integer division, alignment & bit manipulation",
                    "classification and bit intrinsics",
                    "floating-point classification & ieee-754 bit reinterpretation",
                    "core collection types",
                    "collection factories",
                    "richer collection structures",
                    "collection algorithms",
                    "statically acyclic core collection implementations",
                    "portable constructors (parity across portable and jvm overlays)",
                    "richer portable structures",
                    "collection & array algorithms",
                    "linkedhashmap uses colhash.linkedhashmap so insertion-only get stays read-only and subtypes map, bip106-d8)",
                    "constructors matching portable std/collections.ba",
                    "richer portable structures (shared with portable std/collections.ba)",
                    "collection & array algorithms (shared with portable std/collections.ba)",
                    "public constants",
                    "public bip056 symbolic enums & bip082 flag enums",
                    "public bip056 symbolic enums",
                    "public records",
                    "error & frame metadata types",
                    "error & frame records",
                    "dictionaries",
                    "utilities",
                    "level & frame helpers",
                    "one-shot compression & decompression",
                    "streaming decoder & encoder",
                    "magic numbers & frame limits",
                    "block & literal limits",
                    "rfc 8878 magic numbers (32-bit unsigned hex literals, bip069-d8)",
                    "codec limits",
                    "lsp completionitemkind constants",
                    "language features",
                    "canonical singleton primitives",
                    "canonical singleton primitives (concrete immutable records, deeply const)",
                    "player physics constants",
                    "player physics constants (doom units, 35 hz tic rate)",
                    "normalized doom key codes",
                    "normalized doom key codes shared between js hosts and babble",
                    "value kinds",
                    "value kind tags",
                    "control-flow signals",
                    "numeric promotion ranks",
                    "materials",
                    "signed distance fields",
                    "material fields");

    private Bip103DocsAssertions() {}

    static String extractHoverDocSection(String hoverMarkdown) {
        if (hoverMarkdown == null) {
            return "";
        }
        String sep = "\n\n---\n\n";
        int idx = hoverMarkdown.indexOf(sep);
        if (idx >= 0) {
            return hoverMarkdown.substring(idx + sep.length()).trim();
        }
        String fallback = "\n---\n";
        int idx2 = hoverMarkdown.indexOf(fallback);
        return idx2 >= 0 ? hoverMarkdown.substring(idx2 + fallback.length()).trim() : "";
    }

    static String firstParagraphSummary(String docMarkdown) {
        if (docMarkdown == null || docMarkdown.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        boolean started = false;
        for (String line : docMarkdown.split("\\R", -1)) {
            String trimmed = line.trim();
            if (!started && trimmed.startsWith("> **Deprecated")) {
                continue;
            }
            if (trimmed.isEmpty() || trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                if (started) {
                    break;
                }
                continue;
            }
            if (started) {
                sb.append(' ');
            }
            sb.append(trimmed);
            started = true;
        }
        return sb.toString();
    }

    static String stripFencedCodeBlocks(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(markdown.length());
        char fenceChar = 0;
        int fenceLen = 0;
        for (String line : markdown.split("\\R", -1)) {
            String trimmed = line.stripLeading();
            int run = leadingFenceRun(trimmed);
            if (fenceChar == 0) {
                if (run >= 3) {
                    fenceChar = trimmed.charAt(0);
                    fenceLen = run;
                } else {
                    out.append(line).append('\n');
                }
            } else if (run >= fenceLen
                    && trimmed.charAt(0) == fenceChar
                    && trimmed.substring(run).isBlank()) {
                fenceChar = 0;
                fenceLen = 0;
            }
        }
        return out.toString();
    }

    private static int leadingFenceRun(String s) {
        if (s.isEmpty() || (s.charAt(0) != '`' && s.charAt(0) != '~')) {
            return 0;
        }
        char c = s.charAt(0);
        int n = 0;
        while (n < s.length() && s.charAt(n) == c) {
            n++;
        }
        return n;
    }

    static String assertPunctuationAndNoLegacyTags(String context, String text) {
        assertNotNull(text, context + ": doc text must not be null");
        assertFalse(text.isBlank(), context + ": doc text must not be blank");
        for (String line : stripFencedCodeBlocks(text).split("\\R", -1)) {
            if (line.isBlank()) {
                continue;
            }
            assertFalse(
                    RAW_DOC_DELIM_RE.matcher(line).find(),
                    context + ": raw /** or */ delimiter in doc line: " + line);
            assertFalse(
                    HEADING_LINE_RE.matcher(line).find(),
                    context + ": raw Markdown #/## heading delimiter in doc line: " + line);
            String scrubbed = stripInlineCodeAndUrls(line);
            assertFalse(
                    FORBIDDEN_TAG_RE.matcher(scrubbed).find(),
                    context + ": forbidden @param/@return/@returns/@throws tag in: " + line);
            assertFalse(
                    BAD_PUNCT_RE.matcher(scrubbed).find(),
                    context + ": space before colon or semicolon in prose: " + line);
        }
        return text;
    }

    static String assertCleanBip103Summary(String context, String summary) {
        return assertCleanDoc(context, summary, true);
    }

    static String assertCleanBip103Doc(String context, String docMarkdown) {
        return assertCleanDoc(context, docMarkdown, false);
    }

    private static String assertCleanDoc(String context, String text, boolean isSummary) {
        assertPunctuationAndNoLegacyTags(context, text);
        if (isSummary) {
            assertFalse(
                    text.contains("\n") || text.contains("\r"),
                    context + ": MCP summary must be a single paragraph line: " + text);
            assertFalse(
                    text.contains("```") || text.contains("~~~"),
                    context + ": code fence leaked into summary: " + text);
            String trimmed = text.trim();
            assertFalse(
                    trimmed.startsWith("- ") || trimmed.startsWith("* "),
                    context + ": leading bullet leaked into summary: " + text);
        }
        for (String line : stripFencedCodeBlocks(text).split("\\R", -1)) {
            if (line.isBlank()) {
                continue;
            }
            assertFalse(
                    BANNER_LINE_RE.matcher(line).matches(),
                    context + ": leaked section banner or internal tag in doc: " + line);
            assertFalse(
                    SURVEYED_LEAKED_HEADINGS.contains(normalizeHeadingKey(line)),
                    context + ": leaked bare group heading in doc: " + line);
        }
        if (isSummary) {
            assertFalse(
                    BULLET_AFTER_SENTENCE_RE.matcher(stripInlineCodeAndUrls(text)).find(),
                    context + ": bullet list bled into opening summary paragraph: " + text);
        }
        return text;
    }

    private static String stripInlineCodeAndUrls(String s) {
        return URL_RE.matcher(INLINE_CODE_RE.matcher(s).replaceAll("CODE")).replaceAll("URL");
    }

    private static String normalizeHeadingKey(String line) {
        String key = line.trim().toLowerCase(Locale.ROOT);
        while (key.endsWith(":") || key.endsWith(".")) {
            key = key.substring(0, key.length() - 1).trim();
        }
        return key;
    }

    static String assertHoverHasParameters(
            String context, String hoverMarkdown, List<String> paramNames) {
        String doc = extractHoverDocSection(hoverMarkdown);
        assertCleanBip103Doc(context + " hover", doc);
        assertTrue(
                doc.contains("**Parameters:**"),
                context + ": missing **Parameters:** section in hover:\n" + hoverMarkdown);
        for (String param : paramNames) {
            String bullet = "\n- `" + param + "`: ";
            int at = doc.indexOf(bullet);
            assertTrue(
                    at >= 0,
                    context + ": missing parameter `" + param + "` in hover:\n" + hoverMarkdown);
            int after = at + bullet.length();
            int nl = doc.indexOf('\n', after);
            String desc = (nl >= 0 ? doc.substring(after, nl) : doc.substring(after)).trim();
            assertFalse(desc.isEmpty(), context + ": blank parameter doc for `" + param + "`");
        }
        return doc;
    }

    static String assertHoverHasReturns(String context, String hoverMarkdown) {
        String doc = extractHoverDocSection(hoverMarkdown);
        assertCleanBip103Doc(context + " hover", doc);
        String marker = "**Returns:** ";
        int at = doc.indexOf(marker);
        assertTrue(at >= 0, context + ": missing **Returns:** section in hover:\n" + hoverMarkdown);
        assertFalse(
                doc.substring(at + marker.length()).trim().isEmpty(),
                context + ": blank **Returns:** description in hover");
        return doc;
    }

    static Map<String, Object> assertSignatureHelpHasParameters(
            String context,
            Map<String, Object> sigHelp,
            int expectedActiveParam,
            boolean requireParamDoc) {
        assertNotNull(sigHelp, context + ": signatureHelp response must not be null");
        List<Map<String, Object>> signatures = extractMapList(sigHelp.get("signatures"));
        assertFalse(signatures.isEmpty(), context + ": signatureHelp has empty signatures list");

        Object activeParamObj = sigHelp.get("activeParameter");
        assertTrue(
                activeParamObj instanceof Number,
                context + ": missing numeric activeParameter in signatureHelp: " + sigHelp);
        assertEquals(
                expectedActiveParam,
                ((Number) activeParamObj).intValue(),
                context + ": unexpected activeParameter in signatureHelp: " + sigHelp);

        int activeSig = sigHelp.get("activeSignature") instanceof Number n ? n.intValue() : 0;
        if (activeSig < 0 || activeSig >= signatures.size()) {
            activeSig = 0;
        }
        List<Integer> candidateOrder = new ArrayList<>(signatures.size());
        candidateOrder.add(activeSig);
        for (int i = 0; i < signatures.size(); i++) {
            if (i != activeSig) {
                candidateOrder.add(i);
            }
        }
        String lastFailure = "";
        for (int idx : candidateOrder) {
            Map<String, Object> sig = signatures.get(idx);
            String sigDoc = extractMarkdownValue(sig.get("documentation"));
            if (sigDoc.isBlank()) {
                lastFailure = "blank signature documentation on arm " + idx;
                continue;
            }
            assertCleanBip103Doc(context + " signature[" + idx + "]", sigDoc);
            List<Map<String, Object>> params = extractMapList(sig.get("parameters"));
            if (expectedActiveParam < 0 || expectedActiveParam >= params.size()) {
                lastFailure = "expectedActiveParam out of bounds on arm " + idx;
                continue;
            }
            if (requireParamDoc) {
                String paramDoc =
                        extractMarkdownValue(params.get(expectedActiveParam).get("documentation"));
                if (paramDoc.isBlank()) {
                    lastFailure = "blank param[" + expectedActiveParam + "] doc on arm " + idx;
                    continue;
                }
                assertCleanBip103Doc(
                        context + " signature[" + idx + "].param[" + expectedActiveParam + "]",
                        paramDoc);
            }
            return sigHelp;
        }
        fail(context + ": signatureHelp validation failed (" + lastFailure + "): " + sigHelp);
        return sigHelp;
    }

    static String assertDiskModuleHeaderClean(Path diskFile) {
        assertTrue(Files.isRegularFile(diskFile), "Expected .ba file on disk: " + diskFile);
        String source;
        try {
            source = Files.readString(diskFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed reading " + diskFile, e);
        }
        String[] lines = source.split("\\R", -1);
        int i = (lines.length > 0 && lines[0].startsWith("#!")) ? 1 : 0;
        while (i < lines.length
                && (lines[i].isBlank() || lines[i].stripLeading().startsWith("#@"))) {
            i++;
        }
        if (i >= lines.length || !lines[i].stripLeading().startsWith("#")) {
            fail(diskFile + ": missing top-of-file BIP103-D2 module header comment");
        }
        List<String> headerLines = new ArrayList<>();
        while (i < lines.length) {
            String trimmedLeft = lines[i].stripLeading();
            if (trimmedLeft.startsWith("#@")) {
                break;
            }
            if (trimmedLeft.startsWith("#(")) {
                i = consumeBlockComment(lines, i, trimmedLeft.substring(2), headerLines);
                continue;
            }
            if (trimmedLeft.startsWith("# ")) {
                headerLines.add(trimmedLeft.substring(2).stripTrailing());
                i++;
            } else if (trimmedLeft.startsWith("#")) {
                headerLines.add(trimmedLeft.substring(1).stripTrailing());
                i++;
            } else {
                break;
            }
        }
        if (i < lines.length && !lines[i].isBlank()) {
            fail(
                    diskFile
                            + ": top-of-file comment is not followed by a blank line "
                            + "(attaches to first declaration instead of moduleDoc)");
        }
        String fullHeader = String.join("\n", headerLines).trim();
        assertCleanBip103Summary(
                diskFile + " moduleHeader summary", firstParagraphSummary(fullHeader));
        assertCleanBip103Doc(diskFile + " moduleHeader", fullHeader);
        return fullHeader;
    }

    private static int consumeBlockComment(
            String[] lines, int startIdx, String restFirst, List<String> out) {
        int close = restFirst.indexOf("#)");
        if (close >= 0) {
            out.add(restFirst.substring(0, close).trim());
            return startIdx + 1;
        }
        if (!restFirst.isBlank()) {
            out.add(restFirst.stripTrailing());
        }
        int i = startIdx + 1;
        while (i < lines.length) {
            int endIdx = lines[i].indexOf("#)");
            if (endIdx >= 0) {
                String beforeClose = lines[i].substring(0, endIdx).trim();
                if (!beforeClose.isEmpty()) {
                    out.add(beforeClose);
                }
                return i + 1;
            }
            out.add(lines[i].stripTrailing());
            i++;
        }
        return i;
    }

    static void assertFormattedClean(ConcurrentHashMap<Path, Boolean> cache, Path... paths) {
        for (Path rootOrFile : paths) {
            Path norm = rootOrFile.toAbsolutePath().normalize();
            assertTrue(Files.exists(norm), "Expected path to exist for format check: " + norm);
            if (Files.isRegularFile(norm)) {
                verifySingleFileFormatted(cache, norm);
            } else {
                List<Path> baFiles;
                try (Stream<Path> walk = Files.walk(norm)) {
                    baFiles =
                            walk.filter(Files::isRegularFile)
                                    .filter(p -> p.getFileName().toString().endsWith(".ba"))
                                    .filter(p -> !hasIgnoredWalkComponent(norm, p))
                                    .sorted(Comparator.naturalOrder())
                                    .toList();
                } catch (IOException e) {
                    throw new UncheckedIOException("Failed walking " + norm, e);
                }
                assertFalse(baFiles.isEmpty(), "Expected >= 1 .ba file under " + norm);
                for (Path ba : baFiles) {
                    verifySingleFileFormatted(cache, ba);
                }
            }
        }
    }

    private static void verifySingleFileFormatted(
            ConcurrentHashMap<Path, Boolean> cache, Path norm) {
        if (Boolean.TRUE.equals(cache.get(norm))) {
            return;
        }
        String original;
        try {
            original = Files.readString(norm, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed reading " + norm, e);
        }
        String formatted;
        try {
            formatted = Formatter.format(original, norm.toString());
        } catch (ScriptException | RuntimeException e) {
            fail("Formatter failed on " + norm + ": " + e.getMessage());
            return;
        }
        if (!original.equals(formatted)) {
            fail("Unformatted Babble file (Formatter.format differs from disk): " + norm);
        }
        assertFalse(
                formatted.lines().anyMatch(l -> l.endsWith(" ") || l.contains("\t")),
                "Formatted output has trailing space or tab in " + norm);
        cache.put(norm, Boolean.TRUE);
    }

    private static boolean hasIgnoredWalkComponent(Path base, Path candidate) {
        for (Path part : base.relativize(candidate)) {
            if (IGNORED_WALK_DIRS.contains(part.toString())) {
                return true;
            }
        }
        return false;
    }

    static long physicalLoc(Path path) {
        Path norm = path.toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(norm), "Expected regular file for LOC check: " + norm);
        try (Stream<String> lines = Files.lines(norm, StandardCharsets.UTF_8)) {
            return lines.count();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed counting lines in " + norm, e);
        }
    }

    static long assertPhysicalLocAtMost(Path path, int maxLoc) {
        long loc = physicalLoc(path);
        assertTrue(
                loc <= maxLoc,
                "File exceeds " + maxLoc + " physical-LOC limit (" + loc + " LOC): " + path);
        return loc;
    }

    static void assertAllProductionBaFilesUnderHardCeiling(Path workspaceRoot, int maxLoc) {
        List<Path> mainRoots = new ArrayList<>();
        Path directMain = workspaceRoot.resolve("src/main");
        if (Files.isDirectory(directMain)) {
            mainRoots.add(directMain);
        }
        try (Stream<Path> children = Files.list(workspaceRoot)) {
            children.filter(Files::isDirectory)
                    .filter(d -> d.getFileName().toString().startsWith("babble-"))
                    .map(d -> d.resolve("src/main"))
                    .filter(Files::isDirectory)
                    .sorted(Comparator.naturalOrder())
                    .forEach(mainRoots::add);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed listing workspaceRoot " + workspaceRoot, e);
        }
        assertFalse(
                mainRoots.isEmpty(),
                "Expected >= 1 babble-*/src/main directory under " + workspaceRoot);
        int checked = 0;
        for (Path mainRoot : mainRoots) {
            List<Path> baFiles;
            try (Stream<Path> walk = Files.walk(mainRoot)) {
                baFiles =
                        walk.filter(Files::isRegularFile)
                                .filter(p -> p.getFileName().toString().endsWith(".ba"))
                                .sorted(Comparator.naturalOrder())
                                .toList();
            } catch (IOException e) {
                throw new UncheckedIOException("Failed walking " + mainRoot, e);
            }
            for (Path ba : baFiles) {
                assertPhysicalLocAtMost(ba, maxLoc);
                checked++;
            }
        }
        assertTrue(checked > 0, "Expected >= 1 production .ba file under babble-*/src/main");
    }

    static String extractMarkdownValue(Object docObj) {
        if (docObj == null) {
            return "";
        }
        if (docObj instanceof String s) {
            return s;
        }
        if (docObj instanceof Map<?, ?> m) {
            Object v = m.get("value");
            return v != null ? String.valueOf(v) : "";
        }
        return String.valueOf(docObj);
    }

    static List<Map<String, Object>> extractMapList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                @SuppressWarnings("unchecked")
                Map<String, Object> cast = (Map<String, Object>) m;
                out.add(cast);
            }
        }
        return out;
    }

    private static final Pattern QUOTED_KEYWORD_RE = Pattern.compile("\"([a-z0-9_]+)\"");
    private static final Pattern DOUBLE_QUOTED_STRING_RE =
            Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"");
    private static final Set<String> BABBLEBABBLE_HOST_BRIDGES =
            Set.of(
                    "jvm_bridge.ba",
                    "jvm_cli.ba",
                    "wasm_playground.ba",
                    "wasm_raytracer.ba",
                    "wasm_doom.ba");

    static final List<String> BANNER_AUDIT_TARGETS =
            List.of(
                    "babble-zstd/src/main/babble/zstd/zstd.ba",
                    "babble-zstd/src/main/babble/zstd/common.ba",
                    "babble-lsp/src/main/babble/babblelsp/type_lite.ba",
                    "babble-lsp/src/main/babble/babblelsp/protocol.ba",
                    "babble-syntax/src/main/babble/babble/types/model.ba",
                    "examples/doom/play/types.ba",
                    "examples/doom/ui/game.ba",
                    "examples/babblebabble/src/main/babble/babblebabble/values.ba",
                    "examples/babblebabble/guest/raytracer.ba",
                    "babble-core/src/main/resources/org/babblelang/std/text.ba",
                    "babble-core/src/main/resources/org/babblelang/std/math.ba",
                    "babble-core/src/main/resources/org/babblelang/std/math.jvm.ba",
                    "babble-core/src/main/resources/org/babblelang/std/collections.ba",
                    "babble-core/src/main/resources/org/babblelang/std/collections.jvm.ba",
                    "babble-core/src/main/resources/org/babblelang/std/json.ba",
                    "babble-llm/src/main/babble/llm/gpu_attn.ba",
                    "babble-zstd/src/main/babble/zstd/decode.ba",
                    "babble-lsp/src/main/babble/babblelsp/features/docs.ba");

    static final List<String> CEILING_WATCH_FILES =
            List.of(
                    "babble-syntax/src/main/babble/babble/capabilities/cap_check.ba",
                    "babble-syntax/src/main/babble/babble/effects/effect_checker.ba",
                    "babble-llm/src/main/babble/llm/nemochonk.ba",
                    "babble-syntax/src/main/babble/babble/types/checker.ba",
                    "babble-syntax/src/main/babble/babble/effects/effect_bounds.ba",
                    "babble-lsp/src/main/babble/babblelsp/index.ba",
                    "babble-core/src/main/resources/org/babblelang/std/text.ba");

    static final List<String> LIVE_PUNCTUATION_MODULES =
            List.of(
                    "babble-core/src/main/resources/org/babblelang/std/json.ba",
                    "babble-core/src/main/resources/org/babblelang/std/binary.ba",
                    "babble-syntax/src/main/babble/babble/format/formatter.ba",
                    "babble-syntax/src/main/babble/babble/syntax/trivia.ba",
                    "babble-lsp/src/main/babble/babblelsp/type_lite.ba",
                    "babble-lsp/src/main/babble/babblelsp/features/docs.ba",
                    "babble-zstd/src/main/babble/zstd/decode.ba",
                    "babble-llm/src/main/babble/llm/gpu_attn.ba",
                    "examples/raytracer/core/geometry/sdf.ba",
                    "examples/doom/math/tables.ba",
                    "examples/babblebabble/src/main/babble/playground/zip.ba");

    static final List<String> DOGFOOD_ENTRY_MODULES =
            List.of(
                    "babble-syntax/src/main/babble/babble/format/formatter.ba",
                    "babble-syntax/src/main/babble/babble/types/api.ba",
                    "babble-lsp/src/main/babble/babblelsp/server.ba",
                    "babble-zstd/src/main/babble/zstd/zstd.ba",
                    "babble-llm/src/main/babble/llm/model.ba",
                    "examples/raytracer/scenes/registry.ba",
                    "examples/doom/ui/game.ba",
                    "examples/babblebabble/src/main/babble/babblebabble/api.ba");

    static void assertLiveModulesPunctuationClean(Bip103DocsE2EHarness h) {
        int checked = 0;
        for (String rel : LIVE_PUNCTUATION_MODULES) {
            assertPunctuationAndNoLegacyTags(rel + " header", h.assertModuleHeaderOnDisk(rel));
            checked++;
            for (Map<String, Object> sym : h.mcpOutline(rel)) {
                if (sym.get("doc") instanceof String doc && !doc.isBlank()) {
                    assertPunctuationAndNoLegacyTags(rel + "#" + sym.get("name"), doc);
                    checked++;
                }
                for (Map<String, Object> child : extractMapList(sym.get("children"))) {
                    if (child.get("doc") instanceof String cdoc && !cdoc.isBlank()) {
                        assertPunctuationAndNoLegacyTags(
                                rel + "#" + sym.get("name") + "." + child.get("name"), cdoc);
                        checked++;
                    }
                }
            }
        }
        assertTrue(checked >= 100, "Expected >= 100 live doc comments checked, got " + checked);
    }

    static void assertStdTextUtf8LengthProvenanceSynced(Path repoRoot) {
        Path textBa = repoRoot.resolve("babble-core/src/main/resources/org/babblelang/std/text.ba");
        Path batest =
                repoRoot.resolve(
                        "babble-tests/src/test/batest/diagnostics/syntax_and_hints.batest.md");
        String[] lines = readUtf8(textBa).split("\\R", -1);
        int startLine = -1;
        int endLine = -1;
        for (int i = 0; i < lines.length; i++) {
            if (startLine < 0 && lines[i].startsWith("export def utf8Length")) {
                startLine = i + 1;
            } else if (startLine > 0 && lines[i].equals(")")) {
                endLine = i + 1;
                break;
            }
        }
        assertTrue(startLine > 0 && endLine > startLine, "Could not locate utf8Length in text.ba");
        String golden = readUtf8(batest);
        assertTrue(golden.contains("::: std/text:" + startLine + ":1"));
        assertTrue(golden.contains(startLine + " | | export def utf8Length"));
        assertTrue(golden.contains(endLine + " | | )"));
    }

    static void assertRepositoryCommentLandminesClean(Path repoRoot) {
        Path stdDir = repoRoot.resolve("babble-core/src/main/resources/org/babblelang/std");
        Path internalDir = stdDir.resolve("internal");
        List<Path> publicStdFiles;
        try (Stream<Path> walk = Files.walk(stdDir)) {
            publicStdFiles =
                    walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".ba"))
                            .filter(p -> !p.startsWith(internalDir))
                            .sorted(Comparator.naturalOrder())
                            .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed walking " + stdDir, e);
        }
        for (Path p : publicStdFiles) {
            for (String line : readUtf8(p).split("\\R", -1)) {
                int hash = line.indexOf('#');
                if (hash >= 0 && line.substring(hash).contains("import(\"std/")) {
                    fail("Forbidden literal import(\"std/...\") inside public std comment: " + p);
                }
            }
        }

        Path bbDir = repoRoot.resolve("examples/babblebabble/src/main/babble/babblebabble");
        List<Path> bbFiles;
        try (Stream<Path> list = Files.list(bbDir)) {
            bbFiles =
                    list.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".ba"))
                            .filter(p ->
                                    !BABBLEBABBLE_HOST_BRIDGES.contains(p.getFileName().toString()))
                            .sorted(Comparator.naturalOrder())
                            .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("Failed listing " + bbDir, e);
        }
        for (Path p : bbFiles) {
            for (String line : readUtf8(p).split("\\R", -1)) {
                if (line.trim().startsWith("#")) {
                    continue;
                }
                String scrubbed = DOUBLE_QUOTED_STRING_RE.matcher(line).replaceAll("\"\"");
                assertFalse(
                        scrubbed.contains("java.")
                                || scrubbed.contains("javax.")
                                || scrubbed.contains("axiom wasm."),
                        "Forbidden host reference in portable babblebabble (" + p + "): " + line);
            }
        }

        String tokenSrc =
                readUtf8(repoRoot.resolve("babble-syntax/src/main/babble/babble/syntax/token.ba"));
        int lkStart = tokenSrc.indexOf("export def lookupKeyword");
        int lkEnd = tokenSrc.indexOf("else (TokenKind.TK_ID)", lkStart);
        assertTrue(lkStart >= 0 && lkEnd > lkStart);
        for (String line : tokenSrc.substring(lkStart, lkEnd).split("\\R", -1)) {
            String scrubbed = DOUBLE_QUOTED_STRING_RE.matcher(line).replaceAll("\"\"");
            if (scrubbed.indexOf('#') >= 0) {
                int rawHash = line.lastIndexOf('#');
                String commentTail = rawHash >= 0 ? line.substring(rawHash) : "";
                assertFalse(QUOTED_KEYWORD_RE.matcher(commentTail).find(), line);
            }
        }

        assertFirstOccurrenceStartsDeclaration(
                repoRoot.resolve("babble-syntax/src/main/babble/babble/types/builtins.ba"),
                "export def builtinMembers");
        assertFirstOccurrenceStartsDeclaration(
                repoRoot.resolve("babble-syntax/src/main/babble/babble/effects/effect_builtins.ba"),
                "export def builtinMemberEffect");
    }

    private static void assertFirstOccurrenceStartsDeclaration(Path file, String marker) {
        String src = readUtf8(file);
        int idx = src.indexOf(marker);
        assertTrue(idx >= 0 && (idx == 0 || src.charAt(idx - 1) == '\n'), file.toString());
    }

    private static String readUtf8(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed reading " + path, e);
        }
    }
}
