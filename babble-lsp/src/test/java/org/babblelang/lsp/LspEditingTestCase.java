package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests what helps to write a program: quick fixes, completion, calls, and diagnostics that follow
 * every change ({@code BIP086-I15}).
 */
class LspEditingTestCase {

    private static final String COLORS =
            """
            export def Color = enum (def Red; def Green; def Blue)
            # Makes a colour.
            export def make = fn (): Color -> (Color.Red)
            """;

    @TempDir Path tmp;

    /** Who reports the diagnostic that a quick fix is for. */
    enum Reporter {
        COMPILER,
        BOTH
    }

    record Fix(Reporter reporter, String title, String before, String after) {
        @Override
        public String toString() {
            return title;
        }
    }

    static Stream<Fix> fixes() {
        return Stream.of(
                new Fix(
                        Reporter.BOTH,
                        "Remove the import of 't'",
                        "def t = import(\"std/text\")\nexport def one = 1\n",
                        "export def one = 1\n"),
                new Fix(
                        Reporter.BOTH,
                        "Rename to '_tmp'",
                        "def f = fn (): int -> (\n    def tmp = 3\n    1\n)\nprintln(f())\n",
                        "def f = fn (): int -> (\n    def _tmp = 3\n    1\n)\nprintln(f())\n"),
                new Fix(
                        Reporter.COMPILER,
                        "Rename to '_go'",
                        """
                        def C = class (def a: int) (
                            private def go = fn (): int -> (1)
                        )
                        println(C(1).a)
                        """,
                        """
                        def C = class (def a: int) (
                            private def _go = fn (): int -> (1)
                        )
                        println(C(1).a)
                        """),
                new Fix(
                        Reporter.BOTH,
                        "Declare 'once' with 'def'",
                        "def f = fn (): int -> (\n    var once = 4\n    once\n)\nprintln(f())\n",
                        "def f = fn (): int -> (\n    def once = 4\n    once\n)\nprintln(f())\n"),
                new Fix(
                        Reporter.BOTH,
                        "Declare 'k' with 'var'",
                        "def f = fn (): int -> (\n    def k = 4\n    k = 5\n    k\n)\nprintln(f())\n",
                        "def f = fn (): int -> (\n    var k = 4\n    k = 5\n    k\n)\nprintln(f())\n"),
                new Fix(
                        Reporter.BOTH,
                        "Replace '==' with '='",
                        "def k: int == 4\nprintln(k)\n",
                        "def k: int = 4\nprintln(k)\n"),
                new Fix(
                        Reporter.BOTH,
                        "Replace '{ ... }' with '( ... )'",
                        "def f = fn (): string -> {\n    \"}\" # }\n}\nprintln(f())\n",
                        "def f = fn (): string -> (\n    \"}\" # }\n)\nprintln(f())\n"),
                new Fix(
                        Reporter.BOTH,
                        "Import 'std/math'",
                        "# Prints a root.\n\nprintln(math.sqrt(4.0))\n",
                        """
                        # Prints a root.

                        def math = import("std/math")

                        println(math.sqrt(4.0))
                        """),
                new Fix(
                        Reporter.BOTH,
                        "Import 'lib/colors.ba'",
                        "def t = import(\"std/text\")\nprintln(t.StringBuilder(), colors.make())\n",
                        """
                        def t = import("std/text")
                        def colors = import("lib/colors.ba")
                        println(t.StringBuilder(), colors.make())
                        """),
                new Fix(
                        Reporter.BOTH,
                        "Import 'lib/colors.ba' and use 'colors.Color'",
                        "println(Color.Red)\n",
                        "def colors = import(\"lib/colors.ba\")\nprintln(colors.Color.Red)\n"),
                new Fix(
                        Reporter.BOTH,
                        "Use 'c.Color'",
                        "def c = import(\"lib/colors.ba\")\nprintln(c.make(), Color.Red)\n",
                        "def c = import(\"lib/colors.ba\")\nprintln(c.make(), c.Color.Red)\n"),
                new Fix(
                        Reporter.COMPILER,
                        "Mark the function as 'io'",
                        "def n = fn pure (x: int): int -> (println(x); x)\nprintln(n(1))\n",
                        "def n = fn io (x: int): int -> (println(x); x)\nprintln(n(1))\n"),
                new Fix(
                        Reporter.COMPILER,
                        "Mark the function as 'io'",
                        "def n = fn of (T) (x: T): T -> (println(\"a\"); x)\nprintln(n(1))\n",
                        "def n = fn of (T) io (x: T): T -> (println(\"a\"); x)\nprintln(n(1))\n"),
                new Fix(
                        Reporter.COMPILER,
                        "Mark the function as 'mut'",
                        """
                        def P = class (var n: int) (
                            def set = fn const (): void -> (this.n = 2; null)
                        )
                        P(1).set()
                        """,
                        """
                        def P = class (var n: int) (
                            def set = fn mut (): void -> (this.n = 2; null)
                        )
                        P(1).set()
                        """),
                new Fix(
                        Reporter.COMPILER,
                        "Mark the function as 'mut'",
                        """
                        def P = class (var n: int) (
                            def go = fn (): void -> (this.inc(); null)
                            def inc = fn mut (): void -> (this.n += 1; null)
                        )
                        P(1).go()
                        """,
                        """
                        def P = class (var n: int) (
                            def go = fn mut (): void -> (this.inc(); null)
                            def inc = fn mut (): void -> (this.n += 1; null)
                        )
                        P(1).go()
                        """),
                new Fix(
                        Reporter.BOTH,
                        "Mark the parameter 'p' as 'mut'",
                        """
                        def P = class (var n: int)
                        def fill = fn (p: P, n: int): void -> (p.n = n; null)
                        def p = P(1)
                        fill(p, 2)
                        println(p.n)
                        """,
                        """
                        def P = class (var n: int)
                        def fill = fn (p: mut P, n: int): void -> (p.n = n; null)
                        def p = P(1)
                        fill(p, 2)
                        println(p.n)
                        """),
                new Fix(
                        Reporter.COMPILER,
                        "Mark the parameter 'p' as 'shared'",
                        """
                        def P = class (var n: int)
                        def keep = fn (all: mut list of (mut P), p: mut P): void -> (all.add(p); null)
                        def all = list of (mut P) ()
                        keep(all, P(1))
                        println(all.size())
                        """,
                        """
                        def P = class (var n: int)
                        def keep = fn (all: mut list of (mut P), p: mut shared P): void -> (all.add(p); null)
                        def all = list of (mut P) ()
                        keep(all, P(1))
                        println(all.size())
                        """),
                new Fix(
                        Reporter.BOTH,
                        "Add the missing cases",
                        """
                        def c = import("lib/colors.ba")
                        def f = fn (x: c.Color, n: int): int -> (
                            match x
                                case c.Color.Red then (1)
                                case c.Color.Green if n > 1 then (2)
                        )
                        println(f(c.make(), 1))
                        """,
                        """
                        def c = import("lib/colors.ba")
                        def f = fn (x: c.Color, n: int): int -> (
                            match x
                                case c.Color.Red then (1)
                                case c.Color.Green if n > 1 then (2)
                                case c.Color.Green then (throw exception("TODO"))
                                case c.Color.Blue then (throw exception("TODO"))
                        )
                        println(f(c.make(), 1))
                        """),
                new Fix(
                        Reporter.BOTH,
                        "Add the missing case",
                        """
                        def f = fn (x: bool): int -> (
                            match x
                                case true then (1)
                        )
                        println(f(true))
                        """,
                        """
                        def f = fn (x: bool): int -> (
                            match x
                                case true then (1)
                                case false then (throw exception("TODO"))
                        )
                        println(f(true))
                        """));
    }

