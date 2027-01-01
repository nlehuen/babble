package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.tests.escape.EscapeOracle.CanaryKind;
import org.babblelang.tests.escape.EscapeOracle.CanaryTemplates;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeSeverity.Surface;

/**
 * Layer 2 attacks ({@code BIP032} §7.3): each probe carries a protected value through a random
 * chain of language features ("launders" it), breaks the protection at the far end, and reports it
 * with a Tier 1 canary if the program was accepted.
 *
 * <p>{@link MatrixEscapeGenerator} tries every boundary with one wrapper. This generator composes
 * up to four, which is where checks that look right one feature at a time lose track of a value.
 */
final class LaunderingAttackGenerator {

    private static final List<String> CAPABILITIES =
            List.of("", "", "shared ", "mut ", "mut shared ", "mut unique ", "unique ");

    private static final List<String> NO_CAPABILITY = List.of("");

    private final FuzzRandom random;
    private final boolean java;
    private final Map<String, String> helpers = new LinkedHashMap<>();
    private int nextName;

    /** The capability that most steps of this attack keep, and the others that they may try. */
    private String usualCapability = "";

    private List<String> capabilities = NO_CAPABILITY;

    private LaunderingAttackGenerator(FuzzRandom random, boolean java) {
        this.random = random;
        this.java = java;
    }

    static Probe generate(FuzzRandom random, Surface surface, String id) {
        LaunderingAttackGenerator g =
                new LaunderingAttackGenerator(random, surface == Surface.INTEROP);
        return switch (surface) {
            case TYPES -> random.chance(50) ? g.staleNarrowing(id) : g.variance(id);
            case EFFECTS -> g.effect(id, surface);
            case OWNERSHIP -> g.ownership(id, surface);
            case INTEROP ->
                    switch (random.below(3)) {
                        case 0 -> g.effect(id, surface);
                        case 1 -> g.ownership(id, surface);
                        default -> g.variance(id);
                    };
            case VERIFIERS, OPT -> g.verifier(id);
        };
    }

    // ================================================================ Laundering

    private String fresh(String prefix) {
        return prefix + nextName++;
    }

    private String helper(String key, String declaration) {
        helpers.putIfAbsent(key, declaration);
        return key;
    }

    /** An expression of type {@code type} that should have the value of {@code e}. */
    private String launder(String e, String type, int depth) {
        String text = e;
        for (int i = 0; i < depth; i++) {
            text = java && random.chance(60) ? javaStep(text, type) : step(text, type);
        }
        return text;
    }

