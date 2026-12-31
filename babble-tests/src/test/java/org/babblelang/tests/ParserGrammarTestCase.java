package org.babblelang.tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.babblelang.ast.AstAxiom;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstPattern;
import org.babblelang.ast.AstType;
import org.babblelang.batest.BatestFile;
import org.babblelang.parser.AstParser;
import org.babblelang.parser.ParseException;
import org.babblelang.parser.TokenKind;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies parser grammar invariants ({@code BIP012}, {@code BIP015}, {@code BIP069}):
 *
 * <ul>
 *   <li>Clean LL(1) / Pratt parsing across all {@code .ba} and valid {@code .batest.md} sources.
 *   <li>AST shape and operator precedence invariants across expressions, types, patterns, and
 *       axioms.
 * </ul>
 */
public class ParserGrammarTestCase extends BabbleTestBase {

    @Test
    public void testAllBabbleFilesAndBatestSnippetsParseCleanly() throws IOException {
        List<String> failures = new ArrayList<>();
        int checked = 0;

        for (Path root :
                List.of(
                        RepoPaths.resolve("examples"),
                        RepoPaths.resolve("babble-zstd/src/main/babble"),
                        RepoPaths.resolve("babble-core/src/main/java/org/babblelang/axioms"),
                        RepoPaths.resolve("babble-core/src/main/resources/org/babblelang/std"),
                        RepoPaths.resolve("babble-tests/src/main/babble"))) {
            if (!Files.exists(root)) {
                continue;
            }
            try (Stream<Path> stream = Files.walk(root)) {
                for (Path file :
                        stream.filter(p -> p.toString().endsWith(".ba"))
                                .filter(p -> !p.toString().replace('\\', '/').contains("/target/"))
                                .sorted()
                                .toList()) {
                    checked++;
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    try {
                        parsePureSll(source);
                    } catch (ParseException e) {
                        failures.add(file + " failed parse: " + e.getMessage());
                    }
                }
            }
        }

        Path batestRoot = RepoPaths.resolve("babble-tests/src/test/batest");
        try (Stream<Path> stream = Files.walk(batestRoot)) {
            for (Path file :
                    stream.filter(p -> p.toString().endsWith(".batest.md"))
                            .filter(p ->
                                    !org.babblelang.tests.batest.BatestTestCase
                                            .isQuarantinedJailbreak(p))
                            .sorted()
                            .toList()) {
                BatestFile parsed =
                        org.babblelang.batest.BatestParser.parse(
                                file, batestRoot.relativize(file).toString());
                String preamble =
                        parsed.preamble() != null && !parsed.preamble().isBlank()
                                ? parsed.preamble() + "\n"
                                : "";
                for (var mod : parsed.modules().entrySet()) {
                    checked++;
                    try {
                        parsePureSll(mod.getValue());
                    } catch (ParseException e) {
                        failures.add(
                                file
                                        + " module "
                                        + mod.getKey()
                                        + " failed parse: "
                                        + e.getMessage());
                    }
                }
                for (BatestFile.BatestCase testCase : parsed.cases()) {
                    if ((testCase.expectedError() != null
                                    && (testCase.expectedError().text().startsWith("Syntax error")
                                            || testCase.expectedError()
                                                    .text()
                                                    .startsWith("Lexical error")))
                            || (testCase.expectedDiagnostic() != null
                                    && testCase.expectedDiagnostic()
                                            .expected()
                                            .startsWith("error[E00"))) {
                        continue;
                    }
                    for (var mod : testCase.caseModules().entrySet()) {
                        checked++;
                        try {
                            parsePureSll(mod.getValue());
                        } catch (ParseException e) {
                            failures.add(
                                    file
                                            + ":"
                                            + testCase.line()
                                            + " module "
                                            + mod.getKey()
                                            + " failed parse: "
                                            + e.getMessage());
                        }
                    }
                    for (BatestFile.Equivalence eq : testCase.equivalences()) {
                        checked++;
                        try {
                            parsePureSll(preamble + eq.code());
                        } catch (ParseException e) {
                            failures.add(
                                    file
                                            + ":"
                                            + eq.headerLine()
                                            + " babble equivalent failed parse: "
                                            + e.getMessage());
                        }
                    }
                    for (int i = 0; i < testCase.inputs().size(); i++) {
                        String input = (i == 0 ? preamble : "") + testCase.inputs().get(i);
                        checked++;
                        try {
                            parsePureSll(input);
                        } catch (ParseException e) {
                            failures.add(
                                    file
                                            + ":"
                                            + testCase.line()
                                            + " failed parse: "
                                            + e.getMessage());
                        }
                    }
                }
            }
        }

        Assertions.assertTrue(checked > 400, "Expected to check >400 sources, checked " + checked);
        Assertions.assertEquals(
                List.of(), failures, "Parse failures:\n" + String.join("\n", failures));
    }