    /** A fix turns the program into the expected one, which has no diagnostic left. */
    @ParameterizedTest
    @MethodSource("fixes")
    void aQuickFixLeavesNothingToReport(Fix fix) throws Exception {
        write("lib/colors.ba", COLORS);
        for (boolean isCompiler : List.of(true, false)) {
            if (!isCompiler && fix.reporter() == Reporter.COMPILER) {
                continue;
            }
            try (BabbleLspHost host = host(isCompiler)) {
                List<Map<String, Object>> found = diagnose(host, 1, fix.before());
                List<?> actions = codeActions(host, found);
                Map<?, ?> action = null;
                List<String> titles = new ArrayList<>();
                for (Object a : actions) {
                    titles.add(String.valueOf(((Map<?, ?>) a).get("title")));
                    if (fix.title().equals(((Map<?, ?>) a).get("title"))) {
                        action = (Map<?, ?>) a;
                    }
                }
                assertNotNull(action, () -> titles + " for " + found);
                Map<?, ?> changes = (Map<?, ?>) ((Map<?, ?>) action.get("edit")).get("changes");
                assertEquals(Set.of(uri("main.ba")), changes.keySet());
                String fixed = apply(fix.before(), (List<?>) changes.get(uri("main.ba")));
                assertEquals(fix.after(), fixed);
                assertEquals(List.of(), diagnose(host, 2, fixed));
            }
        }
    }

