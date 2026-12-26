package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests {@code textDocument/rename} ({@code BIP086-I14}). A fixture wraps each occurrence of the
 * renamed declaration in guillemets: renaming from any of them must edit exactly all of them, and
 * the Babble compiler must accept the program before and after.
 */
class LspRenameTestCase {

    private static final char OPEN = '«';
    private static final char CLOSE = '»';

    @TempDir Path tmp;

    @Test
    void parametersAndTheirLabels() throws Exception {
        assertRenames(
                Map.of(
                        "area.ba",
                        """
                        export def area = fn («width»: int, height: int = «width»): int -> («width» * height)
                        def same = area
                        def width = 7
                        println(area(«width»: 3, height: width))
                        println(same(«width»: 3))
                        def other = fn (width: int): int -> (width)
                        println(other(width: 1))
                        def apply = fn calling f (f: fn (width: int): int): int -> (f(2))
                        println(apply(fn (width: int) -> (width + 1)))
                        """,
                        "use.ba",
                        """
                        def a = import("area.ba")
                        println(a.area(«width»: 5))
                        """));
    }

    @Test
    void localBindings() throws Exception {
        assertRenames(
                Map.of(
                        "for.ba",
                        """
                        def item = 0
                        for «item» in list(1, 2) do (println(«item»))
                        println(item)
                        """));
        assertRenames(
                Map.of(
                        "catch.ba",
                        """
                        try (println("x")) catch «failed»: exception (println(«failed»))
                        """));
        assertRenames(
                Map.of(
                        "match.ba",
                        """
                        def P = record (x: int, y: int)
                        def f = fn (v: any): int -> (
                            match v
                                case is P(x: def «got», y: 1) then («got»)
                                case is int then (0)
                                else (1)
                        )
                        println(f(P(1, 1)))
                        """));
        assertRenames(
                Map.of(
                        "destructure.ba",
                        """
                        def P = record (x: int, y: int)
                        def P(x: «left», y: right) = P(1, 2)
                        println(«left» + right)
                        """));
    }

    @Test
    void classesInTypesPatternsAndOtherModules() throws Exception {
        assertRenames(
                Map.of(
                        "shape.ba",
                        """
                        export def «Shape» = class (def name: string) (
                            def twin = fn (): «Shape» -> («Shape»(this.name))
                        )
                        def names = fn (all: list of «Shape»): list of string -> (
                            def out = list of string ()
                            for s in all do (out.add(s.name))
                            out
                        )
                        def isShape = fn (x: any): bool -> (x is «Shape»)
                        def asShape = fn (x: any): «Shape»? -> (
                            match x
                                case is «Shape» then (x as «Shape»)
                                else (null)
                        )
                        println(names(list of «Shape» («Shape»("a"))).size())
                        println(isShape(1))
                        println(asShape(1) == null)
                        """,
                        "sub/use.ba",
                        """
                        def s = import("../shape.ba")
                        def label = fn (x: s.«Shape»): string -> (x.twin().name)
                        println(label(s.«Shape»("Shape")))
                        """));
    }

    @Test
    void interfaceMembersAndTheirImplementations() throws Exception {
        assertRenames(
                Map.of(
                        "sized.ba",
                        """
                        export def Sized = interface (
                            def «measure»: fn (): int
                        )
                        """,
                        "box.ba",
                        """
                        def m = import("sized.ba")
                        export def Box = class (def n: int) implements m.Sized (
                            def «measure» = fn (): int -> (this.n)
                        )
                        export def Ruler = class () (
                            def measure = fn (): int -> (1)
                        )
                        """,
                        "main.ba",
                        """
                        def m = import("sized.ba")
                        def b = import("box.ba")
                        def total = fn (s: m.Sized): int -> (s.«measure»())
                        println(total(b.Box(2)) + b.Box(3).«measure»() + b.Ruler().measure())
                        """));
    }