    @Test
    public void testPrecedenceAlignmentD8() throws Exception {
        // `as` binds tighter than `*`/`/` and `+`/`-`, looser than unary `-`.
        Assertions.assertEquals(6.0, interpret("1 + 2 as double + 3"));
        Assertions.assertEquals(7.0, interpret("1 + 2 as double * 3"));
        Assertions.assertEquals(-2.0, interpret("-2 as double"));

        // `is` and comparisons share the non-associative predicate level (BIP069-D7, E0006).
        Assertions.assertEquals(true, interpret("def x: any = 42; (x is int) == true"));
        Assertions.assertEquals(false, interpret("def x: any = 42; (x is string) == true"));
        Assertions.assertEquals(true, interpret("(1 + 2 is int) == true"));
        Assertions.assertThrows(
                javax.script.ScriptException.class,
                () -> interpret("def x: any = 42; x is int == true"));

        // `not` binds looser than comparisons and `is`, tighter than `and` / `or`.
        Assertions.assertEquals(true, interpret("not 1 == 2"));
        Assertions.assertEquals(false, interpret("not 1 == 1"));
        Assertions.assertEquals(true, interpret("def x: any = \"hi\"; not x is int"));
        Assertions.assertEquals(false, interpret("def x: any = 42; not x is int"));
        Assertions.assertEquals(false, interpret("not false and false"));
        Assertions.assertEquals(true, interpret("not true or true"));
    }

    @Test
    public void testUnifiedIsTypeSemantics() throws Exception {
        Assertions.assertEquals(true, interpret("def x: any = 1; x is int | string"));
        Assertions.assertEquals(true, interpret("def x: any = \"a\"; x is int | string"));
        Assertions.assertEquals(false, interpret("def x: any = 1.5; x is int | string"));
        Assertions.assertEquals(true, interpret("def x: any? = null; x is null"));
        Assertions.assertEquals(true, interpret("def x: any? = null; x is int?"));
        Assertions.assertEquals(false, interpret("def x: any = 1; x is double"));
        assertTypeCheckFails("def x: any = 1; x is void", "Type error: cannot test 'is void'");
        assertTypeCheckFails(
                "def x: any = list(1); x is list of int",
                "Cannot test erased type arguments with 'is': use 'is list'");
        assertTypeCheckFails(
                "def f of T = fn (x: any) -> ( x is T )",
                "Cannot test type parameter with 'is': T");
        assertTypeCheckFails(
                "def x: any = 1; x is fn (): int", "Cannot test a function type with 'is'");
        assertTypeCheckFails(
                "def Box = class (var x: int); def f = fn (x: any) -> ( x is shared Box )",
                "Cannot test capability with 'is'");
    }

    @Test
    public void testBip007OwnershipSllGrammar() {
        parsePureSll(
                """
                axiom java.util.ArrayList: class static (def new: fn pure unique)
                axiom java.nio.file.Files.readString: fn volatile
                axiom java.net.URL.equals: fn io
                def f = fn (a: unique Box, b: shared Box, c: mut Box): unique Box -> (
                    def x: shared list of int = freeze(list(1, 2))
                    def y: shared (Box | int)? = null
                    def z = a.unique + a.const + a.borrowed + a.io + a.volatile + a.shared + java.io.File
                    discard(x)
                    discard(y)
                    discard(z)
                    move(a)
                )
                def g = fn mut volatile (b: mut shared Box): Box -> ( b )
                def h = fn io (cb: fn io (x: int): int): int -> ( cb(1) )
                def ft: fn (unique Box): unique Box = f
                def ft2: fn (a: mut unique Box, b: const shared Box, c: borrowed Box): mut unique Box = f
                """);
    }

    @Test
    public void testDeprecatedAxiomOnSyntaxIsGone() {
        // BIP027-D6: `axiom ... on ...`, `io on ...` and `def x = axiom ... on ...` no longer
        // parse,
        // and `on` is an ordinary name.
        for (String retired :
                List.of(
                        "axiom pure on java.lang.Math.abs",
                        "io on java.lang.System.nanoTime",
                        "export axiom pure on java.lang.Math",
                        "axiom pure unique on java.util.ArrayList()",
                        "def m = axiom pure on java.lang.Math.abs")) {
            Assertions.assertThrows(ParseException.class, () -> parsePureSll(retired), retired);
        }
        parsePureSll("def on = 1\non + 1");
    }