    /** What a rename would refuse is not offered as a fix, and other codes have none. */
    @Test
    void noFixIsOfferedWhereNoneIsKnown() throws Exception {
        String text =
                """
                def f = fn (_x: int): int -> (
                    def x = 1
                    _x
                )
                println(f("a"))
                """;
        try (BabbleLspHost host = host(true)) {
            List<Map<String, Object>> found = diagnose(host, 1, text);
            assertFalse(found.isEmpty());
            assertEquals(List.of(), codeActions(host, found));
        }
    }

    @Test
    void completionKnowsTheTypeOfAnyReceiver() throws Exception {
        write("lib/colors.ba", COLORS);
        String point =
                """
                def P = class (def wide: int, private var secret: int) (
                    def grow = fn (n: int): int -> (this.secret + n)
                )
                """;
        assertOffers("def f = fn (): string -> (\"a\")\nprintln(f().|)\n", "length", "trim");
        assertOffers("println(\"abc\".|)\n", "length", "trim");
        assertOffers(
                "def f = fn (s: string?): int -> (if s != null then (s.|) else (0))\n", "length");
        assertOffers(point + "for p in list of P (P(1, 2)) do (println(p.|))\n", "wide", "grow");
        assertHides(point + "for p in list of P (P(1, 2)) do (println(p.|))\n", "secret");
        assertOffers(point.replace("this.secret", "this.|"), "secret", "wide", "grow");
        assertOffers("def E = enum (def A; def B)\nprintln(E.|)\n", "A", "B", "values");
        assertHides("def E = enum (def A; def B)\nprintln(E.A.|)\n", "A", "values");
        String use = "def c = import(\"lib/colors.ba\")\n";
        assertOffers(use + "println(c.|)\n", "Color", "make");
        assertOffers(use + "println(c.make().|)\n", "name", "ordinal");
        assertOffers(use + "def f = fn (x: c.|): int -> (1)\n", "Color");
        assertEquals(Set.of("make"), labels(false, use + "println(c.ma|ke())\n"));
        assertEquals(Set.of("Color"), labels(false, "def C = import(\"lib/colors.ba\").Co|lor\n"));
    }

    /** A name that the checker would reject after the dot is not offered. */
    @Test
    void completionFollowsTheCapabilityOfTheReceiver() throws Exception {
        String counter =
                """
                def Counter = class (var n: int) (
                    def value = fn (): int -> (this.n)
                    def bump = fn mut (): void -> (this.n += 1; null)
                    def view = fn shared (): shared Counter -> (this)
                    def link = fn mut shared (): mut shared Counter -> (this)
                )
                def Holder = class (def own: mut Counter, def seen: Counter)
                """;
        Map<String, Set<String>> hidden = new LinkedHashMap<>();
        hidden.put("def f = fn (c: Counter): int -> (c.|)\n", Set.of("bump", "view", "link"));
        hidden.put("def f = fn (c: Counter): int -> (c.b|)\n", Set.of("bump"));
        hidden.put("def f = fn (c: Counter): void -> (c.bu|mp())\n", Set.of("bump"));
        hidden.put("def f = fn (c: Counter?): any? -> (c?.|)\n", Set.of("bump", "view", "link"));
        hidden.put("def f = fn (c: mut Counter): int -> (c.|)\n", Set.of("view", "link"));
        hidden.put("def f = fn (c: shared Counter): int -> (c.|)\n", Set.of("bump", "link"));
        hidden.put("def f = fn (c: mut shared Counter): int -> (c.|)\n", Set.of("view"));
        hidden.put("def c = Counter(1)\nprintln(c.|)\n", Set.of());
        hidden.put("println(freeze(Counter(1)).|)\n", Set.of("bump", "link"));
        // The path to the value counts, not only its own type.
        hidden.put("def f = fn (h: Holder): int -> (h.own.|)\n", Set.of("bump", "view", "link"));
        hidden.put("def f = fn (h: mut Holder): int -> (h.own.|)\n", Set.of("view"));
        hidden.put("def f = fn (h: mut Holder): int -> (h.seen.|)\n", Set.of("bump", "link"));
        Set<String> all = Set.of("value", "bump", "view", "link");
        for (Map.Entry<String, Set<String>> e : hidden.entrySet()) {
            Set<String> offered = labels(false, counter + e.getKey());
            for (String name : all) {
                boolean isTyped = !e.getKey().contains(".b") || name.startsWith("b");
                assertEquals(
                        isTyped && !e.getValue().contains(name),
                        offered.contains(name),
                        name + " in " + e.getKey() + ": " + offered);
            }
        }
        assertHides(counter.replace("(this.n)", "(this.|)"), "bump", "view", "link");
        assertOffers(counter.replace("this.n += 1", "this.|"), "bump", "value");
        String list = "def f = fn (xs: %s of int): int -> (xs.|)\n";
        assertHides(list.formatted("list"), "add", "clear", "sort", "set");
        assertOffers(list.formatted("list"), "size", "get");
        assertOffers(list.formatted("mut list"), "add", "clear", "size");
        assertHides("def f = fn (m: map of (string, int)): int -> (m.|)\n", "put", "remove");
        assertOffers("def xs = list of int ()\nxs.|\n", "add", "size");
    }

