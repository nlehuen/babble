package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests that a server which keeps what it checked ({@code BIP086-I16}) reports the same as one that
 * just started, whatever happened to the files in between.
 */
class LspIncrementalTestCase {

    private static final int CREATED = 1;
    private static final int CHANGED = 2;
    private static final int DELETED = 3;

    @TempDir Path tmp;

    /** The text of each open document. */
    private final Map<String, String> buffers = new TreeMap<>();

    private int version;

    @Test
    void eachModuleIsCheckedOnce() throws Exception {
        int count = 40;
        write(name(0), "export def x0 = 0\n");
        for (int i = 1; i < count; i++) {
            String value = "export def x" + i + " = m.x" + (i - 1) + " + 1\n";
            write(name(i), "def m = import(\"" + name(i - 1) + "\")\n" + value);
        }
        try (BabbleLspHost host = host()) {
            findSymbols(host);
            assertEquals(count, host.getCheckCount());
            findSymbols(host);
            assertEquals(count, host.getCheckCount());

            // What the last module exports has no importer.
            write(name(count - 1), "export def last = 1\n");
            watched(host, name(count - 1), CHANGED);
            findSymbols(host);
            assertEquals(count + 1, host.getCheckCount());

            // Every module but the changed last one imports the first, directly or not.
            write(name(0), "export def x0 = 1.5\n");
            watched(host, name(0), CHANGED);
            findSymbols(host);
            assertEquals(count + 1 + count - 1, host.getCheckCount());
        }
    }

    /** The same import text names a file next to the importer, or one at the root. */
    @Test
    void theSameImportTextNamesDifferentFiles() throws Exception {
        write("a.ba", "export def x = \"root\"\n");
        write("lib/a.ba", "export def x = 1\n");
        write("lib/b.ba", "def m = import(\"a.ba\")\nexport def y: int = m.x\n");
        write(
                "main.ba",
                """
                def r = import("a.ba")
                def b = import("lib/b.ba")
                def l = import("lib/a.ba")
                println(b.y)
                def s: string = r.x
                def n: int = l.x
                println(s + string(n))
                """);
        try (BabbleLspHost host = host()) {
            assertEquals(List.of(), messages(host, "main.ba"));
            assertEquals(List.of(), messages(host, "lib/b.ba"));
        }
    }

    /** {@code c.ba} is imported by {@code b.ba} before {@code main.ba} imports it too. */
    @Test
    void membersAreFoundWhoeverImportedTheirModuleFirst() throws Exception {
        write("c.ba", "export def P = class (def v: int) (def go = fn (): int -> (this.v))\n");
        write("b.ba", "def c = import(\"c.ba\")\nexport def one = c.P(1).go()\n");
        write(
                "main.ba",
                """
                def b = import("b.ba")
                def c = import("c.ba")
                def s: string = c.P(b.one).go()
                println(s)
                """);
        try (BabbleLspHost host = host()) {
            assertEquals(
                    List.of("Type mismatch: cannot assign 'int' to 'string'"),
                    messages(host, "main.ba"));
        }
    }

    /** A value that a module re-exports has the type that it was given, or is declared with. */
    @Test
    void reexportedValuesUseTheirModule() throws Exception {
        write("a.ba", "export def x = 1\n");
        write("b.ba", "def a = import(\"a.ba\")\nexport def y = a.x\nexport def z: int = a.x\n");
        write("c.ba", "def b = import(\"b.ba\")\nexport def s: string = b.y\n");
        write("d.ba", "def b = import(\"b.ba\")\nexport def s: string = b.z\n");
        try (BabbleLspHost host = host()) {
            List<String> mismatch = List.of("Type mismatch: cannot assign 'int' to 'string'");
            assertEquals(List.of(), messages(host, "b.ba"));
            assertEquals(mismatch, messages(host, "c.ba"));
            assertEquals(mismatch, messages(host, "d.ba"));
        }
    }

