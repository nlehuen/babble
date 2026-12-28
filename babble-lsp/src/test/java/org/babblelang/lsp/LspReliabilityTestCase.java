package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that the language server survives what an editor sends it, keeps its cached types up to
 * date, and reports no error on programs that the compiler accepts ({@code BIP086-I14}).
 */
class LspReliabilityTestCase {

    @TempDir Path tmp;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requestsOnTypedMembersAnswer(boolean oracle) throws Exception {
        write("shapes/box.ba", "export def Box = class (def width: int)\n");
        String text =
                """
                def t = import("std/text")
                def b = import("shapes/box.ba")
                def f = fn (box: b.Box, sb: mut t.StringBuilder): int -> (
                    sb.append("x")
                    box.width
                )
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            open(host, "main.ba", text);
            for (String method : List.of("hover", "definition", "completion", "references")) {
                for (String member : List.of("append", "width")) {
                    Object result = ask(host, method, "main.ba", text, text.indexOf(member) + 1);
                    assertNotNull(result, method + " on " + member);
                }
            }
            String definition =
                    String.valueOf(
                            ask(host, "definition", "main.ba", text, text.indexOf("width") + 1));
            assertTrue(definition.contains("shapes/box.ba"), definition);
            int inImport = text.indexOf("shapes/");
            assertNotNull(ask(host, "completion", "main.ba", text, inImport));
        }
    }

    @Test
    void theJvmServerSurvivesDeepNesting() throws Exception {
        write("main.ba", "println(1)\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (BabbleLspHost host = host(false)) {
            new JsonRpcTransport(host, tmp, true)
                    .serveLsp(new ByteArrayInputStream(deeplyNestedSession()), out);
        }
        assertAnswersAfterDeepNesting(out.toByteArray());
    }

    @Test
    void theWasmServerSurvivesDeepNesting() throws Exception {
        write("main.ba", "println(1)\n");
        assertAnswersAfterDeepNesting(serveWithNode(deeplyNestedSession()));
    }

    /** The first answer cannot be written before the whole session is read. */
    @Test
    void theJvmServerDropsCancelledRequests() throws Exception {
        CountDownLatch isRead = new CountDownLatch(1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        InputStream in =
                new ByteArrayInputStream(cancellingSession()) {
                    @Override
                    public synchronized int read(byte[] b, int off, int len) {
                        int n = super.read(b, off, len);
                        if (n < 0) {
                            isRead.countDown();
                        }
                        return n;
                    }
                };
        OutputStream slowOut =
                new FilterOutputStream(out) {
                    @Override
                    public void write(byte[] b, int off, int len) throws IOException {
                        try {
                            assertTrue(isRead.await(60, TimeUnit.SECONDS), "Input is not read");
                        } catch (InterruptedException e) {
                            throw new IOException(e);
                        }
                        super.out.write(b, off, len);
                    }
                };
        try (BabbleLspHost host = host(false)) {
            new JsonRpcTransport(host, tmp, 0L).serveLsp(in, slowOut);
        }
        assertOnlyTheCancelledRequestFails(out.toByteArray());
    }

    @Test
    void theWasmServerDropsCancelledRequests() throws Exception {
        assertOnlyTheCancelledRequestFails(serveWithNode(cancellingSession()));
    }

    private byte[] serveWithNode(byte[] input) throws Exception {
        Assumptions.assumeTrue(isNodeAvailable(), "Node.js is not installed");
        Path session = tmp.resolve("session.bin");
        Path out = tmp.resolve("out.bin");
        Files.write(session, input);
        Process node =
                new ProcessBuilder(
                                "node",
                                "--experimental-wasm-exnref",
                                repository()
                                        .resolve("babble-lsp/wasm/babble-lsp-node.mjs")
                                        .toString(),
                                "--stdio",
                                "--root",
                                tmp.toString())
                        .redirectInput(session.toFile())
                        .redirectOutput(out.toFile())
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start();
        try {
            assertTrue(node.waitFor(60, TimeUnit.SECONDS), "The server did not exit");
        } finally {
            node.destroyForcibly();
        }
        return Files.readAllBytes(out);
    }

    private byte[] cancellingSession() throws Exception {
        String text = "def answer = 42\n";
        ByteArrayOutputStream session = new ByteArrayOutputStream();
        session.write(frame(message(1, "initialize", Map.of("capabilities", Map.of()))));
        session.write(frame(message(null, "textDocument/didOpen", opened("main.ba", text))));
        session.write(frame(message(2, "textDocument/hover", at("main.ba", text, 5))));
        session.write(frame(message(3, "textDocument/hover", at("main.ba", text, 5))));
        session.write(frame(message(null, "$/cancelRequest", Map.of("id", 2))));
        session.write(frame(message(null, "exit", Map.of())));
        return session.toByteArray();
    }

    private static void assertOnlyTheCancelledRequestFails(byte[] output) throws Exception {
        Map<Object, Object> errorCodes = new HashMap<>();
        InputStream in = new ByteArrayInputStream(output);
        for (String frame = nextFrame(in); frame != null; frame = nextFrame(in)) {
            Map<String, Object> message = JSON.std.mapFrom(frame);
            if (message.containsKey("id")) {
                Object error = message.get("error");
                errorCodes.put(
                        message.get("id"), error instanceof Map<?, ?> e ? e.get("code") : "none");
            }
        }
        assertEquals(Map.of(1, "none", 2, -32800, 3, "none"), errorCodes);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void importsResolveFromTheImportingModule(boolean oracle) throws Exception {
        write("lib/util.ba", "export def twice = fn (n: int): int -> (n * 2)\n");
        write("util.ba", "export def other = 1\n");
        String text =
                """
                def u = import("util.ba")
                def t = import("std/text")
                def sb = t.StringBuilder()
                sb.append(string(u.twice(2)))
                println(sb.toString())
                """;
        write("lib/main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            assertEquals(List.of(), errors(open(host, "lib/main.ba", text), uri("lib/main.ba")));
            if (oracle) {
                String found = host.oracle().analyzeDocumentJson(uri("lib/main.ba"));
                assertFalse(found.contains("E0110"), found);
            }
        }
    }

    /** {@code core.ba} doesn't change, but passes on a change of the type that it re-exports. */
    @Test
    void changesReachImportersThroughReexports() throws Exception {
        write("shape.ba", "export def Shape = interface (def area: fn (): int)\n");
        write("core.ba", "def s = import(\"shape.ba\")\nexport def Shape = s.Shape\n");
        String use =
                """
                def core = import("core.ba")
                def f = fn (s: core.Shape): int -> (s.area())
                """;
        write("use.ba", use);
        try (BabbleLspHost host = host(false)) {
            assertEquals(List.of(), errors(open(host, "use.ba", use), uri("use.ba")));
            List<Map<String, Object>> sent =
                    open(host, "shape.ba", "export def Shape = interface (def size: fn (): int)\n");
            assertErrorCount(1, sent, "use.ba");
            sent = change(host, "shape.ba", "export def Shape = interface (def area: fn (): int)");
            assertErrorCount(0, sent, "use.ba");
        }
    }

    @Test
    void aNewFileSatisfiesTheImportsThatNameIt() throws Exception {
        String use = "def lib = import(\"lib.ba\")\nprintln(lib.one)\n";
        write("use.ba", use);
        try (BabbleLspHost host = host(false)) {
            assertErrorCount(1, open(host, "use.ba", use), "use.ba");
            write("lib.ba", "export def one = 1\n");
            assertErrorCount(0, watched(host, "lib.ba", 1), "use.ba");
            Files.delete(tmp.resolve("lib.ba"));
            assertErrorCount(1, watched(host, "lib.ba", 3), "use.ba");
        }
    }

    @Test
    void inferredTypesAndSupertypesAreExported() throws Exception {
        String size = "export def size = fn (n: int) -> (n)\n";
        String base = "export def I = interface (def id: fn (): int)\n";
        write("lib.ba", size + base + "export def C = class () (def id = fn (): int -> (1))\n");
        String use =
                """
                def lib = import("lib.ba")
                def n: int = lib.size(1)
                def i: lib.I = lib.C()
                """;
        write("use.ba", use);
        try (BabbleLspHost host = host(false)) {
            assertErrorCount(1, open(host, "use.ba", use), "use.ba");
            String fixed =
                    size
                            + base
                            + "export def C = class () implements I (def id = fn (): int -> (1))\n";
            assertErrorCount(0, open(host, "lib.ba", fixed), "use.ba");
            assertErrorCount(
                    1, change(host, "lib.ba", fixed.replace("-> (n)", "-> (\"n\")")), "use.ba");
        }
    }

    /** BIP079: the dims of a binding follow from its refinements and its `where` constraints. */
    @Test
    void dimsFollowRefinementsAndWhereConstraints() throws Exception {
        write(
                "lib.ba",
                """
                export def Cfg = record (n: dim, k: dim, g: dim) where n == k * g
                export def Buf = record (n: dim, t: shared tensor of (float, n))
                """);
        String use =
                """
                def lib = import("lib.ba")
                def Cache = class (w: dim) (
                    def n: dim = w
                    var buf: shared lib.Buf? of (n = this.n) = null
                    def put = fn mut (t: shared tensor of (float, this.n)): void -> (
                        def cur = this.buf
                        if cur == null then (
                            this.buf = lib.Buf(this.n, t)
                        ) else (
                            this.buf = lib.Buf(this.n, cur.t.sliceUpdate(0, 0, t))
                        )
                    )
                )
                def split = fn (c: lib.Cfg, t: shared tensor of (float, c.n)): void -> (
                    def cfg = c
                    def r = t.reshape of (cfg.k, cfg.g) ()
                )
                def store = fn (c: lib.Cfg, b: lib.Buf, t: shared tensor of (float, c.n)): void -> (
                    def same = b as lib.Buf of (n = c.n)
                    def u: shared tensor of (float, c.n) = same.t
                )
                def Grow = class (def n: dim) (
                    def grown = fn (to: dim): mut unique Grow of (n = to) -> (Grow(to))
                )
                """;
        write("use.ba", use);
        try (BabbleLspHost host = host(false)) {
            assertEquals(List.of(), errors(open(host, "use.ba", use), uri("use.ba")));
            assertErrorCount(
                    1, change(host, "use.ba", use.replace("(n = c.n)", "(n = c.k)")), "use.ba");
            assertErrorCount(
                    1,
                    change(host, "use.ba", use.replace("cfg.k, cfg.g", "cfg.k, cfg.k")),
                    "use.ba");
        }
    }

    @Test
    void closingADocumentDropsItsUnsavedText() throws Exception {
        write("lib.ba", "export def one = 1\n");
        String use = "def lib = import(\"lib.ba\")\nprintln(lib.one)\n";
        write("use.ba", use);
        try (BabbleLspHost host = host(false)) {
            open(host, "use.ba", use);
            assertErrorCount(1, open(host, "lib.ba", "export def two = 2\n"), "use.ba");
            assertErrorCount(
                    0,
                    notify(
                            host,
                            "textDocument/didClose",
                            Map.of("textDocument", Map.of("uri", uri("lib.ba")))),
                    "use.ba");
        }
    }

    /** A source passed to an MCP tool replaces the file for that call only. */
    @Test
    void mcpSourcesLeaveNoTrace() throws Exception {
        write("lib.ba", "export def one = 1\n");
        write("use.ba", "def lib = import(\"lib.ba\")\nprintln(lib.one)\n");
        try (BabbleLspHost host = host(false)) {
            String before = diagnosticsTool(host, Map.of());
            assertFalse(before.contains("E0111"), before);
            Map<String, Object> hidden =
                    Map.of(
                            "uri",
                            uri("lib.ba"),
                            "source",
                            "export def two = 2\n",
                            "line",
                            0,
                            "character",
                            12);
            tool(host, "babble_references", hidden);
            assertEquals(before, diagnosticsTool(host, Map.of()));
        }
    }

    /** The compiler accepts every one of these files: an error on one of them is a false error. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "babble-core/src/main/resources",
                "babble-llm",
                "babble-lsp/src/main/babble",
                "babble-maven-plugin/src/it",
                "babble-syntax/src/main/babble",
                "babble-zstd",
                "examples"
            })
    void noFalseErrorsOnThisRepository(String directory) throws Exception {
        Path sources = repository().resolve(directory);
        List<Path> files;
        try (Stream<Path> found = Files.walk(sources)) {
            files =
                    found.filter(f -> f.toString().endsWith(".ba"))
                            .filter(f -> !sources.relativize(f).toString().contains("target/"))
                            .sorted()
                            .toList();
        }
        assertFalse(files.isEmpty(), directory);
        List<String> errors = new ArrayList<>();
        try (BabbleLspHost host =
                new BabbleLspHost(
                        WorkspaceDiscovery.discover(repository(), List.of(), List.of()),
                        false,
                        false)) {
            for (Path file : files) {
                String uri = "file://" + file;
                Map<String, Object> document =
                        Map.of("uri", uri, "version", 1, "text", Files.readString(file));
                for (Object e :
                        errors(
                                notify(
                                        host,
                                        "textDocument/didOpen",
                                        Map.of("textDocument", document)),
                                uri)) {
                    errors.add(sources.relativize(file) + ": " + e);
                }
                notify(host, "textDocument/didClose", Map.of("textDocument", Map.of("uri", uri)));
            }
        }
        assertEquals(List.of(), errors);
    }

    // A document that nests deeper than the parser's stack, then a request on a normal document.
    private byte[] deeplyNestedSession() throws Exception {
        ByteArrayOutputStream session = new ByteArrayOutputStream();
        String deep = "def x = " + "(".repeat(20_000) + "1" + ")".repeat(20_000) + "\n";
        String text = "def answer = 42\nprintln(answer)\n";
        session.write(frame(message(1, "initialize", Map.of("capabilities", Map.of()))));
        session.write(frame(message(null, "textDocument/didOpen", opened("deep.ba", deep))));
        Map<String, Object> deepDocument = Map.of("textDocument", Map.of("uri", uri("deep.ba")));
        session.write(frame(message(2, "textDocument/documentSymbol", deepDocument)));
        session.write(frame(message(null, "textDocument/didOpen", opened("main.ba", text))));
        session.write(
                frame(
                        message(
                                3,
                                "textDocument/hover",
                                at("main.ba", text, text.lastIndexOf("answer")))));
        session.write(frame(message(null, "exit", Map.of())));
        return session.toByteArray();
    }

    private static void assertAnswersAfterDeepNesting(byte[] output) throws Exception {
        Map<?, ?> hover = null;
        boolean isAnswered = false;
        InputStream in = new ByteArrayInputStream(output);
        for (String frame = nextFrame(in); frame != null; frame = nextFrame(in)) {
            Map<String, Object> message = JSON.std.mapFrom(frame);
            if (Integer.valueOf(2).equals(message.get("id"))) {
                isAnswered = message.containsKey("result") || message.containsKey("error");
            } else if (Integer.valueOf(3).equals(message.get("id"))) {
                hover = message;
            }
        }
        assertTrue(isAnswered, "No answer about the deeply nested document");
        assertNotNull(hover, "No answer after the deeply nested document");
        assertTrue(String.valueOf(hover.get("result")).contains("answer"), hover.toString());
    }

    private static String nextFrame(InputStream in) throws Exception {
        StringBuilder header = new StringBuilder();
        while (header.indexOf("\r\n\r\n") < 0) {
            int c = in.read();
            if (c < 0) {
                return null;
            }
            header.append((char) c);
        }
        int length = Integer.parseInt(header.toString().replaceAll("(?s)[^0-9]*([0-9]+).*", "$1"));
        return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    }

    private static byte[] frame(String json) {
        int length = json.getBytes(StandardCharsets.UTF_8).length;
        return ("Content-Length: " + length + "\r\n\r\n" + json).getBytes(StandardCharsets.UTF_8);
    }

    private static String message(Integer id, String method, Map<String, Object> params)
            throws Exception {
        return JSON.std.asString(
                id == null
                        ? Map.of("jsonrpc", "2.0", "method", method, "params", params)
                        : Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
    }

    private Object ask(BabbleLspHost host, String method, String name, String text, int offset)
            throws Exception {
        Map<String, Object> params = at(name, text, offset);
        Map<String, Object> response =
                JSON.std.mapFrom(
                        host.handleLspMessage(message(1, "textDocument/" + method, params)));
        assertNull(response.get("error"), () -> method + ": " + response);
        return response.get("result");
    }

    private Map<String, Object> at(String name, String text, int offset) {
        String head = text.substring(0, offset);
        long line = head.chars().filter(c -> c == '\n').count();
        int character = offset - (head.lastIndexOf('\n') + 1);
        return Map.of(
                "textDocument",
                Map.of("uri", uri(name)),
                "position",
                Map.of("line", line, "character", character),
                "context",
                Map.of("includeDeclaration", true));
    }

    private Map<String, Object> opened(String name, String text) {
        return Map.of("textDocument", Map.of("uri", uri(name), "version", 1, "text", text));
    }

    private List<Map<String, Object>> open(BabbleLspHost host, String name, String text)
            throws Exception {
        return notify(host, "textDocument/didOpen", opened(name, text));
    }

    private List<Map<String, Object>> change(BabbleLspHost host, String name, String text)
            throws Exception {
        return notify(
                host,
                "textDocument/didChange",
                Map.of(
                        "textDocument",
                        Map.of("uri", uri(name), "version", 2),
                        "contentChanges",
                        List.of(Map.of("text", text))));
    }

    private List<Map<String, Object>> watched(BabbleLspHost host, String name, int changeType)
            throws Exception {
        return notify(
                host,
                "workspace/didChangeWatchedFiles",
                Map.of("changes", List.of(Map.of("uri", uri(name), "type", changeType))));
    }

    /** Sends a notification and returns those that the server sends back. */
    private static List<Map<String, Object>> notify(
            BabbleLspHost host, String method, Map<String, Object> params) throws Exception {
        host.handleLspMessage(message(null, method, params));
        List<Map<String, Object>> sent = new ArrayList<>();
        for (String notification : host.drainNotifications()) {
            sent.add(JSON.std.mapFrom(notification));
        }
        return sent;
    }

    /** The errors in the last diagnostics published for {@code uri}. */
    private static List<Object> errors(List<Map<String, Object>> sent, String uri) {
        List<Object> errors = null;
        for (Map<String, Object> notification : sent) {
            Map<?, ?> params = (Map<?, ?>) notification.get("params");
            if (uri.equals(params.get("uri"))) {
                errors = new ArrayList<>();
                for (Object d : (List<?>) params.get("diagnostics")) {
                    if (((Number) ((Map<?, ?>) d).get("severity")).intValue() == 1) {
                        errors.add(d);
                    }
                }
            }
        }
        assertNotNull(errors, () -> "No diagnostics were published for " + uri + ": " + sent);
        return errors;
    }

    private void assertErrorCount(int expected, List<Map<String, Object>> sent, String name) {
        List<Object> errors = errors(sent, uri(name));
        assertEquals(expected, errors.size(), errors::toString);
    }

    private static String diagnosticsTool(BabbleLspHost host, Map<String, Object> arguments)
            throws Exception {
        return tool(host, "babble_diagnostics", arguments);
    }

    private static String tool(BabbleLspHost host, String name, Map<String, Object> arguments)
            throws Exception {
        return host.handleMcpMessage(
                message(1, "tools/call", Map.of("name", name, "arguments", arguments)));
    }

    private BabbleLspHost host(boolean oracle) {
        return new BabbleLspHost(
                WorkspaceDiscovery.discover(tmp, List.of(), List.of()), oracle, false);
    }

    private String uri(String name) {
        return "file://" + tmp.resolve(name);
    }

    private void write(String name, String text) throws Exception {
        Path path = tmp.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }

    private static Path repository() {
        Path dir = Path.of("").toAbsolutePath();
        return Files.isDirectory(dir.resolve("babble-lsp")) ? dir : dir.getParent();
    }

    private static boolean isNodeAvailable() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