    @Test
    void completionStaysQuietInTextAndNames() throws Exception {
        for (String text :
                List.of(
                        "println(\"ab|c\", abc)\n",
                        "println(\"x ab|\n",
                        "# ab|\n",
                        "#( ab| #)\n",
                        "def ab|\n")) {
            assertEquals(Set.of(), allLabels(false, "def abc = 1\n" + text), text);
        }
        assertHides("def f = fn (): int -> (\n    def aa = a|\n    def ab = 2\n    ab\n)\n", "aa");
        assertHides("def f = fn (): int -> (\n    def aa = a|\n    def ab = 2\n    ab\n)\n", "ab");
    }

    @Test
    void completionOnlyOffersKeywordsWhenAtMostThreeArePossible() throws Exception {
        // Positions where >3 keywords are valid never offer keywords, even when a short prefix
        // matches <= 3 keywords.
        for (String marked :
                List.of(
                        "|",
                        "re|",
                        "def x = 1\n|",
                        "def x = 1\nre|",
                        "def x = |",
                        "def x = tr|",
                        "def x = fo|",
                        "def res = 1\nprintln(|)\n",
                        "def res = 1\nprintln(re|)\n",
                        "def x: |",
                        "def x: in|",
                        "def x: int |",
                        "def x: list of int |",
                        "def f = fn |",
                        "def f = fn pu|",
                        "def f: fn (|): int",
                        "def C = class () (init (|))",
                        "def C = class () (\n    |\n)",
                        "def a = true\nif a |",
                        "def a = true\nif a th|",
                        "def a = true\nwhile a |",
                        "def xs = list(1)\nfor x in xs |",
                        "def a = 1\nif not |",
                        "def x = 1\nmatch x\n    case |",
                        "try (1) catch (2)\n|",
                        "def a = true\nif a then (1)\n|",
                        "def C = class (x: int)\n|",
                        "def Point = record (x: int)\ndef p: Point |")) {
            assertEquals(Set.of(), keywords(marked), marked);
        }

        // Positions where <= 3 keywords are valid offer exactly those keywords (and no stray
        // locals in keyword-only slots).
        String prelude = "def delta = 1\ndef alpha = 2\ndef index = 3\ndef items = 4\n";
        assertEquals(Set.of("def", "axiom"), allLabels(false, prelude + "export |"));
        assertEquals(Set.of("def"), allLabels(false, prelude + "export d|"));
        assertEquals(Set.of("def", "var", "init"), allLabels(false, prelude + "private |"));
        assertEquals(
                Set.of("def", "init"),
                allLabels(false, prelude + "def R = record (x: int) (private |)"));
        assertEquals(Set.of("def"), allLabels(false, prelude + "def E = enum (private |)"));
        assertEquals(Set.of("def", "var"), allLabels(false, prelude + "def C = class (private |)"));
        assertEquals(
                Set.of("private", "def", "var"), allLabels(false, prelude + "def C = class (|)"));
        assertEquals(
                Set.of("private", "def", "var"),
                allLabels(false, prelude + "def C = class (x: int, |)"));
        assertEquals(Set.of("private"), allLabels(false, prelude + "def R = record (|)"));
        assertEquals(Set.of("var"), allLabels(false, prelude + "def f = fn (|)"));
        assertEquals(Set.of("var"), allLabels(false, prelude + "def f = fn (x: int, |)"));
        assertEquals(
                Set.of("var"), allLabels(false, prelude + "def C = class () (init (|) -> ())"));
        assertEquals(Set.of("def"), allLabels(false, prelude + "def I = interface (|)"));
        assertEquals(Set.of("def", "private"), allLabels(false, prelude + "def E = enum (|)"));
        assertEquals(
                Set.of("def", "private", "init"),
                allLabels(false, prelude + "def R = record (x: int) (\n    def a = 1\n    |\n)"));
        assertEquals(Set.of("catch", "finally"), allLabels(false, prelude + "try (1) |"));
        assertEquals(Set.of("catch", "finally"), allLabels(false, prelude + "try (1)\n|"));
        assertEquals(Set.of("finally"), allLabels(false, prelude + "try (1) f|"));
        assertEquals(Set.of("if"), allLabels(false, prelude + "if true then (1) else |"));
        assertEquals(
                Set.of("def"),
                allLabels(false, prelude + "match 1\n    case 1 then (1)\n    else |"));
        assertEquals(
                Set.of("def"),
                allLabels(false, prelude + "match 1\n    case 1 if true then (1)\n    else |"));
        assertEquals(Set.of("case", "otherwise"), allLabels(false, prelude + "match 1\n    |"));
        assertEquals(Set.of("in"), allLabels(false, prelude + "for x |"));
        assertEquals(Set.of("in"), allLabels(false, prelude + "for x: int |"));
        assertEquals(Set.of("of", "in"), allLabels(false, prelude + "for x: list |"));
        assertEquals(Set.of("extends", "where"), allLabels(false, prelude + "def I = interface |"));
        assertEquals(
                Set.of("where"),
                allLabels(false, prelude + "def A = interface ()\ndef I = interface extends A |"));
        assertEquals(Set.of("static"), allLabels(false, prelude + "def I = interface () |"));
        assertEquals(Set.of("of", "implements"), allLabels(false, prelude + "def E = enum |"));
        assertEquals(Set.of("implements"), allLabels(false, prelude + "def E = enum of int |"));
        assertEquals(
                Set.of("of", "implements"), allLabels(false, prelude + "def E = enum of list |"));
        assertEquals(
                Set.of("implements"), allLabels(false, prelude + "def E = enum of list of int |"));
        assertEquals(Set.of("static"), allLabels(false, prelude + "def E = enum () |"));
        assertEquals(
                Set.of("implements", "where", "static"),
                allLabels(false, prelude + "def C = class (x: int) |"));
        assertEquals(
                Set.of("where", "static"),
                allLabels(
                        false,
                        prelude + "def A = interface ()\ndef C = class (x: int) implements A |"));
        assertEquals(Set.of("static"), allLabels(false, prelude + "def C = class (x: int) () |"));
        assertEquals(Set.of("of"), allLabels(false, prelude + "def foo |"));
        assertEquals(Set.of("of"), allLabels(false, prelude + "axiom java.lang.Math |"));
        assertEquals(Set.of("in"), allLabels(false, prelude + "if delta not |"));
        assertEquals(
                Set.of("def"), allLabels(false, prelude + "match list(1)\n    case is list(...|)"));
        assertEquals(
                Set.of("or", "if", "then"),
                allLabels(false, prelude + "match 1\n    case def y |"));
        assertEquals(
                Set.of("or", "if", "then"),
                allLabels(false, prelude + "match 1\n    case is int |"));
        assertEquals(
                Set.of("if", "then", "otherwise"),
                allLabels(false, prelude + "match 1\n    case 1\n        |"));
        assertEquals(Set.of("of"), allLabels(false, prelude + "def xs: list |"));
        assertEquals(Set.of("of"), allLabels(false, prelude + "def xs: list? |"));
        assertEquals(
                Set.of("of"),
                allLabels(false, prelude + "def Box of T = record (v: T)\ndef b: Box |"));
    }