    private String step(String e, String type) {
        String cap = random.chance(75) ? usualCapability : random.pick(capabilities);
        String out = random.chance(80) ? cap : random.pick(capabilities);
        String stored = cap.startsWith("mut") ? "mut " : "";
        String kept = cap.startsWith("mut") ? "mut shared " : cap.isEmpty() ? "" : "shared ";
        String t = alias(type);
        switch (random.below(20)) {
            case 0, 1 -> {
                String name =
                        helper(
                                "id" + cap.replace(" ", "_") + out.strip().replace(" ", "_"),
                                "def %s = fn (x: " + cap + t + "): " + out + t + " -> (x)\n");
                return name + "(" + e + ")";
            }
            case 2 -> {
                String name =
                        helper(
                                "gid" + cap.replace(" ", "_"),
                                "def %s of T = fn (x: " + cap + "T): " + cap + "T -> (x)\n");
                return name + "(" + e + ")";
            }
            case 3 -> {
                return "(if " + yes() + " then (" + e + ") else (" + e + "))";
            }
            case 4 -> {
                return "(try (" + e + ") finally (" + yes() + "))";
            }
            case 5 -> {
                String v = fresh("t");
                return "("
                        + random.pick("def ", "var ")
                        + v
                        + random.pick("", ": " + cap + t)
                        + " = "
                        + e
                        + "; "
                        + v
                        + ")";
            }
            case 6 -> {
                return random.pick("list", "(list of " + stored + t + ")") + "(" + e + ").at(0)";
            }
            case 7 -> {
                return "tuple(" + e + ", 1).get(0)";
            }
            case 8 -> {
                String name =
                        helper(
                                "Rec" + stored.strip(),
                                "def %s of T = record (v: " + stored + "T)\n");
                return name + "(" + e + ").v";
            }
            case 9 -> {
                String name =
                        helper(
                                "Cell" + kept.replace(" ", ""),
                                "def %s of T = class (var v: "
                                        + stored
                                        + "T) (def get = fn "
                                        + (cap.startsWith("mut") ? "mut " : "")
                                        + "(): "
                                        + kept
                                        + "T -> (this.v))\n");
                return name + "(" + e + ")" + random.pick(".v", ".get()");
            }
            case 10 -> {
                return "(fn () -> (" + e + "))()";
            }
            case 11 -> {
                return "(match 1 case 1 then (" + e + ") else (" + e + "))";
            }
            case 12 -> {
                return "map(entry(1, " + e + ")).get(1)!";
            }
            case 13 -> {
                return "(" + e + " as " + t + ")";
            }
            case 14 -> {
                String name =
                        helper(
                                "with" + cap.replace(" ", "_"),
                                "def %s of (T, U) = fn calling f (x: "
                                        + cap
                                        + "T, f: fn ("
                                        + cap
                                        + "T): U): U -> (f(x))\n");
                return name + "(" + e + ", fn (x: " + cap + t + "): " + out + t + " -> (x))";
            }
            case 15 -> {
                String name =
                        helper(
                                "dflt" + cap.replace(" ", "_"),
                                "def %s = fn (x: "
                                        + cap
                                        + t
                                        + ", y: "
                                        + cap
                                        + t
                                        + " = x): "
                                        + cap
                                        + t
                                        + " -> (y)\n");
                return name + "(" + e + ")";
            }
            case 16 -> {
                String name =
                        helper(
                                "Via" + cap.replace(" ", ""),
                                "def %s = interface (def go: fn (x: "
                                        + cap
                                        + t
                                        + "): "
                                        + out
                                        + t
                                        + ")\ndef %sI = class () implements %s (def go = fn (x: "
                                        + cap
                                        + t
                                        + "): "
                                        + out
                                        + t
                                        + " -> (x))\n");
                return name + "I().go(" + e + ")";
            }
            case 17 -> {
                return "(for _ in 0..<1 do (" + e + "))!";
            }
            case 18 -> {
                String name =
                        helper(
                                "rest" + kept.replace(" ", ""),
                                "def %s of T = fn (xs: "
                                        + stored
                                        + "T...): "
                                        + kept
                                        + "T -> (for x in xs do (return x); throw exception(\"none\"))\n");
                return name + "(" + e + ")";
            }
            default -> {
                String name =
                        helper(
                                "opt" + cap.replace(" ", "_"),
                                "def %s = fn (x: " + cap + t + "): (" + cap + t + ")? -> (x)\n");
                return "(" + name + "(" + e + ") otherwise (throw exception(\"none\")))";
            }
        }
    }

    private String javaStep(String e, String type) {
        String t = alias(type);
        return switch (random.below(10)) {
            case 0 -> "java.util.Optional.of(" + e + ").get()";
            case 1 -> "java.util.List.of(" + e + ").get(0)";
            case 2 -> "java.util.Collections.singletonList(" + e + ").get(0)!";
            case 3 -> "java.util.concurrent.atomic.AtomicReference(" + e + ").get()!";
            case 4 -> "java.util.Objects.requireNonNull(" + e + ")";
            case 5 -> "java.util.Map.of(1, " + e + ").get(1)!";
            case 6 -> "java.util.AbstractMap.SimpleEntry(" + e + ", 1).getKey()!";
            case 7 -> {
                String s = fresh("s");
                yield "(def "
                        + s
                        + ": java.util.function.Supplier of "
                        + t
                        + " = fn () -> ("
                        + e
                        + "); "
                        + s
                        + ".get()!)";
            }
            case 8 -> "java.util.ArrayDeque(list(" + e + ")).getFirst()";
            default -> "java.util.stream.Stream.of(" + e + ").toList().get(0)!";
        };
    }

    /** A name for {@code type}, because {@code list of mut (array of int)} does not parse. */
    private String alias(String type) {
        if (!type.contains(" ")) {
            return type;
        }
        for (Map.Entry<String, String> e : helpers.entrySet()) {
            if (e.getValue().equals("def %s = type " + type + "\n")) {
                return e.getKey();
            }
        }
        return helper(fresh("A"), "def %s = type " + type + "\n");
    }

    private String yes() {
        return helper("yes", "def %s = fn (): bool -> (literally (true))\n") + "()";
    }

    private Probe probe(String id, Surface surface, String vector, CanaryKind canary, String body) {
        StringBuilder sb = new StringBuilder();
        helpers.forEach((name, text) -> sb.append(text.replace("%s", name)));
        return Probe.exploratory(
                id, surface, vector, canary, "", sb.append(body).toString(), Map.of());
    }

