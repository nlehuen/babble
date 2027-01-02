package org.babblelang.lsp.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import org.babblelang.lsp.JsonRpcTransport;
import org.babblelang.lsp.LspMain;

/**
 * Reusable in-process opaque-box {@code BIP103} documentation E2E harness for {@code babble-lsp}.
 *
 * <p>Drives {@link LspMain#run} over thread-affinity-free in-memory byte queues ({@code --stdio
 * --no-debounce} {@code Content-Length}-framed LSP 3.17 JSON-RPC and {@code --mcp --no-debounce}
 * {@code NDJSON}-framed MCP JSON-RPC), plus in-process formatter and physical-LOC ceiling checks,
 * without shelling out to {@code babble-cli} or writing probe files into the repository tree.
 */
public final class Bip103DocsE2EHarness implements AutoCloseable {
    public static final int HARD_MAX_LOC = 2_000;
    public static final int SOFT_MAX_LOC = 1_250;

    public static final List<String> IN_SCOPE_FORMAT_ROOTS =
            List.of(
                    "babble-core/src/main/resources/org/babblelang/std",
                    "babble-tests/src/test/babble/std/host_capabilities_test.ba",
                    "babble-syntax/src/main/babble",
                    "babble-lsp/src/main/babble",
                    "babble-zstd/src",
                    "babble-llm/src",
                    "examples/raytracer",
                    "examples/doom",
                    "examples/babblebabble");

    private static final class RepoHolder {
        static final Bip103DocsE2EHarness INSTANCE = createSharedRepoInstance();

        private static Bip103DocsE2EHarness createSharedRepoInstance() {
            Bip103DocsE2EHarness h = new Bip103DocsE2EHarness(resolveRepoRoot(), true);
            Runtime.getRuntime()
                    .addShutdownHook(
                            new Thread(h::shutdownInternal, "bip103-e2e-repo-harness-shutdown"));
            return h;
        }
    }

    private final Path workspaceRoot;
    private final boolean sharedSingleton;
    private final Object lspLock = new Object();
    private final Object mcpLock = new Object();
    private final AtomicInteger virtualSeq = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final ConcurrentHashMap<String, List<Map<String, Object>>> outlineCache =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Path, Boolean> formatCheckCache = new ConcurrentHashMap<>();
    private final LspWireSession lspSession;
    private final McpWireSession mcpSession;

    private Bip103DocsE2EHarness(Path workspaceRoot, boolean sharedSingleton) {
        this.workspaceRoot = workspaceRoot.toAbsolutePath().normalize();
        this.sharedSingleton = sharedSingleton;
        this.lspSession = new LspWireSession(this.workspaceRoot);
        this.mcpSession = new McpWireSession(this.workspaceRoot);
    }

    /** Resolves the Babble monorepo root whether Surefire runs from {@code babble-lsp} or root. */
    public static Path resolveRepoRoot() {
        String prop = System.getProperty("babble.repoRoot");
        if (prop != null && !prop.isBlank()) {
            Path p = Path.of(prop).toAbsolutePath().normalize();
            if (isBabbleRepoRoot(p)) {
                return p;
            }
        }
        for (Path cur = Path.of("").toAbsolutePath().normalize();
                cur != null;
                cur = cur.getParent()) {
            if (isBabbleRepoRoot(cur)) {
                return cur;
            }
        }
        fail("Unable to locate Babble repository root from " + Path.of("").toAbsolutePath());
        return Path.of("");
    }

    private static boolean isBabbleRepoRoot(Path dir) {
        return Files.isRegularFile(dir.resolve("pom.xml"))
                && Files.isDirectory(dir.resolve("babble-core"))
                && Files.isDirectory(dir.resolve("babble-syntax"))
                && Files.isDirectory(dir.resolve("babble-lsp"));
    }

    public static Bip103DocsE2EHarness repoInstance() {
        return RepoHolder.INSTANCE;
    }

    public static Bip103DocsE2EHarness forWorkspace(Path workspaceRoot) {
        return new Bip103DocsE2EHarness(workspaceRoot, false);
    }

    public Path workspaceRoot() {
        return workspaceRoot;
    }

    public Path resolvePath(String relPath) {
        return workspaceRoot.resolve(relPath).normalize();
    }

    public Path stdDiskPath(String stdRel) {
        if (stdRel.startsWith("babble-tests/") || stdRel.startsWith("babble-core/")) {
            return workspaceRoot.resolve(stdRel).normalize();
        }
        String sub = stdRel.startsWith("std/") ? stdRel.substring(4) : stdRel;
        if (!sub.endsWith(".ba")) {
            sub = sub + ".ba";
        }
        return workspaceRoot
                .resolve("babble-core/src/main/resources/org/babblelang/std")
                .resolve(sub)
                .normalize();
    }