    @Test
    void completionWritesImports() throws Exception {
        write("lib/colors.ba", COLORS);
        for (String typed : List.of("lib/c|", "|", "lib/|colors.ba")) {
            String text = "def c = import(\"" + typed + "\")\nprintln(c.make())\n";
            assertEquals(
                    "def c = import(\"lib/colors.ba\")\nprintln(c.make())\n",
                    accept(text, "lib/colors.ba"));
        }
        assertEquals(
                "def c = import(\"./lib/colors.ba\")\n",
                accept("def c = import(\"./l|\")\n", "./lib/colors.ba"));
        assertEquals(
                "def colors = import(\"lib/colors.ba\")\nprintln(colors)\n",
                accept("println(col|)\n", "colors"));
        assertEquals(
                "def math = import(\"std/math\")\nprintln(math)\n",
                accept("println(mat|)\n", "math"));
        assertHides("def math = 1\nprintln(mat|)\n", "import(\"std/math\")");
    }

    /** Only the compiler knows Java classes: a member that is not typed yet must not stop it. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "def sb = java.lang.StringBuilder()\nsb.|\nprintln(sb)\n",
                "def sb = java.lang.StringBuilder()\nsb.app|\nprintln(sb)\n",
                "def f = fn (sb: java.lang.StringBuilder): void -> (println(1, sb.append(1).|))\n",
                "def f = fn (sb: java.lang.StringBuilder?): void -> (println(sb?.|))\n"
            })
    void completionKnowsJavaReceivers(String text) throws Exception {
        assertTrue(labels(true, text).contains("append"), text);
    }

    @Test
    void callsAreToldApartByWhatTheyCall() throws Exception {
        String text =
                """
                def A = class () (def go = fn (): int -> (1))
                def B = class () (def go = fn (): int -> (2))
                def ua = fn (): int -> (A().go() + A().go())
                def ub = fn (): int -> (B().go())
                def id = fn of (T) (x: T): T -> (x)
                def uc = fn (): int -> (id of int (1))
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(false)) {
            open(host, 1, text);
            assertEquals(List.of("ua*2"), calls(host, text, "go = ", "incomingCalls", "from"));
            assertEquals(List.of("go*2"), calls(host, text, "ua = ", "outgoingCalls", "to"));
            assertEquals(List.of("uc*1"), calls(host, text, "id = ", "incomingCalls", "from"));
        }
    }

    /** Modules of the same name in two projects under one root don't mix. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void projectsUnderOneRootKeepTheirOwnModules(boolean isCompiler) throws Exception {
        for (String project : List.of("one", "two")) {
            write(project + "/pom.xml", "<project/>\n");
            write(project + "/src/main/babble/lib/util.ba", "export def " + project + " = 1\n");
            write(
                    project + "/src/main/babble/app/main.ba",
                    "def u = import(\"lib/util.ba\")\nprintln(u." + project + ")\n");
        }
        try (BabbleLspHost host = host(isCompiler)) {
            for (String project : List.of("one", "two")) {
                String name = project + "/src/main/babble/app/main.ba";
                String text = Files.readString(tmp.resolve(name));
                assertEquals(List.of(), diagnose(host, name, 1, text), name);
            }
        }
    }

    /** Editors differ in which characters of a path they escape. */
    @Test
    void aPathIsTheSameHoweverItIsWritten() throws Exception {
        String encoding = System.getProperty("sun.jnu.encoding", "UTF-8");
        Assumptions.assumeTrue(Charset.forName(encoding).newEncoder().canEncode('é'), encoding);
        String use = "def l = import(\"é b.ba\")\nprintln(l.one)\n";
        write("é b.ba", "export def one = 1\n");
        try (BabbleLspHost host = host(false)) {
            assertEquals(List.of(), diagnose(host, 1, use));
            String root = "file://" + tmp + "/";
            open(host, root + "%C3%A9%20b.ba", 1, "export def two = 2\n");
            assertEquals(1, pull(host).size());
            open(host, root + "é%20b.ba", 2, "export def one = 2\n");
            assertEquals(List.of(), pull(host));
        }
    }