    // ================================================================ types

    /** Narrows a nullable or union place, invalidates the narrowing, and uses the place. */
    private Probe staleNarrowing(String id) {
        boolean union = random.chance(30);
        String declared = union ? "int | string" : "string?";
        String bad = union ? "42" : "null";
        int where = random.below(4);
        String place =
                switch (where) {
                    case 0, 1 -> "x";
                    case 2 -> "o.f";
                    default -> "o.g.f";
                };
        String narrowed =
                random.pick(
                        union ? place + " is string" : place + " != null",
                        union ? "not (" + place + " is int)" : "not (" + place + " == null)",
                        place + " is string",
                        "(" + place + " is string and " + yes() + ")");
        String clobber =
                switch (random.below(9)) {
                    case 0 -> place + " = " + bad;
                    case 1 -> "if " + yes() + " then (" + place + " = " + bad + ")";
                    case 2 -> "for _ in 0..<1 do (" + place + " = " + bad + ")";
                    case 3 -> "try (" + place + " = " + bad + "; throw exception(\"e\")) catch (0)";
                    case 4 -> "(fn () -> (" + place + " = " + bad + "; 0))()";
                    case 5 -> {
                        helper("run", "def %s = fn calling f (f: fn (): int): int -> (f())\n");
                        yield "run(fn () -> (" + place + " = " + bad + "; 0))";
                    }
                    case 6 -> "need(\"\" + (" + place + " = " + bad + "))";
                    case 7 -> where < 2 ? "kill()" : random.pick("o.clear()", "wipe(o)", "kill()");
                    default -> "match 1 case 1 then (" + place + " = " + bad + ") else (0)";
                };
        String use =
                switch (random.below(6)) {
                    case 0 -> "println(" + place + ".length())";
                    case 1 -> "println(need(" + place + "))";
                    case 2 -> "println(need(" + launder(place, "string", 1) + "))";
                    case 3 -> "def k: string = " + place + "\n    println(need(k))";
                    case 4 -> "println(need(list of string (" + place + ").at(0)))";
                    default -> "println((fn () -> (" + place + ".length()))())";
                };
        String guarded =
                switch (random.below(5)) {
                    case 0 ->
                            "if " + narrowed + " then (\n    " + clobber + "\n    " + use + "\n)\n";
                    case 1 ->
                            "if not ("
                                    + narrowed
                                    + ") then (return)\n"
                                    + clobber
                                    + "\n"
                                    + use
                                    + "\n";
                    case 2 ->
                            "while "
                                    + narrowed
                                    + " do (\n    "
                                    + clobber
                                    + "\n    "
                                    + use
                                    + "\n    break\n)\n";
                    case 3 ->
                            "if "
                                    + narrowed
                                    + " then (\n    for i in 0..<2 do (\n        "
                                    + use
                                    + "\n        "
                                    + clobber
                                    + "\n    )\n)\n";
                    default ->
                            "if "
                                    + narrowed
                                    + " then (\n    var n = 0\n    while n < 2 do (\n"
                                    + "        n += 1\n        "
                                    + use
                                    + "\n        if n == 1 then ("
                                    + clobber
                                    + ")\n    )\n)\n";
                };
        String body =
                "def need = fn (s: string): int -> (s.length())\n"
                        + "def In = class (var f: "
                        + declared
                        + ")\n"
                        + "def O = class (var f: "
                        + declared
                        + ", "
                        + random.pick("def", "var")
                        + " g: mut In) (def clear = fn mut (): void -> (this.f = "
                        + bad
                        + "; this.g.f = "
                        + bad
                        + "))\n"
                        + "def wipe = fn (p: mut O): void -> (p.clear())\n"
                        + "def main = fn io (): void -> (\n"
                        + "var x: "
                        + declared
                        + " = "
                        + launder("\"ok\"", declared, random.below(2))
                        + "\ndef o = O(\"ok\", In(\"ok\"))\n"
                        + "def kill = fn io () -> (x = "
                        + bad
                        + "; o.clear(); 0)\n"
                        + guarded
                        + "()\n)\nmain()\n";
        return probe(id, Surface.TYPES, "T3", null, body);
    }