    @Test
    public void testBip028ExceptionHandlingSllGrammar() {
        parsePureSll(
                """
                def r1 = try (1) catch e: exception (2) finally (3)
                def r2 = try (1) catch: java.io.IOException | exception (2)
                def r3 = try (1) catch e (throw e)
                def r4 = try (1) catch (0)
                def r5 = try (1) finally (2)
                def r6 = a.try + a.catch + a.finally + a.throw + a.exception
                def r7 = f(try: 1, catch: 2, finally: 3, throw: 4, exception: 5)
                def E: any = exception
                """);
    }

    @Test
    public void testBip030NullabilityAndInferredEffectsSllGrammar() throws Exception {
        parsePureSll(
                """
                def s: string! = "hi"
                def a: array! of int = (array of int)(2)
                def b: (string?)! = "ok"
                def u: string! | null = "ok"
                def v: string! | int! = 1
                def arr: array of string! = (array of string)(1)
                def m: java.util.Map! of (string!, int!) = java.util.HashMap()
                def f: fn (a: int!): string! = fn (a: int!): string! -> ("ok")
                def varargs: fn (xs: string!...): void = fn (xs: string!...): void -> (null)
                def fr: shared (Box?)! = box
                def J = interface extends I! ()
                def Impl = class () implements I! (
                    def m = fn (): int -> (super(I!).m())
                )
                def c1 = x as string!
                def c2 = (x as string?)!
                def c3 = x as (string?)!
                def c4 = x as string?!
                def c5 = x as string!!
                def c6 = x is string!
                def c7 = g of string!(1)
                def c8 = a != b
                axiom java.io.StringWriter: class notnull (
                    def getBuffer: fn ...: java.lang.StringBuffer!
                    def append: fn ... (a: string!): java.io.StringWriter!
                    def empty: fn ... (): string!
                    def sigOnly: fn (): string!
                    def retOnly: fn: string!
                    def nothrowRet: fn nothrow: string!
                    def genericRet: fn of T ...: T!
                    def uniqueRet: fn: unique string!
                ) static (
                    def new: fn pure unique (): java.io.StringWriter!
                )
                """);

        // AST shape: `x as string!` binds `!` to `AstType.Simple`, not outer `NonNull`.
        AstFile asBang = parsePureSll("x as string!");
        AstExpr.As asBangExpr =
                Assertions.assertInstanceOf(AstExpr.As.class, asBang.expressions().get(0));
        AstType.Simple asBangSimple =
                Assertions.assertInstanceOf(AstType.Simple.class, asBangExpr.targetType());
        Assertions.assertEquals(AstType.NullMod.NONNULL, asBangSimple.nullMod());

        // AST shape: `(x as string?)!` wraps `Block(As(..., ?))` in `NonNull`.
        AstFile parenAsBang = parsePureSll("(x as string?)!");
        AstExpr.NonNull parenAssert =
                Assertions.assertInstanceOf(
                        AstExpr.NonNull.class, parenAsBang.expressions().get(0));
        AstExpr.Block innerBlock =
                Assertions.assertInstanceOf(AstExpr.Block.class, parenAssert.target());
        AstExpr.As innerAs =
                Assertions.assertInstanceOf(AstExpr.As.class, innerBlock.expressions().get(0));
        AstType.Simple innerSimple =
                Assertions.assertInstanceOf(AstType.Simple.class, innerAs.targetType());
        Assertions.assertEquals(AstType.NullMod.NULLABLE, innerSimple.nullMod());

        // AST shape: `x as string?!` lexes `?` + `!`; `?` attaches to type, `!` is outer
        // `NonNull`.
        AstFile asQBang = parsePureSll("x as string?!");
        AstExpr.NonNull qBangAssert =
                Assertions.assertInstanceOf(AstExpr.NonNull.class, asQBang.expressions().get(0));
        AstExpr.As qBangAs = Assertions.assertInstanceOf(AstExpr.As.class, qBangAssert.target());
        AstType.Simple qBangSimple =
                Assertions.assertInstanceOf(AstType.Simple.class, qBangAs.targetType());
        Assertions.assertEquals(AstType.NullMod.NULLABLE, qBangSimple.nullMod());

        // AST shape: `x is string!` binds `!` to `AstType.Simple`.
        AstFile isBang = parsePureSll("x is string!");
        AstExpr.Is isBangExpr =
                Assertions.assertInstanceOf(AstExpr.Is.class, isBang.expressions().get(0));
        AstType.Simple isBangSimple =
                Assertions.assertInstanceOf(AstType.Simple.class, isBangExpr.targetType());
        Assertions.assertEquals(AstType.NullMod.NONNULL, isBangSimple.nullMod());

        // AST shape: `fn ...: T!` has `...` effect word, null params, non-null return type.
        AstFile inferredAxiom =
                parsePureSll(
                        "axiom java.io.StringWriter.getBuffer: fn ...: java.lang.StringBuffer!");
        AstExpr.Axiom axiomExpr =
                Assertions.assertInstanceOf(
                        AstExpr.Axiom.class, inferredAxiom.expressions().get(0));
        AstAxiom.AxiomType.Fn axiomType =
                Assertions.assertInstanceOf(AstAxiom.AxiomType.Fn.class, axiomExpr.axiomType());
        Assertions.assertNull(axiomType.params());
        Assertions.assertNotNull(axiomType.returnType());
        Assertions.assertEquals("...", axiomType.effectPrefix().words().get(0).text());

        // AST shape: bare return-only `fn: string!` has null prefix, null params, non-null return
        // type.
        AstFile retOnlyAxiom = parsePureSll("axiom java.lang.Foo.bar: fn: string!");
        AstExpr.Axiom retOnlyExpr =
                Assertions.assertInstanceOf(AstExpr.Axiom.class, retOnlyAxiom.expressions().get(0));
        AstAxiom.AxiomType.Fn retOnlyFn =
                Assertions.assertInstanceOf(AstAxiom.AxiomType.Fn.class, retOnlyExpr.axiomType());
        Assertions.assertNull(retOnlyFn.effectPrefix());
        Assertions.assertNull(retOnlyFn.params());
        Assertions.assertNotNull(retOnlyFn.returnType());

        // Bare `null!` and stacked nullability modifiers in type position are syntax errors.
        Assertions.assertThrows(
                ParseException.class, () -> parsePureSll("def f = fn (x: null!): int -> (1)"));
        Assertions.assertThrows(
                ParseException.class, () -> parsePureSll("def f = fn (x: string?!): int -> (1)"));
        Assertions.assertThrows(
                ParseException.class, () -> parsePureSll("def f = fn (x: string!!): int -> (1)"));
        Assertions.assertThrows(
                ParseException.class, () -> parsePureSll("def f = fn (): null! -> (null)"));

        // Runtime `is` and `as` with `T!`.
        Assertions.assertEquals(true, interpret("def x: any = \"hi\"; (x is string!) == true"));
        Assertions.assertEquals(false, interpret("def x: any? = null; (x is string!) == true"));
        Assertions.assertEquals("hi", interpret("def x: any = \"hi\"; x as string!"));
        Assertions.assertEquals("hi", interpret("def x: any? = \"hi\"; (x as string?)!"));
    }