    @Test
    void recordFields() throws Exception {
        assertRenames(
                Map.of(
                        "point.ba",
                        """
                        export def Point = record («x»: int, y: int) (
                            def sum = fn (): int -> (this.«x» + this.y)
                        )
                        export def Other = record (x: int)
                        """,
                        "use.ba",
                        """
                        def p = import("point.ba")
                        def a = p.Point(«x»: 1, y: 2)
                        def o = p.Other(x: 3)
                        println(a.«x» + o.x)
                        def f = fn (v: any): int -> (
                            match v
                                case is p.Point(«x»: 1) then (1)
                                case is p.Other(x: 1) then (2)
                                else (0)
                        )
                        println(f(a))
                        """));
    }

    @Test
    void typeParametersEnumMembersAndImports() throws Exception {
        assertRenames(
                Map.of(
                        "generic.ba",
                        """
                        def first = fn of «T» (xs: list of «T»): «T» -> (
                            def x: «T» = xs.get(0)
                            x
                        )
                        def last = fn of T (xs: list of T): T -> (xs.get(xs.size() - 1))
                        println(first(list(1)) + last(list(2)))
                        """));
        assertRenames(
                Map.of(
                        "color.ba",
                        """
                        def Color = enum (
                            def «Red»
                            def Blue
                        )
                        def code = fn (c: Color): int -> (
                            match c
                                case Color.«Red» then (1)
                                case Color.Blue then (2)
                        )
                        println(code(Color.«Red»))
                        """));
        assertRenames(
                Map.of(
                        "lib.ba",
                        "export def Lib = class (def n: int)\n",
                        "main.ba",
                        """
                        def «lib» = import("lib.ba")
                        def f = fn (x: «lib».Lib): int -> (x.n)
                        println(f(«lib».Lib(1)))
                        """));
    }

    @Test
    void methodLocalsAreNotMembers() throws Exception {
        assertRenames(
                Map.of(
                        "local.ba",
                        """
                        def C = class (def size: int) (
                            def grown = fn (): int -> (
                                def «next» = this.size + 1
                                «next»
                            )
                            def next = fn (): int -> (0)
                        )
                        println(C(1).grown() + C(1).next())
                        """));
    }

    @Test
    void modulesReexportedByAnotherModule() throws Exception {
        assertRenames(
                Map.of(
                        "core/color.ba",
                        "export def «pack» = fn (r: int): int -> (r * 2)\n",
                        "core/core.ba",
                        """
                        export def color = import("color.ba")
                        """,
                        "tests/use.ba",
                        """
                        def core = import("../core/core.ba")
                        def color = core.color
                        println(color.«pack»(1) + core.color.«pack»(2))
                        """));
    }

    @Test
    void axiomParametersAreInert() throws Exception {
        assertRenames(
                Map.of(
                        "axiom.ba",
                        """
                        axiom java.util.Objects.hash: fn (item: any?): int
                        def twice = fn («item»: int): int -> («item» * 2)
                        println(twice(«item»: 2))
                        """));
    }

    /** A member binds no unqualified name, except in an enum body, where an alias names it. */
    @Test
    void bareNamesInsideOfTypes() throws Exception {
        assertRenames(
                Map.of(
                        "outer.ba",
                        """
                        def «size» = fn (n: int): int -> (n * 2)
                        def C = class (def n: int) (
                            def size = fn (): int -> («size»(this.n))
                        )
                        println(C(1).size() + «size»(3))
                        """));
        assertRenames(
                Map.of(
                        "member.ba",
                        """
                        def size = fn (n: int): int -> (n * 2)
                        def C = class (def n: int) (
                            def «size» = fn (): int -> (size(this.n))
                        )
                        println(C(1).«size»() + size(3))
                        """));
        assertRenames(
                Map.of(
                        "header.ba",
                        """
                        def C = class («width»: int, def height: int = 2) (
                            def width = «width» * 2
                            def area = fn (): int -> («width» * this.height + this.width)
                            def scaled = fn (width: int): int -> (width)
                        )
                        println(C(«width»: 3).area() + C(1).width + C(1).scaled(width: 2))
                        """));
        assertRenames(
                Map.of(
                        "alias.ba",
                        """
                        def Level = enum of int (
                            def «Low» = 1
                            def High = 2
                            def Lowest = «Low»
                        )
                        println(Level.«Low».value + Level.Lowest.value)
                        """));
    }