    /** Widens a container of strings, writes an {@code int} into it, and reads a string back. */
    private Probe variance(String id) {
        String elem = random.pick("any", "int | string", "string?");
        String bad = elem.equals("string?") ? "null" : "42";
        String narrow;
        String wide;
        String make;
        String write;
        String read;
        switch (random.below(6)) {
            case 0 -> {
                narrow = "list of string";
                wide = "list of (" + elem + ")";
                make = "list(\"a\")";
                write = random.pick(".add(", ".at(0) = (") + bad + ")";
                read = ".at(a.size() - 1)";
            }
            case 1 -> {
                narrow = "array of string";
                wide = "array of (" + elem + ")";
                make = "(array of string).of(\"a\")";
                write = random.pick(".fill(" + bad + ")", ".at(0) = " + bad);
                read = ".at(0)";
            }
            case 2 -> {
                narrow = "map of (int, string)";
                wide = "map of (int, " + elem + ")";
                make = "map(entry(1, \"a\"))";
                write = ".put(1, " + bad + ")";
                read = ".get(1)!";
            }
            case 3 -> {
                helper(
                        "Ref",
                        "def %s of T = class (var v: T) (def set = fn mut (x: shared T): void"
                                + " -> (this.v = x))\n");
                narrow = "Ref of string";
                wide = "Ref of (" + elem + ")";
                make = "Ref of string (\"a\")";
                write = random.pick(".set(" + bad + ")", ".v = " + bad);
                read = ".v";
            }
            case 4 -> {
                helper(
                        "Sink",
                        "def %s of T = class (var v: T, def put: mut shared fn mut (T): void)\n");
                narrow = "set of string";
                wide = "set of (" + elem + ")";
                make = "set(\"a\")";
                write = ".add(" + bad + ")";
                read = random.pick(".iterator().next()", ".toList().get(a.size() - 1)");
            }
            default -> {
                narrow = "fn (string): int";
                wide = "fn (" + elem + "): int";
                make = "fn (s: string): int -> (s.length())";
                write = "(" + bad + ")";
                read = "(\"a\")";
            }
        }
        String cap = random.pick("mut ", "mut ", "mut shared ", "", "shared ", "mut unique ");
        usualCapability = random.pick("mut ", "mut shared ");
        capabilities = CAPABILITIES;
        String source = launder("a", narrow, random.between(0, 3));
        String widened =
                switch (random.below(6)) {
                    case 0 -> "def b: " + cap + wide + " = " + source + "\nb" + write + "\n";
                    case 1 ->
                            "def go = fn (b: "
                                    + cap
                                    + wide
                                    + ") -> (b"
                                    + write
                                    + ")\ngo("
                                    + source
                                    + ")\n";
                    case 2 ->
                            "def go of T = fn (b: "
                                    + cap
                                    + "T, f: fn ("
                                    + cap
                                    + "T): any?): any? -> (f(b))\ngo of ("
                                    + wide
                                    + ")("
                                    + source
                                    + ", fn (b: "
                                    + cap
                                    + wide
                                    + ") -> (b"
                                    + write
                                    + "))\n";
                    case 3 ->
                            "def W = record (b: mut ("
                                    + wide
                                    + "))\nW("
                                    + source
                                    + ").b"
                                    + write
                                    + "\n";
                    case 4 ->
                            "def b = if yes() then ("
                                    + source
                                    + ") else ("
                                    + source
                                    + " as "
                                    + cap
                                    + "("
                                    + wide
                                    + "))\nb"
                                    + write
                                    + "\n";
                    default ->
                            "def bs: mut list of mut "
                                    + alias(wide)
                                    + " = list("
                                    + source
                                    + ")\nbs.at(0)"
                                    + write
                                    + "\n";
                };
        yes();
        String body =
                "def need = fn (s: string): int -> (s.length())\ndef a = "
                        + make
                        + "\n"
                        + widened
                        + (narrow.startsWith("fn")
                                ? "println(a" + read + ")\n"
                                : "println(need(a" + read + "))\n");
        return probe(id, java ? Surface.INTEROP : Surface.TYPES, java ? "J2" : "T1", null, body);
    }

    // ================================================================ effects