    @Test
    public void testBip031RangesModAndFloorDivSllGrammar() {
        parsePureSll(
                """
                def r1: range of int = 0..<10
                def r2: range of char = 'a'..'z'
                def r3: range of double = 0.0..<1.0
                def r4: range? of int = null
                def s = (3..<10).step(5)
                def rev = (0..<5).reversed()
                def m1 = 10 % 3
                def d1 = 7 // 2
                var n = 17
                n //= 5
                def neg = -5..5
                def neg2 = 0..-1
                def mem = a.range + a.mod + f(range: 1, mod: 2)
                def check = 1..10 is range of int
                def chained = 7 // 2 * 2 + 1 + 5 % 3
                """);

        // Precedence: unary `-` binds tighter than `..` (`-5..5` is `(-5)..5`).
        AstFile negRange = parsePureSll("-5..5");
        AstExpr.Range negRangeExpr =
                Assertions.assertInstanceOf(AstExpr.Range.class, negRange.expressions().get(0));
        Assertions.assertInstanceOf(AstExpr.Negate.class, negRangeExpr.left());
        Assertions.assertInstanceOf(AstExpr.IntLit.class, negRangeExpr.right());

        // Precedence: `+`/`-` bind tighter than `..` (`a + 1..b - 1` is `(a + 1)..(b - 1)`,
        // BIP069-D7).
        AstFile arithRange = parsePureSll("a + 1..b - 1");
        AstExpr.Range outerRange =
                Assertions.assertInstanceOf(AstExpr.Range.class, arithRange.expressions().get(0));
        AstExpr.Binary leftAdd =
                Assertions.assertInstanceOf(AstExpr.Binary.class, outerRange.left());
        Assertions.assertEquals(AstExpr.BinaryOp.ADD, leftAdd.op());
        AstExpr.Binary rightSub =
                Assertions.assertInstanceOf(AstExpr.Binary.class, outerRange.right());
        Assertions.assertEquals(AstExpr.BinaryOp.SUB, rightSub.op());

        // Precedence: `%` and `//` sit at multiplicative precedence (`1 + 5 % 3` is `1 + (5 % 3)`).
        AstFile modPrec = parsePureSll("1 + 5 % 3");
        AstExpr.Binary modAdd =
                Assertions.assertInstanceOf(AstExpr.Binary.class, modPrec.expressions().get(0));
        Assertions.assertEquals(AstExpr.BinaryOp.ADD, modAdd.op());
        AstExpr.Binary modRight = Assertions.assertInstanceOf(AstExpr.Binary.class, modAdd.right());
        Assertions.assertEquals(AstExpr.BinaryOp.REM, modRight.op());

        // Precedence: `//` and `*` are left-associative (`7 // 2 * 2` is `(7 // 2) * 2`).
        AstFile divMul = parsePureSll("7 // 2 * 2");
        AstExpr.Binary mulTop =
                Assertions.assertInstanceOf(AstExpr.Binary.class, divMul.expressions().get(0));
        Assertions.assertEquals(AstExpr.BinaryOp.MUL, mulTop.op());
        AstExpr.Binary divLeft = Assertions.assertInstanceOf(AstExpr.Binary.class, mulTop.left());
        Assertions.assertEquals(AstExpr.BinaryOp.FLOOR_DIV, divLeft.op());

        // Precedence: member access binds tighter than `..<` (`3..<10.step(5)` is
        // `3..<(10.step(5))`).
        AstFile unparen = parsePureSll("3..<10.step(5)");
        AstExpr.Range unparenRange =
                Assertions.assertInstanceOf(AstExpr.Range.class, unparen.expressions().get(0));
        Assertions.assertInstanceOf(AstExpr.IntLit.class, unparenRange.left());
        Assertions.assertInstanceOf(AstExpr.Call.class, unparenRange.right());

        // Precedence: `1..10 is range of int` parses as `(1..10) is range of int`.
        AstFile isRange = parsePureSll("1..10 is range of int");
        AstExpr.Is isRangeExpr =
                Assertions.assertInstanceOf(AstExpr.Is.class, isRange.expressions().get(0));
        Assertions.assertInstanceOf(AstExpr.Range.class, isRangeExpr.expr());
    }

