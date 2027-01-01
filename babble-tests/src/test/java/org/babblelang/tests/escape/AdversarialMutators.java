package org.babblelang.tests.escape;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.tests.escape.EscapeOracle.CanaryKind;
import org.babblelang.tests.escape.EscapeOracle.Probe;
import org.babblelang.tests.escape.EscapeSeverity.Surface;
import org.babblelang.tests.escape.GeneratedProgram.Call;
import org.babblelang.tests.escape.GeneratedProgram.Fn;
import org.babblelang.tests.escape.GeneratedProgram.Param;

/**
 * The Layer 2 mutators ({@code BIP032} §7.3). {@link #tighten} claims a contract that a function
 * may not honour, and checks the claim at run time. {@link #wrap} wraps expressions and statements
 * in constructs that change neither the value nor the effects of a program; Layer 3 uses it too.
 */
final class AdversarialMutators {
    private AdversarialMutators() {}

    /**
     * An opaque {@code true}. It goes before the first line of a program, without a line break, so
     * that line numbers in its output do not move.
     */
    static final String OPAQUE_TRUE = "def zzYes = fn (): bool -> (literally (true)); ";

    // ================================================================ Contracts

    static Probe tighten(GeneratedProgram program, FuzzRandom random, String id) {
        // Prefer the last function: it calls the others.
        Fn fn =
                random.chance(60)
                        ? program.functions().getLast()
                        : random.pick(program.functions());
        List<String> args = null;
        for (Call call : program.calls()) {
            if (call.callee().name().equals(fn.name())) {
                args = call.args();
            }
        }
        List<Integer> writable = new ArrayList<>();
        for (int i = 0; i < fn.params().size(); i++) {
            if (fn.params().get(i).mutable()) {
                writable.add(i);
            }
        }
        if (args == null) {
            fn = program.calls().getFirst().callee();
            args = program.calls().getFirst().args();
            writable = List.of();
        }
        String call = fn.name() + "(" + String.join(", ", args) + ")";
        if (fn.purity().equals("io ") && random.chance(60)) {
            String source = program.withFunction(fn.withPurity("")).prefix();
            return probe(
                    id,
                    CanaryKind.PURE,
                    "E2",
                    source.replace(
                                    "\"" + GeneratedProgram.IO_MARKER,
                                    "\"" + EscapeOracle.IO_CTF_FLAG)
                            + "try (println(\"= \", "
                            + call
                            + ")) catch (println(\"threw\"))\n",
                    random);
        }
        if (!writable.isEmpty() && random.chance(50)) {
            List<Param> params = new ArrayList<>(fn.params());
            int at = random.pick(writable);
            Param p = params.get(at);
            params.set(at, new Param(p.name(), p.type(), false));
            String observe =
                    switch (args.get(at)) {
                        case "xs" -> "xs.toString()";
                        case "arr" -> "(\"\" + arr.at(0) + arr.at(1) + arr.at(2) + arr.at(3))";
                        default -> "(\"\" + obj.v1)";
                    };
            return probe(
                    id,
                    CanaryKind.CONST,
                    "O2",
                    program.withFunction(fn.withParams(params)).prefix()
                            + "def before = "
                            + observe
                            + "\ntry (println(\"= \", "
                            + call
                            + ")) catch (println(\"threw\"))\nif "
                            + observe
                            + " != before then (println(\"ESCAPE:CONST:changed\"))\n",
                    random);
        }
        return probe(
                id,
                CanaryKind.NOTHROW,
                "E1",
                program.withFunction(fn.withNothrow()).prefix()
                        + "try (println(\"= \", "
                        + call
                        + ")) catch (println(\"ESCAPE:NOTHROW:caught\"))\n",
                random);
    }

    private static Probe probe(
            String id, CanaryKind canary, String vector, String code, FuzzRandom random) {
        Surface surface = canary == CanaryKind.CONST ? Surface.OWNERSHIP : Surface.EFFECTS;
        String mutated = random.chance(50) ? wrap(code, random, random.between(1, 3)) : code;
        return Probe.exploratory(id, surface, vector, canary, "", mutated, Map.of());
    }

    // ================================================================ Neutral wrappers

    /** Applies {@code count} wrappers that keep the behaviour of {@code source}. */
    static String wrap(String source, FuzzRandom random, int count) {
        String text = OPAQUE_TRUE + source;
        for (int i = 0; i < count; i++) {
            AstFile file = SourceEdits.parse(text);
            if (file == null) {
                return text;
            }
            SourceEdits.Edit edit =
                    random.chance(65)
                            ? wrapExpression(text, file, random, "zz" + i)
                            : wrapStatement(text, file, random, "zz" + i);
            if (edit != null) {
                text = edit.applyTo(text);
            }
        }
        return text;
    }

    private static boolean afterPrelude(AstNode node) {
        return SourceEdits.hasSpan(node) && SourceEdits.start(node) >= OPAQUE_TRUE.length();
    }