    public URI fileUri(String relPath) {
        return resolvePath(relPath).toUri();
    }

    public URI fileUri(Path path) {
        return path.toAbsolutePath().normalize().toUri();
    }

    public static URI stdUri(String stdModuleOrRel) {
        if (stdModuleOrRel.startsWith("babble-std://")) {
            return URI.create(stdModuleOrRel);
        }
        String norm = stdModuleOrRel.replace('\\', '/');
        while (norm.startsWith("/")) {
            norm = norm.substring(1);
        }
        if (!norm.startsWith("std/")) {
            norm = "std/" + norm;
        }
        if (!norm.endsWith(".ba")) {
            norm = norm + ".ba";
        }
        return URI.create("babble-std://" + norm);
    }

    public URI resolveTargetUri(String relOrUri) {
        if (relOrUri.startsWith("babble-std://") || relOrUri.startsWith("file://")) {
            return URI.create(relOrUri);
        }
        Path wsCandidate = workspaceRoot.resolve(relOrUri).normalize();
        if (Files.exists(wsCandidate)) {
            return wsCandidate.toUri();
        }
        if (relOrUri.startsWith("std/")) {
            if (relOrUri.endsWith(".wasm-js.ba")
                    || relOrUri.endsWith(".wasm-bare.ba")
                    || relOrUri.endsWith(".wasm.ba")) {
                Path diskOverlay =
                        workspaceRoot
                                .resolve("babble-core/src/main/resources/org/babblelang")
                                .resolve(relOrUri)
                                .normalize();
                if (Files.exists(diskOverlay)) {
                    return diskOverlay.toUri();
                }
            }
            return stdUri(relOrUri);
        }
        return wsCandidate.toUri();
    }

    public void clearCaches() {
        outlineCache.clear();
        formatCheckCache.clear();
    }

    @Override
    public void close() {
        if (!sharedSingleton) {
            shutdownInternal();
        }
    }