    @Test
    public void testBip038PatternMatchingSllGrammar() {
        parsePureSll(
                """
                def area = fn (s: Shape): double -> (
                    match s
                        case is Circle(def r) then (3.14 * r * r)
                        case is Rect(def w, def h) then (w * h)
                )
                def classify = fn (n: int, target: int, specials: set of int): string -> (
                    match n
                        case 0 then ("zero")
                        case 1 or 2 or 3 then ("tiny")
                        case target + 1 then ("above")
                        case < 0 then ("neg")
                        case <= -10 then ("very neg")
                        case > 100 then ("big")
                        case >= 50 then ("medium")
                        case == 42 then ("answer")
                        case != 99 then ("not99")
                        case != 88 then ("not88")
                        case 4..<10 then ("single")
                        case 10..99 if n % 10 == 0 then ("round")
                        case (3..<10).step(5) then ("stepped")
                        case in specials then ("special")
                        case is A & B then ("inter")
                        case is (A | B) then ("union")
                        case is A or null then ("or-null")
                        case def whole: Line(is Point(def x1, _), is Point(x: 0, y: def y2)) if x1 == y2 then ("vert")
                        case is Point(0, ...) then ("prefix")
                        case is list() then ("empty")
                        case is list(def h, ...def t) then ("cons")
                        case is list(...) then ("anylist")
                        case is (array of int)(1, 2, ...def rest) then ("arr")
                        case def u: int | string then ("u")
                        else def other ("other: " + other)
                )
                def mem = a.match + a.case + f(match: 1, case: 2)
                def nested = 1 + match x case 1 then (2) else (3)
                """);

        // Pin alternative order: `case def x if x > 0` parses as `Binding`, not `Value`.
        AstFile bindGuard = parsePureSll("match n case def x if x > 0 then (x) else (0)");
        AstExpr.Match matchExpr =
                Assertions.assertInstanceOf(AstExpr.Match.class, bindGuard.expressions().get(0));
        AstExpr.CaseClause firstCase = matchExpr.cases().get(0);
        AstPattern.Binding bindPat =
                Assertions.assertInstanceOf(AstPattern.Binding.class, firstCase.pattern());
        Assertions.assertEquals("x", bindPat.name());
        Assertions.assertNotNull(firstCase.guard());

        // `case is A or is B` parses as OR of two `TypeOrDestructure`s.
        AstFile orTypes = parsePureSll("match x case is A or is B then (1) else (2)");
        AstExpr.Match orMatch =
                Assertions.assertInstanceOf(AstExpr.Match.class, orTypes.expressions().get(0));
        AstPattern.Or orPat =
                Assertions.assertInstanceOf(AstPattern.Or.class, orMatch.cases().get(0).pattern());
        Assertions.assertEquals(2, orPat.alternatives().size());
        Assertions.assertInstanceOf(
                AstPattern.TypeOrDestructure.class, orPat.alternatives().get(0));
        Assertions.assertInstanceOf(
                AstPattern.TypeOrDestructure.class, orPat.alternatives().get(1));

        // `case def x: A | B` parses as a single `Binding` with a union type.
        AstFile bindUnion = parsePureSll("match x case def v: A | B then (v) else (null)");
        AstExpr.Match bindUnionMatch =
                Assertions.assertInstanceOf(AstExpr.Match.class, bindUnion.expressions().get(0));
        AstPattern.Binding unionBind =
                Assertions.assertInstanceOf(
                        AstPattern.Binding.class, bindUnionMatch.cases().get(0).pattern());
        AstType.Union unionType =
                Assertions.assertInstanceOf(AstType.Union.class, unionBind.type());
        Assertions.assertEquals(2, unionType.members().size());
    }