    @Test
    void refusesWithAReason() throws Exception {
        String shapes =
                """
                def «a» = 1
                def b = 2
                def f = fn (c: int): int -> (a + b + c)
                println(f(3))
                """;
        assertRefuses(shapes, "1x", "'1x' is not a valid name");
        assertRefuses(shapes, "a b", "'a b' is not a valid name");
        assertRefuses(shapes, "while", "'while' is not a valid name");
        assertRefuses(shapes, "", "'' is not a valid name");
        assertRefuses(shapes, "b", "'b' is already defined in the same scope");
        assertRefuses(shapes, "c", "would refer to another 'c'");
        assertRefuses(
                """
                def a = 1
                def f = fn («c»: int): int -> (a + c)
                println(f(3))
                """,
                "a",
                "would refer to the renamed declaration");
        assertRefuses(
                """
                def t = import("std/text")
                println(t.«StringBuilder»().toString())
                """,
                "Builder",
                "the standard library declares it");
        assertRefuses(
                """
                def SelfIter = class (var v: int = 0) implements Iterator of int (
                    def «hasNext» = fn (): bool -> (this.v < 3)
                    def next = fn mut (): int -> (this.v += 1; this.v)
                )
                for x in SelfIter() do (println(x))
                """,
                "more",
                "outside of this workspace");
        assertRefuses(
                """
                def P = record («x»: int, y: int)
                println(P(1, 2).y)
                """,
                "y",
                "already");
        assertRefuses(
                """
                def C = class («w»: int, def v: int) (def f = fn (): int -> (w + this.v))
                println(C(1, 2).f())
                """,
                "v",
                "already a parameter");
        assertRefuses(
                """
                def V = record (x: int) (def «times» = fn (k: int): V -> (V(this.x * k)))
                println((V(2) * 3).x)
                """,
                "scaled",
                "the language calls it");
        assertRefuses(
                """
                def C = class («w»: int) (
                    def area: int
                    init (this.area = w * w)
                    init (w: int, h: int) -> (this(w * h))
                )
                println(C(w: 1).area + C(w: 1, h: 2).area)
                """,
                "width",
                "cannot tell whether 'w'");
        assertRefuses(
                """
                def Color = enum (def «Red»; def Blue)
                println(Color.Red != Color.Blue)
                """,
                "Blue",
                "already has a member");
    }