    private void shutdownInternal() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        synchronized (lspLock) {
            lspSession.close();
        }
        synchronized (mcpLock) {
            mcpSession.close();
        }
    }

    public record LspPos(int line, int character) {}

    public static LspPos offsetToPos(String text, int charOffset) {
        if (charOffset < 0 || charOffset > text.length()) {
            fail("charOffset " + charOffset + " out of bounds for length " + text.length());
        }
        int line = 0;
        int col = 0;
        for (int i = 0; i < charOffset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                col = 0;
            } else {
                col++;
            }
        }
        return new LspPos(line, col);
    }

    public static int findOccurrenceOffset(String text, String needle, int occurrence, int delta) {
        if (occurrence < 1) {
            fail("occurrence must be >= 1, got " + occurrence);
        }
        int from = 0;
        int idx = -1;
        for (int k = 0; k < occurrence; k++) {
            idx = text.indexOf(needle, from);
            if (idx < 0) {
                fail("Occurrence #" + occurrence + " of `" + needle + "` not found in:\n" + text);
            }
            from = idx + Math.max(1, needle.length());
        }
        int target = idx + delta;
        if (target < 0 || target > text.length()) {
            fail("Offset " + target + " out of bounds for `" + needle + "` + " + delta);
        }
        return target;
    }

    public <T> T withVirtualDoc(String relDir, String code, Function<VirtualDoc, T> action) {
        Path dir = relDir.isEmpty() ? workspaceRoot : workspaceRoot.resolve(relDir).normalize();
        String filename = "__bip103_virtual_probe_" + virtualSeq.incrementAndGet() + "__.ba";
        return withVirtualDoc(dir, filename, code, action);
    }

    public <T> T withVirtualDoc(
            Path virtualDir, String filename, String code, Function<VirtualDoc, T> action) {
        Path dir =
                virtualDir.isAbsolute()
                        ? virtualDir.normalize()
                        : workspaceRoot.resolve(virtualDir).normalize();
        Path virtualFile = dir.resolve(filename).normalize();
        URI uri = virtualFile.toUri();
        assertFalse(Files.exists(virtualFile), "Virtual file exists on disk: " + virtualFile);
        synchronized (lspLock) {
            lspSession.notify(
                    "textDocument/didOpen",
                    Map.of(
                            "textDocument",
                            Map.of(
                                    "uri",
                                    uri.toString(),
                                    "languageId",
                                    "babble",
                                    "version",
                                    1,
                                    "text",
                                    code)));
            try {
                return action.apply(new VirtualDoc(this, uri, code));
            } finally {
                lspSession.notify(
                        "textDocument/didClose",
                        Map.of("textDocument", Map.of("uri", uri.toString())));
                assertFalse(
                        Files.exists(virtualFile), "Virtual file leaked to disk: " + virtualFile);
            }
        }
    }

    public void withVirtualDocVoid(String relDir, String code, Consumer<VirtualDoc> action) {
        Object ok =
                withVirtualDoc(
                        relDir,
                        code,
                        vdoc -> {
                            action.accept(vdoc);
                            return Boolean.TRUE;
                        });
        assertNotNull(ok);
    }

    /** Handle for an open in-memory virtual LSP document inside {@link #withVirtualDoc}. */
    public static final class VirtualDoc {
        private final Bip103DocsE2EHarness harness;
        private final URI uri;
        private final String code;

        VirtualDoc(Bip103DocsE2EHarness harness, URI uri, String code) {
            this.harness = harness;
            this.uri = uri;
            this.code = code;
        }

        public URI uri() {
            return uri;
        }

        public String code() {
            return code;
        }

        public LspPos posOf(String needle) {
            return posOf(needle, Math.min(1, needle.length()));
        }

        public LspPos posOf(String needle, int delta) {
            return posOfOccurrence(needle, 1, delta);
        }

        public LspPos posOfOccurrence(String needle, int occurrence, int delta) {
            return offsetToPos(code, findOccurrenceOffset(code, needle, occurrence, delta));
        }

        public String hoverAt(String needle) {
            return hoverAt(needle, Math.min(1, needle.length()));
        }

        public String hoverAt(String needle, int delta) {
            LspPos pos = posOf(needle, delta);
            return harness.lspHover(uri, pos.line(), pos.character());
        }

        public String hoverAtOccurrence(String needle, int occurrence, int delta) {
            LspPos pos = posOfOccurrence(needle, occurrence, delta);
            return harness.lspHover(uri, pos.line(), pos.character());
        }

        public List<Map<String, Object>> completionsAt(String needle, int delta) {
            LspPos pos = posOf(needle, delta);
            return harness.lspCompletion(uri, pos.line(), pos.character());
        }

        public Map<String, Object> signatureHelpAt(String needle, int delta) {
            LspPos pos = posOf(needle, delta);
            return harness.lspSignatureHelp(uri, pos.line(), pos.character());
        }

        public List<Map<String, Object>> documentSymbols() {
            return harness.lspDocumentSymbols(uri);
        }

        public List<Map<String, Object>> diagnostics() {
            return harness.lspDiagnostics(uri);
        }

        public List<Map<String, Object>> publishedDiagnostics() {
            return harness.lspPublishedDiagnostics(uri);
        }

        public List<Map<String, Object>> assertNoErrorDiagnostics() {
            List<Map<String, Object>> diags = diagnostics();
            for (Map<String, Object> d : diags) {
                int sev = d.get("severity") instanceof Number n ? n.intValue() : 1;
                if (sev == 1) {
                    fail(
                            "Expected 0 error diagnostics in virtual probe, got: "
                                    + diags
                                    + "\n"
                                    + code);
                }
            }
            return diags;
        }
    }

    public String lspHover(URI uri, int line, int col) {
        synchronized (lspLock) {
            Object res = lspSession.request("textDocument/hover", textDocPosParams(uri, line, col));
            return res instanceof Map<?, ?> m
                    ? Bip103DocsAssertions.extractMarkdownValue(m.get("contents"))
                    : "";
        }
    }

    public List<Map<String, Object>> lspCompletion(URI uri, int line, int col) {
        synchronized (lspLock) {
            Object res =
                    lspSession.request("textDocument/completion", textDocPosParams(uri, line, col));
            return res instanceof Map<?, ?> m
                    ? Bip103DocsAssertions.extractMapList(m.get("items"))
                    : Bip103DocsAssertions.extractMapList(res);
        }
    }

    public Map<String, Object> lspSignatureHelp(URI uri, int line, int col) {
        synchronized (lspLock) {
            Object res =
                    lspSession.request(
                            "textDocument/signatureHelp", textDocPosParams(uri, line, col));
            if (!(res instanceof Map<?, ?> m)) {
                return null;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> cast = (Map<String, Object>) m;
            return cast;
        }
    }

    private static Map<String, Object> textDocPosParams(URI uri, int line, int col) {
        return Map.of(
                "textDocument",
                Map.of("uri", uri.toString()),
                "position",
                Map.of("line", line, "character", col));
    }

    public List<Map<String, Object>> lspDocumentSymbols(URI uri) {
        synchronized (lspLock) {
            Object res =
                    lspSession.request(
                            "textDocument/documentSymbol",
                            Map.of("textDocument", Map.of("uri", uri.toString())));
            return Bip103DocsAssertions.extractMapList(res);
        }
    }

    public List<Map<String, Object>> lspWorkspaceSymbols(String query) {
        synchronized (lspLock) {
            return Bip103DocsAssertions.extractMapList(
                    lspSession.request("workspace/symbol", Map.of("query", query)));
        }
    }

    public List<Map<String, Object>> lspDiagnostics(URI uri) {
        synchronized (lspLock) {
            Object res =
                    lspSession.request(
                            "textDocument/diagnostic",
                            Map.of("textDocument", Map.of("uri", uri.toString())));
            return res instanceof Map<?, ?> m
                    ? Bip103DocsAssertions.extractMapList(m.get("items"))
                    : List.of();
        }
    }

    public List<Map<String, Object>> lspPublishedDiagnostics(URI uri) {
        synchronized (lspLock) {
            List<Map<String, Object>> pulled = lspDiagnostics(uri);
            List<Map<String, Object>> pub = lspSession.publishedFor(uri.toString());
            return pub != null ? pub : pulled;
        }
    }

    public List<Map<String, Object>> mcpToolsList() {
        synchronized (mcpLock) {
            Object res = mcpSession.request("tools/list", Map.of());
            return res instanceof Map<?, ?> m
                    ? Bip103DocsAssertions.extractMapList(m.get("tools"))
                    : List.of();
        }
    }

    public String mcpCallToolRaw(
            String toolName, Map<String, Object> arguments, boolean allowToolError) {
        synchronized (mcpLock) {
            Object res =
                    mcpSession.request(
                            "tools/call", Map.of("name", toolName, "arguments", arguments));
            if (!(res instanceof Map<?, ?> m)) {
                fail("Unexpected MCP tools/call result for " + toolName + ": " + res);
                return "";
            }
            List<Map<String, Object>> content =
                    Bip103DocsAssertions.extractMapList(m.get("content"));
            assertFalse(content.isEmpty(), "Empty MCP content for " + toolName + ": " + res);
            String text = String.valueOf(content.get(0).get("text"));
            if (Boolean.TRUE.equals(m.get("isError")) && !allowToolError) {
                fail("MCP tool `" + toolName + "` returned isError=true: " + text);
            }
            return text;
        }
    }

    public List<Map<String, Object>> mcpOutline(URI uri) {
        return outlineCache.computeIfAbsent(
                uri.toString(),
                u ->
                        parseJsonMapList(
                                "babble_symbols(" + u + ")",
                                mcpCallToolRaw("babble_symbols", Map.of("uri", u), false)));
    }

    public List<Map<String, Object>> mcpOutline(Path path) {
        return mcpOutline(fileUri(path));
    }

    public List<Map<String, Object>> mcpOutline(String relOrUri) {
        return mcpOutline(resolveTargetUri(relOrUri));
    }

    public Map<String, Map<String, Object>> mcpExportedSymbols(URI uri) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> sym : mcpOutline(uri)) {
            if (Boolean.TRUE.equals(sym.get("exported"))
                    && sym.get("name") instanceof String name) {
                out.put(name, sym);
            }
        }
        return out;
    }

    public Map<String, Map<String, Object>> mcpExportedSymbols(Path path) {
        return mcpExportedSymbols(fileUri(path));
    }

    public Map<String, Map<String, Object>> mcpExportedSymbols(String relOrUri) {
        return mcpExportedSymbols(resolveTargetUri(relOrUri));
    }

    public List<Map<String, Object>> mcpSymbols(URI uri, boolean exportedOnly) {
        if (!exportedOnly) {
            return mcpOutline(uri);
        }
        String raw =
                mcpCallToolRaw(
                        "babble_symbols",
                        Map.of("uri", uri.toString(), "exportedOnly", true),
                        false);
        return parseJsonMapList("babble_symbols(exportedOnly)", raw);
    }

    public List<Map<String, Object>> mcpSymbolsFiltered(
            URI uri, String query, String kind, boolean exportedOnly) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (uri != null) {
            args.put("uri", uri.toString());
        }
        if (query != null && !query.isEmpty()) {
            args.put("query", query);
        }
        if (kind != null && !kind.isEmpty()) {
            args.put("kind", kind);
        }
        args.put("exportedOnly", exportedOnly);
        return parseJsonMapList(
                "babble_symbols(filtered)", mcpCallToolRaw("babble_symbols", args, false));
    }

    public List<Map<String, Object>> mcpWorkspaceSymbols(String query) {
        return parseJsonMapList(
                "babble_symbols(query=" + query + ")",
                mcpCallToolRaw("babble_symbols", Map.of("query", query), false));
    }

    public String mcpHover(URI uri, int line, int col) {
        return extractHoverResultJson(
                "babble_hover",
                mcpCallToolRaw(
                        "babble_hover",
                        Map.of("uri", uri.toString(), "line", line, "character", col),
                        false));
    }

    public String mcpHoverEphemeral(URI uri, String source, int line, int col) {
        Map<String, Object> args = new LinkedHashMap<>();
        if (uri != null) {
            args.put("uri", uri.toString());
        }
        args.put("source", source);
        args.put("line", line);
        args.put("character", col);
        return extractHoverResultJson(
                "babble_hover(ephemeral)", mcpCallToolRaw("babble_hover", args, false));
    }

    public List<Map<String, Object>> mcpCompletions(URI uri, int line, int col) {
        String raw =
                mcpCallToolRaw(
                        "babble_completions",
                        Map.of("uri", uri.toString(), "line", line, "character", col),
                        false);
        try {
            Object parsed = JSON.std.anyFrom(raw);
            return parsed instanceof Map<?, ?> m
                    ? Bip103DocsAssertions.extractMapList(m.get("items"))
                    : Bip103DocsAssertions.extractMapList(parsed);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed parsing babble_completions JSON", e);
        }
    }

    public List<Map<String, Object>> mcpDiagnostics(URI uri) {
        return parseJsonMapList(
                "babble_diagnostics(" + uri + ")",
                mcpCallToolRaw("babble_diagnostics", Map.of("uri", uri.toString()), false));
    }

    public String mcpFormat(String source) {
        return mcpCallToolRaw("babble_format", Map.of("source", source), false);
    }

    public String mcpExplain(String code) {
        return mcpCallToolRaw("babble_explain", Map.of("code", code), false);
    }

    private static List<Map<String, Object>> parseJsonMapList(String context, String rawJson) {
        try {
            return Bip103DocsAssertions.extractMapList(JSON.std.anyFrom(rawJson));
        } catch (IOException e) {
            fail(context + ": invalid JSON array: " + rawJson + " (" + e.getMessage() + ")");
            return List.of();
        }
    }

    private static String extractHoverResultJson(String context, String rawJson) {
        try {
            Object parsed = JSON.std.anyFrom(rawJson);
            return parsed instanceof Map<?, ?> m
                    ? Bip103DocsAssertions.extractMarkdownValue(m.get("contents"))
                    : "";
        } catch (IOException e) {
            fail(context + ": invalid hover JSON: " + rawJson + " (" + e.getMessage() + ")");
            return "";
        }
    }

    public void assertFormattedClean(String... relPaths) {
        Path[] resolved = new Path[relPaths.length];
        for (int i = 0; i < relPaths.length; i++) {
            resolved[i] = resolvePath(relPaths[i]);
        }
        assertFormattedClean(resolved);
    }

    public void assertFormattedClean(Path... paths) {
        Bip103DocsAssertions.assertFormattedClean(formatCheckCache, paths);
    }

    public void assertAllInScopeRootsFormattedClean() {
        assertFormattedClean(IN_SCOPE_FORMAT_ROOTS.toArray(String[]::new));
    }

    public long physicalLoc(Path path) {
        return Bip103DocsAssertions.physicalLoc(path);
    }

    public long physicalLoc(String relPath) {
        return physicalLoc(resolvePath(relPath));
    }

    public long assertPhysicalLocAtMost(Path path, int maxLoc) {
        return Bip103DocsAssertions.assertPhysicalLocAtMost(path, maxLoc);
    }

    public long assertPhysicalLocAtMost(String relPath, int maxLoc) {
        return assertPhysicalLocAtMost(resolvePath(relPath), maxLoc);
    }

    public void assertAllProductionBaFilesUnderHardCeiling() {
        Bip103DocsAssertions.assertAllProductionBaFilesUnderHardCeiling(
                workspaceRoot, HARD_MAX_LOC);
    }

    public String assertModuleHeaderOnDisk(Path diskFile) {
        return Bip103DocsAssertions.assertDiskModuleHeaderClean(diskFile);
    }

    public String assertModuleHeaderOnDisk(String relPath) {
        return assertModuleHeaderOnDisk(resolvePath(relPath));
    }

    public String assertModuleHeaderViaLsp(String stdImportSpec) {
        return assertModuleHeaderViaLsp("", stdImportSpec);
    }

    public String assertModuleHeaderViaLsp(String relDir, String importSpec) {
        String quoted = "\"" + importSpec + "\"";
        boolean checkStdCompletion =
                importSpec.startsWith("std/")
                        && Files.isRegularFile(stdDiskPath(importSpec + ".ba"));
        String probeCode =
                checkStdCompletion
                        ? "def _m = import(" + quoted + ")\ndef _c = import(\"std/\")\n"
                        : "def _m = import(" + quoted + ")\n";
        return withVirtualDoc(
                relDir,
                probeCode,
                vdoc -> {
                    String hover = vdoc.hoverAt(quoted, 1);
                    assertTrue(
                            hover.contains("module \"" + importSpec + "\""),
                            "Expected module signature in import hover for "
                                    + importSpec
                                    + ", got:\n"
                                    + hover);
                    String doc = extractHoverDocSection(hover);
                    assertCleanBip103Doc(importSpec + " import hover", doc);
                    assertCleanBip103Summary(
                            importSpec + " import hover summary",
                            Bip103DocsAssertions.firstParagraphSummary(doc));
                    if (checkStdCompletion) {
                        Map<String, Object> matched =
                                vdoc.completionsAt("\"std/\"", 5).stream()
                                        .filter(it -> importSpec.equals(it.get("label")))
                                        .findFirst()
                                        .orElse(null);
                        assertNotNull(matched, "Missing `" + importSpec + "` in std/ completions");
                        assertCleanBip103Doc(
                                importSpec + " import completion",
                                Bip103DocsAssertions.extractMarkdownValue(
                                        matched.get("documentation")));
                    }
                    return doc;
                });
    }

    public Map<String, Map<String, Object>> assertExportsDocumented(
            String relOrUri, String... requiredNames) {
        return assertExportsDocumentedSkipping(relOrUri, Set.of(), requiredNames);
    }

    public Map<String, Map<String, Object>> assertExportsDocumentedSkipping(
            String relOrUri, Set<String> skipNames, String... requiredNames) {
        Map<String, Map<String, Object>> exports = mcpExportedSymbols(relOrUri);
        if (requiredNames.length == 0 && skipNames.isEmpty()) {
            assertFalse(exports.isEmpty(), relOrUri + ": expected >= 1 exported symbol");
        }
        for (String req : requiredNames) {
            assertTrue(
                    exports.containsKey(req),
                    relOrUri + ": missing export `" + req + "` (found: " + exports.keySet() + ")");
        }
        for (Map.Entry<String, Map<String, Object>> entry : exports.entrySet()) {
            if (!skipNames.contains(entry.getKey())) {
                Object rawDoc = entry.getValue().get("doc");
                assertCleanBip103Summary(
                        relOrUri + "#" + entry.getKey(), rawDoc instanceof String s ? s : null);
            }
        }
        return exports;
    }

    public Map<String, Map<String, Object>> assertChildrenDocumented(
            String relOrUri, String ownerName, String... requiredChildren) {
        Map<String, Object> owner =
                mcpOutline(relOrUri).stream()
                        .filter(s -> ownerName.equals(s.get("name")))
                        .findFirst()
                        .orElse(null);
        assertNotNull(owner, relOrUri + ": missing owner `" + ownerName + "` in outline");
        Map<String, Map<String, Object>> byName = new LinkedHashMap<>();
        for (Map<String, Object> child :
                Bip103DocsAssertions.extractMapList(owner.get("children"))) {
            if (child.get("name") instanceof String cname) {
                Map<String, Object> prev = byName.get(cname);
                if (prev == null || (prev.get("doc") == null && child.get("doc") != null)) {
                    byName.put(cname, child);
                }
            }
        }
        for (String reqChild : requiredChildren) {
            Map<String, Object> child = byName.get(reqChild);
            assertNotNull(
                    child,
                    relOrUri
                            + ": missing child `"
                            + ownerName
                            + "."
                            + reqChild
                            + "` (found: "
                            + byName.keySet()
                            + ")");
            Object rawDoc = child.get("doc");
            assertCleanBip103Summary(
                    relOrUri + "#" + ownerName + "." + reqChild,
                    rawDoc instanceof String s ? s : null);
        }
        return byName;
    }

    public static String extractHoverDocSection(String hoverMarkdown) {
        return Bip103DocsAssertions.extractHoverDocSection(hoverMarkdown);
    }

    public static String assertCleanBip103Summary(String context, String summary) {
        return Bip103DocsAssertions.assertCleanBip103Summary(context, summary);
    }

    public static String assertCleanBip103Doc(String context, String docMarkdown) {
        return Bip103DocsAssertions.assertCleanBip103Doc(context, docMarkdown);
    }

    public static String assertHoverHasParameters(
            String context, String hoverMarkdown, List<String> paramNames) {
        return Bip103DocsAssertions.assertHoverHasParameters(context, hoverMarkdown, paramNames);
    }

    public static String assertHoverHasParameters(String hoverMarkdown, String... paramNames) {
        return Bip103DocsAssertions.assertHoverHasParameters(
                "hover", hoverMarkdown, List.of(paramNames));
    }

    public static String assertHoverHasReturns(String context, String hoverMarkdown) {
        return Bip103DocsAssertions.assertHoverHasReturns(context, hoverMarkdown);
    }

    public static String assertHoverHasReturns(String hoverMarkdown) {
        return Bip103DocsAssertions.assertHoverHasReturns("hover", hoverMarkdown);
    }

    public static Map<String, Object> assertSignatureHelpHasParameters(
            String context,
            Map<String, Object> sigHelp,
            int expectedActiveParam,
            boolean requireParamDoc) {
        return Bip103DocsAssertions.assertSignatureHelpHasParameters(
                context, sigHelp, expectedActiveParam, requireParamDoc);
    }

    private static String canonicalUriKey(String uri) {
        try {
            if (uri.startsWith("file://")) {
                return Path.of(URI.create(uri)).toAbsolutePath().normalize().toString();
            }
        } catch (RuntimeException ignored) {
            // Fall back to raw URI string for non-file URIs.
        }
        return uri;
    }

    private static final class LspWireSession implements AutoCloseable {
        private final ByteQueuePipe clientToServer = new ByteQueuePipe();
        private final ByteQueuePipe serverToClient = new ByteQueuePipe();
        private final BufferedInputStream serverIn =
                new BufferedInputStream(serverToClient.input());
        private final OutputStream serverOut = clientToServer.output();
        private final Thread serverThread;
        private final ConcurrentHashMap<String, List<Map<String, Object>>> publishedByUri =
                new ConcurrentHashMap<>();
        private int nextId = 1;

        LspWireSession(Path workspaceRoot) {
            PrintStream nullErr =
                    new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
            this.serverThread =
                    Thread.ofVirtual()
                            .name("bip103-e2e-lsp-" + workspaceRoot.getFileName())
                            .start(() -> {
                                try {
                                    String[] args = {
                                        "--stdio",
                                        "--no-debounce",
                                        "--root",
                                        workspaceRoot.toString()
                                    };
                                    assertEquals(
                                            0,
                                            LspMain.run(
                                                    args,
                                                    clientToServer.input(),
                                                    serverToClient.output(),
                                                    nullErr,
                                                    false));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                } finally {
                                    serverToClient.output().close();
                                }
                            });
            Object initRes =
                    request(
                            "initialize",
                            Map.of(
                                    "rootUri",
                                    workspaceRoot.toUri().toString(),
                                    "capabilities",
                                    Map.of()));
            assertNotNull(initRes, "Expected non-null LSP initialize result");
            notify("initialized", Map.of());
        }

        Object request(String method, Map<String, Object> params) {
            int id = nextId++;
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("jsonrpc", "2.0");
            msg.put("id", id);
            msg.put("method", method);
            msg.put("params", params);
            writeFrame(msg);
            return awaitResponse(id);
        }

        void notify(String method, Map<String, Object> params) {
            Map<String, Object> msg = new LinkedHashMap<>();
            msg.put("jsonrpc", "2.0");
            msg.put("method", method);
            msg.put("params", params);
            writeFrame(msg);
        }

        List<Map<String, Object>> publishedFor(String uri) {
            return publishedByUri.get(canonicalUriKey(uri));
        }

        private void writeFrame(Map<String, Object> msg) {
            try {
                byte[] body = JSON.std.asString(msg).getBytes(StandardCharsets.UTF_8);
                byte[] hdr =
                        ("Content-Length: " + body.length + "\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII);
                serverOut.write(hdr);
                serverOut.write(body);
                serverOut.flush();
            } catch (IOException e) {
                throw new UncheckedIOException("Failed writing LSP frame", e);
            }
        }

        private Object awaitResponse(int expectedId) {
            while (true) {
                Map<String, Object> msg;
                try {
                    String raw = JsonRpcTransport.readLspFrame(serverIn);
                    if (raw == null) {
                        fail("Unexpected EOF from LSP server waiting for id=" + expectedId);
                        return null;
                    }
                    msg = JSON.std.mapFrom(raw);
                } catch (IOException e) {
                    throw new UncheckedIOException("Failed reading LSP id=" + expectedId, e);
                }
                Object methodObj = msg.get("method");
                boolean hasId = msg.containsKey("id");
                if (methodObj instanceof String method && !hasId) {
                    if ("textDocument/publishDiagnostics".equals(method)
                            && msg.get("params") instanceof Map<?, ?> p
                            && p.get("uri") instanceof String u) {
                        publishedByUri.put(
                                canonicalUriKey(u),
                                Bip103DocsAssertions.extractMapList(p.get("diagnostics")));
                    }
                    continue;
                }
                if (methodObj instanceof String && hasId) {
                    Map<String, Object> reply = new LinkedHashMap<>();
                    reply.put("jsonrpc", "2.0");
                    reply.put("id", msg.get("id"));
                    reply.put("result", null);
                    writeFrame(reply);
                    continue;
                }
                if (msg.get("id") instanceof Number n && n.intValue() == expectedId) {
                    if (msg.get("error") != null) {
                        fail("LSP JSON-RPC error for id=" + expectedId + ": " + msg.get("error"));
                    }
                    return msg.get("result");
                }
            }
        }

        @Override
        public void close() {
            try {
                Object unused = request("shutdown", Map.of());
                if (unused != null) {
                    // LSP shutdown returns null result.
                }
                notify("exit", Map.of());
            } catch (RuntimeException | AssertionError ignored) {
                // Best-effort shutdown during teardown.
            } finally {
                try {
                    serverOut.close();
                } catch (IOException ignored) {
                    // QueueOutputStream close does not fail.
                }
                try {
                    serverThread.join(Duration.ofSeconds(5));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static final class McpWireSession implements AutoCloseable {
        private final ByteQueuePipe clientToServer = new ByteQueuePipe();
        private final ByteQueuePipe serverToClient = new ByteQueuePipe();
        private final BufferedReader serverReader =
                new BufferedReader(
                        new InputStreamReader(serverToClient.input(), StandardCharsets.UTF_8));
        private final OutputStream serverOut = clientToServer.output();
        private final Thread serverThread;
        private int nextId = 1;

        McpWireSession(Path workspaceRoot) {
            PrintStream nullErr =
                    new PrintStream(OutputStream.nullOutputStream(), false, StandardCharsets.UTF_8);
            this.serverThread =
                    Thread.ofVirtual()
                            .name("bip103-e2e-mcp-" + workspaceRoot.getFileName())
                            .start(() -> {
                                try {
                                    String[] args = {
                                        "--mcp", "--no-debounce", "--root", workspaceRoot.toString()
                                    };
                                    assertEquals(
                                            0,
                                            LspMain.run(
                                                    args,
                                                    clientToServer.input(),
                                                    serverToClient.output(),
                                                    nullErr,
                                                    true));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                } finally {
                                    serverToClient.output().close();
                                }
                            });
            Object initRes = request("initialize", Map.of());
            assertTrue(
                    initRes instanceof Map<?, ?> resMap
                            && resMap.get("serverInfo") instanceof Map<?, ?> info
                            && "babble-mcp".equals(info.get("name")),
                    "Expected babble-mcp serverInfo: " + initRes);
            writeLine(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
        }

        Object request(String method, Map<String, Object> params) {
            int id = nextId++;
            Map<String, Object> req = new LinkedHashMap<>();
            req.put("jsonrpc", "2.0");
            req.put("id", id);
            req.put("method", method);
            req.put("params", params);
            writeLine(req);
            try {
                String line = serverReader.readLine();
                assertNotNull(line, "Unexpected EOF from MCP server waiting for " + method);
                Map<String, Object> resp = JSON.std.mapFrom(line);
                if (resp.get("error") != null) {
                    fail("MCP JSON-RPC error for " + method + ": " + resp.get("error"));
                }
                return resp.get("result");
            } catch (IOException e) {
                throw new UncheckedIOException("Failed reading MCP response for " + method, e);
            }
        }

        private void writeLine(Map<String, Object> msg) {
            try {
                serverOut.write((JSON.std.asString(msg) + "\n").getBytes(StandardCharsets.UTF_8));
                serverOut.flush();
            } catch (IOException e) {
                throw new UncheckedIOException("Failed writing MCP NDJSON line", e);
            }
        }

        @Override
        public void close() {
            try {
                serverOut.close();
            } catch (IOException ignored) {
                // QueueOutputStream close does not fail.
            }
            try {
                serverThread.join(Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class ByteQueuePipe {
        private static final byte[] EOF = new byte[0];
        private static final long READ_TIMEOUT_SECONDS = 60L;

        private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final QueueInputStream in = new QueueInputStream();
        private final QueueOutputStream out = new QueueOutputStream();

        InputStream input() {
            return in;
        }

        QueueOutputStream output() {
            return out;
        }

        private final class QueueOutputStream extends OutputStream {
            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                Objects.checkFromIndexSize(off, len, b.length);
                if (closed.get()) {
                    throw new IOException("Pipe closed");
                }
                if (len > 0) {
                    assertTrue(queue.add(Arrays.copyOfRange(b, off, off + len)));
                }
            }

            @Override
            public void close() {
                if (closed.compareAndSet(false, true)) {
                    assertTrue(queue.add(EOF));
                }
            }
        }

        private final class QueueInputStream extends InputStream {
            private byte[] current;
            private int pos;
            private boolean eof;

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : (one[0] & 0xFF);
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                Objects.checkFromIndexSize(off, len, b.length);
                if (len == 0) {
                    return 0;
                }
                if (eof) {
                    return -1;
                }
                while (current == null || pos >= current.length) {
                    byte[] next;
                    try {
                        next = queue.poll(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Interrupted waiting for JSON-RPC pipe data", e);
                    }
                    if (next == null) {
                        throw new IOException("Timed out waiting for JSON-RPC response after 60s");
                    }
                    if (next == EOF) {
                        eof = true;
                        assertTrue(queue.add(EOF));
                        return -1;
                    }
                    current = next;
                    pos = 0;
                }
                int avail = Math.min(len, current.length - pos);
                System.arraycopy(current, pos, b, off, avail);
                pos += avail;
                return avail;
            }
        }
    }
}