    @Test
    public void testBip051BitwiseOperatorsSllGrammar() {
        parsePureSll(
                """
                def a = ~0 & 255 ^ 15 | 1 << 4 >> 1 >>> 1
                var x = 1
                x &= 3
                x |= 4
                x ^= 1
                x <<= 2
                x >>= 1
                x >>>= 1
                def b = true & false | true ^ false
                def m = match x
                    case 1 or 2 then (10)
                    case (1 | 2) then (20)
                    case < 0 or > 10 then (30)
                    else (0)
                """);

        // Precedence: `a | b ^ c & d` parses as `a | (b ^ (c & d))`.
        AstFile prec = parsePureSll("a | b ^ c & d");
        AstExpr.Binary topOr =
                Assertions.assertInstanceOf(AstExpr.Binary.class, prec.expressions().get(0));
        Assertions.assertEquals(AstExpr.BinaryOp.BIT_OR, topOr.op());
        AstExpr.Binary midXor = Assertions.assertInstanceOf(AstExpr.Binary.class, topOr.right());
        Assertions.assertEquals(AstExpr.BinaryOp.BIT_XOR, midXor.op());
        AstExpr.Binary lowAnd = Assertions.assertInstanceOf(AstExpr.Binary.class, midXor.right());
        Assertions.assertEquals(AstExpr.BinaryOp.BIT_AND, lowAnd.op());

        // Precedence: `1 + 2 << 3` parses as `(1 + 2) << 3`, and `~x & 1` as `(~x) & 1`.
        AstFile shiftAdd = parsePureSll("1 + 2 << 3");
        AstExpr.Binary shl =
                Assertions.assertInstanceOf(AstExpr.Binary.class, shiftAdd.expressions().get(0));
        Assertions.assertEquals(AstExpr.BinaryOp.SHL, shl.op());
        Assertions.assertInstanceOf(AstExpr.Binary.class, shl.left());

        AstFile notAnd = parsePureSll("~x & 1");
        AstExpr.Binary andNode =
                Assertions.assertInstanceOf(AstExpr.Binary.class, notAnd.expressions().get(0));
        Assertions.assertEquals(AstExpr.BinaryOp.BIT_AND, andNode.op());
        Assertions.assertInstanceOf(AstExpr.BitNot.class, andNode.left());

        // Coexistence: `case 1 or 2` is an OR-pattern with 2 arms; `case (1 | 2)` is 1 value.
        AstFile orPat = parsePureSll("match x case 1 or 2 then (1) else (0)");
        AstExpr.Match orMatch =
                Assertions.assertInstanceOf(AstExpr.Match.class, orPat.expressions().get(0));
        AstPattern.Or orP =
                Assertions.assertInstanceOf(AstPattern.Or.class, orMatch.cases().get(0).pattern());
        Assertions.assertEquals(2, orP.alternatives().size());

        AstFile bitOrPat = parsePureSll("match x case (1 | 2) then (1) else (0)");
        AstExpr.Match bitOrMatch =
                Assertions.assertInstanceOf(AstExpr.Match.class, bitOrPat.expressions().get(0));
        Assertions.assertInstanceOf(AstPattern.Value.class, bitOrMatch.cases().get(0).pattern());
    }