    /**
     * Renames random names of the language server's own sources and back. Each pair must restore
     * the text, and the compiler must accept the sources with every other name changed. A seed
     * always picks the same names.
     */
    @ParameterizedTest
    @ValueSource(ints = {1, 2, 3})
    void randomRenamesOfTheServersSources(int seed) throws Exception {
        Map<String, String> files = new TreeMap<>();
        for (String root : List.of("babble-lsp/src/main/babble", "babble-syntax/src/main/babble")) {
            Path sources = repository().resolve(root);
            try (Stream<Path> found = Files.walk(sources)) {
                for (Path f : found.filter(f -> f.toString().endsWith(".ba")).toList()) {
                    files.put(sources.relativize(f).toString(), Files.readString(f));
                }
            }
        }
        write(files);
        Random random = new Random(seed);
        List<String> names = List.copyOf(files.keySet());
        int renamed = 0;
        try (BabbleLspHost host = host(false)) {
            for (int i = 0; i < 40; i++) {
                String name = names.get(random.nextInt(names.size()));
                String text = files.get(name);
                List<Integer> words = new ArrayList<>();
                Matcher word = Pattern.compile("\\b[A-Za-z_]\\w*").matcher(text);
                while (word.find()) {
                    words.add(word.start());
                }
                int offset = words.get(random.nextInt(words.size()));
                String newName = "zz" + i + "q";
                Map<String, Object> response = rename(host, uri(name), text, offset, newName);
                // Keywords, text, and names that cannot change have no edits.
                if (response.get("result") == null) {
                    continue;
                }
                renamed++;
                Map<String, String> before = files;
                files = update(host, before, response);
                String at = "seed " + seed + ", " + name + "@" + offset + " as " + newName;
                Matcher old = Pattern.compile("\\w+").matcher(text);
                assertTrue(old.find(offset), at);
                String changed = files.get(name);
                int newOffset = changed.indexOf(newName);
                assertTrue(newOffset >= 0, at);
                if (i % 2 == 0) {
                    response = rename(host, uri(name), changed, newOffset, old.group());
                    assertNotNull(response.get("result"), at + ": " + response);
                    files = update(host, files, response);
                    assertEquals(before, files, at);
                }
            }
        }
        assertTrue(renamed >= 10, "Only " + renamed + " names were renamed");
        // Checking these checks everything that they import.
        Map<String, String> notImported = new TreeMap<>(files);
        String all = String.join("\n", files.values());
        notImported.keySet().removeIf(f -> all.contains("import(\"" + f + "\")"));
        notImported.keySet().removeIf(f -> all.contains("import(\"" + Path.of(f).getFileName()));
        assertTrue(
                notImported.containsKey("babblelsp/jvm_main.ba"), notImported.keySet()::toString);
        assertCompiles(notImported);
        String broken = files.get("babblelsp/vfs.ba") + "def broken: int = \"\"\n";
        write(Map.of("babblelsp/vfs.ba", broken));
        assertThrows(AssertionError.class, () -> assertCompiles(notImported));
    }

