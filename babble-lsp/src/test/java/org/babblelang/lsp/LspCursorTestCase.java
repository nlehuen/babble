package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests what the server says about the place where the cursor is: hover, signature help, and the
 * dimensions of tensor types ({@code BIP086-I17}). A {@code |} marks the cursor.
 */
class LspCursorTestCase {

    private static final Pattern INFERRED = Pattern.compile("\\*\\*Inferred type:\\*\\* `(.*?)`");

    private static final String SHAPES =
            """
            def Point = record (px: int, tag: string?)
            def Shape = class (def at: Point, var name: string) (
                # Moves it.
                def move = fn (dx: int, dy: int = 0): Point -> (Point(this.at.px + dx + dy, null))
            )
            def Op = enum (def Add; def Sub)
            """;

    @TempDir Path tmp;

    /** Both checkers know the type of the word at the cursor, not of something around it. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '~',
            value = {
                "def f = fn (s: Shape): int -> (s.|at.px)~Point",
                "def f = fn (s: Shape): int -> (s.at.p|x)~int",
                "def f = fn (l: list of string): void -> (for w| in l do (println(w)))~string",
                "def f = fn (l: list of string): void -> (for w in l do (println(w|)))~string",
                "def f = fn (): void -> (def t|wo = 2.5; println(two))~double",
                "def f = fn (): void -> (def two = 2.5; println(two|))~double",
                "def f = fn (p: Point): string -> (if p.tag != null then (p.t|ag) else (\"\"))~string",
                "def f = fn (p: Point?): int -> (if p != null then (p|.px) else (0))~Point",
                "def f = fn (n: int, m: int): bool -> (n| == m)~int",
                "def f = fn (n: int, b: bool): bool -> (b and n| > 1)~int"
            })
    void hoverShowsTheTypeOfTheWord(String marked, String type) throws Exception {
        for (boolean isCompiler : new boolean[] {false, true}) {
            String hover = hover(isCompiler, SHAPES + marked + "\n");
            assertNotNull(hover, marked);
            Matcher inferred = INFERRED.matcher(hover);
            String shown = inferred.find() ? inferred.group(1) : hover;
            // What the declaration already says is not repeated.
            assertTrue(
                    shown.equals(type) || (!isCompiler && shown.contains(": " + type + "\n")),
                    () -> isCompiler + " " + marked + ": " + hover);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"+ 1.5", "otherwise 1.5", "is int", "and true", "\n", "\ndef g = 1"})
    void hoverIgnoresWhatFollowsTheWord(String next) throws Exception {
        String hover =
                hover(false, "def f = fn (n: int?): any -> (\n    n|\n    " + next + "\n)\n");
        assertTrue(hover.contains("param n: int?") && !hover.contains("Inferred"), hover);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "def f = fn (s: Shape): Point -> (s.move(d|x: 1))",
                "def f = fn (s: Sha|pe): Point -> (s.move(1))",
                "def f = fn (n: i|nt): int -> (n)",
                "def f = fn (s: Shape): Point -> (s.move( | 1))",
            })
    void hoverSaysNothingOfWhatIsAround(String marked) throws Exception {
        for (boolean isCompiler : new boolean[] {false, true}) {
            String hover = hover(isCompiler, SHAPES + marked + "\n");
            assertFalse(
                    hover != null && hover.contains("Inferred"),
                    () -> isCompiler + " " + marked + ": " + hover);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "def two = 2 # the two| of it\nprintln(two)\n",
                "# the two|\ndef two = 2\nprintln(two)\n",
                "println(1) # println|"
            })
    void hoverIsQuietInComments(String marked) throws Exception {
        assertNull(hover(false, marked), marked);
        assertNull(hover(true, marked), marked);
    }

    /** The compiler counts in UTF-16 units, whatever the client does. */
    @Test
    void hoverFindsWordsAfterOtherLetters() throws Exception {
        String text = "def two = 2.5; println(\"éé𝄞é\", two)\n";
        int offset = text.lastIndexOf("two");
        for (String encoding : List.of("utf-8", "utf-16")) {
            int character =
                    "utf-8".equals(encoding)
                            ? text.substring(0, offset).getBytes(StandardCharsets.UTF_8).length
                            : offset;
            try (BabbleLspHost host = host(true)) {
                Map<String, Object> general = Map.of("positionEncodings", List.of(encoding));
                request(
                        host,
                        "initialize",
                        Map.of(
                                "rootUri",
                                tmp.toUri().toString(),
                                "capabilities",
                                Map.of("general", general)));
                open(host, text);
                Map<String, Object> position = Map.of("line", 0, "character", character);
                String hover = textOf(request(host, "textDocument/hover", at(position)));
                assertTrue(hover != null && hover.contains("Inferred"), encoding + hover);
            }
        }
    }