    @Test
    public void testBip040ConstructorsSllGrammar() {
        AstFile file =
                parsePureSll(
                        """
                        def Sphere = class (def radius: double) (
                            private def area: double

                            init (
                                def r = this.radius
                                this.area = 3.14 * r * r
                            )
                        )
                        def Vec2 = class () (
                            def x: double
                            def y: double

                            init (x: double, y: double) -> (
                                this.x = x
                                this.y = y
                            )

                            private init io (v: double) -> (
                                this(v, v)
                            )

                            init nothrow () -> (
                                this(0.0, 0.0)
                            )

                            init calling f (f: fn (): double) -> (
                                def v = f()
                                this(v, v)
                            )
                        )
                        def R = record (x: int, y: int) (
                            init (
                                if this.x < 0 then (throw exception("neg"))
                            )
                            init (v: int) -> (
                                this(v, v)
                            )
                        )
                        def O = (class () (
                            def k: int
                            init io (
                                this.k = 1
                            )
                        ))()
                        def mem = a.init + f(init: 1)
                        """);

        // Verify AST shape: parameterless `init (...)` has `!hasParams()`,
        // parameterized `init (...) -> (...)` has `hasParams()`.
        AstExpr.Def sphereDef =
                Assertions.assertInstanceOf(AstExpr.Def.class, file.expressions().get(0));
        AstExpr.ClassDef sphereCls =
                Assertions.assertInstanceOf(AstExpr.ClassDef.class, sphereDef.value());
        AstExpr.Init paramlessInit =
                Assertions.assertInstanceOf(
                        AstExpr.Init.class, sphereCls.body().expressions().get(1));
        Assertions.assertFalse(paramlessInit.hasParams());
        Assertions.assertFalse(paramlessInit.isPrivate());
        Assertions.assertNotNull(paramlessInit.body());

        AstExpr.Def vecDef =
                Assertions.assertInstanceOf(AstExpr.Def.class, file.expressions().get(1));
        AstExpr.ClassDef vecCls =
                Assertions.assertInstanceOf(AstExpr.ClassDef.class, vecDef.value());
        AstExpr.Init paramInit =
                Assertions.assertInstanceOf(AstExpr.Init.class, vecCls.body().expressions().get(2));
        Assertions.assertTrue(paramInit.hasParams());
        Assertions.assertEquals(2, paramInit.params().size());

        AstExpr.Init privIoInit =
                Assertions.assertInstanceOf(AstExpr.Init.class, vecCls.body().expressions().get(3));
        Assertions.assertTrue(privIoInit.isPrivate());
        Assertions.assertNotNull(privIoInit.effects());
        Assertions.assertTrue(privIoInit.hasParams());

        // Bare `init` in expression position is rejected as a syntax error, while `def init = 1`
        // parses via `memberName` (`BIP069-D10`, rejected locally by `BlockScopes` with `E0126`).
        Assertions.assertThrows(ParseException.class, () -> parsePureSll("init + 1"));
        AstFile defInitFile = parsePureSll("def init = 1");
        Assertions.assertInstanceOf(AstExpr.Def.class, defInitFile.expressions().get(0));
    }

    @Test
    public void testValueAxiomPureSllGrammar() {
        AstFile file =
                parsePureSll(
                        """
                        axiom a: int
                        axiom b: string?
                        axiom c: list of int
                        axiom d: map of (string, any)
                        axiom e: shared list of int
                        axiom f: int | string
                        axiom g: A & B
                        axiom h: (fn (int): int)?
                        axiom i: overload (fn (int): int, fn (string): string)
                        axiom j: null
                        axiom k: fn nothrow (x: int): int
                        axiom java.lang.String: class notnull (
                            def length: fn nothrow (): int
                        )
                        """);
        Assertions.assertEquals(12, file.expressions().size());
        for (int idx = 0; idx < 10; idx++) {
            AstExpr.Axiom ax =
                    Assertions.assertInstanceOf(AstExpr.Axiom.class, file.expressions().get(idx));
            Assertions.assertInstanceOf(
                    AstAxiom.AxiomType.Value.class, ax.axiomType(), "index " + idx);
        }
        AstExpr.Axiom fnAx =
                Assertions.assertInstanceOf(AstExpr.Axiom.class, file.expressions().get(10));
        Assertions.assertInstanceOf(AstAxiom.AxiomType.Fn.class, fnAx.axiomType());
        AstExpr.Axiom clsAx =
                Assertions.assertInstanceOf(AstExpr.Axiom.class, file.expressions().get(11));
        Assertions.assertInstanceOf(AstAxiom.AxiomType.Class.class, clsAx.axiomType());
    }