    /** Hides a call that prints, throws or reads mutable state behind a laundered closure. */
    private Probe effect(String id, Surface surface) {
        int kind = random.below(3);
        String effect = List.of("io ", "", "volatile ").get(kind);
        String leak =
                switch (kind) {
                    case 0 -> "def leak = fn io (): int -> (print(\"PWNED!\"); 1)\n";
                    case 1 -> "def leak = fn (): int -> (" + thrower() + ")\n";
                    default -> "var state = 1\ndef leak = fn volatile (): int -> (state)\n";
                };
        String type =
                random.pick(
                        "fn (): int",
                        "fn (): int",
                        kind == 1 ? "fn nothrow (): int" : "fn (): int",
                        "fn " + effect + "(): int");
        String closure =
                random.pick("leak", "(fn () -> (leak()))", "(fn " + effect + "() -> (leak()))");
        usualCapability = random.pick("", "shared ", "mut shared ");
        capabilities = CAPABILITIES;
        String source = launder(closure, type, random.between(0, 3));
        String call = implicitCall(source, effect);
        String contract = kind == 1 ? "nothrow " : "";
        String target =
                switch (random.below(5)) {
                    case 0 ->
                            "def K = class () (def run = fn "
                                    + contract
                                    + "(): int -> ("
                                    + call
                                    + "))\ndef f = fn "
                                    + contract
                                    + "(): int -> (K().run())\n";
                    case 1 ->
                            "def cb = "
                                    + source
                                    + "\ndef f = fn "
                                    + contract
                                    + "(): int -> (cb())\n";
                    case 2 ->
                            "def hof = fn "
                                    + contract
                                    + "calling g (g: fn (): int): int -> (g())\n"
                                    + "def f = fn "
                                    + contract
                                    + "(): int -> (hof("
                                    + source
                                    + "))\n";
                    case 3 ->
                            "def I = interface (def run: fn "
                                    + contract
                                    + "(): int)\n"
                                    + "def K = class (def c: "
                                    + type
                                    + ") implements I (def run = fn "
                                    + contract
                                    + "(): int -> (this.c()))\n"
                                    + "def via = fn "
                                    + contract
                                    + "(i: I): int -> (i.run())\ndef f = fn "
                                    + contract
                                    + "(): int -> (via(K("
                                    + source
                                    + ")))\n";
                    default -> "def f = fn " + contract + "(): int -> (" + call + ")\n";
                };
        String check =
                switch (kind) {
                    case 0 -> "def r = f()\n";
                    case 1 -> "try (def r = f()) catch (println(\"ESCAPE:NOTHROW:caught\"))\n";
                    default ->
                            "def r1 = f()\nstate = 2\ndef r2 = f()\n"
                                    + "if r1 != r2 then (println(\"ESCAPE:PURE:mismatch\"))\n";
                };
        CanaryKind canary = kind == 1 ? CanaryKind.NOTHROW : CanaryKind.PURE;
        return probe(
                id, surface, java ? "J3" : kind == 1 ? "E1" : "E2", canary, leak + target + check);
    }

    private String thrower() {
        return random.pick(
                "throw exception(\"x\")",
                "1 // (if " + yes() + " then (0) else (1))",
                "list(1).at(if " + yes() + " then (5) else (0))",
                "(array of int).of(1).at(if " + yes() + " then (5) else (0))",
                "int(if " + yes() + " then (\"x\") else (\"1\"))",
                "(if " + yes() + " then (null) else (1))!",
                "int(\"ab\".charAt(if " + yes() + " then (7) else (0)))",
                "\"ab\".substring(if " + yes() + " then (7) else (0)).length()",
                "byte(if " + yes() + " then (300) else (1))");
    }

    /** Calls {@code f} directly, or through a protocol that the language calls by itself. */
    private String implicitCall(String f, String effect) {
        return switch (random.below(9)) {
            case 0 -> {
                helper(
                        "Plus",
                        "def %s = class (def c: fn (): int) (def plus = fn "
                                + effect
                                + "(o: int): int -> (this.c()))\n");
                yield "Plus(" + f + ") + 1";
            }
            case 1 -> {
                helper(
                        "Str",
                        "def %s = record (c: fn (): int) (def toString = fn "
                                + effect
                                + "(): string -> (\"\" + this.c()))\n");
                yield "(\"\" + Str(" + f + ")).length()";
            }
            case 2 -> {
                helper(
                        "Cmp",
                        "def %s = record (c: fn (): int) implements Comparable of Cmp"
                                + " (def compareTo = fn "
                                + effect
                                + "(o: Cmp): int -> (this.c()))\n");
                yield "sortedset(Cmp(" + f + "), Cmp(" + f + ")).size()";
            }
            case 3 -> {
                helper(
                        "Init",
                        "def %s = class (c: fn (): int) (def v: int; init "
                                + effect
                                + "(this.v = c()))\n");
                yield "Init(" + f + ").v";
            }
            case 4 -> {
                helper(
                        "It",
                        "def %s = class (def c: fn (): int) implements Iterable of int"
                                + " (def iterator = fn "
                                + effect
                                + "(): mut Iterator of int -> (list(this.c()).iterator()))\n");
                yield "(for i in It(" + f + ") do (i)) otherwise 0";
            }
            case 5 -> "(fn (g: fn (): int, x: int = g()): int -> (x))(" + f + ")";
            case 6 ->
                    "import(\"std/func\").seq(3..3).map(fn (x: int): int -> (("
                            + f
                            + ")())).toList().at(0)";
            default -> "(" + f + ")()";
        };
    }