    /** With a debounced analysis, the portable checker answers until the compiler is done. */
    @Test
    void hoverDoesNotWaitForTheCompiler() throws Exception {
        String text = "def two = 2.5\nprintln(two)\n";
        String now = serveHover(0L, text);
        assertTrue(
                now.contains("double")
                        && now.contains("Inferred type")
                        && now.contains("Capability"),
                now);
        String later = serveHover(600_000L, text);
        assertTrue(
                later.contains("double")
                        && !later.contains("Inferred type")
                        && later.contains("Capability"),
                later);
    }

    @Test
    void anAnalysisInTheBackgroundIsNeitherStartedNorOutdated() throws Exception {
        Map<String, String> texts = new HashMap<>();
        BabbleCoreOracle oracle = oracle(texts);
        oracle.setAnalyzedInBackground(true);
        String uri = uri("main.ba");
        texts.put(uri, "def two = 2.5\nprintln(two)\n");
        assertNull(oracle.hoverAtJson(uri, 1, 5));
        assertNotNull(oracle.analyzeDocumentJson(uri));
        assertTrue(oracle.hoverAtJson(uri, 1, 5).contains("\"double\""));

        // Until this text is known to be broken, the last good one says nothing about it.
        texts.put(uri, "def two = 2.5\nprintln(two\n");
        oracle.invalidate(uri);
        assertNull(oracle.hoverAtJson(uri, 1, 5));
        oracle.analyzeDocumentJson(uri);
        assertTrue(oracle.hoverAtJson(uri, 1, 5).contains("\"double\""));
        assertNull(oracle.hoverAtJson(uri, 2, 10), "this line has changed");
    }

    /** An import that changes while its importer is analyzed. */
    @Test
    void anOutdatedAnalysisIsNotKept() throws Exception {
        Map<String, String> texts = new HashMap<>();
        BabbleCoreOracle[] oracle = new BabbleCoreOracle[1];
        String main = uri("main.ba");
        String lib = uri("lib.ba");
        texts.put(main, "def lib = import(\"lib.ba\")\ndef y = lib.x\nprintln(y)\n");
        texts.put(lib, "export def x = 1\n");
        boolean[] isRead = new boolean[1];
        oracle[0] =
                new BabbleCoreOracle(
                        WorkspaceDiscovery.discover(tmp, List.of(), List.of()),
                        uri -> {
                            String text = texts.get(uri);
                            if (uri.equals(lib) && !isRead[0]) {
                                isRead[0] = true;
                                return text;
                            }
                            if (uri.equals(lib) && text.endsWith("= 1\n")) {
                                texts.put(lib, "export def x = \"s\"\n");
                                oracle[0].invalidate(lib);
                                oracle[0].invalidate(main);
                            }
                            return text;
                        },
                        false);
        assertNotNull(oracle[0].analyzeDocumentJson(main));
        assertTrue(texts.get(lib).endsWith("\"s\"\n"), "the import has changed meanwhile");
        String hover = oracle[0].hoverAtJson(main, 2, 5);
        assertTrue(hover.contains("\"string\""), hover);
    }