    @Test
    void aNewFileTakesOverAnImport() throws Exception {
        write("a.ba", "export def x = 1\n");
        write("lib/b.ba", "def a = import(\"a.ba\")\nexport def y: int = a.x\n");
        write("main.ba", "def b = import(\"lib/b.ba\")\nprintln(b.y)\n");
        try (BabbleLspHost host = host()) {
            assertEquals(List.of(), messages(host, "lib/b.ba"));
            write("lib/a.ba", "export def z = 1\n");
            watched(host, "lib/a.ba", CREATED);
            assertEquals(
                    List.of("No such member 'x' on type 'module(a.ba)'"),
                    messages(host, "lib/b.ba"));
            assertSameAsFresh(host, "main.ba");
            Files.delete(tmp.resolve("lib/a.ba"));
            watched(host, "lib/a.ba", DELETED);
            assertEquals(List.of(), messages(host, "lib/b.ba"));
        }
    }

    /** {@code main.ba} imports the missing file through {@code b.ba} only. */
    @Test
    void aNewFileReachesIndirectImporters() throws Exception {
        write("b.ba", "def a = import(\"a.ba\")\nexport def y = a.x\n");
        write("main.ba", "def b = import(\"b.ba\")\ndef s: string = b.y\nprintln(s)\n");
        try (BabbleLspHost host = host()) {
            assertEquals(List.of(), messages(host, "main.ba"));
            write("a.ba", "export def x = 1\n");
            watched(host, "a.ba", CREATED);
            assertEquals(
                    List.of("Type mismatch: cannot assign 'int' to 'string'"),
                    messages(host, "main.ba"));
        }
    }

    /** The server may learn that a file exists only after its document was opened. */
    @Test
    void aFileCreatedWhileItIsOpenIsFound() throws Exception {
        write("main.ba", "def a = import(\"a.ba\")\nprintln(a.x)\n");
        try (BabbleLspHost host = host()) {
            assertEquals(List.of("Module not found: a.ba"), messages(host, "main.ba"));
            write("a.ba", "export def x = 1\n");
            open(host, "a.ba", "export def x = 1\n");
            watched(host, "a.ba", CREATED);
            assertEquals(List.of(), messages(host, "main.ba"));
        }
    }

    /** Without {@code lib/b.ba}, {@code lib/a.ba} imports {@code b.ba}, which imports it. */
    @Test
    void closingADocumentMayLeaveModulesThatImportEachOther() throws Exception {
        write("b.ba", "def a = import(\"lib/a.ba\")\nexport def x = 1\nprintln(a.y)\n");
        write("lib/a.ba", "def b = import(\"b.ba\")\nexport def y = 1\nprintln(b.x)\n");
        try (BabbleLspHost host = host()) {
            open(host, "lib/a.ba", Files.readString(tmp.resolve("lib/a.ba")));
            open(host, "lib/b.ba", "export def x = 1\n");
            assertEquals(List.of(), messages(host, "b.ba"));
            assertEquals(List.of(), messages(host, "lib/a.ba"));
            close(host, "lib/b.ba");
            assertSameAsFresh(host, "b.ba");
            assertSameAsFresh(host, "lib/a.ba");
        }
    }

