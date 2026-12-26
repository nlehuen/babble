package org.babblelang.tests;

import java.util.ArrayList;
import java.util.List;
import org.babblelang.analysis.BlockScopes;
import org.babblelang.analysis.Resolution;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstFile;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstWalk;
import org.babblelang.parser.AstParser;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/**
 * Golden tests for the resolver (compiler phase 2): for each use of a name, in the order of the
 * parse tree (an assignment {@code x=} before the uses in its value), how the compiled code reaches
 * it.
 *
 * <ul>
 *   <li>{@code LOCAL}: a JVM local of the method the use is compiled into;
 *   <li>{@code CELL}: the same, captured by a nested method, so it lives in a cell;
 *   <li>{@code CAPTURED}: a cell captured from an enclosing method;
 *   <li>{@code DYNAMIC}: looked up at runtime in a namespace (file, package, globals).
 * </ul>
 */
public class ResolverTestCase {
    private static List<String> bindings(String source) {
        AstFile file = AstParser.parse(source);
        ScopeAnalysis analysis = BlockScopes.analyze(file);
        Resolution resolution = analysis.resolution();
        List<String> result = new ArrayList<>();
        collect(file, analysis, resolution, result);
        return result;
    }

    private static void collect(
            AstNode tree, ScopeAnalysis analysis, Resolution resolution, List<String> result) {
        String name = null;
        if (tree instanceof AstExpr.Ident ident) {
            name = ident.name();
        } else if (tree instanceof AstExpr.Assign assign) {
            AstExpr recv = ScopeAnalysis.assignReceiver(assign);
            if (recv == null) {
                result.add(
                        ScopeAnalysis.assignName(assign)
                                + "= "
                                + kind(assign, analysis, resolution.variable(assign)));
            } else {
                collect(recv, analysis, resolution, result);
            }
            collect(assign.value(), analysis, resolution, result);
            return;
        } else if (tree instanceof AstExpr.This) {
            name = "this";
        } else if (tree instanceof AstExpr.Recurse) {
            name = "recurse";
        }
        if (name != null) {
            result.add(name + " " + kind(tree, analysis, resolution.variable(tree)));
        }
        AstWalk.forEachChild(tree, child -> collect(child, analysis, resolution, result));
    }

    private static String kind(AstNode use, ScopeAnalysis analysis, Resolution.Variable variable) {
        if (variable == null) {
            return "DYNAMIC";
        }
        if (variable.method() != method(use, analysis)) {
            return "CAPTURED";
        }
        return variable.isCell() ? "CELL" : "LOCAL";
    }

    /**
     * The method a use is compiled into: the innermost function literal, class or object body, or
     * the file.
     */
    private static AstNode method(AstNode ctx, ScopeAnalysis analysis) {
        for (AstNode p = analysis.parent(ctx); p != null; p = analysis.parent(p)) {
            if (p instanceof AstExpr.Fn
                    || (p instanceof AstExpr.ClassDef c && isInClassBody(ctx, c, analysis))
                    || p instanceof AstFile) {
                return p;
            }
        }
        throw new IllegalStateException();
    }

    /** A class's implements list and static block are evaluated where the class expression is. */
    private static boolean isInClassBody(AstNode ctx, AstExpr.ClassDef c, ScopeAnalysis analysis) {
        for (AstNode p = ctx; p != null; p = analysis.parent(p)) {
            if (p == c.body() || c.params().contains(p)) {
                return true;
            }
            if (p == c.staticBody()) {
                return false;
            }
        }
        return false;
    }

    @Test
    public void testFunctionLocalsAndGlobals() {
        Assertions.assertEquals(
                List.of(
                        "i LOCAL",
                        "n LOCAL",
                        "s= LOCAL",
                        "s LOCAL",
                        "i LOCAL",
                        "i= LOCAL",
                        "i LOCAL",
                        "s LOCAL",
                        "loop DYNAMIC",
                        "println DYNAMIC"),
                bindings(
                        "def loop = fn (n) -> ( var i = 0; var s = 0; while i < n do ( s = s + i; i = i + 1 ); s ); loop(3); println(1)"));
    }

    @Test
    public void testCapturedVariablesAreCells() {
        Assertions.assertEquals(
                List.of("c= CAPTURED", "c CAPTURED", "counter DYNAMIC"),
                bindings(
                        "def counter = fn () -> ( var c = 0; fn () -> ( c = c + 1 ) ); counter()"));
        // Through two levels: the middle function carries the cell.
        Assertions.assertEquals(
                List.of("a CAPTURED", "b LOCAL"),
                bindings("def f = fn (a) -> ( fn () -> ( fn (b) -> ( a + b ) ) )"));
    }

