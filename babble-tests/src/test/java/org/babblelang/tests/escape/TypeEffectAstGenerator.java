package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.babblelang.tests.escape.GeneratedProgram.Call;
import org.babblelang.tests.escape.GeneratedProgram.Fn;
import org.babblelang.tests.escape.GeneratedProgram.Param;

/**
 * Layer 2 type- and effect-directed random program generator ({@code BIP032} §7.3).
 *
 * <p>Programs are well typed by construction as far as this small model of Babble goes (the front
 * end accepts most of them), always terminate, and print every result and every piece of mutable
 * state, so that any disagreement between two execution modes shows up on {@code stdout}.
 */
final class TypeEffectAstGenerator {

    /** The types of the model. */
    private enum Ty {
        INT("int"),
        LONG("long"),
        DOUBLE("double"),
        BOOL("bool"),
        STRING("string"),
        OPT_INT("int?"),
        OPT_STRING("string?"),
        UNION("int | string"),
        ENUM("E"),
        RECORD("R"),
        SEALED("S"),
        TUPLE("tuple of (int, string)"),
        CLASS("C"),
        LIST("list of int"),
        ARRAY("array of int");

        private final String text;

        Ty(String text) {
            this.text = text;
        }

        boolean isMutable() {
            return this == CLASS || this == LIST || this == ARRAY;
        }
    }

    private static final List<Ty> SCALARS = List.of(Ty.INT, Ty.LONG, Ty.DOUBLE, Ty.BOOL, Ty.STRING);
    private static final List<Ty> VALUES =
            List.of(
                    Ty.INT,
                    Ty.INT,
                    Ty.INT,
                    Ty.LONG,
                    Ty.DOUBLE,
                    Ty.BOOL,
                    Ty.STRING,
                    Ty.OPT_INT,
                    Ty.OPT_STRING,
                    Ty.UNION,
                    Ty.ENUM,
                    Ty.RECORD,
                    Ty.SEALED,
                    Ty.TUPLE);

    private static final List<Ty> OPAQUE =
            List.of(Ty.INT, Ty.LONG, Ty.OPT_INT, Ty.OPT_STRING, Ty.UNION, Ty.SEALED);

    private record Var(String name, Ty type, boolean assignable, boolean writable) {}

    private record Field(String name, Ty type) {}

    private record Callee(Fn fn, List<Ty> params, Ty result, int cost) {}

    private static final int MAX_COST = 4_000;

    private final FuzzRandom random;
    private final List<Var> scope = new ArrayList<>();
    private final List<Field> recordFields = new ArrayList<>();
    private final List<Field> classFields = new ArrayList<>();
    private final List<Callee> callees = new ArrayList<>();
    private int enumSize;
    private int nextName;
    private int indent;
    private int loopDepth;
    private boolean inLoop;
    private boolean inMethod;
    private String purity = "";
    private int cost;
    private int costFactor = 1;

    private TypeEffectAstGenerator(FuzzRandom random) {
        this.random = random;
    }

    static GeneratedProgram generate(FuzzRandom random) {
        return new TypeEffectAstGenerator(random).program();
    }