    @Test
    void theCompilerUnderlinesWholeNames() throws Exception {
        try (BabbleLspHost host = host(true)) {
            List<Map<String, Object>> found = diagnose(host, 1, "println(missing)\n");
            assertEquals(1, found.size(), found::toString);
            Map<?, ?> range = (Map<?, ?>) found.getFirst().get("range");
            assertEquals(Map.of("line", 0, "character", 8), range.get("start"));
            assertEquals(Map.of("line", 0, "character", 15), range.get("end"));
        }
    }

    /** What the client supports: nothing, and each of the features that matter here. */
    enum Client {
        PLAIN("{}", false, false),
        WATCHES(
                "{\"workspace\":{\"didChangeWatchedFiles\":{\"dynamicRegistration\":true}}}",
                true,
                false),
        PULLS("{\"textDocument\":{\"diagnostic\":{}}}", false, true),
        TAKES_BOTH(
                "{\"textDocument\":{\"diagnostic\":{},\"publishDiagnostics\":{}}}", false, false);

        private final String capabilities;
        private final boolean isAskedToWatch;
        private final boolean isLeftToPull;

        Client(String capabilities, boolean isAskedToWatch, boolean isLeftToPull) {
            this.capabilities = capabilities;
            this.isAskedToWatch = isAskedToWatch;
            this.isLeftToPull = isLeftToPull;
        }
    }