    /**
     * Applies random changes to small modules that import each other, and compares the server with
     * a new one after each step. A seed always replays the same steps: add the seed of a failure
     * here.
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12})
    void randomChangesLeaveNothingStale(int seed) throws Exception {
        Random random = new Random(seed);
        // Half of the seeds import in one order only, so that few modules import each other.
        RandomModules modules = new RandomModules(random, seed % 2 == 0);
        for (String name : RandomModules.NAMES) {
            if (random.nextInt(5) > 0) {
                write(name, modules.text(name));
            }
        }
        List<String> history = new ArrayList<>();
        try (BabbleLspHost host = host()) {
            for (int step = 0; step < 200; step++) {
                for (int i = random.nextInt(2); i >= 0; i--) {
                    history.add(applyRandomChange(host, random, modules));
                }
                List<String> names = new ArrayList<>(RandomModules.NAMES);
                Collections.shuffle(names, random);
                try (BabbleLspHost fresh = freshHost()) {
                    for (String name : names) {
                        if (buffers.containsKey(name) || Files.exists(tmp.resolve(name))) {
                            assertEquals(
                                    diagnostics(fresh, name),
                                    diagnostics(host, name),
                                    () -> describe(seed, name, history));
                        }
                    }
                }
            }
        }
    }

    private String applyRandomChange(BabbleLspHost host, Random random, RandomModules modules)
            throws Exception {
        String name = RandomModules.NAMES.get(random.nextInt(RandomModules.NAMES.size()));
        String text = modules.text(name);
        Path path = tmp.resolve(name);
        boolean isOnDisk = Files.exists(path);
        boolean isOpen = buffers.containsKey(name);
        int kind = random.nextInt(7);
        if (kind == 0 && isOnDisk) {
            Files.delete(path);
            watched(host, name, DELETED);
            return "delete " + name;
        }
        if (kind == 1 && isOnDisk) {
            String before = Files.readString(path);
            write(name, text);
            watched(host, name, CHANGED);
            diagnostics(host, name);
            write(name, before);
            watched(host, name, CHANGED);
            return "change and restore " + name;
        }
        if (kind == 2 && isOpen) {
            close(host, name);
            return "close " + name;
        }
        if (kind >= 3 && kind <= 5) {
            if (isOpen) {
                change(host, name, text);
                return "edit " + name;
            }
            open(host, name, text);
            return "open " + name;
        }
        write(name, text);
        watched(host, name, isOnDisk ? CHANGED : CREATED);
        return "write " + name;
    }

    private String describe(int seed, String name, List<String> history) {
        StringBuilder out = new StringBuilder("seed " + seed + ", " + name + " after " + history);
        for (String n : RandomModules.NAMES) {
            try {
                Path path = tmp.resolve(n);
                String text = buffers.get(n);
                if (text != null || Files.exists(path)) {
                    out.append("\n--- ").append(n).append(text != null ? " (open)\n" : "\n");
                    out.append(text != null ? text : Files.readString(path));
                }
            } catch (java.io.IOException e) {
                out.append(e);
            }
        }
        return out.toString();
    }

    /** Writes modules that export a class and a value, and use those of the modules they import. */
    private record RandomModules(Random random, boolean isOrdered) {
        static final List<String> NAMES =
                List.of("a.ba", "b.ba", "c.ba", "d.ba", "lib/a.ba", "lib/b.ba", "lib/e.ba");
        private static final List<String> TYPES = List.of("int", "string", "bool");
        private static final List<String> VALUES = List.of("1", "\"s\"", "true");

        String text(String name) {
            List<String> others = new ArrayList<>(NAMES);
            if (isOrdered) {
                others = others.subList(NAMES.indexOf(name) + 1, NAMES.size());
            } else {
                others.remove(name);
            }
            int imports = others.isEmpty() ? 0 : random.nextInt(4);
            StringBuilder out = new StringBuilder();
            if (random.nextInt(3) == 0) {
                out.append("# import(\"zz.ba\")\n");
            }
            for (int i = 0; i < imports; i++) {
                String spec = pick(others);
                if (name.startsWith("lib/") && random.nextInt(3) > 0) {
                    spec = spec.replace("lib/", "");
                }
                out.append("def m" + i + " = import(\"" + spec + "\")\n");
            }
            String type = pick(TYPES);
            String go = "fn (n: " + pick(TYPES) + "): " + type + " -> (this.v)";
            out.append("export def P = class (def v: " + type + ") (def go = " + go + ")\n");
            String x = random.nextInt(3) == 0 ? "x2" : "x";
            out.append("export def " + x + " = " + pick(VALUES) + "\n");
            for (int i = 0; i < imports; i++) {
                out.append(use(i)).append('\n');
            }
            return out.toString();
        }