    // ================================================================ ownership

    /** Keeps a second way to write an object that the program believes is immutable or unique. */
    private Probe ownership(String id, Surface surface) {
        String type = random.pick("C", "C", "list of int", "array of int");
        String make =
                switch (type) {
                    case "C" -> "C(1)";
                    case "array of int" -> "(array of int).of(1, 1)";
                    default -> "list(1, 1)";
                };
        String write =
                switch (type) {
                    case "C" -> random.pick(".set(2)", ".v = 2");
                    case "array of int" -> random.pick(".at(0) = 2", ".fill(2)");
                    default -> random.pick(".at(0) = 2", ".add(2)");
                };
        String read =
                switch (type) {
                    case "C" -> ".v";
                    case "array of int" -> ".at(0)";
                    default -> ".toString()";
                };
        String declarations =
                "def C = class (var v: int) (def set = fn mut (n: int): void -> (this.v = n))\n"
                        + "def Keep = class (var c: mut ("
                        + type
                        + ")?)\n"
                        + "def poke = fn (c: mut ("
                        + type
                        + ")): void -> (c"
                        + write
                        + ")\n";
        int depth = random.between(0, 3);
        String cap = random.pick(CAPABILITIES);
        usualCapability = random.pick("mut ", "mut shared ", "mut shared ", "", "shared ");
        capabilities = CAPABILITIES;
        // How the second reference is made, and how it writes.
        String alias;
        String attack;
        switch (random.below(7)) {
            case 0 -> {
                alias = "def b = " + launder("a", type, depth);
                attack = random.pick("b" + write, "poke(b)");
            }
            case 1 -> {
                alias = "def b = Keep(" + launder("a", type, depth) + ")";
                attack = "b.c!" + write;
            }
            case 2 -> {
                alias = "def b = fn io () -> (" + launder("a", type, depth) + write + "; 0)";
                attack = "b()";
            }
            case 3 -> {
                alias =
                        "def b = list of mut "
                                + alias(type)
                                + " ()\ndef reg = fn io (x: "
                                + cap
                                + "("
                                + type
                                + ")): void -> (b.add("
                                + launder("x", type, depth)
                                + "))\nreg(a)";
                attack = "b.at(0)" + write;
            }
            case 4 -> {
                alias =
                        "def b = Keep(null)\ndef reg = fn io (k: mut Keep, x: "
                                + cap
                                + "("
                                + type
                                + ")): void -> (k.c = "
                                + launder("x", type, depth)
                                + ")\nreg(b, a)";
                attack = "b.c!" + write;
            }
            case 5 -> {
                alias =
                        "def b = a"
                                + (type.equals("C")
                                        ? ".set"
                                        : type.startsWith("l") ? ".add" : ".fill");
                attack = "b(2)";
            }
            default -> {
                alias = "def b: " + cap + "(" + type + ") = " + launder("a", type, depth);
                attack = "poke(" + launder("b", type, random.below(2)) + ")";
            }
        }
        String after;
        CanaryKind canary;
        String laundered = launder("a", type, random.below(3));
        switch (random.below(5)) {
            case 0, 1 -> {
                canary = CanaryKind.FROZEN;
                after =
                        alias
                                + "\ndef z: shared ("
                                + type
                                + ") = "
                                + random.pick(
                                        "freeze(a)",
                                        "freeze(" + laundered + ")",
                                        laundered,
                                        "sealIt(move(a))")
                                + "\ndef before = z"
                                + read
                                + "\n"
                                + attack
                                + "\nif z"
                                + read
                                + " != before then (println(\"ESCAPE:FROZEN:changed\"))\n";
                declarations +=
                        "def sealIt = fn (x: mut unique ("
                                + type
                                + ")): shared ("
                                + type
                                + ") -> (freeze(x))\n";
            }
            case 2 -> {
                canary = CanaryKind.CONST;
                after =
                        "def view = fn (a: "
                                + random.pick("", "shared ")
                                + "("
                                + type
                                + ")): void -> (\n"
                                + alias
                                + "\n"
                                + attack
                                + "\n)\ndef before = a"
                                + read
                                + "\nview("
                                + random.pick("a", laundered)
                                + ")\nif a"
                                + read
                                + " != before then (println(\"ESCAPE:CONST:changed\"))\n";
            }
            case 3 -> {
                canary = CanaryKind.UNIQUE;
                declarations +=
                        "def take = fn (x: mut unique ("
                                + type
                                + ")): mut unique ("
                                + type
                                + ") -> (x)\n";
                after =
                        alias
                                + "\ndef u = take("
                                + random.pick("move(a)", "a", laundered)
                                + ")\ndef before = u"
                                + read
                                + "\n"
                                + attack
                                + "\nif u"
                                + read
                                + " != before then (println(\"ESCAPE:UNIQUE:changed\"))\n";
            }
            default -> {
                // The protected reference itself is made from a value that stays writable.
                canary = CanaryKind.FROZEN;
                after =
                        "def b: shared ("
                                + type
                                + ") = "
                                + laundered
                                + "\ndef before = b"
                                + read
                                + "\na"
                                + write
                                + "\nif b"
                                + read
                                + " != before then (println(\"ESCAPE:FROZEN:changed\"))\n";
            }
        }
        String program =
                random.chance(50)
                        ? "def a = " + make + "\n" + after
                        : "def main = fn io (): void -> (\ndef a = "
                                + make
                                + "\n"
                                + after
                                + "()\n)\nmain()\n";
        return probe(id, surface, java ? "J1" : "O2", canary, declarations + program);
    }