    @Test
    public void testThisAndRecurse() {
        // this in a method is its own; a nested function captures it.
        Assertions.assertEquals(
                List.of("this LOCAL", "this CAPTURED"),
                bindings(
                        "def C = class () ( def v = 1; def m = fn () -> ( this.v ); def n = fn () -> ( fn () -> ( this.v ) ) )"));
        Assertions.assertEquals(
                List.of("n LOCAL", "n LOCAL", "recurse LOCAL", "n LOCAL"),
                bindings("def f = fn (n) -> ( if n < 2 then ( n ) else ( recurse(n - 1) ) )"));
        ScopeAnalysis badRecurse = BlockScopes.analyze(AstParser.parse("recurse"));
        Assertions.assertFalse(badRecurse.typeDiagnostics().isEmpty());
        Assertions.assertEquals(
                "recurse outside of a function", badRecurse.typeDiagnostics().get(0).message());
    }

    @Test
    public void testConstructorParametersUsedByMethodsAreCells() {
        // BIP034-I5: immutable non-member class param `start` is value-captured (no Cell);
        // mutable `fn (var start)` parameter still lives in a Cell.
        Assertions.assertEquals(
                List.of("start CAPTURED", "start LOCAL"),
                bindings(
                        "def C = class (start) ( def next = fn () -> ( start + 1 ); def first = start )"));
        Assertions.assertEquals(
                List.of("start= CAPTURED", "start CAPTURED", "start CELL"),
                bindings(
                        "def f = fn (var start) -> ( def next = fn () -> ( start = start + 1 ); start )"));
    }

    @Test
    public void testBip034P5ValueCaptureVsCellCapture() {
        // Dominating immutable local def -> value-captured (LOCAL in owner, CAPTURED in lambda, no
        // Cell).
        Assertions.assertEquals(
                List.of("a CAPTURED", "a LOCAL"),
                bindings("def f = fn () -> ( def a = 1; def g = fn () -> ( a ); a )"));
        // Mutable local var -> cell-captured (CELL in owner, CAPTURED in lambda).
        Assertions.assertEquals(
                List.of("a= CAPTURED", "a CAPTURED", "a CELL"),
                bindings("def f = fn () -> ( var a = 1; def g = fn () -> ( a = a + 1 ); a )"));
        // Self-recursive local def -> capture site is inside def's own RHS -> must use Cell.
        Assertions.assertEquals(
                List.of("n LOCAL", "n LOCAL", "fact CAPTURED", "n LOCAL", "fact CELL"),
                bindings(
                        "def f = fn () -> ( def fact = fn (n: int): int -> ( if n <= 1 then ( 1 ) else ( n * fact(n - 1) ) ); fact(5) )"));
        // Forward mutual recursion: `b` captured by earlier `a` uses Cell; `a` captured by later
        // `b` is value-captured.
        Assertions.assertEquals(
                List.of("b CAPTURED", "a CAPTURED", "a LOCAL", "b CELL"),
                bindings(
                        "def f = fn () -> ( def a = fn () -> ( b() ); def b = fn () -> ( a() ); a; b )"));
        // Parameter captured in later default -> value-captured; parameter captured in earlier
        // default -> Cell.
        Assertions.assertEquals(
                List.of("x CAPTURED", "x LOCAL", "g LOCAL"),
                bindings("def f = fn (x = 1, g = fn () -> ( x )) -> ( x + g() )"));
        Assertions.assertEquals(
                List.of("y CAPTURED", "g LOCAL", "y CELL"),
                bindings("def f = fn (g = fn () -> ( y ), y = 1) -> ( g() + y )"));
    }

    @Test
    public void testFileNamesAreDynamic() {
        Assertions.assertEquals(
                List.of("x DYNAMIC", "x DYNAMIC", "y DYNAMIC"),
                bindings("def x = 1; def y = x; def f = fn () -> ( x + y )"));
    }

    @Test
    public void testParametersAreNotVisibleToEarlierDefaults() {
        Assertions.assertEquals(
                List.of("c DYNAMIC", "a LOCAL", "b LOCAL"),
                bindings("def f = fn (a, b = c, c = a) -> ( b )"));
    }
}