        private String use(int i) {
            String m = "m" + i;
            return switch (random.nextInt(6)) {
                case 0 -> "export def Q" + m + " = " + m + ".P";
                case 1 -> "export def y" + m + " = " + m + ".x";
                case 2 -> "def u" + m + ": " + pick(TYPES) + " = " + m + ".x";
                case 3 -> {
                    String call = ".P(" + pick(VALUES) + ").go(" + pick(VALUES) + ")";
                    yield "def w" + m + ": " + pick(TYPES) + " = " + m + call;
                }
                case 4 -> "export def z" + m + " = fn (p: " + m + ".P) -> (p.v)";
                default -> "def r" + m + ": " + pick(TYPES) + " = " + m + ".Qm0(1).v";
            };
        }

        private String pick(List<String> from) {
            return from.get(random.nextInt(from.size()));
        }
    }

    private void assertSameAsFresh(BabbleLspHost host, String name) throws Exception {
        try (BabbleLspHost fresh = freshHost()) {
            assertEquals(diagnostics(fresh, name), diagnostics(host, name), name);
        }
    }

    /** A new server with the same open documents. */
    private BabbleLspHost freshHost() throws Exception {
        BabbleLspHost fresh = host();
        for (Map.Entry<String, String> buffer : buffers.entrySet()) {
            sendOpen(fresh, buffer.getKey(), buffer.getValue());
        }
        return fresh;
    }

    private List<String> messages(BabbleLspHost host, String name) throws Exception {
        return diagnostics(host, name).stream()
                .map(d -> String.valueOf(((Map<?, ?>) d).get("message")))
                .toList();
    }

    private List<?> diagnostics(BabbleLspHost host, String name) throws Exception {
        Object report =
                request(
                        host,
                        "textDocument/diagnostic",
                        Map.of("textDocument", Map.of("uri", uri(name))));
        return (List<?>) ((Map<?, ?>) report).get("items");
    }

    private static void findSymbols(BabbleLspHost host) throws Exception {
        Object found = request(host, "workspace/symbol", Map.of("query", "x"));
        assertFalse(((List<?>) found).isEmpty());
    }

    private void open(BabbleLspHost host, String name, String text) throws Exception {
        buffers.put(name, text);
        sendOpen(host, name, text);
    }

    private void sendOpen(BabbleLspHost host, String name, String text) throws Exception {
        version++;
        send(
                host,
                "textDocument/didOpen",
                Map.of("textDocument", Map.of("uri", uri(name), "version", version, "text", text)));
    }

    private void change(BabbleLspHost host, String name, String text) throws Exception {
        buffers.put(name, text);
        version++;
        send(
                host,
                "textDocument/didChange",
                Map.of(
                        "textDocument",
                        Map.of("uri", uri(name), "version", version),
                        "contentChanges",
                        List.of(Map.of("text", text))));
    }

    private void close(BabbleLspHost host, String name) throws Exception {
        buffers.remove(name);
        send(host, "textDocument/didClose", Map.of("textDocument", Map.of("uri", uri(name))));
    }

    private void watched(BabbleLspHost host, String name, int changeType) throws Exception {
        send(
                host,
                "workspace/didChangeWatchedFiles",
                Map.of("changes", List.of(Map.of("uri", uri(name), "type", changeType))));
    }

    private static Object request(BabbleLspHost host, String method, Map<String, Object> params)
            throws Exception {
        Map<String, Object> message =
                Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", params);
        Map<String, Object> response =
                JSON.std.mapFrom(host.handleLspMessage(JSON.std.asString(message)));
        assertNull(response.get("error"), () -> method + ": " + response);
        return response.get("result");
    }

    private static void send(BabbleLspHost host, String method, Map<String, Object> params)
            throws Exception {
        host.handleLspMessage(
                JSON.std.asString(Map.of("jsonrpc", "2.0", "method", method, "params", params)));
        host.drainNotifications();
    }

    private BabbleLspHost host() {
        return new BabbleLspHost(
                WorkspaceDiscovery.discover(tmp, List.of(), List.of()), false, false);
    }

    private static String name(int i) {
        return "m" + i + ".ba";
    }

    private String uri(String name) {
        return "file://" + tmp.resolve(name);
    }

    private void write(String name, String text) throws Exception {
        Path path = tmp.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }
}