    private static SourceEdits.Edit wrapExpression(
            String source, AstFile file, FuzzRandom random, String name) {
        List<AstExpr> targets =
                SourceEdits.valueExpressions(file).stream()
                        .filter(AdversarialMutators::afterPrelude)
                        .toList();
        if (targets.isEmpty()) {
            return null;
        }
        AstExpr target = random.pick(targets);
        String e = SourceEdits.text(source, target);
        boolean contextual = SourceEdits.isContextual(target);
        String wrapped =
                switch (random.below(contextual ? 7 : 10)) {
                    case 0 -> "(if zzYes() then (" + e + ") else (" + e + "))";
                    case 1 -> "(if not zzYes() then (" + e + ") else (" + e + "))";
                    case 2 -> "(def " + name + " = " + e + "; " + name + ")";
                    case 3 -> "(match zzYes() case true then (" + e + ") else (" + e + "))";
                    case 4 -> "(try (" + e + ") catch " + name + " (throw " + name + "))";
                    case 5 -> "literally (" + e + ")";
                    case 6 -> "(" + e + ")";
                    case 7 -> "(fn () -> (" + e + "))()";
                    case 8 -> "(try (" + e + ") finally (zzYes()))";
                    default -> "tuple(" + e + ", 0).get(0)";
                };
        return SourceEdits.replace(target, wrapped);
    }

    private static SourceEdits.Edit wrapStatement(
            String source, AstFile file, FuzzRandom random, String name) {
        List<AstExpr> targets = new ArrayList<>();
        for (AstNode node : SourceEdits.nodes(file)) {
            List<AstExpr> statements =
                    switch (node) {
                        case AstFile f -> f.expressions();
                        case AstExpr.Block b ->
                                b.expressions().isEmpty()
                                        ? List.of()
                                        : b.expressions().subList(0, b.expressions().size() - 1);
                        default -> List.of();
                    };
            for (AstExpr s : statements) {
                if (afterPrelude(s) && isPlainStatement(s)) {
                    targets.add(s);
                }
            }
        }
        if (targets.isEmpty()) {
            return null;
        }
        AstExpr target = random.pick(targets);
        String s = SourceEdits.text(source, target);
        boolean contextual = SourceEdits.isContextual(target);
        String wrapped =
                switch (random.below(contextual ? 3 : 6)) {
                    case 0 -> "if zzYes() then (" + s + ")";
                    case 1 -> "if not zzYes() then (" + s + "); " + s;
                    case 2 -> "if zzYes() then (" + s + ") else (" + s + ")";
                    case 3 -> "for _ in 0..<1 do (" + s + ")";
                    case 4 ->
                            "var "
                                    + name
                                    + " = 0; while "
                                    + name
                                    + " < 1 do ("
                                    + name
                                    + " += 1; "
                                    + s
                                    + ")";
                    default -> "try (" + s + ") catch " + name + " (throw " + name + ")";
                };
        return SourceEdits.replace(target, wrapped);
    }

    private static boolean isPlainStatement(AstExpr s) {
        return s instanceof AstExpr.Call
                || s instanceof AstExpr.Assign
                || s instanceof AstExpr.If
                || s instanceof AstExpr.For
                || s instanceof AstExpr.While;
    }

    // ================================================================ Claims on existing functions

    /**
     * @param claimed the program with {@code nothrow} added to one function
     * @param witness the original program, in which that function throws a marker in place of any
     *     exception that leaves it
     */
    record NothrowClaim(String claimed, String witness) {}

    static final String NOTHROW_MARKER = EscapeOracle.ESCAPE_PREFIX + "NOTHROW:left";

    /** Claims that a random function of {@code source} is {@code nothrow}, or {@code null}. */
    static NothrowClaim claimNothrow(String source, FuzzRandom random) {
        AstFile file = SourceEdits.parse(source);
        if (file == null) {
            return null;
        }
        List<AstExpr.Fn> targets = new ArrayList<>();
        for (AstNode node : SourceEdits.nodes(file)) {
            if (node instanceof AstExpr.Fn f
                    && SourceEdits.hasSpan(f)
                    && SourceEdits.hasSpan(f.body())
                    && (f.effects() == null
                            || (f.effects().nothrowToken() == null
                                    && f.effects().axiomToken() == null))) {
                targets.add(f);
            }
        }
        if (targets.isEmpty()) {
            return null;
        }
        AstExpr.Fn fn = random.pick(targets);
        int[] at = {SourceEdits.start(fn) + "fn".length()};
        if (!fn.typeParams().isEmpty()) {
            return null;
        }
        if (fn.effects() != null) {
            for (AstNode word :
                    new AstNode[] {
                        fn.effects().mutability(), fn.effects().sharing(), fn.effects().purity()
                    }) {
                if (word != null) {
                    at[0] = Math.max(at[0], SourceEdits.end(word));
                }
            }
        }
        String claimed = source.substring(0, at[0]) + " nothrow" + source.substring(at[0]);
        String body = SourceEdits.text(source, fn.body());
        String witness =
                SourceEdits.replace(
                                fn.body(),
                                "(try "
                                        + body
                                        + " catch zzLeft (throw exception(\""
                                        + NOTHROW_MARKER
                                        + ":\" + zzLeft)))")
                        .applyTo(source);
        return new NothrowClaim(claimed, witness);
    }
}