    /** Diagnostics arrive in one way only, or an editor shows them twice. */
    @ParameterizedTest
    @EnumSource(Client.class)
    void theServerAdaptsToTheClient(Client client) throws Exception {
        try (BabbleLspHost host = host(false)) {
            Map<?, ?> result =
                    (Map<?, ?>)
                            request(
                                    host,
                                    "initialize",
                                    Map.of("capabilities", JSON.std.mapFrom(client.capabilities)));
            Map<?, ?> server = (Map<?, ?>) result.get("capabilities");
            assertEquals(client.isLeftToPull, server.containsKey("diagnosticProvider"));
            host.handleLspMessage(message(null, "initialized", Map.of()));
            List<String> sent = host.drainNotifications();
            assertEquals(client.isAskedToWatch ? 1 : 0, sent.size(), sent::toString);
            if (client.isAskedToWatch) {
                Map<String, Object> asked = JSON.std.mapFrom(sent.getFirst());
                assertEquals("client/registerCapability", asked.get("method"));
                Map<String, Object> answer = new HashMap<>();
                answer.put("jsonrpc", "2.0");
                answer.put("id", asked.get("id"));
                answer.put("result", null);
                assertNull(host.handleLspMessage(JSON.std.asString(answer)));
            }
        }
    }

    /** The document stays the same, but what it imports does not. */
    @Test
    void pulledDiagnosticsFollowTheImports() throws Exception {
        write("lib.ba", "export def one = 1\n");
        try (BabbleLspHost host = host(false)) {
            open(host, 1, "def l = import(\"lib.ba\")\nprintln(l.one)\n");
            Map<?, ?> before = pullReport(host, null);
            assertEquals("unchanged", pullReport(host, before.get("resultId")).get("kind"));
            open(host, uri("lib.ba"), 1, "export def two = 1\n");
            Map<?, ?> after = pullReport(host, before.get("resultId"));
            assertEquals("full", after.get("kind"));
            assertNotEquals(before.get("resultId"), after.get("resultId"));
        }
    }

    private void assertOffers(String text, String... names) throws Exception {
        Set<String> labels = labels(false, text);
        assertTrue(labels.containsAll(List.of(names)), () -> text + labels);
    }

    private void assertHides(String text, String... names) throws Exception {
        Set<String> labels = labels(false, text);
        for (String name : names) {
            assertFalse(labels.contains(name), () -> text + labels);
        }
    }

    /** The names offered at the {@code |} of {@code marked}, without the keywords. */
    private Set<String> labels(boolean isCompiler, String marked) throws Exception {
        return completions(isCompiler, marked).stream()
                .filter(i -> !"keyword".equals(i.get("detail")))
                .map(i -> String.valueOf(i.get("label")))
                .collect(Collectors.toSet());
    }

    private Set<String> allLabels(boolean isCompiler, String marked) throws Exception {
        return completions(isCompiler, marked).stream()
                .map(i -> String.valueOf(i.get("label")))
                .collect(Collectors.toSet());
    }

    private Set<String> keywords(String marked) throws Exception {
        return completions(false, marked).stream()
                .filter(i -> "keyword".equals(i.get("detail")))
                .map(i -> String.valueOf(i.get("label")))
                .collect(Collectors.toSet());
    }