    private Map<String, String> update(
            BabbleLspHost host, Map<String, String> before, Map<String, Object> response)
            throws Exception {
        Map<String, String> after = applied(before, response);
        List<Map<String, Object>> changes = new ArrayList<>();
        for (Map.Entry<String, String> file : after.entrySet()) {
            if (!file.getValue().equals(before.get(file.getKey()))) {
                write(Map.of(file.getKey(), file.getValue()));
                changes.add(Map.of("uri", uri(file.getKey()), "type", 2));
            }
        }
        host.handleLspMessage(
                JSON.std.asString(
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "method",
                                "workspace/didChangeWatchedFiles",
                                "params",
                                Map.of("changes", changes))));
        return after;
    }

    private static Path repository() {
        Path dir = Path.of("").toAbsolutePath();
        return Files.isDirectory(dir.resolve("babble-lsp")) ? dir : dir.getParent();
    }

    private void assertRenames(Map<String, String> marked) throws Exception {
        Map<String, String> before = new TreeMap<>();
        Map<String, String> after = new TreeMap<>();
        marked.forEach((name, text) -> {
            before.put(name, text.replace("«", "").replace("»", ""));
            after.put(name, text.replaceAll("«[^»]*»", "renamed"));
        });
        assertCompiles(before);
        assertCompiles(after);
        write(before);
        try (BabbleLspHost host = host(false)) {
            for (Map.Entry<String, String> file : new TreeMap<>(marked).entrySet()) {
                for (int offset : markers(file.getValue())) {
                    String at = file.getKey() + "@" + offset;
                    String text = before.get(file.getKey());
                    Map<String, Object> response =
                            rename(host, uri(file.getKey()), text, offset, "renamed");
                    assertNotNull(response.get("result"), () -> at + ": " + response);
                    assertEquals(after, applied(before, response), at);
                }
            }
        }
    }

    private void assertRefuses(String marked, String newName, String reason) throws Exception {
        String text = marked.replace("«", "").replace("»", "");
        Map<String, String> program = Map.of("refused.ba", text);
        assertCompiles(program);
        write(program);
        try (BabbleLspHost host = host(false)) {
            Map<String, Object> response =
                    rename(host, uri("refused.ba"), text, markers(marked).getFirst(), newName);
            assertTrue(
                    response.get("error") instanceof Map<?, ?> error
                            && String.valueOf(error.get("message")).contains(reason),
                    () -> "Expected a refusal with \"" + reason + "\", got " + response);
        }
    }

    /** Offsets of the marked names in the text without its markers. */
    private static List<Integer> markers(String marked) {
        List<Integer> offsets = new ArrayList<>();
        int offset = 0;
        for (char c : marked.toCharArray()) {
            if (c == OPEN) {
                offsets.add(offset);
            } else if (c != CLOSE) {
                offset++;
            }
        }
        return offsets;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> applied(Map<String, String> before, Map<String, Object> response) {
        Map<String, Object> changes =
                (Map<String, Object>) ((Map<String, Object>) response.get("result")).get("changes");
        Map<String, String> out = new TreeMap<>(before);
        for (String name : before.keySet()) {
            StringBuilder text = new StringBuilder(before.get(name));
            Object edits = changes.getOrDefault(uri(name), List.of());
            // A program without astral characters: UTF-16 columns are `String` indices.
            TreeMap<Integer, Map<String, Object>> byStart = new TreeMap<>();
            for (Map<String, Object> edit : (List<Map<String, Object>>) edits) {
                Map<String, Object> range = (Map<String, Object>) edit.get("range");
                byStart.put(offsetOf(before.get(name), range.get("start")), edit);
            }
            for (Map.Entry<Integer, Map<String, Object>> e : byStart.descendingMap().entrySet()) {
                Map<String, Object> range = (Map<String, Object>) e.getValue().get("range");
                text.replace(
                        e.getKey(),
                        offsetOf(before.get(name), range.get("end")),
                        (String) e.getValue().get("newText"));
            }
            out.put(name, text.toString());
        }
        return out;
    }

    private static int offsetOf(String text, Object position) {
        Map<?, ?> pos = (Map<?, ?>) position;
        int at = 0;
        for (int line = ((Number) pos.get("line")).intValue(); line > 0; line--) {
            at = text.indexOf('\n', at) + 1;
        }
        return at + ((Number) pos.get("character")).intValue();
    }

    private static Map<String, Object> rename(
            BabbleLspHost host, String uri, String text, int offset, String newName)
            throws Exception {
        String head = text.substring(0, offset);
        int line = (int) head.chars().filter(c -> c == '\n').count();
        int character = offset - (head.lastIndexOf('\n') + 1);
        String request =
                JSON.std.asString(
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                1,
                                "method",
                                "textDocument/rename",
                                "params",
                                Map.of(
                                        "textDocument",
                                        Map.of("uri", uri),
                                        "position",
                                        Map.of("line", line, "character", character),
                                        "newName",
                                        newName)));
        return JSON.std.mapFrom(host.handleLspMessage(request));
    }

    /** Checks each module with the compiler's own front end. */
    private void assertCompiles(Map<String, String> program) throws Exception {
        write(program);
        try (BabbleLspHost host = host(true)) {
            for (Map.Entry<String, String> file : program.entrySet()) {
                String diagnostics = host.oracle().analyzeDocumentJson(uri(file.getKey()));
                assertNotNull(diagnostics, file.getKey());
                for (Object d : JSON.std.listFrom(diagnostics)) {
                    assertTrue(
                            ((Number) ((Map<?, ?>) d).get("severity")).intValue() != 1,
                            () -> file.getKey() + ": " + d + "\n" + file.getValue());
                }
            }
        }
    }

    private BabbleLspHost host(boolean oracle) {
        return new BabbleLspHost(
                WorkspaceDiscovery.discover(tmp, List.of(), List.of()), oracle, false);
    }

    private String uri(String name) {
        return "file://" + tmp.resolve(name);
    }

    private void write(Map<String, String> files) throws Exception {
        for (Map.Entry<String, String> f : files.entrySet()) {
            Path path = tmp.resolve(f.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, f.getValue(), StandardCharsets.UTF_8);
        }
    }
}