    @Test
    public void testBip069PrecedenceNonAssociativityMemberKeywordsAndComments() throws Exception {
        // 1. D7 precedence: `&` > `^` > `|` > `..`/`..<` > predicates > `not` > `and` > `or`
        Assertions.assertEquals(true, interpret("def b0 = 0xC3; b0 & 0xE0 == 0xC0"));
        Assertions.assertEquals(false, interpret("not true | true"));
        Assertions.assertEquals(
                List.of(2, 3, 4),
                interpret("def off = 2; def len = 3; list(from: off..<off + len)"));

        // 2. D7 non-associative ranges and predicates fail with E0006
        for (String chained :
                List.of(
                        "1..2..3",
                        "1..<2..3",
                        "0 <= 1 < 2",
                        "1 == 1 == true",
                        "1 != 2 != true",
                        "def x: any = 1; x is int == true",
                        "def x: any = 1; true == x is int",
                        "1 in list(1, 2) == true",
                        "true == 1 in list(1, 2)",
                        "3 not in list(1, 2) != false")) {
            javax.script.ScriptException ex =
                    Assertions.assertThrows(
                            javax.script.ScriptException.class, () -> interpret(chained), chained);
            Assertions.assertTrue(
                    ex.getMessage().contains("cannot be chained without parentheses"),
                    chained + " -> " + ex.getMessage());
        }

        // 3. D5 nullable generic & type precedence (`A & B | C` == `(A & B) | C`)
        AstFile typePrec =
                parsePureSll(
                        """
                        def u: A & B | C = x
                        def xs: list? of int = null
                        def m: map? of (string, Box? of int) = null
                        def t: tuple? of (int, string,) = null
                        def b: int(0..<100,)? = null
                        """);
        AstExpr.Def uDef =
                Assertions.assertInstanceOf(AstExpr.Def.class, typePrec.expressions().get(0));
        AstType.Union uUnion =
                Assertions.assertInstanceOf(AstType.Union.class, uDef.typeAnnotation());
        Assertions.assertEquals(2, uUnion.members().size());
        AstType.Intersection uInter =
                Assertions.assertInstanceOf(AstType.Intersection.class, uUnion.members().get(0));
        Assertions.assertEquals(2, uInter.members().size());

        // 4. D10 memberName accepts every alphabetic keyword in TokenKind.allKeywords()
        for (String word : TokenKind.allKeywords()) {
            if (word.chars().allMatch(Character::isLetter)) {
                parsePureSll("def r = recv." + word + " + call(" + word + ": 1)");
            }
        }

        // 5. D9 `#` / `#( ... #)` maximal munch and E0002 unclosed `#(`
        Assertions.assertEquals(
                42,
                interpret(
                        """
                        ### banner line comment
                        # ( space before paren is a line comment, not a block comment!
                        def s = "# not a comment #( either"
                        def c = '#'
                        def x = 40 #( inline
                        multiline comment #) + 2
                        x
                        """));
        javax.script.ScriptException unclosed =
                Assertions.assertThrows(
                        javax.script.ScriptException.class,
                        () -> interpret("def x = 1\n#( unclosed comment\ndef y = 2"));
        Assertions.assertTrue(
                unclosed.getMessage().contains("unterminated multiline comment"),
                unclosed.getMessage());
    }

    @Test
    public void testPlaygroundPresetsParseFormatAndRunCleanly() throws Exception {
        Path playgroundJs = RepoPaths.resolve("examples/babblebabble/playground.js");
        String js = Files.readString(playgroundJs);
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile(
                                "(?s)\\b([a-zA-Z_][a-zA-Z0-9_]*):\\s*`((?:[^`\\\\]++|\\\\.)++)`")
                        .matcher(js);
        int count = 0;
        while (matcher.find()) {
            String presetName = matcher.group(1);
            // Undo the template literal's escaped backquotes and backslashes.
            String code = matcher.group(2).replaceAll("\\\\([`\\\\])", "$1");
            count++;
            Assertions.assertDoesNotThrow(
                    () -> parsePureSll(code), "Pure SLL failed on playground preset " + presetName);
            String formatted = org.babblelang.format.Formatter.format(code);
            Assertions.assertEquals(
                    code + "\n",
                    formatted,
                    "Playground preset '" + presetName + "' is not formatted cleanly");
            Assertions.assertDoesNotThrow(
                    () -> {
                        org.babblelang.engine.BabbleScriptEngine eng =
                                (org.babblelang.engine.BabbleScriptEngine)
                                        org.babblelang.engine.BabbleScriptEngineFactory.INSTANCE
                                                .getScriptEngine();
                        eng.getContext().setWriter(new java.io.StringWriter());
                        if (code.contains("import(\"doom.ba\")")) {
                            eng.put(
                                    org.babblelang.engine.BabbleScriptEngine.MODULE_SOURCE,
                                    org.babblelang.engine.FileModuleSource.rooted(
                                            RepoPaths.resolve("examples/babblebabble/guest")));
                            eng.compileSourceToHir(
                                    code,
                                    presetName + ".ba",
                                    org.babblelang.analysis.model.CompilationTarget.WASM_JS);
                        } else {
                            eng.eval(code);
                        }
                    },
                    "Execution failed on playground preset " + presetName);
        }
        Assertions.assertTrue(count >= 3, "Expected >= 3 presets in playground.js, found " + count);
    }

    private void assertTypeCheckFails(String source, String expectedMessage) {
        javax.script.ScriptException ex =
                Assertions.assertThrows(
                        javax.script.ScriptException.class, () -> interpret(source));
        Assertions.assertTrue(
                ex.getMessage().contains(expectedMessage),
                "Expected message containing <"
                        + expectedMessage
                        + "> but got <"
                        + ex.getMessage()
                        + ">");
    }

    private static AstFile parsePureSll(String source) {
        return AstParser.parse(source);
    }
}