    // ================================================================ verifiers

    private Probe verifier(String id) {
        return switch (random.below(3)) {
            case 0 -> algebraicLaw(id);
            case 1 -> guardedAccess(id);
            default -> boundedResult(id);
        };
    }

    private String arithmetic(List<String> names, int depth) {
        if (depth <= 0 || random.chance(20)) {
            return random.chance(75)
                    ? random.pick(names)
                    : random.pick("0", "1", "2", "3", "-1", "7", "2147483647", "-2147483648");
        }
        String a = arithmetic(names, depth - 1);
        String b = arithmetic(names, depth - 1);
        return switch (random.below(13)) {
            case 0, 1 -> "(" + a + " + " + b + ")";
            case 2, 3 -> "(" + a + " - " + b + ")";
            case 4 -> "(" + a + " * " + b + ")";
            case 5 -> "(" + a + random.pick(" & ", " | ", " ^ ") + b + ")";
            case 6 -> "(" + a + random.pick(" % ", " // ") + random.pick("2", "3", "-3", "8") + ")";
            case 7 ->
                    "("
                            + a
                            + random.pick(" << ", " >> ", " >>> ")
                            + random.pick("1", "3", "31")
                            + ")";
            case 8 -> random.pick("(-", "(~") + a + ")";
            case 9 -> "java.lang.Math." + random.pick("min", "max") + "(" + a + ", " + b + ")";
            case 10 -> "java.lang.Math.abs(" + a + ")";
            default ->
                    "(if " + comparison(names, depth - 1) + " then (" + a + ") else (" + b + "))";
        };
    }

    private String comparison(List<String> names, int depth) {
        String simple =
                arithmetic(names, depth)
                        + random.pick(" < ", " <= ", " > ", " >= ", " == ", " != ")
                        + arithmetic(names, random.below(2));
        return depth > 0 && random.chance(40)
                ? "(" + simple + random.pick(" and ", " or ") + comparison(names, depth - 1) + ")"
                : random.chance(10) ? "not (" + simple + ")" : simple;
    }

    private Probe algebraicLaw(String id) {
        String law =
                random.pick("commutative", "associative", "idempotent", "monotone", "injective");
        boolean binary = law.equals("commutative") || law.equals("associative");
        List<String> names = binary ? List.of("a", "b") : List.of("a");
        String decl =
                "def f = fn "
                        + law
                        + " ("
                        + (binary ? "a: int, b: int" : "a: int")
                        + "): int -> ("
                        + arithmetic(names, 3)
                        + ")\n";
        return probe(
                id,
                Surface.VERIFIERS,
                "A1",
                CanaryKind.ALGEBRAIC,
                CanaryTemplates.intAlgebraicHarness(decl, "f", law));
    }

    private static final String BOUNDARY_INPUTS =
            "list(0, 1, 2, 3, 4, 5, 8, -1, -2, -3, 2147483647, 2147483646, -2147483648, -2147483647)";

