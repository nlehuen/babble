package org.babblelang.tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.antlr.v4.runtime.BailErrorStrategy;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.antlr.v4.runtime.atn.PredictionMode;
import org.antlr.v4.runtime.misc.ParseCancellationException;
import org.babblelang.batest.BatestFile;
import org.babblelang.parser.BabbleLexer;
import org.babblelang.parser.BabbleParser;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Verifies RM006 / BIP012 parser invariants:
 *
 * <ul>
 *   <li>Zero {@code @parser::members}, zero {@code @lexer::members}, and zero semantic predicates
 *       in {@code Babble.g4}.
 *   <li>Pure {@link PredictionMode#SLL} parsing (zero LL fallback) across all {@code .ba} and valid
 *       {@code .batest} sources.
 *   <li>{@code BIP012-D8} operator precedence for {@code as}, {@code is}, and {@code not}.
 * </ul>
 */
public class ParserGrammarTestCase extends BabbleTestBase {

    @Test
    public void testGrammarHasZeroParserMembersAndZeroPredicates() throws IOException {
        Path grammarPath =
                RepoPaths.resolve("babble-core/src/main/antlr4/org/babblelang/parser/Babble.g4");
        String content =
                Files.readString(grammarPath, StandardCharsets.UTF_8).replaceAll("//.*", "");
        Assertions.assertFalse(
                content.contains("@parser::members"),
                "Babble.g4 must have zero @parser::members blocks");
        Assertions.assertFalse(
                content.contains("@lexer::members"),
                "Babble.g4 must have zero @lexer::members blocks");
        Assertions.assertFalse(
                content.contains("}?"), "Babble.g4 must have zero semantic predicates");
    }

    @Test
    public void testAllBabbleFilesAndBatestSnippetsParseInPureSll() throws IOException {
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
                    } catch (ParseCancellationException e) {
                        failures.add(file + " failed pure SLL parse: " + e.getMessage());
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
                    } catch (ParseCancellationException e) {
                        failures.add(
                                file
                                        + " module "
                                        + mod.getKey()
                                        + " failed pure SLL parse: "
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
                                    && (testCase.expectedDiagnostic()
                                                    .expected()
                                                    .startsWith("error[E00")
                                            || testCase.expectedDiagnostic()
                                                    .expected()
                                                    .startsWith("error\\[E00")))) {
                        continue;
                    }
                    for (var mod : testCase.caseModules().entrySet()) {
                        checked++;
                        try {
                            parsePureSll(mod.getValue());
                        } catch (ParseCancellationException e) {
                            failures.add(
                                    file
                                            + ":"
                                            + testCase.line()
                                            + " module "
                                            + mod.getKey()
                                            + " failed pure SLL parse: "
                                            + e.getMessage());
                        }
                    }
                    for (BatestFile.Equivalence eq : testCase.equivalences()) {
                        checked++;
                        try {
                            parsePureSll(preamble + eq.code());
                        } catch (ParseCancellationException e) {
                            failures.add(
                                    file
                                            + ":"
                                            + eq.headerLine()
                                            + " babble equivalent failed pure SLL parse: "
                                            + e.getMessage());
                        }
                    }
                    for (int i = 0; i < testCase.inputs().size(); i++) {
                        String input = (i == 0 ? preamble : "") + testCase.inputs().get(i);
                        checked++;
                        try {
                            parsePureSll(input);
                        } catch (ParseCancellationException e) {
                            failures.add(
                                    file
                                            + ":"
                                            + testCase.line()
                                            + " failed pure SLL parse: "
                                            + e.getMessage());
                        }
                    }
                }
            }
        }

        Assertions.assertTrue(
                checked > 400, "Expected to check >400 sources in SLL mode, checked " + checked);
        Assertions.assertEquals(
                List.of(), failures, "Pure SLL failures:\n" + String.join("\n", failures));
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
            Assertions.assertThrows(
                    ParseCancellationException.class, () -> parsePureSll(retired), retired);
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

        // AST shape: `x as string!` binds `!` to `SimpleType`, not outer `NonNullAssertion`.
        BabbleParser.FileContext asBang = parsePureSll("x as string!");
        BabbleParser.AsExpressionContext asBangExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.AsExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(asBang.expression(0)));
        BabbleParser.NonParenTypeContext asBangRight =
                Assertions.assertInstanceOf(
                        BabbleParser.NonParenTypeContext.class,
                        asBangExpr.right.unionType().intersectionType(0).nullableType(0));
        BabbleParser.NonParenSimpleContext asBangNonParen =
                Assertions.assertInstanceOf(
                        BabbleParser.NonParenSimpleContext.class,
                        asBangRight.nonParenNullableType());
        BabbleParser.SimpleTypeContext asBangSimple = asBangNonParen.simpleType();
        Assertions.assertNotNull(asBangSimple.nullMod);
        Assertions.assertEquals(BabbleLexer.BANG, asBangSimple.nullMod.getType());

        // AST shape: `(x as string?)!` wraps `BlockExpression(AsExpression(..., ?))` in
        // `NonNullAssertion`.
        BabbleParser.FileContext parenAsBang = parsePureSll("(x as string?)!");
        BabbleParser.NonNullAssertionContext parenAssert =
                Assertions.assertInstanceOf(
                        BabbleParser.NonNullAssertionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(parenAsBang.expression(0)));
        BabbleParser.BlockExpressionContext innerBlock =
                Assertions.assertInstanceOf(
                        BabbleParser.BlockExpressionContext.class, parenAssert.nonOrExpr());
        BabbleParser.AsExpressionContext innerAs =
                Assertions.assertInstanceOf(
                        BabbleParser.AsExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(
                                innerBlock.block().expression(0)));
        BabbleParser.SimpleTypeContext innerSimple =
                Assertions.assertInstanceOf(
                                BabbleParser.NonParenSimpleContext.class,
                                ((BabbleParser.NonParenTypeContext)
                                                innerAs.right
                                                        .unionType()
                                                        .intersectionType(0)
                                                        .nullableType(0))
                                        .nonParenNullableType())
                        .simpleType();
        Assertions.assertEquals(BabbleLexer.QUESTION, innerSimple.nullMod.getType());

        // AST shape: `x as string?!` lexes `?` + `!`; `?` attaches to type, `!` is outer
        // `NonNullAssertion`.
        BabbleParser.FileContext asQBang = parsePureSll("x as string?!");
        BabbleParser.NonNullAssertionContext qBangAssert =
                Assertions.assertInstanceOf(
                        BabbleParser.NonNullAssertionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(asQBang.expression(0)));
        BabbleParser.AsExpressionContext qBangAs =
                Assertions.assertInstanceOf(
                        BabbleParser.AsExpressionContext.class, qBangAssert.nonOrExpr());
        BabbleParser.SimpleTypeContext qBangSimple =
                Assertions.assertInstanceOf(
                                BabbleParser.NonParenSimpleContext.class,
                                ((BabbleParser.NonParenTypeContext)
                                                qBangAs.right
                                                        .unionType()
                                                        .intersectionType(0)
                                                        .nullableType(0))
                                        .nonParenNullableType())
                        .simpleType();
        Assertions.assertEquals(BabbleLexer.QUESTION, qBangSimple.nullMod.getType());

        // AST shape: `x is string!` binds `!` to `SimpleType`.
        BabbleParser.FileContext isBang = parsePureSll("x is string!");
        BabbleParser.IsExpressionContext isBangExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.IsExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(isBang.expression(0)));
        BabbleParser.SimpleTypeContext isBangSimple =
                Assertions.assertInstanceOf(
                                BabbleParser.NonParenSimpleContext.class,
                                ((BabbleParser.NonParenTypeContext)
                                                isBangExpr
                                                        .right
                                                        .unionType()
                                                        .intersectionType(0)
                                                        .nullableType(0))
                                        .nonParenNullableType())
                        .simpleType();
        Assertions.assertEquals(BabbleLexer.BANG, isBangSimple.nullMod.getType());

        // AST shape: `fn ...: T!` has `ELLIPSIS` effect word, null `fnTypeParameters`, non-null
        // return `type`.
        BabbleParser.FileContext inferredAxiom =
                parsePureSll(
                        "axiom java.io.StringWriter.getBuffer: fn ...: java.lang.StringBuffer!");
        BabbleParser.AxiomExpressionContext axiomExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.AxiomExpressionContext.class, inferredAxiom.expression(0));
        BabbleParser.AxiomTypeContext axiomType = axiomExpr.axiomType();
        Assertions.assertNull(axiomType.fnTypeParameters());
        Assertions.assertNotNull(axiomType.type());
        Assertions.assertNotNull(axiomType.axiomEffectPrefix().axiomEffectWord(0).ELLIPSIS());

        // AST shape: bare return-only `fn: string!` has null prefix, null params, non-null return
        // type.
        BabbleParser.FileContext retOnlyAxiom =
                parsePureSll("axiom java.lang.Foo.bar: fn: string!");
        BabbleParser.AxiomExpressionContext retOnlyExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.AxiomExpressionContext.class, retOnlyAxiom.expression(0));
        Assertions.assertNull(retOnlyExpr.axiomType().axiomEffectPrefix());
        Assertions.assertNull(retOnlyExpr.axiomType().fnTypeParameters());
        Assertions.assertNotNull(retOnlyExpr.axiomType().type());

        // Bare `null!` and stacked nullability modifiers in type position are syntax errors.
        Assertions.assertThrows(
                ParseCancellationException.class,
                () -> parsePureSll("def f = fn (x: null!): int -> (1)"));
        Assertions.assertThrows(
                ParseCancellationException.class,
                () -> parsePureSll("def f = fn (x: string?!): int -> (1)"));
        Assertions.assertThrows(
                ParseCancellationException.class,
                () -> parsePureSll("def f = fn (x: string!!): int -> (1)"));
        Assertions.assertThrows(
                ParseCancellationException.class,
                () -> parsePureSll("def f = fn (): null! -> (null)"));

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
        BabbleParser.FileContext negRange = parsePureSll("-5..5");
        BabbleParser.RangeExpressionContext negRangeExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.RangeExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(negRange.expression(0)));
        Assertions.assertInstanceOf(BabbleParser.NegateContext.class, negRangeExpr.left);
        Assertions.assertInstanceOf(BabbleParser.IntegerContext.class, negRangeExpr.right);

        // Precedence: `+`/`-` bind tighter than `..` (`a + 1..b - 1` is `(a + 1)..(b - 1)`,
        // BIP069-D7).
        BabbleParser.FileContext arithRange = parsePureSll("a + 1..b - 1");
        BabbleParser.RangeExpressionContext outerRange =
                Assertions.assertInstanceOf(
                        BabbleParser.RangeExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(arithRange.expression(0)));
        BabbleParser.BinaryOpContext leftAdd =
                Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, outerRange.left);
        Assertions.assertEquals("+", leftAdd.op.getText());
        BabbleParser.BinaryOpContext rightSub =
                Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, outerRange.right);
        Assertions.assertEquals("-", rightSub.op.getText());

        // Precedence: `%` and `//` sit at multiplicative precedence (`1 + 5 % 3` is `1 + (5 % 3)`).
        BabbleParser.FileContext modPrec = parsePureSll("1 + 5 % 3");
        BabbleParser.BinaryOpContext modAdd =
                Assertions.assertInstanceOf(
                        BabbleParser.BinaryOpContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(modPrec.expression(0)));
        Assertions.assertEquals("+", modAdd.op.getText());
        BabbleParser.BinaryOpContext modRight =
                Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, modAdd.right);
        Assertions.assertEquals("%", modRight.op.getText());

        // Precedence: `//` and `*` are left-associative (`7 // 2 * 2` is `(7 // 2) * 2`).
        BabbleParser.FileContext divMul = parsePureSll("7 // 2 * 2");
        BabbleParser.BinaryOpContext mulTop =
                Assertions.assertInstanceOf(
                        BabbleParser.BinaryOpContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(divMul.expression(0)));
        Assertions.assertEquals("*", mulTop.op.getText());
        BabbleParser.BinaryOpContext divLeft =
                Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, mulTop.left);
        Assertions.assertEquals("//", divLeft.op.getText());

        // Precedence: member access binds tighter than `..<` (`3..<10.step(5)` is
        // `3..<(10.step(5))`).
        BabbleParser.FileContext unparen = parsePureSll("3..<10.step(5)");
        BabbleParser.RangeExpressionContext unparenRange =
                Assertions.assertInstanceOf(
                        BabbleParser.RangeExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(unparen.expression(0)));
        Assertions.assertInstanceOf(BabbleParser.IntegerContext.class, unparenRange.left);
        Assertions.assertInstanceOf(BabbleParser.CallContext.class, unparenRange.right);

        // Precedence: `1..10 is range of int` parses as `(1..10) is range of int`.
        BabbleParser.FileContext isRange = parsePureSll("1..10 is range of int");
        BabbleParser.IsExpressionContext isRangeExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.IsExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(isRange.expression(0)));
        Assertions.assertInstanceOf(BabbleParser.RangeExpressionContext.class, isRangeExpr.left);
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

        // Pin SLL alternative order: `case def x if x > 0` parses as `bindingPattern`, not
        // `valuePattern(defExpression)`.
        BabbleParser.FileContext bindGuard =
                parsePureSll("match n case def x if x > 0 then (x) else (0)");
        BabbleParser.MatchExpressionContext matchExpr =
                Assertions.assertInstanceOf(
                        BabbleParser.MatchExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(bindGuard.expression(0)));
        BabbleParser.CaseClauseContext firstCase = matchExpr.caseClause(0);
        BabbleParser.BindingPatternContext bindPat =
                Assertions.assertInstanceOf(
                        BabbleParser.BindingPatternContext.class,
                        firstCase.pattern().atomicPattern(0));
        Assertions.assertEquals("x", bindPat.name.getText());
        Assertions.assertNotNull(firstCase.guard);

        // `case is A | is B` parses as OR of two `typeOrDestructurePattern`s (not a union inside
        // `patternType`).
        BabbleParser.FileContext orTypes =
                parsePureSll("match x case is A or is B then (1) else (2)");
        BabbleParser.MatchExpressionContext orMatch =
                Assertions.assertInstanceOf(
                        BabbleParser.MatchExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(orTypes.expression(0)));
        Assertions.assertEquals(2, orMatch.caseClause(0).pattern().atomicPattern().size());
        Assertions.assertInstanceOf(
                BabbleParser.TypeOrDestructurePatternContext.class,
                orMatch.caseClause(0).pattern().atomicPattern(0));
        Assertions.assertInstanceOf(
                BabbleParser.TypeOrDestructurePatternContext.class,
                orMatch.caseClause(0).pattern().atomicPattern(1));

        // `case def x: A | B` parses as a single `bindingPattern` with a union
        // `patternBindingType`.
        BabbleParser.FileContext bindUnion =
                parsePureSll("match x case def v: A | B then (v) else (null)");
        BabbleParser.MatchExpressionContext bindUnionMatch =
                Assertions.assertInstanceOf(
                        BabbleParser.MatchExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(bindUnion.expression(0)));
        Assertions.assertEquals(1, bindUnionMatch.caseClause(0).pattern().atomicPattern().size());
        BabbleParser.BindingPatternContext unionBind =
                Assertions.assertInstanceOf(
                        BabbleParser.BindingPatternContext.class,
                        bindUnionMatch.caseClause(0).pattern().atomicPattern(0));
        Assertions.assertEquals(2, unionBind.type().unionType().intersectionType().size());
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
        BabbleParser.FileContext prec = parsePureSll("a | b ^ c & d");
        BabbleParser.BinaryOpContext topOr =
                Assertions.assertInstanceOf(
                        BabbleParser.BinaryOpContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(prec.expression(0)));
        Assertions.assertEquals("|", topOr.op.getText());
        BabbleParser.BinaryOpContext midXor =
                Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, topOr.right);
        Assertions.assertEquals("^", midXor.op.getText());
        BabbleParser.BinaryOpContext lowAnd =
                Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, midXor.right);
        Assertions.assertEquals("&", lowAnd.op.getText());

        // Precedence: `1 + 2 << 3` parses as `(1 + 2) << 3`, and `~x & 1` as `(~x) & 1`.
        BabbleParser.FileContext shiftAdd = parsePureSll("1 + 2 << 3");
        BabbleParser.BinaryOpContext shl =
                Assertions.assertInstanceOf(
                        BabbleParser.BinaryOpContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(shiftAdd.expression(0)));
        Assertions.assertEquals("<<", shl.op.getText());
        Assertions.assertInstanceOf(BabbleParser.BinaryOpContext.class, shl.left);

        BabbleParser.FileContext notAnd = parsePureSll("~x & 1");
        BabbleParser.BinaryOpContext andNode =
                Assertions.assertInstanceOf(
                        BabbleParser.BinaryOpContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(notAnd.expression(0)));
        Assertions.assertEquals("&", andNode.op.getText());
        Assertions.assertInstanceOf(BabbleParser.BitNotContext.class, andNode.left);

        // Coexistence: `case 1 | 2` is an OR-pattern with 2 arms; `case (1 | 2)` is 1 valuePattern.
        BabbleParser.FileContext orPat = parsePureSll("match x case 1 or 2 then (1) else (0)");
        BabbleParser.MatchExpressionContext orMatch =
                Assertions.assertInstanceOf(
                        BabbleParser.MatchExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(orPat.expression(0)));
        Assertions.assertEquals(2, orMatch.caseClause(0).pattern().atomicPattern().size());

        BabbleParser.FileContext bitOrPat = parsePureSll("match x case (1 | 2) then (1) else (0)");
        BabbleParser.MatchExpressionContext bitOrMatch =
                Assertions.assertInstanceOf(
                        BabbleParser.MatchExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(bitOrPat.expression(0)));
        Assertions.assertEquals(1, bitOrMatch.caseClause(0).pattern().atomicPattern().size());
    }

    @Test
    public void testBip040ConstructorsSllGrammar() {
        BabbleParser.FileContext file =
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
                        def O = object (
                            def k: int
                            init io (
                                this.k = 1
                            )
                        )
                        def mem = a.init + f(init: 1)
                        """);

        // Verify AST shape: parameterless `init (...)` has null `fnParameters()`,
        // parameterized `init (...) -> (...)` has non-null `fnParameters()`.
        BabbleParser.DefExpressionContext sphereDef =
                Assertions.assertInstanceOf(
                        BabbleParser.DefExpressionContext.class, file.expression(0));
        BabbleParser.ClassExpressionContext sphereCls =
                Assertions.assertInstanceOf(
                        BabbleParser.ClassExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(sphereDef.value));
        BabbleParser.InitExpressionContext paramlessInit =
                Assertions.assertInstanceOf(
                        BabbleParser.InitExpressionContext.class,
                        sphereCls.classBlock.expression(1));
        Assertions.assertNull(paramlessInit.fnParameters());
        Assertions.assertNull(paramlessInit.PRIVATE());
        Assertions.assertNotNull(paramlessInit.initBlock);

        BabbleParser.DefExpressionContext vecDef =
                Assertions.assertInstanceOf(
                        BabbleParser.DefExpressionContext.class, file.expression(1));
        BabbleParser.ClassExpressionContext vecCls =
                Assertions.assertInstanceOf(
                        BabbleParser.ClassExpressionContext.class,
                        org.babblelang.analysis.ScopeAnalysis.unwrap(vecDef.value));
        BabbleParser.InitExpressionContext paramInit =
                Assertions.assertInstanceOf(
                        BabbleParser.InitExpressionContext.class, vecCls.classBlock.expression(2));
        Assertions.assertNotNull(paramInit.fnParameters());
        Assertions.assertEquals(2, paramInit.fnParameters().fnParam().size());

        BabbleParser.InitExpressionContext privIoInit =
                Assertions.assertInstanceOf(
                        BabbleParser.InitExpressionContext.class, vecCls.classBlock.expression(3));
        Assertions.assertNotNull(privIoInit.PRIVATE());
        Assertions.assertNotNull(privIoInit.effectPrefix());
        Assertions.assertNotNull(privIoInit.fnParameters());

        // Bare `init` in expression position is rejected as a syntax error, while `def init = 1`
        // parses via `memberName` (`BIP069-D10`, rejected locally by `BlockScopes` with `E0126`).
        Assertions.assertThrows(ParseCancellationException.class, () -> parsePureSll("init + 1"));
        BabbleParser.FileContext defInitFile = parsePureSll("def init = 1");
        Assertions.assertInstanceOf(
                BabbleParser.DefExpressionContext.class, defInitFile.expression(0));
    }

    @Test
    public void testValueAxiomPureSllGrammar() {
        BabbleParser.FileContext file =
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
        Assertions.assertEquals(12, file.expression().size());
        for (int idx = 0; idx < 10; idx++) {
            BabbleParser.AxiomExpressionContext ax =
                    Assertions.assertInstanceOf(
                            BabbleParser.AxiomExpressionContext.class, file.expression(idx));
            Assertions.assertNotNull(ax.axiomType().axiomValueType(), "index " + idx);
        }
        BabbleParser.AxiomExpressionContext fnAx =
                Assertions.assertInstanceOf(
                        BabbleParser.AxiomExpressionContext.class, file.expression(10));
        Assertions.assertNotNull(fnAx.axiomType().FN());
        BabbleParser.AxiomExpressionContext clsAx =
                Assertions.assertInstanceOf(
                        BabbleParser.AxiomExpressionContext.class, file.expression(11));
        Assertions.assertNotNull(clsAx.axiomType().CLASS());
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
        BabbleParser.FileContext typePrec =
                parsePureSll(
                        """
                        def u: A & B | C = x
                        def xs: list? of int = null
                        def m: map? of (string, Box? of int) = null
                        def t: tuple? of (int, string,) = null
                        def b: int(0..<100,)? = null
                        """);
        BabbleParser.DefExpressionContext uDef =
                Assertions.assertInstanceOf(
                        BabbleParser.DefExpressionContext.class, typePrec.expression(0));
        Assertions.assertEquals(2, uDef.type().unionType().intersectionType().size());
        Assertions.assertEquals(
                2, uDef.type().unionType().intersectionType(0).nullableType().size());

        // 4. D10 memberName accepts every alphabetic keyword in BabbleLexer.VOCABULARY in pure SLL
        for (int tok = 1; tok <= BabbleLexer.VOCABULARY.getMaxTokenType(); tok++) {
            String lit = BabbleLexer.VOCABULARY.getLiteralName(tok);
            if (lit != null && lit.length() > 2) {
                String word = lit.substring(1, lit.length() - 1);
                if (word.chars().allMatch(Character::isLetter)) {
                    parsePureSll("def r = recv." + word + " + call(" + word + ": 1)");
                }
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
                java.util.regex.Pattern.compile("(?s)\\b([a-zA-Z_][a-zA-Z0-9_]*):\\s*`([^`]+)`")
                        .matcher(js);
        int count = 0;
        while (matcher.find()) {
            String presetName = matcher.group(1);
            String code = matcher.group(2);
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
                                    org.babblelang.analysis.CompilationTarget.WASM_JS);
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

    private static BabbleParser.FileContext parsePureSll(String source) {
        BabbleLexer lexer = new BabbleLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();
        CommonTokenStream tokens = new CommonTokenStream(lexer);
        BabbleParser parser = new BabbleParser(tokens);
        parser.removeErrorListeners();
        parser.setErrorHandler(new BailErrorStrategy());
        parser.getInterpreter().setPredictionMode(PredictionMode.SLL);
        return parser.file();
    }
}