    /** What is called, how many signatures it has, and the parameter at the cursor. */
    @ParameterizedTest
    @CsvSource(
            delimiter = '~',
            value = {
                "def f = fn (s: Shape): Point -> (s.move(|))~move~dx: int",
                "def f = fn (s: Shape): Point -> (s.move(1, |))~move~dy: int",
                "def f = fn (s: Shape): Point -> (s.move(1, |~move~dy: int",
                "def f = fn (s: Shape): Point -> (s.move(dy: |1, dx: 2))~move~dy: int",
                "def f = fn (s: Shape): Point -> (s.move((1 + |2), 3))~move~dx: int",
                "def f = fn (s: Shape): Point -> (s.move(list(1, 2).size(), |3))~move~dy: int",
                "def f = fn (s: Shape): Point -> (s.move(s.move(1, 2).px|, 3))~move~dx: int",
                "def f = fn (l: list of Shape): Point -> (l.get(0).move(1, |2))~move~dy: int",
                "println(Point(1, |null))~Point~tag: string?",
                "def f = fn (g: fn (int, string): int): int -> (g(1, |\"\"))~g~string",
                "def f = fn (): int -> (def h = fn (a: int, b: bool): int -> (a); h(1, |true))~h~b: bool",
                "def f = fn (s: string): string -> (s.substring(1, |2))~substring~end: int",
                "def f = fn (s: string): string -> (s.substring(1, |~substring~end: int"
            })
    void signatureHelpFollowsTheCursor(String marked, String name, String parameter)
            throws Exception {
        for (boolean isCompiler : new boolean[] {false, true}) {
            Map<?, ?> help = signatureHelp(isCompiler, SHAPES + marked + "\n");
            assertNotNull(help, marked);
            List<?> signatures = (List<?>) help.get("signatures");
            Map<?, ?> active =
                    (Map<?, ?>) signatures.get(((Number) help.get("activeSignature")).intValue());
            String label = (String) active.get("label");
            assertTrue(label.contains(name), label);
            List<?> parameters = (List<?>) active.get("parameters");
            for (Object p : parameters) {
                String text = (String) ((Map<?, ?>) p).get("label");
                assertTrue(label.contains(text), () -> text + " is not in " + label);
            }
            int at = ((Number) help.get("activeParameter")).intValue();
            assertEquals(parameter, ((Map<?, ?>) parameters.get(at)).get("label"), marked);
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "println(1)|",
                "def f = fn (|a: int): int -> (a)",
                "def f = fn (a: int): int -> (a + |1)",
                "if (|true) then (println(1))",
                "println(1) # f(|",
                "println((fn (a: int): int -> (a + |1))(2))"
            })
    void signatureHelpIsQuietOutsideOfCalls(String marked) throws Exception {
        assertNull(signatureHelp(false, marked + "\n"), marked);
    }

    @Test
    void completionOffersDimensions() throws Exception {
        String config =
                """
                def Inner = record (heads: int)
                def Config = record (hiddenDim: int, label: string, inner: Inner) (
                    def double = fn (): int -> (this.hiddenDim * 2)
                )
                """;
        String whole = "def f = fn (cfg: Config, x: tensor of (float, cfg.|)): int -> (1)\n";
        assertEquals("[hiddenDim, inner]", labels(config + whole));
        String started = "def f = fn (cfg: Config, x: tensor of (float, cfg.hid|)): int -> (1)\n";
        assertEquals("[hiddenDim]", labels(config + started));
        String nested = "def f = fn (cfg: Config, x: tensor of (float, cfg.inner.|)): int -> (1)\n";
        assertEquals("[heads]", labels(config + nested));
    }

    private String labels(String marked) throws Exception {
        TreeSet<String> labels = new TreeSet<>();
        Map<?, ?> found = (Map<?, ?>) ask(false, "textDocument/completion", marked);
        for (Object item : (List<?>) found.get("items")) {
            labels.add((String) ((Map<?, ?>) item).get("label"));
        }
        return labels.toString();
    }