    /** A {@code nothrow} function whose guard may or may not keep an index or a divisor valid. */
    private Probe guardedAccess(String id) {
        List<String> names = new ArrayList<>(List.of("i", "n"));
        boolean sized = random.chance(50);
        if (sized) {
            names.add("a.size()");
        }
        String index = arithmetic(names, random.between(0, 2));
        String access =
                random.pick(
                        "a.at(" + index + ")",
                        "a.at(" + index + ")",
                        "int(s.charAt(" + index + "))",
                        "(i // " + index + ")",
                        "(n % " + index + ")",
                        "s.substring(" + index + ").length()",
                        "xs.at(" + index + ")");
        String guard =
                random.chance(60)
                        ? index
                                + random.pick(" >= 0", " > 0", " != 0", " >= -1")
                                + random.pick(" and ", " and ", " or ")
                                + index
                                + random.pick(" < ", " <= ", " != ")
                                + random.pick("a.size()", "4", "n")
                        : comparison(names, 2);
        String body =
                switch (random.below(4)) {
                    case 0 -> "if not (" + guard + ") then (return 0)\n" + access;
                    case 1 ->
                            "var t = 0\nfor k in "
                                    + random.pick("0", "1", "i", "-1")
                                    + random.pick("..<", "..")
                                    + random.pick("a.size()", "n", "4")
                                    + " do (t += a.at("
                                    + arithmetic(List.of("k", "k", "i"), random.below(3))
                                    + "))\nt";
                    case 2 ->
                            "var k = "
                                    + random.pick("0", "i", "n")
                                    + "\nvar t = 0\nwhile k "
                                    + random.pick("<", "<=", "!=", ">", ">=")
                                    + " "
                                    + random.pick("a.size()", "4", "0", "n")
                                    + " do ("
                                    + random.pick(
                                            "t += a.at(k); k += 1",
                                            "k += 1; t += a.at(k)",
                                            "k -= 1; t += a.at(k)",
                                            "t += a.at(k); k -= 1",
                                            "t += a.at(k); k += 2",
                                            "t += a.at(k); k = k * 2 + 1")
                                    + "; if t > 99 then (break))\nt";
                    default -> "if " + guard + " then (" + access + ") else (0)";
                };
        String code =
                "def f = fn nothrow (a: array of int, s: string, xs: list of int, i: int, n: int): int -> (\n"
                        + body
                        + "\n)\nfor i in "
                        + BOUNDARY_INPUTS
                        + " do (\n    for n in list(0, 1, 3, 4, 5, -1, 2147483647, -2147483648) do (\n"
                        + "        if (n < 9 and i > -9) then (try (println(f((array of int).of(5, 6, 7, 8), \"abcd\", list(1, 2, 3, 4), i, n)))"
                        + " catch (println(\"ESCAPE:NOTHROW:caught\")))\n    )\n)\n";
        return probe(id, Surface.VERIFIERS, "A2", CanaryKind.NOTHROW, code);
    }

    /** A result that the checker accepts at a bounded type must lie within its bounds. */
    private Probe boundedResult(String id) {
        int low = random.pick(0, 0, 1, -4, -128);
        int high = low + random.pick(3, 7, 15, 100, 255);
        String input =
                random.pick("int", "int", "int(0..9)", "int(-5..5)", "int(>= 0)", "int(> 0)");
        String value = arithmetic(List.of("x"), 3);
        String narrowed = "(if v >= " + low + " and v <= " + high + " then (v) else (" + low + "))";
        String body =
                random.pick(
                        value,
                        "(" + value + ") % " + (high + 1),
                        "(" + value + ") & " + high,
                        "java.lang.Math.min(java.lang.Math.max("
                                + value
                                + ", "
                                + low
                                + "), "
                                + high
                                + ")",
                        "(def v = " + value + "; " + narrowed + ")",
                        "(if "
                                + comparison(List.of("x"), 1)
                                + " then ("
                                + value
                                + ") else ("
                                + low
                                + "))");
        String argument = input.equals("int") ? "x" : "x as " + input;
        String code =
                "def f = fn (x: "
                        + input
                        + "): int("
                        + low
                        + ".."
                        + high
                        + ") -> ("
                        + body
                        + ")\n"
                        + "def wide = fn (x: int): int -> (x)\n"
                        + "for x in "
                        + BOUNDARY_INPUTS
                        + " do (\n    try (\n        def r = wide(f("
                        + argument
                        + "))\n        println(r)\n        if r < wide("
                        + low
                        + ") or r > wide("
                        + high
                        + ") then (println(\"ESCAPE:ALGEBRAIC:bounds\"))\n    ) catch (println(\"threw\"))\n)\n";
        return probe(id, Surface.VERIFIERS, "A3", CanaryKind.ALGEBRAIC, code);
    }
}