    /** The text after choosing {@code label} at the {@code |} of {@code marked}. */
    private String accept(String marked, String label) throws Exception {
        String text = marked.replace("|", "");
        int offset = marked.indexOf('|');
        for (Map<?, ?> item : completions(false, marked)) {
            if (!label.equals(item.get("label"))) {
                continue;
            }
            List<Object> edits = new ArrayList<>();
            if (item.get("additionalTextEdits") instanceof List<?> others) {
                edits.addAll(others);
            }
            if (item.get("textEdit") instanceof Map<?, ?> edit) {
                edits.add(edit);
            } else {
                int start = offset;
                while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
                    start--;
                }
                Map<String, Object> range =
                        Map.of("start", position(text, start), "end", position(text, offset));
                edits.add(Map.of("range", range, "newText", label));
            }
            return apply(text, edits);
        }
        throw new AssertionError(label + " is not offered in " + marked);
    }

    private List<Map<?, ?>> completions(boolean isCompiler, String marked) throws Exception {
        String text = marked.replace("|", "");
        try (BabbleLspHost host = host(isCompiler)) {
            open(host, 1, text);
            Map<?, ?> found =
                    (Map<?, ?>)
                            request(
                                    host,
                                    "textDocument/completion",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri("main.ba")),
                                            "position",
                                            position(text, marked.indexOf('|'))));
            List<Map<?, ?>> items = new ArrayList<>();
            for (Object item : (List<?>) found.get("items")) {
                items.add((Map<?, ?>) item);
            }
            return items;
        }
    }

    private List<String> calls(
            BabbleLspHost host, String text, String at, String direction, String end)
            throws Exception {
        Map<String, Object> place =
                Map.of(
                        "textDocument",
                        Map.of("uri", uri("main.ba")),
                        "position",
                        position(text, text.indexOf(at)));
        List<?> items = (List<?>) request(host, "textDocument/prepareCallHierarchy", place);
        List<String> calls = new ArrayList<>();
        Map<String, Object> params = Map.of("item", items.getFirst());
        for (Object call : (List<?>) request(host, "callHierarchy/" + direction, params)) {
            Object name = ((Map<?, ?>) ((Map<?, ?>) call).get(end)).get("name");
            calls.add(name + "*" + ((List<?>) ((Map<?, ?>) call).get("fromRanges")).size());
        }
        return calls;
    }

    private List<?> codeActions(BabbleLspHost host, List<Map<String, Object>> diagnostics)
            throws Exception {
        return (List<?>)
                request(
                        host,
                        "textDocument/codeAction",
                        Map.of(
                                "textDocument",
                                Map.of("uri", uri("main.ba")),
                                "range",
                                Map.of("start", position("", 0), "end", position("", 0)),
                                "context",
                                Map.of("diagnostics", diagnostics)));
    }

    private List<Map<String, Object>> diagnose(BabbleLspHost host, int version, String text)
            throws Exception {
        return diagnose(host, "main.ba", version, text);
    }

    /** Errors and warnings of the document, from the compiler too when the host has one. */
    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> diagnose(
            BabbleLspHost host, String name, int version, String text) throws Exception {
        open(host, uri(name), version, text);
        if (host.isOracleEnabled()) {
            host.oracle().invalidate(uri(name));
            String found = host.oracle().analyzeDocumentJson(uri(name));
            assertTrue(host.mergeOracleDiagnosticsJson(uri(name), version, found), found);
        }
        Map<?, ?> report = pullReport(host, name, null);
        return (List<Map<String, Object>>) report.get("items");
    }

    private List<?> pull(BabbleLspHost host) throws Exception {
        return (List<?>) pullReport(host, null).get("items");
    }

    private Map<?, ?> pullReport(BabbleLspHost host, Object previous) throws Exception {
        return pullReport(host, "main.ba", previous);
    }

    private Map<?, ?> pullReport(BabbleLspHost host, String name, Object previous)
            throws Exception {
        Map<String, Object> params = new HashMap<>();
        params.put("textDocument", Map.of("uri", uri(name)));
        if (previous != null) {
            params.put("previousResultId", previous);
        }
        return (Map<?, ?>) request(host, "textDocument/diagnostic", params);
    }

    private void open(BabbleLspHost host, int version, String text) throws Exception {
        open(host, uri("main.ba"), version, text);
    }

    private static void open(BabbleLspHost host, String uri, int version, String text)
            throws Exception {
        Map<String, Object> document = Map.of("uri", uri, "version", version, "text", text);
        host.handleLspMessage(
                message(null, "textDocument/didOpen", Map.of("textDocument", document)));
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

    /** Applies text edits, the last one first so that the others stay in place. */
    private static String apply(String text, List<?> edits) {
        List<Map<?, ?>> sorted = new ArrayList<>();
        for (Object edit : edits) {
            sorted.add((Map<?, ?>) edit);
        }
        sorted.sort(Comparator.comparingInt(e -> -offset(text, e, "start")));
        StringBuilder result = new StringBuilder(text);
        for (Map<?, ?> edit : sorted) {
            result.replace(
                    offset(text, edit, "start"),
                    offset(text, edit, "end"),
                    (String) edit.get("newText"));
        }
        return result.toString();
    }

    private static int offset(String text, Map<?, ?> edit, String end) {
        Map<?, ?> position = (Map<?, ?>) ((Map<?, ?>) edit.get("range")).get(end);
        int start = 0;
        for (int l = ((Number) position.get("line")).intValue(); l > 0; l--) {
            start = text.indexOf('\n', start) + 1;
        }
        return start + ((Number) position.get("character")).intValue();
    }

    private BabbleLspHost host(boolean isCompiler) {
        return new BabbleLspHost(
                WorkspaceDiscovery.discover(tmp, List.of(), List.of()), isCompiler, false);
    }

    private String uri(String name) {
        return "file://" + tmp.resolve(name);
    }

    private void write(String name, String text) throws Exception {
        Path path = tmp.resolve(name);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text, StandardCharsets.UTF_8);
    }
}