    private GeneratedProgram program() {
        List<String> declarations = declarations();
        List<Fn> functions = new ArrayList<>();
        int count = random.between(2, 4);
        for (int i = 0; i < count; i++) {
            functions.add(function("f" + i));
        }
        List<String> state =
                List.of(
                        "def xs = list(" + intLiteral() + ", 2, 3)\n",
                        "def arr = (array of int).of(4, " + intLiteral() + ", 6, 7)\n",
                        "def obj = " + classLiteral() + "\n");
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Callee callee = i == 0 ? callees.getLast() : random.pick(callees);
            List<String> args = new ArrayList<>();
            for (int p = 0; p < callee.params().size(); p++) {
                boolean fuel = callee.fn().params().get(p).type().startsWith("int(");
                args.add(fuel ? String.valueOf(random.below(7)) : argument(callee.params().get(p)));
            }
            calls.add(new Call(callee.fn(), args, observeState()));
        }
        return new GeneratedProgram(declarations, functions, state, calls);
    }

    private String observeState() {
        StringBuilder sb = new StringBuilder("println(xs, \" \", arr.at(0), \" \", arr.at(1)");
        for (Field f : classFields) {
            sb.append(", \" \", obj.").append(f.name());
        }
        return sb.append(", \" \", g)\n").toString();
    }

    private List<String> declarations() {
        List<String> out = new ArrayList<>();
        enumSize = random.between(2, 4);
        StringBuilder members = new StringBuilder();
        for (int i = 0; i < enumSize; i++) {
            members.append(i == 0 ? "" : "; ").append("def M").append(i);
        }
        out.add("def E = enum (" + members + ")\n");
        for (int i = random.between(1, 4); i > 0; i--) {
            recordFields.add(new Field("a" + i, random.pick(SCALARS)));
        }
        out.add("def R = record (" + fieldList(recordFields, "") + ")\n");
        out.add(
                """
                def S = sealed interface (def area: fn (): int)
                def S0 = record (w: int) implements S (def area = fn (): int -> (this.w * 3))
                def S1 = record (r: int, k: double) implements S (def area = fn (): int -> (this.r - 1))
                """);
        for (int i = random.between(1, 3); i > 0; i--) {
            classFields.add(new Field("v" + i, i == 1 ? Ty.INT : random.pick(SCALARS)));
        }
        // Identity functions that hide the case or the value of a literal from flow typing and
        // from the compile-time overflow and bounds checks.
        for (Ty t : OPAQUE) {
            out.add("def " + opaque(t) + " = fn (v: " + t.text + "): " + t.text + " -> (v)\n");
        }
        out.add(
                "def clip = fn (s: string): string -> (if s.length() > 60 then (\"#\") else (s))\n");
        out.add("def apply = fn calling f (f: fn (int): int, x: int): int -> (f(x))\n");
        out.add("var g: int = " + random.below(9) + "\n");
        out.add(classDeclaration());
        return out;
    }

    private static String opaque(Ty type) {
        return "any" + type.name().charAt(0) + type.name().charAt(type.name().length() - 1);
    }

    private static String fieldList(List<Field> fields, String keyword) {
        StringBuilder sb = new StringBuilder();
        for (Field f : fields) {
            sb.append(sb.isEmpty() ? "" : ", ")
                    .append(keyword)
                    .append(f.name())
                    .append(": ")
                    .append(f.type().text);
        }
        return sb.toString();
    }

    private String classDeclaration() {
        inMethod = true;
        scope.add(new Var("d", Ty.INT, false, false));
        indent = 2;
        String getter = expression(Ty.INT, 2);
        Field field = random.pick(classFields);
        String value = expression(field.type(), 2);
        String result = expression(Ty.INT, 1);
        scope.clear();
        indent = 0;
        inMethod = false;
        return "def C = class ("
                + fieldList(classFields, "var ")
                + ") (\n    def read = fn (d: int): int -> ("
                + getter
                + ")\n    def write = fn mut (d: int): int -> (\n        this."
                + field.name()
                + " = "
                + value
                + "\n        "
                + result
                + "\n    )\n)\n";
    }

    // ================================================================ Functions

    private Fn function(String name) {
        scope.clear();
        cost = 1;
        costFactor = 1;
        loopDepth = 0;
        inLoop = false;
        purity = random.chance(25) ? "io " : random.chance(15) ? "volatile " : "";
        List<Param> params = new ArrayList<>();
        List<Ty> types = new ArrayList<>();
        for (int i = random.between(1, 4); i > 0; i--) {
            Ty t =
                    random.chance(35)
                            ? random.pick(Ty.CLASS, Ty.LIST, Ty.ARRAY)
                            : random.pick(VALUES);
            if (t.isMutable() && types.contains(t)) {
                t = Ty.INT; // Each mutable object is passed once, so that no call aliases it.
            }
            boolean writable = t.isMutable() && random.chance(60);
            String param = fresh("p");
            params.add(new Param(param, t.text, writable));
            types.add(t);
            scope.add(new Var(param, t, false, writable));
        }
        Ty result = random.pick(VALUES);
        indent = 1;
        StringBuilder body = new StringBuilder();
        if (purity.equals("io ")) {
            line(body, "print(\"" + GeneratedProgram.IO_MARKER + name + ";\")");
        }
        if (random.chance(15)) {
            result = recursiveBody(body, params, types);
        } else {
            statements(body, random.between(2, 5), 3);
            line(body, expression(result, 3));
        }
        Fn fn = new Fn(name, purity, false, params, result.text, body.toString());
        callees.add(new Callee(fn, types, result, cost));
        return fn;
    }

    /** A recursion that counts an added {@code int} parameter down from a small value. */
    private Ty recursiveBody(StringBuilder body, List<Param> params, List<Ty> types) {
        String fuel = fresh("fuel");
        params.addFirst(new Param(fuel, "int(0..6)", false));
        types.addFirst(Ty.INT);
        scope.add(new Var(fuel, Ty.INT, false, false));
        costFactor = 8;
        String base = expression(Ty.INT, 2);
        StringBuilder again = new StringBuilder("recurse(" + fuel + " - 1");
        for (int i = 1; i < params.size(); i++) {
            Ty t = types.get(i);
            again.append(", ").append(t.isMutable() ? params.get(i).name() : expression(t, 1));
        }
        again.append(")");
        String step =
                random.chance(50) ? again.toString() : "(" + again + " + " + atom(Ty.INT) + ")";
        line(body, "if " + fuel + " <= 0 then (" + base + ") else (" + step + ")");
        return Ty.INT;
    }

    /** An argument for a call from main code. */
    private String argument(Ty type) {
        scope.clear();
        return switch (type) {
            case LIST -> "xs";
            case ARRAY -> "arr";
            case CLASS -> "obj";
            default -> literal(type);
        };
    }

    // ================================================================ Statements

    private void line(StringBuilder out, String text) {
        out.append("    ".repeat(indent)).append(text).append('\n');
    }

    private void nested(Runnable body) {
        int mark = scope.size();
        indent++;
        body.run();
        indent--;
        scope.subList(mark, scope.size()).clear();
    }

    private String block(int statements, int depth) {
        StringBuilder sb = new StringBuilder("(\n");
        nested(() -> statements(sb, statements, depth));
        return sb.append("    ".repeat(indent)).append(")").toString();
    }

    private void statements(StringBuilder out, int count, int depth) {
        for (int i = 0; i < count; i++) {
            statement(out, depth);
        }
    }

    private void statement(StringBuilder out, int depth) {
        int kind = random.below(depth <= 0 ? 60 : 100);
        if (kind < 20) {
            Ty t = random.pick(VALUES);
            boolean isVar = random.chance(55);
            String value = expression(t, 2);
            String name = fresh("v");
            line(out, (isVar ? "var " : "def ") + name + ": " + t.text + " = " + value);
            scope.add(new Var(name, t, isVar, false));
        } else if (kind < 38) {
            assignment(out);
        } else if (kind < 52) {
            mutation(out);
        } else if (kind < 56) {
            line(out, "def _ = " + expression(random.pick(VALUES), 2));
        } else if (kind < 60) {
            if (purity.equals("io ")) {
                line(out, "print(" + expression(random.pick(SCALARS), 2) + ", \";\")");
            } else {
                closure(out);
            }
        } else if (kind < 74) {
            String head =
                    "if "
                            + expression(Ty.BOOL, 2)
                            + " then "
                            + block(random.between(1, 3), depth - 1);
            line(
                    out,
                    random.chance(50)
                            ? head + " else " + block(random.between(1, 2), depth - 1)
                            : head);
        } else if (kind < 90 && loopDepth < 2) {
            loop(out, depth);
        } else if (kind < 96) {
            String tail =
                    random.chance(40)
                            ? " finally " + block(1, depth - 1)
                            : random.chance(30)
                                    ? " catch "
                                            + block(1, depth - 1)
                                            + " finally "
                                            + block(1, depth - 1)
                                    : " catch " + block(random.between(1, 2), depth - 1);
            line(out, "try " + block(random.between(1, 3), depth - 1) + tail);
        } else if (inLoop) {
            line(
                    out,
                    "if "
                            + expression(Ty.BOOL, 1)
                            + " then ("
                            + random.pick("break", "continue")
                            + ")");
        } else {
            line(out, "if " + expression(Ty.BOOL, 1) + " then (throw exception(\"t\"))");
        }
    }

    private void assignment(StringBuilder out) {
        List<Var> targets = scope.stream().filter(Var::assignable).toList();
        if (targets.isEmpty()) {
            mutation(out);
            return;
        }
        Var v = random.pick(targets);
        boolean compound = v.type() == Ty.INT || v.type() == Ty.LONG || v.type() == Ty.DOUBLE;
        String op = compound && random.chance(60) ? random.pick("+=", "-=", "*=") : "=";
        line(out, v.name() + " " + op + " " + expression(v.type(), 2));
    }

    private void mutation(StringBuilder out) {
        List<Var> targets = scope.stream().filter(Var::writable).toList();
        if (targets.isEmpty() || random.chance(10)) {
            if (purity.equals("io ")) {
                line(out, "g " + random.pick("=", "+=") + " " + expression(Ty.INT, 2));
                return;
            }
            Ty t = random.pick(Ty.CLASS, Ty.LIST, Ty.ARRAY);
            String name = fresh("m");
            line(out, "def " + name + " = " + literal(t));
            scope.add(new Var(name, t, false, true));
            return;
        }
        Var v = random.pick(targets);
        String n = v.name();
        switch (v.type()) {
            case LIST -> {
                switch (random.below(3)) {
                    case 0 -> line(out, n + ".add(" + expression(Ty.INT, 2) + ")");
                    case 1 -> line(out, n + ".at(" + index(n) + ") = " + expression(Ty.INT, 2));
                    default -> line(out, n + ".at(0) += " + expression(Ty.INT, 1));
                }
            }
            case ARRAY ->
                    line(
                            out,
                            n
                                    + ".at("
                                    + index(n)
                                    + ") "
                                    + random.pick("=", "+=", "*=")
                                    + " "
                                    + expression(Ty.INT, 2));
            case CLASS -> {
                Field f = random.pick(classFields);
                if (random.chance(40)) {
                    line(out, n + ".write(" + expression(Ty.INT, 1) + ")");
                } else {
                    line(out, n + "." + f.name() + " = " + expression(f.type(), 2));
                }
            }
            default -> throw new AssertionError(v);
        }
    }

    private void closure(StringBuilder out) {
        String target = null;
        for (Var v : scope) {
            if (v.assignable() && v.type() == Ty.INT) {
                target = v.name();
            }
        }
        if (target == null) {
            line(out, "def _ = " + expression(Ty.INT, 2));
            return;
        }
        // A frame-local callback may write a local variable of a pure function.
        String x = fresh("x");
        scope.add(new Var(x, Ty.INT, false, false));
        String delta = callbackExpression(1);
        scope.removeLast();
        line(
                out,
                "apply(fn ("
                        + x
                        + ": int): int -> ("
                        + target
                        + " += "
                        + delta
                        + "; "
                        + target
                        + "), "
                        + expression(Ty.INT, 1)
                        + ")");
    }

    private void loop(StringBuilder out, int depth) {
        boolean outerLoop = inLoop;
        int outerFactor = costFactor;
        loopDepth++;
        costFactor *= 6;
        int shape = random.below(4);
        if (shape == 0) {
            String i = fresh("w");
            line(out, "var " + i + " = 0");
            int limit = random.between(1, 5);
            line(out, "while " + i + " < " + limit + " do (");
            inLoop = true;
            nested(() -> {
                line(out, i + " += 1");
                scope.add(new Var(i, Ty.INT, false, false));
                statements(out, random.between(1, 3), depth - 1);
            });
            line(out, ")");
        } else {
            List<Var> lists =
                    scope.stream().filter(v -> v.type() == Ty.LIST && !v.writable()).toList();
            String source =
                    shape == 1 && !lists.isEmpty()
                            ? random.pick(lists).name()
                            : random.pick(
                                    "0..<" + random.between(1, 6),
                                    random.between(-2, 2) + "..(" + atom(Ty.INT) + " & 3)",
                                    "(0..<9).step(" + random.between(2, 4) + ")");
            String i = fresh("i");
            line(out, "for " + i + " in " + source + " do (");
            inLoop = true;
            nested(() -> {
                scope.add(new Var(i, Ty.INT, false, false));
                statements(out, random.between(1, 3), depth - 1);
            });
            line(out, ")");
        }
        loopDepth--;
        costFactor = outerFactor;
        inLoop = outerLoop;
    }

    // ================================================================ Expressions

    private String fresh(String prefix) {
        return prefix + nextName++;
    }

    private String index(String collection) {
        return switch (random.below(5)) {
            case 0 -> "0";
            case 1 -> atom(Ty.INT) + " & 3";
            case 2 -> atom(Ty.INT);
            default -> atom(Ty.INT) + " % " + collection + ".size()";
        };
    }

    private String intLiteral() {
        return random.pick(
                "0",
                "1",
                "2",
                "3",
                "7",
                "10",
                "31",
                "100",
                "-1",
                "-2",
                "-5",
                "65536",
                "2147483647",
                "-2147483647");
    }

    private String classLiteral() {
        StringBuilder sb = new StringBuilder("C(");
        for (int i = 0; i < classFields.size(); i++) {
            sb.append(i == 0 ? "" : ", ").append(literal(classFields.get(i).type()));
        }
        return sb.append(")").toString();
    }

    private String literal(Ty type) {
        return switch (type) {
            case INT -> intLiteral();
            case LONG -> random.pick("0L", "1L", "-3L", "4294967296L", "9223372036854775807L");
            case DOUBLE -> random.pick("0.0", "1.5", "-0.0", "-2.25", "1.0e10", "0.1");
            case BOOL -> random.pick("true", "false");
            case STRING -> random.pick("\"\"", "\"a\"", "\"bc\"", "\"xyz\"");
            case OPT_INT -> random.chance(40) ? "null" : intLiteral();
            case OPT_STRING -> random.chance(40) ? "null" : literal(Ty.STRING);
            case UNION -> literal(random.pick(Ty.INT, Ty.STRING));
            case ENUM -> "E.M" + random.below(enumSize);
            case RECORD -> {
                StringBuilder sb = new StringBuilder("R(");
                for (int i = 0; i < recordFields.size(); i++) {
                    sb.append(i == 0 ? "" : ", ").append(literal(recordFields.get(i).type()));
                }
                yield sb.append(")").toString();
            }
            case SEALED ->
                    random.chance(50)
                            ? "S0(" + intLiteral() + ")"
                            : "S1(" + intLiteral() + ", " + literal(Ty.DOUBLE) + ")";
            case TUPLE -> "tuple(" + intLiteral() + ", " + literal(Ty.STRING) + ")";
            case CLASS -> classLiteral();
            case LIST -> "list(" + intLiteral() + ", " + intLiteral() + ")";
            case ARRAY -> "(array of int).of(" + intLiteral() + ", 1, 2, 3)";
        };
    }

    private String atom(Ty type) {
        List<Var> candidates = scope.stream().filter(v -> v.type() == type).toList();
        if (!candidates.isEmpty() && random.chance(85)) {
            return random.pick(candidates).name();
        }
        if (inMethod && random.chance(70)) {
            List<Field> own = classFields.stream().filter(f -> f.type() == type).toList();
            if (!own.isEmpty()) {
                return "this." + random.pick(own).name();
            }
        }
        if (type == Ty.INT && !purity.isEmpty() && random.chance(40)) {
            return "g";
        }
        String text = literal(type);
        if ((type == Ty.INT || type == Ty.LONG) && (text.length() > 2 || random.chance(40))) {
            return opaque(type) + "(" + text + ")";
        }
        return text.startsWith("-") ? "(" + text + ")" : text;
    }

    private String expression(Ty type, int depth) {
        return switch (type) {
            case OPT_INT, OPT_STRING, UNION, SEALED ->
                    opaque(type) + "(" + compute(type, depth) + ")";
            default -> compute(type, depth);
        };
    }

    private String compute(Ty type, int depth) {
        if (depth <= 0 || random.chance(12)) {
            return atom(type);
        }
        int kind = random.below(100);
        if (kind < 10) {
            return "(if "
                    + expression(Ty.BOOL, depth - 1)
                    + " then ("
                    + expression(type, depth - 1)
                    + ") else ("
                    + expression(type, depth - 1)
                    + "))";
        }
        if (kind < 15) {
            return match(type, depth);
        }
        if (kind < 19) {
            return scoped(() -> {
                Ty t = random.pick(VALUES);
                String value = expression(t, depth - 1);
                String name = fresh("t");
                scope.add(new Var(name, t, false, false));
                return "(def "
                        + name
                        + ": "
                        + t.text
                        + " = "
                        + value
                        + "; "
                        + expression(type, depth - 1)
                        + ")";
            });
        }
        if (kind < 22) {
            return "(try ("
                    + expression(type, depth - 1)
                    + ") catch ("
                    + expression(type, depth - 1)
                    + "))";
        }
        if (kind < 34) {
            String call = call(type, depth);
            if (call != null) {
                return call;
            }
        }
        if (kind < 40) {
            String read = fieldRead(type);
            if (read != null) {
                return read;
            }
        }
        return operation(type, depth - 1);
    }

    /** The body of a callback, which is inferred pure, so it may not read {@code g}. */
    private String callbackExpression(int depth) {
        String outer = purity;
        purity = "";
        String text = expression(Ty.INT, depth);
        purity = outer;
        return text;
    }

    private String scoped(Supplier<String> body) {
        int mark = scope.size();
        String text = body.get();
        scope.subList(mark, scope.size()).clear();
        return text;
    }

    private String match(Ty type, int depth) {
        String fallback = expression(type, depth - 1);
        return switch (random.below(4)) {
            case 0 -> {
                StringBuilder sb = new StringBuilder("(match " + expression(Ty.ENUM, 1));
                for (int i = 0; i < enumSize - 1; i++) {
                    sb.append(" case E.M")
                            .append(i)
                            .append(" then (")
                            .append(expression(type, depth - 1))
                            .append(")");
                }
                yield sb.append(" else (").append(fallback).append("))").toString();
            }
            case 1 ->
                    "(match "
                            + expression(Ty.INT, depth - 1)
                            + " case 0 then ("
                            + expression(type, depth - 1)
                            + ") case 1..9 then ("
                            + expression(type, depth - 1)
                            + ") else ("
                            + fallback
                            + "))";
            case 2 ->
                    scoped(() -> {
                        String subject = expression(Ty.SEALED, 1);
                        String w = fresh("w");
                        int mark = scope.size();
                        scope.add(new Var(w, Ty.INT, false, false));
                        String left = expression(type, depth - 1);
                        scope.subList(mark, scope.size()).clear();
                        String r = fresh("r");
                        String k = fresh("k");
                        scope.add(new Var(r, Ty.INT, false, false));
                        scope.add(new Var(k, Ty.DOUBLE, false, false));
                        return "(match "
                                + subject
                                + " case is S0(def "
                                + w
                                + ") then ("
                                + left
                                + ") case is S1(def "
                                + r
                                + ", def "
                                + k
                                + ") then ("
                                + expression(type, depth - 1)
                                + "))";
                    });
            default -> {
                List<Var> unions = scope.stream().filter(v -> v.type() == Ty.UNION).toList();
                if (unions.isEmpty()) {
                    yield fallback;
                }
                yield scoped(() -> {
                    Var u = random.pick(unions);
                    String i = fresh("n");
                    scope.add(new Var(i, Ty.INT, false, false));
                    return "(match "
                            + u.name()
                            + " case def "
                            + i
                            + ": int then ("
                            + expression(type, depth - 1)
                            + ") else ("
                            + fallback
                            + "))";
                });
            }
        };
    }

    private String call(Ty type, int depth) {
        if (type == Ty.INT && random.chance(30)) {
            List<Var> objects = scope.stream().filter(v -> v.type() == Ty.CLASS).toList();
            if (!objects.isEmpty()) {
                Var v = random.pick(objects);
                return v.name()
                        + (v.writable() && random.chance(60) ? ".write(" : ".read(")
                        + expression(Ty.INT, depth - 1)
                        + ")";
            }
        }
        if (type == Ty.INT && random.chance(25)) {
            return scoped(() -> {
                String arg = expression(Ty.INT, depth - 1);
                String x = fresh("x");
                scope.add(new Var(x, Ty.INT, false, false));
                return "apply(fn ("
                        + x
                        + ": int): int -> ("
                        + callbackExpression(depth - 1)
                        + "), "
                        + arg
                        + ")";
            });
        }
        if (inMethod) {
            return null;
        }
        List<Callee> candidates =
                callees.stream()
                        .filter(c -> c.result() == type)
                        .filter(c -> allows(c.fn().purity()))
                        .filter(c -> cost + costFactor * c.cost() < MAX_COST)
                        .toList();
        if (candidates.isEmpty()) {
            return null;
        }
        Callee callee = random.pick(candidates);
        List<String> args = new ArrayList<>();
        for (int i = 0; i < callee.params().size(); i++) {
            Ty t = callee.params().get(i);
            boolean needsWrite = callee.fn().params().get(i).mutable();
            if (!t.isMutable()) {
                args.add(
                        callee.fn().params().get(i).type().startsWith("int(")
                                ? String.valueOf(random.below(5))
                                : expression(t, depth - 1));
                continue;
            }
            List<Var> sources =
                    scope.stream()
                            .filter(v -> v.type() == t && (v.writable() || !needsWrite))
                            .toList();
            args.add(sources.isEmpty() ? literal(t) : random.pick(sources).name());
        }
        cost += costFactor * callee.cost();
        return callee.fn().name() + "(" + String.join(", ", args) + ")";
    }

    private boolean allows(String calleePurity) {
        return calleePurity.isEmpty()
                || purity.equals("io ")
                || (purity.equals("volatile ") && calleePurity.equals("volatile "));
    }

    private String fieldRead(Ty type) {
        List<String> reads = new ArrayList<>();
        for (Var v : scope) {
            List<Field> fields =
                    v.type() == Ty.RECORD
                            ? recordFields
                            : v.type() == Ty.CLASS ? classFields : List.of();
            for (Field f : fields) {
                if (f.type() == type) {
                    reads.add(v.name() + "." + f.name());
                }
            }
            if (v.type() == Ty.TUPLE && (type == Ty.INT || type == Ty.STRING)) {
                reads.add(v.name() + ".get(" + (type == Ty.INT ? 0 : 1) + ")");
            }
            if (type == Ty.INT && (v.type() == Ty.LIST || v.type() == Ty.ARRAY)) {
                reads.add(v.name() + ".size()");
                reads.add(v.name() + ".at(" + index(v.name()) + ")");
            }
        }
        return reads.isEmpty() ? null : random.pick(reads);
    }

    private String binary(Ty operands, int depth, String... operators) {
        return "("
                + expression(operands, depth)
                + " "
                + random.pick(operators)
                + " "
                + expression(operands, depth)
                + ")";
    }

    private String operation(Ty type, int depth) {
        return switch (type) {
            case INT ->
                    switch (random.below(14)) {
                        case 0, 1, 2 -> binary(Ty.INT, depth, "+", "-", "*");
                        case 3 -> binary(Ty.INT, depth, "&", "|", "^");
                        case 4 ->
                                "("
                                        + expression(Ty.INT, depth)
                                        + random.pick(" // (", " % (")
                                        + expression(Ty.INT, depth)
                                        + " | 1))";
                        case 5 -> binary(Ty.INT, depth, "//", "%");
                        case 6 ->
                                "("
                                        + expression(Ty.INT, depth)
                                        + random.pick(" << (", " >> (", " >>> (")
                                        + expression(Ty.INT, depth)
                                        + " & 31))";
                        case 7 -> random.pick("(-", "(~") + expression(Ty.INT, depth) + ")";
                        case 8 -> "int.wrap(" + expression(Ty.LONG, depth) + ")";
                        case 9 -> parenthesized(Ty.STRING, depth) + ".length()";
                        case 10 ->
                                "("
                                        + expression(Ty.OPT_INT, depth)
                                        + " otherwise "
                                        + expression(Ty.INT, depth)
                                        + ")";
                        case 11 -> parenthesized(Ty.SEALED, depth) + ".area()";
                        case 12 -> parenthesized(Ty.ENUM, depth) + ".ordinal";
                        default -> {
                            List<Var> unions =
                                    scope.stream().filter(v -> v.type() == Ty.UNION).toList();
                            if (unions.isEmpty()) {
                                yield binary(Ty.INT, depth, "+", "-");
                            }
                            String u = random.pick(unions).name();
                            yield "(if "
                                    + u
                                    + " is int then ("
                                    + u
                                    + ") else ("
                                    + u
                                    + ".length()))";
                        }
                    };
            case LONG ->
                    switch (random.below(6)) {
                        case 0, 1 -> binary(Ty.LONG, depth, "+", "-", "*");
                        case 2 -> binary(Ty.LONG, depth, "&", "|", "^");
                        case 3 -> "long(" + expression(Ty.INT, depth) + ")";
                        case 4 ->
                                "("
                                        + expression(Ty.LONG, depth)
                                        + random.pick(" // ", " % ")
                                        + "("
                                        + expression(Ty.LONG, depth)
                                        + " | 1L))";
                        default ->
                                "("
                                        + expression(Ty.LONG, depth)
                                        + random.pick(" << (", " >> (", " >>> (")
                                        + expression(Ty.INT, depth)
                                        + " & 63))";
                    };
            case DOUBLE ->
                    switch (random.below(4)) {
                        case 0, 1 -> binary(Ty.DOUBLE, depth, "+", "-", "*", "/");
                        case 2 -> "double(" + expression(random.pick(Ty.INT, Ty.LONG), depth) + ")";
                        default -> "(-" + expression(Ty.DOUBLE, depth) + ")";
                    };
            case BOOL ->
                    switch (random.below(9)) {
                        case 0, 1 -> binary(Ty.INT, depth, "<", "<=", "==", "!=", ">", ">=");
                        case 2 ->
                                binary(
                                        random.pick(Ty.LONG, Ty.DOUBLE),
                                        depth,
                                        "<",
                                        "<=",
                                        "==",
                                        "!=",
                                        ">",
                                        ">=");
                        case 3, 4 -> binary(Ty.BOOL, depth, "and", "or");
                        case 5 -> "(not " + expression(Ty.BOOL, depth) + ")";
                        case 6 ->
                                binary(
                                        random.pick(
                                                Ty.STRING,
                                                Ty.RECORD,
                                                Ty.ENUM,
                                                Ty.TUPLE,
                                                Ty.SEALED,
                                                Ty.OPT_INT,
                                                Ty.OPT_STRING),
                                        depth,
                                        "==",
                                        "!=");
                        case 7 ->
                                "("
                                        + expression(Ty.SEALED, depth)
                                        + " is "
                                        + random.pick("S0", "S1")
                                        + ")";
                        default ->
                                "("
                                        + expression(Ty.INT, depth)
                                        + " in "
                                        + random.between(-3, 2)
                                        + "..<"
                                        + random.between(3, 99)
                                        + ")";
                    };
            case STRING ->
                    switch (random.below(4)) {
                        case 0 ->
                                "("
                                        + expression(Ty.OPT_STRING, depth)
                                        + " otherwise "
                                        + expression(Ty.STRING, depth)
                                        + ")";
                        // Repeated doubling would exhaust the memory.
                        case 1 -> "clip" + binary(Ty.STRING, depth, "+");
                        default ->
                                "("
                                        + literal(Ty.STRING)
                                        + " + "
                                        + expression(
                                                random.pick(
                                                        Ty.INT,
                                                        Ty.LONG,
                                                        Ty.DOUBLE,
                                                        Ty.BOOL,
                                                        Ty.RECORD,
                                                        Ty.ENUM,
                                                        Ty.OPT_INT),
                                                depth)
                                        + ")";
                    };
            case OPT_INT -> expression(random.chance(60) ? Ty.INT : Ty.OPT_INT, depth);
            case OPT_STRING -> expression(random.chance(60) ? Ty.STRING : Ty.OPT_STRING, depth);
            case UNION -> expression(random.pick(Ty.INT, Ty.STRING, Ty.UNION), depth);
            case ENUM -> atom(Ty.ENUM);
            case RECORD -> {
                StringBuilder sb = new StringBuilder("R(");
                for (int i = 0; i < recordFields.size(); i++) {
                    sb.append(i == 0 ? "" : ", ")
                            .append(expression(recordFields.get(i).type(), depth));
                }
                yield sb.append(")").toString();
            }
            case SEALED ->
                    random.chance(50)
                            ? "S0(" + expression(Ty.INT, depth) + ")"
                            : "S1("
                                    + expression(Ty.INT, depth)
                                    + ", "
                                    + expression(Ty.DOUBLE, depth)
                                    + ")";
            case TUPLE ->
                    "tuple("
                            + expression(Ty.INT, depth)
                            + ", "
                            + expression(Ty.STRING, depth)
                            + ")";
            case CLASS, LIST, ARRAY -> atom(type);
        };
    }

    private String parenthesized(Ty type, int depth) {
        String e = expression(type, depth);
        return e.startsWith("(") ? e : "(" + e + ")";
    }
}