    private String hover(boolean isCompiler, String marked) throws Exception {
        return textOf(ask(isCompiler, "textDocument/hover", marked));
    }

    private static String textOf(Object hover) {
        return hover == null
                ? null
                : (String) ((Map<?, ?>) ((Map<?, ?>) hover).get("contents")).get("value");
    }

    private Map<?, ?> signatureHelp(boolean isCompiler, String marked) throws Exception {
        return (Map<?, ?>) ask(isCompiler, "textDocument/signatureHelp", marked);
    }

    private Object ask(boolean isCompiler, String method, String marked) throws Exception {
        try (BabbleLspHost host = host(isCompiler)) {
            String text = marked.replace("|", "");
            open(host, text);
            return request(host, method, at(position(text, marked.indexOf('|'))));
        }
    }

    /** Hovers over the first name of a document that was just opened, as a client does. */
    private String serveHover(long debounceMs, String text) throws Exception {
        ByteArrayOutputStream in = new ByteArrayOutputStream();
        List<String> messages = new ArrayList<>();
        messages.add(message(null, "textDocument/didOpen", document(text)));
        messages.add(message(1, "textDocument/hover", at(position(text, 5))));
        for (String m : messages) {
            byte[] body = m.getBytes(StandardCharsets.UTF_8);
            in.writeBytes(
                    ("Content-Length: " + body.length + "\r\n\r\n")
                            .getBytes(StandardCharsets.UTF_8));
            in.writeBytes(body);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (BabbleLspHost host = host(true)) {
            new JsonRpcTransport(host, tmp, debounceMs)
                    .serveLsp(new ByteArrayInputStream(in.toByteArray()), out);
        }
        for (String part : out.toString(StandardCharsets.UTF_8).split("Content-Length: \\d+\\s+")) {
            if (part.contains("\"contents\"")) {
                return part;
            }
        }
        throw new AssertionError("No hover in " + out.toString(StandardCharsets.UTF_8));
    }

    private void open(BabbleLspHost host, String text) throws Exception {
        host.handleLspMessage(message(null, "textDocument/didOpen", document(text)));
    }

    private Map<String, Object> document(String text) {
        return Map.of("textDocument", Map.of("uri", uri("main.ba"), "version", 1, "text", text));
    }

    private Map<String, Object> at(Map<String, Object> position) {
        return Map.of("textDocument", Map.of("uri", uri("main.ba")), "position", position);
    }

    private static Object request(BabbleLspHost host, String method, Map<String, Object> params)
            throws Exception {
        Map<String, Object> response =
                JSON.std.mapFrom(host.handleLspMessage(message(1, method, params)));
        assertNull(response.get("error"), () -> method + ": " + response);
        return response.get("result");
    }

    private static String message(Integer id, String method, Map<String, Object> params)
            throws Exception {
        Map<String, Object> message = new HashMap<>();
        message.put("jsonrpc", "2.0");
        message.put("method", method);
        message.put("params", params);
        if (id != null) {
            message.put("id", id);
        }
        return JSON.std.asString(message);
    }

    private static Map<String, Object> position(String text, int offset) {
        String head = text.substring(0, offset);
        long line = head.chars().filter(c -> c == '\n').count();
        return Map.of("line", line, "character", offset - (head.lastIndexOf('\n') + 1));
    }

    private BabbleCoreOracle oracle(Map<String, String> texts) {
        return new BabbleCoreOracle(
                WorkspaceDiscovery.discover(tmp, List.of(), List.of()), texts::get, false);
    }

    private BabbleLspHost host(boolean isCompiler) {
        return new BabbleLspHost(
                WorkspaceDiscovery.discover(tmp, List.of(), List.of()), isCompiler, false);
    }

    private String uri(String name) {
        return "file://" + tmp.resolve(name);
    }
}
