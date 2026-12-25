package org.babblelang.tests;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.script.ScriptException;
import org.babblelang.batest.BatestFile;
import org.babblelang.batest.BatestParser;
import org.babblelang.format.Formatter;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** The formatter: what it settles, what it keeps, and that it changes no program's meaning. */
public class FormatterTestCase {
    private static void assertFormats(String expected, String source) throws ScriptException {
        Assertions.assertEquals(expected, Formatter.format(source));
        // What is formatted stays as it is.
        Assertions.assertEquals(expected, Formatter.format(expected));
    }

    @Test
    public void testSpaces() throws Exception {
        assertFormats("def x = 1 + 2 * (3 - 4) / 5\n", "def  x=1+2*(3-4)/5");
        assertFormats(
                "f(a, b: 2)(c).d.e = not (g() == h)\n", "f ( a ,b:2 ) (c) . d . e=not(g()==h)");
        assertFormats(
                "def add: fn (a: int, b: int): int = fn (a: int, b: int = 1): int -> (a + b)\n",
                "def add:fn (a:int,b:int):int=fn (a:int,b:int=1):int->( a+b )");
        assertFormats("def f = fn () -> ()\n", "def f=fn ()->( )");
        assertFormats(
                "x += 1\no.n -= int(2.5)\ny *= 2; z /= 3\n", "x+=1\no . n-=int( 2.5 )\ny*=2;z/=3");
        assertFormats(
                "x is java.util.List and x != null or y != 1.5\n",
                "x  is java . util . List and x!=null or y!=1.5");
        assertFormats("def x = a + b as int == 1\n", "def x=a+b   as  int==1");
        assertFormats(
                "def f = x as fn (a: int, b: string): bool\n",
                "def f = x as fn (a:int,b:string):bool");
        assertFormats("x is int and y is string\n", "x  is  int  and  y  is  string");
        assertFormats(
                "def x: int | string?\ndef y: (int | string)? = null\ndef z: (fn (n: int): int)? = fn (n: int): int -> (n)\n",
                "def x:int|string ?\ndef y:(int|string)?=null\ndef z:(fn (n:int):int)?=fn (n:int):int->(n)");
        assertFormats("def n: null = null\n", "def  n : null = null");
        assertFormats(
                "def x: A & B | C\ndef y: (A & B)? = null\n", "def x:A&B|C\ndef y:(A  &  B)?=null");
        assertFormats(
                "def r = f as (java.lang.Runnable & java.io.Serializable)\n",
                "def r=f as ( java.lang.Runnable&java.io.Serializable )");
        assertFormats(
                "def T = type A & (B | C)\ndef P of (K, V) = type entry of (K, V)\n",
                "def T=type  A&(B|C)\ndef P  of (K,V)=type entry of(K,V)");
        assertFormats("return (a)\n", "return(a)");
        assertFormats("return\n", "return ");
    }

    @Test
    public void testGenerics() throws Exception {
        assertFormats(
                """
                def id of T: fn (x: T): T = fn (x: T): T -> (x)
                def Stack of T = class (def value: T, def next: Stack? of T)
                def l: java.util.List of string = java.util.ArrayList()
                def m: java.util.Map of (string, Stack? of int) = java.util.HashMap()
                def f: (fn (x: int): Box of (int | string))? = null
                def a: array of int = (array of int)(10)
                def g: array of (array of double) = (array of (array of double))(2)
                def b: array? of int = null
                def p = (array of int).of(1, 2, 3)
                """,
                """
                def id  of  T : fn ( x : T ) : T = fn ( x : T ) : T -> ( x )
                def Stack  of  T = class ( def value : T , def next : Stack ?  of  T ) ( )
                def l : java.util.List  of  string = java.util.ArrayList ( )
                def m : java.util.Map  of  ( string , Stack ?  of  int ) = java.util.HashMap ( )
                def f : ( fn ( x : int ) : Box  of  ( int | string ) ) ? = null
                def a : array  of  int = ( array  of  int ) ( 10 )
                def g : array  of  ( array  of  double ) = ( array  of  ( array  of  double ) ) ( 2 )
                def b : array ?  of  int = null
                def p = ( array  of  int ) . of ( 1 , 2 , 3 )
                """);
    }

    @Test
    public void testUnaryMinusElseIfAndLeadingDots() throws Exception {
        // A unary minus sticks to its operand; a binary one is spaced.
        assertFormats("def x = -3 - -y * f(-1, - -z)\n", "def x = - 3--y*f(- 1,- - z)");
        // An "else if" chain is brought back on the lines of its parentheses, as "else" is.
        assertFormats(
                """
                def sign = fn (n) -> (
                    if n < 0 then (
                        "negative"
                    ) else if n == 0 then ("zero") else if n < 10 then (
                        "small"
                    ) else ("large")
                )
                """,
                """
                def sign = fn (n) -> (
                if n < 0 then (
                "negative"
                ) else
                if n == 0 then ( "zero" )
                else if n < 10 then (
                "small"
                ) else ( "large" )
                )
                """);
        // A line starting with a dot continues the expression above it.
        assertFormats(
                """
                def s = java.lang.StringBuilder()
                    .append("a")
                    .append(-1)
                    .toString()
                """,
                """
                def s = java.lang.StringBuilder()
                .append("a")
                        .append(-1)
                  .toString()
                """);
    }

    @Test
    public void testClassesAndInterfaces() throws Exception {
        assertFormats(
                """
                def Point = record (def x: double, private def y = 0.0) implements Shape, java.lang.Runnable (
                    def norm = fn () -> (super(Shape).norm() + super.size())
                ) static (
                    def origin = this(0.0)
                )
                def Shape = interface extends A, B (
                    def area
                )
                def one = (class () implements Shape (
                    def area = 1
                ))()
                """,
                """
                def Point = record (def x:double,private def y=0.0)implements Shape,java.lang.Runnable(
                def norm = fn ()->(super (Shape).norm()+super.size())
                )
                static
                (
                def origin = this(0.0)
                )
                def Shape = interface extends A,B
                (
                def area
                )
                def one = (class () implements Shape(
                def area = 1
                ))()
                """);
    }

    @Test
    public void testDirectlyCalledBodylessClassPreservesEmptyBody() throws Exception {
        assertFormats(
                """
                def a = class (def foo: int) ()(42)
                def b = class (def foo: int = 1) ()()
                def c = (class (def foo: int))(42)
                """,
                """
                def a = class (def foo: int) () (42)
                def b = class (def foo: int = 1) () ()
                def c = (class (def foo: int) ())(42)
                """);
    }

    @Test
    public void testIndentationFollowsParentheses() throws Exception {
        assertFormats(
                """
                (class () (
                    def f = fn (n) -> (
                        if n < 2 then (
                            1
                        ) else (
                            while false do (
                                g(
                                    n,
                                    (
                                        n
                                    )
                                )
                            )
                        )
                    )
                ))()
                """,
                """
                (class () (
                def f = fn (n) -> (
                      if n < 2 then (
                  1
                         ) else (
                while false do (
                g(
                n,
                (
                n
                )
                )
                )
                )
                  )
                    ))()
                """);
    }

    @Test
    public void testBlockParenthesesJoinTheirLine() throws Exception {
        assertFormats(
                """
                def I = interface (
                    def f = fn () -> (
                        if a then (
                            1
                        ) else (
                            2
                        )
                        def g = fn () -> (
                            3
                        )
                    )
                )
                """,
                """
                def I = interface
                (
                    def f = fn () ->
                    (
                        if a then
                        (
                            1
                        )
                        else
                        (
                            2
                        )
                        def g = fn () ->

                        (
                            3
                        )
                    )
                )
                """);
        // Not through a comment, which would end up elsewhere, or swallow the rest of the line.
        assertFormats(
                """
                if a then  # why
                (
                    1
                )
                # otherwise
                else (
                    2
                )
                """,
                """
                if a then # why
                (
                1
                )
                # otherwise
                else (
                2
                )
                """);
    }

    @Test
    public void testContinuationLines() throws Exception {
        assertFormats(
                """
                def f = fn () -> (
                    def total = first +
                        second +
                        third(
                            1
                        )
                    def g =
                        fn (a) -> (
                            a
                        )
                    total =
                        g(total)
                    if total > 0 and
                        total < 10 then (
                        total
                    )
                )
                def C = class () implements A,
                    B
                """,
                """
                def f = fn () -> (
                def total = first +
                second +
                third(
                1
                )
                def g =
                fn (a) -> (
                a
                )
                total =
                g(total)
                if total > 0 and
                total < 10 then (
                total
                )
                )
                def C = class () implements A,
                B ()
                """);
    }

    @Test
    public void testParameterLists() throws Exception {
        assertFormats(
                """
                def f = fn (
                    a,
                    b = 1
                ) -> (
                    a
                )
                f(
                    1,
                    b: 2
                )
                f(1,
                    2)
                """,
                """
                def f = fn (
                a,
                b=1
                ) -> (
                a
                )
                f(
                1,
                b:2
                )
                f(1,
                2)
                """);
    }

    @Test
    public void testSemicolons() throws Exception {
        assertFormats("a; b; c\nd\n(e; f)\n(g)\n", ";a;b ; c;\n;d;\n(e ;f;)\n( ; g ; )\n");
    }

    @Test
    public void testBlankLines() throws Exception {
        assertFormats(
                """
                a

                def f = fn () -> (
                    b

                    c
                )

                d
                """,
                """


                a



                def f = fn () -> (

                    b
                \t
                    c

                )

                d


                """);
        assertFormats("a\n", "a");
        assertFormats("a\nb\n", "a   \r\nb\t\r\n");
    }

    @Test
    public void testComments() throws Exception {
        assertFormats(
                """
                # first

                #(
                    several
                      lines

                #)
                def f = fn () -> (  # a function
                    # alone
                    a      # aligned
                    b + c  # with the line above
                    d #( inside
                    #) + e

                    # last
                )
                def longer = 1  # not aligned with those above
                # end
                """,
                """
                # first  \s

                #(
                    several
                      lines
                  \s
                #)
                def f = fn () -> (# a function
                # alone
                a # aligned
                b+c # with the line above
                d   #( inside
                    #)   + e

                # last
                )
                def longer = 1 # not aligned with those above
                # end\
                """);
        // A comment of several lines moves as a whole: its lines stay where they are, relative to
        // its start.
        assertFormats(
                """
                (
                    #( one
                        two
                  three
                    #)
                    a
                )
                """,
                """
                (
                  #( one
                      two
                three
                  #)
                a
                )
                """);
    }

    @Test
    public void testOnlyComments() throws Exception {
        assertFormats("# nothing\n\n#( yet #)\n", "\n  # nothing\n\n\n#( yet #)\n;\n\n");
        assertFormats("", "");
        assertFormats("", " \n\n");
    }

    @Test
    public void testStringsAreKept() throws Exception {
        assertFormats(
                "def s = \"a  # b ( \\\" \" + \"\\n  c\"\n", "def s=\"a  # b ( \\\" \"+\"\\n  c\"");
        assertFormats("def p = r\"C:\\dir\\\"\n", "def p=r\"C:\\dir\\\"");
    }

    @Test
    public void testSafeNavigationFormatting() throws Exception {
        assertFormats(
                """
                def x = a?.f(1)?.g
                def y = a
                    ?.f(1)
                    ?.g
                """,
                """
                def x = a ?. f ( 1 ) ?. g
                def y = a
                ?. f(1)
                ?. g
                """);
    }

    @Test
    public void testSyntaxErrors() {
        ScriptException e =
                Assertions.assertThrows(
                        ScriptException.class,
                        () -> Formatter.format("def f = (\n  1 +\n)", "f.ba"));
        Assertions.assertTrue(
                e.getMessage().contains("Syntax error: unexpected ')'"), e.getMessage());
        Assertions.assertEquals(3, e.getLineNumber());
        Assertions.assertEquals("f.ba", e.getFileName());
        Assertions.assertThrows(
                ScriptException.class, () -> Formatter.format("# a comment\n\"open"));
    }

    /**
     * Every script of the repository formats, to a text formatting leaves alone. That it parses to
     * the same tree is the formatter's own check.
     */
    @Test
    public void testEveryScript() throws Exception {
        Path stdRoot = RepoPaths.resolve("babble-core/src/main/resources/org/babblelang/std");
        List<Path> scripts = new ArrayList<>();
        for (Path root :
                List.of(
                        RepoPaths.resolve("examples"),
                        RepoPaths.resolve("babble-core/src/main/java/org/babblelang/axioms"),
                        stdRoot,
                        RepoPaths.resolve("babble-syntax/src/main/babble"),
                        RepoPaths.resolve("babble-lsp/src/main/babble"))) {
            if (!Files.exists(root)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(root)) {
                walk.filter(path -> path.toString().endsWith(".ba"))
                        .filter(path -> !path.toString().replace('\\', '/').contains("/target/"))
                        .forEach(scripts::add);
            }
        }
        scripts.sort(java.util.Comparator.naturalOrder());
        Assertions.assertFalse(scripts.isEmpty());
        for (Path script : scripts) {
            String original = Files.readString(script);
            String formatted = Formatter.format(original, script.toString());
            Assertions.assertEquals(
                    formatted, Formatter.format(formatted, script.toString()), script.toString());
            Assertions.assertTrue(
                    formatted.lines().noneMatch(line -> line.endsWith(" ") || line.contains("\t")),
                    script.toString());
            if (script.startsWith(
                            RepoPaths.resolve("babble-core/src/main/java/org/babblelang/axioms"))
                    || script.startsWith(stdRoot)) {
                Assertions.assertEquals(
                        original,
                        formatted,
                        "Standard/axiom file is not formatter-clean: " + script);
            }
        }
    }

    @Test
    public void testAllBatestSnippetsFormatIdempotently() throws Exception {
        List<String> failures = new ArrayList<>();
        int checked = 0;

        Path batestRoot = RepoPaths.resolve("babble-tests/src/test/batest");
        try (Stream<Path> stream = Files.walk(batestRoot)) {
            for (Path file :
                    stream.filter(p -> p.toString().endsWith(".batest.md"))
                            .filter(p ->
                                    !org.babblelang.tests.batest.BatestTestCase
                                            .isQuarantinedJailbreak(p))
                            .sorted()
                            .toList()) {
                String relative = batestRoot.relativize(file).toString();
                BatestFile parsed = BatestParser.parse(file, relative);
                if (parsed.preamble() != null && !parsed.preamble().isBlank()) {
                    checked++;
                    checkFormatsIdempotently(parsed.preamble(), relative + " preamble", failures);
                }
                for (var mod : parsed.modules().entrySet()) {
                    checked++;
                    checkFormatsIdempotently(
                            mod.getValue(), relative + " module " + mod.getKey(), failures);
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
                        checkFormatsIdempotently(
                                mod.getValue(),
                                relative + ":" + testCase.line() + " module " + mod.getKey(),
                                failures);
                    }
                    for (int i = 0; i < testCase.inputs().size(); i++) {
                        checked++;
                        checkFormatsIdempotently(
                                testCase.inputs().get(i),
                                relative + ":" + testCase.line() + " input[" + i + "]",
                                failures);
                    }
                    for (BatestFile.Equivalence eq : testCase.equivalences()) {
                        checked++;
                        checkFormatsIdempotently(
                                eq.code(),
                                relative + ":" + eq.headerLine() + " babble equivalent",
                                failures);
                    }
                }
            }
        }

        Assertions.assertTrue(
                checked > 400, "Expected to check >400 .batest.md snippets, checked " + checked);
        Assertions.assertEquals(
                List.of(), failures, "Formatter failures:\n" + String.join("\n", failures));
    }

    private static void checkFormatsIdempotently(
            String source, String label, List<String> failures) {
        try {
            String formatted = Formatter.format(source, label);
            String second = Formatter.format(formatted, label);
            if (!formatted.equals(second)) {
                failures.add(label + " did not reach a fixed point on second format");
            }
            if (formatted.lines().anyMatch(line -> line.endsWith(" "))) {
                failures.add(label + " formatted output has trailing spaces");
            }
        } catch (Exception e) {
            failures.add(label + " failed to format: " + e.getMessage());
        }
    }

    @Test
    public void testRm002EffectsAndAxioms() throws Exception {
        assertFormats(
                """
                axiom java.lang.Math.abs: fn pure nothrow
                axiom java.util.List.add: fn mut
                axiom java.awt.Point: class () static (def new: fn pure)
                axiom java.nio.file.Files.readString: fn volatile
                export axiom java.time.Instant.now: fn volatile
                axiom java.lang.System.nanoTime: fn io
                def add: fn nothrow (a: int, b: int): int = fn nothrow (a: int, b: int): int -> (
                    a + b
                )
                def id of T = fn (x: shared T): T -> (x)
                def step = fn (p: mut Point, q: Point): int -> (
                    p.x = q.x
                    p.x
                )
                def unnamed: fn (int, int): int = fn (a: int, b: int): int -> (a + b)
                unnamed(1, 2)
                """,
                """
                axiom   java . lang . Math . abs :  fn   pure   nothrow
                axiom java.util.List.add : fn mut
                axiom java.awt.Point : class ( ) static ( def new : fn pure )
                axiom   java.nio.file.Files.readString  :  fn  volatile
                export   axiom  java.time.Instant.now : fn  volatile
                axiom   java.lang.System.nanoTime : fn   io
                def add : fn  nothrow ( a : int , b : int ) : int = fn  nothrow ( a : int , b : int ) : int -> (
                a+b
                )
                def id  of  T = fn ( x : shared  T ) : T -> ( x )
                def step = fn ( p : mut  Point , q : Point ) : int -> (
                p.x = q.x
                p.x
                )
                def unnamed : fn ( int , int ) : int = fn ( a : int , b : int ) : int -> ( a + b )
                unnamed ( 1 , 2 )
                """);
    }

    @Test
    public void testBip011CoreTypesSyntax() throws Exception {
        assertFormats(
                """
                def s: string? = "hi"
                def u = s!.toUpperCase()
                def a = 42L
                def b = 1.5f
                def c = 'a'
                def xs = list(int)(1, 2)
                def ys = xs.set(0, 3)
                """,
                """
                def s : string? = "hi"
                def u = s ! . toUpperCase ( )
                def a = 42L
                def b = 1.5f
                def c = 'a'
                def xs = list ( int ) ( 1 , 2 )
                def ys = xs . set ( 0 , 3 )
                """);
    }

    @Test
    public void testBip007OwnershipSyntax() throws Exception {
        assertFormats(
                """
                axiom java.util.ArrayList: class () static (def new: fn pure unique)
                def f = fn (b: mut unique Box, c: shared Box, d: borrowed Box, e: const shared Box): mut unique Box -> (
                    def x: shared list of int = freeze(list(1, 2))
                    def y: const borrowed Box = d
                    def z: const unique Box = b
                    discard(x)
                    move(b)
                )
                """,
                """
                axiom java . util . ArrayList : class ( ) static ( def new : fn pure unique )
                def f = fn ( b : mut  unique  Box , c : shared  Box , d : borrowed  Box , e : const  shared  Box ) : mut  unique  Box -> (
                  def x : shared  list of int = freeze ( list ( 1 , 2 ) )
                  def y : const  borrowed  Box = d
                  def z : const  unique  Box = b
                  discard ( x )
                  move ( b )
                )
                """);
    }

    @Test
    public void testBip020ArraySyntax() throws Exception {
        assertFormats(
                """
                def a: array of int = (array of int)(100)
                def b: (array of (Shape & Named))? = null
                def c = (array of int).of(1, 2, 3)
                def d = array.of(1, 2)
                def e = (array of double)(from: d)
                """,
                """
                def a : array  of  int = ( array  of  int ) ( 100 )
                def b : ( array  of ( Shape & Named ) ) ? = null
                def c = ( array  of  int ) . of ( 1 , 2 , 3 )
                def d = array . of ( 1 , 2 )
                def e = ( array  of  double ) ( from : d )
                """);
    }

    @Test
    public void testBip021OptionalAndKeywordOnlySyntax() throws Exception {
        assertFormats(
                """
                def f: fn (a: int, b: int = ..., ..., c: string = ...): int = fn (a: int, b: int = 1, ..., c: string = ""): int -> (
                    a + b
                )
                def C = class (def x: int = 0, ..., def y: int)
                """,
                """
                def f : fn ( a : int , b : int = ... , ... , c : string = ... ) : int = fn ( a : int , b : int = 1 , ... , c : string = "" ) : int -> (
                    a + b
                )
                def C = class ( def x : int = 0 , ... , def y : int ) ( )
                """);
    }

    @Test
    public void testBip021P3GenericLiteralsAndBounds() throws Exception {
        assertFormats(
                """
                def id = fn of T (t: T): T -> (
                    t
                )
                def biggest of (T: java.lang.Comparable of T) = fn (a: T, b: T): T -> (
                    if a.compareTo(b) > 0 then (a) else (b)
                )
                def f: fn of (T: Shape & Named) (x: T): string = fn of (T: Shape & Named) (x: T): string -> (
                    x.name()
                )
                """,
                """
                def id = fn  of  T ( t : T ) : T -> (
                    t
                )
                def biggest  of ( T : java . lang . Comparable  of  T ) = fn ( a : T , b : T ) : T -> (
                    if a . compareTo ( b ) > 0 then ( a ) else ( b )
                )
                def f : fn  of ( T : Shape & Named ) ( x : T ) : string = fn  of ( T : Shape & Named ) ( x : T ) : string -> (
                    x . name ( )
                )
                """);
    }

    @Test
    public void testBip021P4VariadicAndSpreadSyntax() throws Exception {
        assertFormats(
                """
                def join: fn (parts: string..., sep: string = ...): string = fn (parts: string..., sep: string = ", "): string -> (
                    sep
                )
                def countNulls = fn (items: string?...): int -> (
                    0
                )
                def xs = list("a", "b")
                join(...xs, sep: "-")
                join(parts: ...xs)
                """,
                """
                def join : fn ( parts : string ... , sep : string = ... ) : string = fn ( parts : string ... , sep : string = ", " ) : string -> (
                    sep
                )
                def countNulls = fn ( items : string ?... ) : int -> (
                    0
                )
                def xs = list ( "a" , "b" )
                join ( ... xs , sep : "-" )
                join ( parts : ... xs )
                """);
    }

    @Test
    public void testBip021P5OverloadSyntax() throws Exception {
        assertFormats(
                """
                def f: overload (fn (a: int): int, fn (s: string): int) = overload (
                    fn (a: int): int -> (a + 1),
                    fn (s: string): int -> (s.length())
                )
                """,
                """
                def f : overload ( fn ( a : int ) : int , fn ( s : string ) : int ) = overload (
                fn ( a : int ) : int -> ( a + 1 ) ,
                fn ( s : string ) : int -> ( s . length ( ) )
                )
                """);
    }

    @Test
    public void testMultilineAndRawStrings() throws Exception {
        // Top-level (line.indent = 0 -> 4 spaces), intentional extra indent preserved, trailing
        // space stripped
        assertFormats(
                """
                def s = \"\"\"
                      alpha
                    beta

                    gamma\\s
                    \"\"\"
                """,
                """
                def s=\"\"\"  \s
                  alpha  \s
                beta
                  \s
                gamma\\s  \s
                \"\"\"
                """);

        // Block-level (line.indent = 1 -> 8 spaces) and continuation (line.indent = 2 -> 12 spaces)
        assertFormats(
                """
                def f = fn (): string -> (
                    def a = \"\"\"
                        hello
                        \"\"\"
                    def b =
                        r\"\"\"
                            C:\\Users\\ada
                            \"\"\"
                    a + b
                )
                """,
                """
                def f = fn () : string -> (
                def a = \"\"\"
                  hello
                  \"\"\"
                def b =
                r\"\"\"
                C:\\Users\\ada
                \"\"\"
                a + b
                )
                """);

        // Closing delimiter on last content line, line continuation, and trailing comment
        assertFormats(
                """
                def c = \"\"\"
                    first \\
                    second\"\"\"  # trailing
                """,
                """
                def c = \"\"\"
                  first \\
                  second\"\"\" # trailing
                """);

        // Uniform tab indentation canonicalizes to spaces when no extra leading tabs exist
        assertFormats(
                """
                def t = \"\"\"
                    one
                    two
                    \"\"\"
                """,
                "def t = \"\"\"\n\tone\n\ttwo\n\t\"\"\"\n");

        // Extra leading tab in raw/escaped block preserves oldMinIndent so spaces+tabs are never
        // mixed
        String rawTab = "def rt = r\"\"\"\n\tindented\n\"\"\"\n";
        assertFormats(rawTab, rawTab);
        String tabExtraBody = "def tb = \"\"\"\n\ta\n\t\tb\n\t\"\"\"\n";
        assertFormats(tabExtraBody, tabExtraBody);
        String rawTabExtraBody = "def rtb = r\"\"\"\n\ta\n\t\tb\n\t\"\"\"\n";
        assertFormats(rawTabExtraBody, rawTabExtraBody);

        // Whitespace-only closing line with extra tab does not emit tabs past minIndent, so
        // canonicalizes to spaces idempotently
        assertFormats("def tc = \"\"\"\n    a\n    \"\"\"\n", "def tc = \"\"\"\n\ta\n\t\t\"\"\"\n");
        assertFormats(
                "def rtc = r\"\"\"\n    a\n    \"\"\"\n", "def rtc = r\"\"\"\n\ta\n\t\t\"\"\"\n");
        assertFormats("\"\"\"\n    a\n    \"\"\"\n", "\"\"\"\n\ta\n\t\t\"\"\"\n");
        assertFormats("r\"\"\"\n    a\n    \"\"\"\n", "r\"\"\"\n\ta\n\t\t\"\"\"\n");

        // Invalid multiline and unclosed single-line strings are rejected cleanly
        Assertions.assertThrows(
                ScriptException.class, () -> Formatter.format("def s = \"\"\"abc\"\"\""));
        Assertions.assertThrows(
                ScriptException.class, () -> Formatter.format("def s = \"\"\"\n \tbad\n \"\"\""));
        Assertions.assertThrows(
                ScriptException.class,
                () -> Formatter.format("def s = \"\"\"\n    \\q\n    \"\"\""));
        Assertions.assertThrows(ScriptException.class, () -> Formatter.format("def s = r\"open"));
    }

    @Test
    public void testTryCatchFinallyAndThrowFormatting() throws Exception {
        assertFormats(
                """
                def v = try (
                    throw exception("boom")
                ) catch e: java.io.IOException | exception (
                    e.getMessage()
                ) catch: java.lang.RuntimeException (
                    "rt"
                ) catch e (
                    throw e
                ) catch (
                    "fallback"
                ) finally (
                    cleanup()
                )
                """,
                """
                def v=try
                (
                throw   exception("boom")
                )
                catch   e :java.io.IOException|exception
                (
                e.getMessage()
                )
                catch:java.lang.RuntimeException(
                "rt"
                )
                catch e(
                throw e
                )
                catch(
                "fallback"
                )
                finally
                (
                cleanup()
                )
                """);
        // Comments between clauses are preserved without breaking line joins.
        assertFormats(
                """
                try (
                    work()
                )
                # handle failure
                catch e: exception (
                    recover(e)
                )
                # always clean up
                finally (
                    close()
                )
                """,
                """
                try (
                work()
                )
                # handle failure
                catch e:exception (
                recover(e)
                )
                # always clean up
                finally (
                close()
                )
                """);
    }

    @Test
    public void testBip030NullabilityAndInferredEffectsSyntax() throws Exception {
        assertFormats(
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
                def fr: shared (Box?)! = x
                def c1 = x is string!
                def c2 = x as string!
                def c3 = (x as string?)!
                axiom java.io.StringWriter: class (
                    def getBuffer: fn ...: java.lang.StringBuffer!
                )
                axiom java.util.Optional of T: class notnull (
                    def get: fn ...: T!
                    def orElse: fn ... (other: T): T
                ) static (
                    def of: fn of T ... (value: T!): java.util.Optional! of T
                )
                axiom java.lang.Foo: class (
                    def a: fn ... (): T!
                    def b: fn (): T!
                    def c: fn (a: int): T!
                    def d: fn: T!
                    def e: fn nothrow: T!
                    def g: fn of T ...: T!
                )
                """,
                """
                def s : string ! = "hi"
                def a : array ! of int = ( array of int ) ( 2 )
                def b : ( string ? ) ! = "ok"
                def u : string ! | null = "ok"
                def v : string ! | int ! = 1
                def arr : array of string ! = ( array of string ) ( 1 )
                def m : java . util . Map ! of ( string ! , int ! ) = java . util . HashMap ( )
                def f : fn ( a : int ! ) : string ! = fn ( a : int ! ) : string ! -> ( "ok" )
                def varargs : fn ( xs : string ! ... ) : void = fn ( xs : string ! ... ) : void -> ( null )
                def fr : shared ( Box ? ) ! = x
                def c1 = x is string !
                def c2 = x as string !
                def c3 = ( x as string ? ) !
                axiom java.io.StringWriter:class (
                def getBuffer:fn ...:java.lang.StringBuffer!
                )
                axiom java . util . Optional  of  T : class  notnull (
                def get : fn  ...  :  T !
                def orElse : fn  ... ( other : T ) : T
                ) static (
                def of : fn  of  T  ... ( value : T ! ) : java . util . Optional !  of  T
                )
                axiom java.lang.Foo : class (
                def a : fn ... ( ) : T !
                def b : fn ( ) : T !
                def c : fn ( a : int ) : T !
                def d : fn : T !
                def e : fn nothrow : T !
                def g : fn of T ...:T!
                )
                """);
    }

    @Test
    public void testVarFormatting() throws Exception {
        assertFormats(
                """
                var x: int = 0
                def f = fn (var n: int, var xs: mut list of int): int -> (
                    var acc = n
                    acc += xs.size()
                    acc
                )
                def C = class (def id: int, var count: int, private var hidden: int = 0) (
                    var cb: fn (int): int = fn (k: int): int -> (k)
                ) static (
                    def tag = "C"
                    private var total = 0
                )
                """,
                """
                var  x : int = 0
                def f = fn ( var  n : int , var  xs : mut  list  of  int ) : int -> (
                var acc=n
                acc+=xs.size()
                acc
                )
                def C = class ( def id : int , var count : int , private  var  hidden : int = 0 ) (
                var cb : fn ( int ) : int = fn ( k : int ) : int -> ( k )
                ) static (
                def tag="C"
                private  var  total = 0
                )
                """);
    }

    @Test
    public void testRangesModAndFloorDivFormatting() throws Exception {
        assertFormats(
                """
                def r1: range of int = 0..<n
                def r2: range of char = 'a'..'z'
                def r3 = (a + 1)..(b - 1)
                def r4 = (3..<10).step(5).reversed()
                def r5 = -5..5
                def r6 = 0..-1
                def m = (i - 1) % n
                def q = 7 // 2
                var k = 17
                k //= 5
                k %= 2
                """,
                """
                def r1 : range  of  int = 0 ..< n
                def r2 : range  of  char = 'a' .. 'z'
                def r3 = ( a + 1 ) .. ( b - 1 )
                def r4 = ( 3 ..< 10 ) . step ( 5 ) . reversed ( )
                def r5 = - 5 .. 5
                def r6 = 0 .. - 1
                def m = ( i - 1 )  %  n
                def q = 7//2
                var k = 17
                k//=5
                k%=2
                """);
    }

    @Test
    public void testMatchFormatting() throws Exception {
        assertFormats(
                """
                def label = match n
                    case 0 then ("zero")
                    case 1 or 2 or 3 then ("small")
                    case < 0 then ("neg")
                    case >= 10 then ("big")
                    case 4..<10 then ("mid")
                    case in specials then ("special")
                    case is int | long then ("integral")
                    case is Point(def x, def y) then ("pt")
                    case is Point(x: 0, y: def py) then ("axis")
                    case is list(def h, ...def t) then ("cons")
                    case is (array of int)(1, ...) then ("arr")
                    case def k: int if k > 10 then (
                        def d = k * 2
                        "big: " + d
                    )
                    else def other (
                        "other: " + other
                    )
                """,
                """
                def label = match  n
                case  0  then  ( "zero" )
                case 1 or 2 or 3 then ("small")
                case <0 then ("neg")
                case >=10 then ("big")
                case 4 ..< 10 then ("mid")
                case  in  specials  then ("special")
                case  is  int|long  then ("integral")
                case  is  Point ( def x , def y ) then ("pt")
                case is Point ( x : 0 , y : def py ) then ("axis")
                case is list ( def h , ... def t ) then ("cons")
                case is ( array of int ) ( 1 , ... ) then ("arr")
                case def k : int if k > 10 then
                (
                def d = k * 2
                "big: " + d
                )
                else def other
                (
                "other: " + other
                )
                """);
        assertFormats(
                """
                def area = fn (s: Shape): double -> (
                    match s
                        case is Circle(def r) then (3.14 * r * r)
                        case is Rect(def w, def h) then (w * h)
                        else (0.0)
                )
                """,
                """
                def area = fn (s:Shape):double -> (
                match s
                case is Circle ( def r ) then ( 3.14 * r * r )
                case is Rect ( def w , def h ) then ( w * h )
                else ( 0.0 )
                )
                """);
    }

    @Test
    public void testBip040ConstructorsFormatting() throws Exception {
        assertFormats(
                """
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
                )
                def Sphere = class (def r: double) (
                    private def area: double

                    init (
                        this.area = 3.14 * this.r * this.r
                    )
                )
                def m = a.init + f(init: 1)
                """,
                """
                def Vec2 = class ( ) (
                def x : double
                def y : double

                init ( x : double , y : double ) ->
                (
                this.x=x
                this.y=y
                )

                private  init  io ( v : double ) -> (
                this ( v , v )
                )
                )
                def Sphere = class ( def r : double ) (
                private def area : double

                init
                (
                this.area = 3.14 * this.r * this.r
                )
                )
                def m = a . init + f ( init : 1 )
                """);
    }

    @Test
    public void testBip084KeepSortedFileAndBlocks() throws Exception {
        // Top-level with explicit off and partial range (header/footer untouched).
        assertFormats(
                """
                def header = 0
                #@ keep-sorted:on
                def a = 1
                def b = 2
                def c = 3
                #@ keep-sorted:off
                def footer = 99
                """,
                """
                def header = 0
                #@ keep-sorted:on
                def c = 3
                def a = 1
                def b = 2
                #@ keep-sorted:off
                def footer = 99
                """);

        // Top-level closed implicitly by EOF.
        assertFormats(
                """
                # prelude
                #@ keep-sorted:on
                def alpha = 1
                def beta = 2
                def gamma = 3
                """,
                """
                # prelude
                #@ keep-sorted:on
                def gamma = 3
                def alpha = 1
                def beta = 2
                """);

        // Multiple disjoint keep-sorted regions in the same list, plus block/class/static bodies.
        assertFormats(
                """
                def C = class () (
                    #@ keep-sorted:on
                    def a = 1
                    def b = 2
                    #@ keep-sorted:off
                    def pivot = 0
                    #@ keep-sorted:on
                    var x = 10
                    var y = 20
                    #@ keep-sorted:off
                ) static (
                    #@ keep-sorted:on
                    def first = "a"
                    def second = "b"
                    #@ keep-sorted:off
                )
                """,
                """
                def C = class () (
                    #@ keep-sorted:on
                    def b = 2
                    def a = 1
                    #@ keep-sorted:off
                    def pivot = 0
                    #@ keep-sorted:on
                    var y = 20
                    var x = 10
                    #@ keep-sorted:off
                ) static (
                    #@ keep-sorted:on
                    def second = "b"
                    def first = "a"
                    #@ keep-sorted:off
                )
                """);

        // Empty (0 items), singleton (1 item), and comment-only files.
        assertFormats(
                """
                #@ keep-sorted:on
                #@ keep-sorted:off
                #@ keep-sorted:on
                def only = 1
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                #@ keep-sorted:off
                #@ keep-sorted:on
                def only = 1
                #@ keep-sorted:off
                """);
        assertFormats(
                """
                #@ keep-sorted:on
                # nothing yet
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                # nothing yet
                #@ keep-sorted:off
                """);
        assertFormats(
                "#@ keep-sorted:on\n# just comments\n", "#@ keep-sorted:on\n# just comments\n");
    }

    @Test
    public void testBip084KeepSortedTokenStreamOrderAndStability() throws Exception {
        // Token-by-token order differs from raw string order:
        // "a" < "a1" (whereas ':' (58) > '1' (49)), "foo" < "foo2" < "fooBar" < "foo_bar",
        // and case-sensitive 'A' < 'a', plus shorter token prefix first: f(a) < f(a, b).
        assertFormats(
                """
                #@ keep-sorted:on
                def A = 1
                def a: int = 1
                def a1: int = 2
                def foo = 1
                def foo2 = 2
                def fooBar = 3
                def foo_bar = 4
                f(a)
                f(a, b)
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                f(a, b)
                f(a)
                def foo_bar = 4
                def fooBar = 3
                def foo2 = 2
                def foo = 1
                def a1: int = 2
                def a: int = 1
                def A = 1
                #@ keep-sorted:off
                """);

        // Stability on identical token streams (comments preserved in original relative order),
        // and immunity to spacing, redundant semicolons, single-line trailing commas, empty (),
        // and multiline string re-indentation.
        assertFormats(
                """
                #@ keep-sorted:on
                def a = class (def x: int)
                def b = f(1, 2)
                def s = \"\"\"
                    hello
                    \"\"\"
                # first tie
                print("same")
                # second tie
                print("same")
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                # first tie
                print("same");
                def s = \"\"\"
                  hello
                  \"\"\"
                # second tie
                print(  "same"  )
                def b = f(1, 2,)
                def a = class (def x: int) ()
                #@ keep-sorted:off
                """);
    }

    @Test
    public void testBip084KeepSortedAllHomogeneousLists() throws Exception {
        // axiomMembers (instance + static), overloadType, axiomValueHead overload
        assertFormats(
                """
                axiom foo.Bar: class (
                    #@ keep-sorted:on
                    def alpha: fn (): int
                    def beta: fn (): int
                    #@ keep-sorted:off
                ) static (
                    #@ keep-sorted:on
                    def one: fn (): int
                    def two: fn (): int
                    #@ keep-sorted:off
                )
                axiom foo.Over: overload (
                    #@ keep-sorted:on
                    fn (a: int): int,
                    fn (b: string): string
                    #@ keep-sorted:off
                )
                def T = type overload (
                    #@ keep-sorted:on
                    fn (a: int): int,
                    fn (b: string): string
                    #@ keep-sorted:off
                )
                """,
                """
                axiom foo.Bar: class (
                    #@ keep-sorted:on
                    def beta: fn (): int
                    def alpha: fn (): int
                    #@ keep-sorted:off
                ) static (
                    #@ keep-sorted:on
                    def two: fn (): int
                    def one: fn (): int
                    #@ keep-sorted:off
                )
                axiom foo.Over: overload (
                    #@ keep-sorted:on
                    fn (b: string): string,
                    fn (a: int): int
                    #@ keep-sorted:off
                )
                def T = type overload (
                    #@ keep-sorted:on
                    fn (b: string): string,
                    fn (a: int): int
                    #@ keep-sorted:off
                )
                """);

        // callParameters (no trailing comma, with trailing comma, partial slice),
        // overloadExpression
        assertFormats(
                """
                def a = list(
                    #@ keep-sorted:on
                    "alpha",
                    "beta",
                    "gamma"
                    #@ keep-sorted:off
                )
                def b = list(
                    #@ keep-sorted:on
                    "alpha",
                    "beta",
                    #@ keep-sorted:off
                )
                def c = f(
                    head: 0,
                    #@ keep-sorted:on
                    a: 1,
                    b: 2,
                    #@ keep-sorted:off
                    tail: 9
                )
                def ov = overload (
                    #@ keep-sorted:on
                    fn (a: int): int -> (a),
                    fn (b: string): string -> (b)
                    #@ keep-sorted:off
                )
                """,
                """
                def a = list(
                    #@ keep-sorted:on
                    "gamma",
                    "alpha",
                    "beta"
                    #@ keep-sorted:off
                )
                def b = list(
                    #@ keep-sorted:on
                    "beta",
                    "alpha",
                    #@ keep-sorted:off
                )
                def c = f(
                    head: 0,
                    #@ keep-sorted:on
                    b: 2,
                    a: 1,
                    #@ keep-sorted:off
                    tail: 9
                )
                def ov = overload (
                    #@ keep-sorted:on
                    fn (b: string): string -> (b),
                    fn (a: int): int -> (a)
                    #@ keep-sorted:off
                )
                """);

        // classParameters, fnParameters, fnTypeParameters (both positional and kw-only after ...)
        assertFormats(
                """
                def R = record (
                    #@ keep-sorted:on
                    def a: int,
                    def b: int,
                    #@ keep-sorted:off
                    ...,
                    #@ keep-sorted:on
                    def x: int = 0,
                    def y: int = 0
                    #@ keep-sorted:off
                )
                def f: fn (
                    #@ keep-sorted:on
                    a: int,
                    b: int,
                    #@ keep-sorted:off
                    ...,
                    #@ keep-sorted:on
                    x: int = ...,
                    y: int = ...
                    #@ keep-sorted:off
                ): int = fn (
                    #@ keep-sorted:on
                    a: int,
                    b: int,
                    #@ keep-sorted:off
                    ...,
                    #@ keep-sorted:on
                    x: int = 1,
                    y: int = 2
                    #@ keep-sorted:off
                ): int -> (a + b + x + y)
                """,
                """
                def R = record (
                    #@ keep-sorted:on
                    def b: int,
                    def a: int,
                    #@ keep-sorted:off
                    ...,
                    #@ keep-sorted:on
                    def y: int = 0,
                    def x: int = 0
                    #@ keep-sorted:off
                )
                def f: fn (
                    #@ keep-sorted:on
                    b: int,
                    a: int,
                    #@ keep-sorted:off
                    ...,
                    #@ keep-sorted:on
                    y: int = ...,
                    x: int = ...
                    #@ keep-sorted:off
                ): int = fn (
                    #@ keep-sorted:on
                    b: int,
                    a: int,
                    #@ keep-sorted:off
                    ...,
                    #@ keep-sorted:on
                    y: int = 2,
                    x: int = 1
                    #@ keep-sorted:off
                ): int -> (a + b + x + y)
                """);

        // typeParameters, typeArguments, typeList, callingClause, scalarBounds
        assertFormats(
                """
                def Box of (
                    #@ keep-sorted:on
                    A,
                    B
                    #@ keep-sorted:off
                ) = class () implements
                #@ keep-sorted:on
                IfaceA,
                    IfaceB
                #@ keep-sorted:off
                (
                    def m: fn calling (
                        #@ keep-sorted:on
                        f,
                        g
                        #@ keep-sorted:off
                    ) (f: fn (): int, g: fn (): int): int = fn (f: fn (): int, g: fn (): int): int -> (f() + g())
                )
                def b: Box of (
                    #@ keep-sorted:on
                    int,
                    string
                    #@ keep-sorted:off
                )
                def n: int(
                    #@ keep-sorted:on
                    != 5,
                    >= 0
                    #@ keep-sorted:off
                ) = 1
                """,
                """
                def Box of (
                    #@ keep-sorted:on
                    B,
                    A
                    #@ keep-sorted:off
                ) = class () implements
                #@ keep-sorted:on
                IfaceB,
                    IfaceA
                #@ keep-sorted:off
                (
                    def m: fn calling (
                        #@ keep-sorted:on
                        g,
                        f
                        #@ keep-sorted:off
                    ) (f: fn (): int, g: fn (): int): int = fn (f: fn (): int, g: fn (): int): int -> (f() + g())
                )
                def b: Box of (
                    #@ keep-sorted:on
                    string,
                    int
                    #@ keep-sorted:off
                )
                def n: int(
                    #@ keep-sorted:on
                    >= 0,
                    != 5
                    #@ keep-sorted:off
                ) = 1
                """);

        // patternArgs, defTuplePattern, defRecordPattern, match caseClauses, try catchClauses
        assertFormats(
                """
                def (
                    #@ keep-sorted:on
                    a,
                    b
                    #@ keep-sorted:off
                ) = tuple(1, 2)
                def Point(
                    #@ keep-sorted:on
                    x: px,
                    y: py,
                    #@ keep-sorted:off
                    ...
                ) = pt
                def r = match x
                    #@ keep-sorted:on
                    case 1 then ("one")
                    case 2 then ("two")
                    case is Point(
                        #@ keep-sorted:on
                        x: def a,
                        y: def b,
                        #@ keep-sorted:off
                        ...
                    ) then ("pt")
                    #@ keep-sorted:off
                    else ("other")
                def r2 = match x
                    #@ keep-sorted:on
                    case 1 then ("one")
                    case 2 then ("two")
                #@ keep-sorted:off
                def t = try (
                    work()
                )
                #@ keep-sorted:on
                catch e: java.io.IOException (
                    "io"
                ) catch e: java.lang.RuntimeException (
                    "rt"
                )
                #@ keep-sorted:off
                finally (
                    cleanup()
                )
                def t2 = try (
                    work()
                )
                #@ keep-sorted:on
                # io
                catch e: java.io.IOException (
                    "io"
                )
                # rt
                catch e: java.lang.RuntimeException (
                    "rt"
                )
                #@ keep-sorted:off
                """,
                """
                def (
                    #@ keep-sorted:on
                    b,
                    a
                    #@ keep-sorted:off
                ) = tuple(1, 2)
                def Point(
                    #@ keep-sorted:on
                    y: py,
                    x: px,
                    #@ keep-sorted:off
                    ...
                ) = pt
                def r = match x
                    #@ keep-sorted:on
                    case is Point(
                        #@ keep-sorted:on
                        y: def b,
                        x: def a,
                        #@ keep-sorted:off
                        ...
                    ) then ("pt")
                    case 2 then ("two")
                    case 1 then ("one")
                    #@ keep-sorted:off
                    else ("other")
                def r2 = match x
                    #@ keep-sorted:on
                    case 2 then ("two")
                    case 1 then ("one")
                    #@ keep-sorted:off
                def t = try (
                    work()
                )
                #@ keep-sorted:on
                catch e: java.lang.RuntimeException (
                    "rt"
                ) catch e: java.io.IOException (
                    "io"
                )
                #@ keep-sorted:off
                finally (
                    cleanup()
                )
                def t2 = try (
                    work()
                )
                #@ keep-sorted:on
                # rt
                catch e: java.lang.RuntimeException (
                    "rt"
                )
                # io
                catch e: java.io.IOException (
                    "io"
                )
                #@ keep-sorted:off
                """);
    }

    @Test
    public void testBip084KeepSortedNestedBottomUp() throws Exception {
        // Outer sort order depends on the ALREADY-sorted inner lists: proves bottom-up sorting
        // achieves single-pass idempotence.
        assertFormats(
                """
                #@ keep-sorted:on
                list(
                    #@ keep-sorted:on
                    "a",
                    "z"
                    #@ keep-sorted:off
                )
                list(
                    #@ keep-sorted:on
                    "b",
                    "m"
                    #@ keep-sorted:off
                )
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                list(
                    #@ keep-sorted:on
                    "z",
                    "a"
                    #@ keep-sorted:off
                )
                list(
                    #@ keep-sorted:on
                    "m",
                    "b"
                    #@ keep-sorted:off
                )
                #@ keep-sorted:off
                """);

        // Nested match keep-sorted inside an outer keep-sorted block (even as the last item).
        assertFormats(
                """
                #@ keep-sorted:on
                def a = 1
                match x
                    #@ keep-sorted:on
                    case 1 then ("a")
                    case 2 then ("b")
                #@ keep-sorted:off
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                match x
                    #@ keep-sorted:on
                    case 2 then ("b")
                    case 1 then ("a")
                #@ keep-sorted:off
                def a = 1
                #@ keep-sorted:off
                """);
    }

    @Test
    public void testBip084KeepSortedCommentsBlankLinesAndSameLine() throws Exception {
        // Header comment (separated by blank line), attached leading comments (single & multiline),
        // inline trailing comments re-aligned, blank-line slot cadence, and footer comment.
        assertFormats(
                """
                #@ keep-sorted:on
                # Section header

                # about alpha
                def alpha = 1  # one

                #(
                    about beta
                #)
                def beta = 2  # two
                # Section footer
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                # Section header

                #(
                    about beta
                #)
                def beta = 2 # two

                # about alpha
                def alpha = 1 # one
                # Section footer
                #@ keep-sorted:off
                """);

        // Trailing comments stay AFTER commas in comma-separated lists and re-align cleanly.
        assertFormats(
                """
                def xs = list(
                    #@ keep-sorted:on
                    "a",     # alpha
                    "zebra"  # last
                    #@ keep-sorted:off
                )
                """,
                """
                def xs = list(
                    #@ keep-sorted:on
                    "zebra",  # last
                    "a"  # alpha
                    #@ keep-sorted:off
                )
                """);

        // Same-line semicolon and comma lists, plus newline upgrade when a trailing line comment
        // moves into a same-line slot.
        assertFormats(
                """
                #@ keep-sorted:on
                def a = 1; def b = 2; def c = 3
                #@ keep-sorted:off
                def ys = list(
                    #@ keep-sorted:on
                    "a", "b", "c"
                    #@ keep-sorted:off
                )
                def zs = list(
                    #@ keep-sorted:on
                    "a",  # alpha
                    "b",
                    "c"
                    #@ keep-sorted:off
                )
                """,
                """
                #@ keep-sorted:on
                def c = 3; def b = 2; def a = 1
                #@ keep-sorted:off
                def ys = list(
                    #@ keep-sorted:on
                    "c", "b", "a"
                    #@ keep-sorted:off
                )
                def zs = list(
                    #@ keep-sorted:on
                    "c", "b",
                    "a"  # alpha
                    #@ keep-sorted:off
                )
                """);
    }

    @Test
    public void testBip084FormatterOffAndOn() throws Exception {
        // Strictly verbatim body (custom spacing, alignment, consecutive blank lines, semicolons,
        // single-line trailing commas, empty () class body, multiline string), while marker lines
        // themselves indent to match surrounding code and \r\n normalizes to \n.
        assertFormats(
                """
                def f = fn () -> (
                    def before = 1 + 2
                    #@ formatter:off
                    def m = array.of(
                        1,   2,   3,
                       10,  20,  30,
                    );


                    def E = class (def x: int) ()
                    def s = \"\"\"
                      raw   indent
                      \"\"\"
                    #@ formatter:on
                    def after = 3 + 4
                )
                """,
                "def f=fn ()->(\n"
                        + "def before=1+2\n"
                        + "#@ formatter:off   \r\n"
                        + "    def m = array.of(\r\n"
                        + "        1,   2,   3,\r\n"
                        + "       10,  20,  30,\r\n"
                        + "    );\r\n"
                        + "\r\n"
                        + "\r\n"
                        + "    def E = class (def x: int) ()\r\n"
                        + "    def s = \"\"\"\r\n"
                        + "      raw   indent\r\n"
                        + "      \"\"\"\r\n"
                        + "  #@ formatter:on  \r\n"
                        + "def after=3+4\n"
                        + ")\n");

        // Unbalanced parentheses across formatter:off .. formatter:on keep paren-stack indent exact
        // after formatter:on.
        assertFormats(
                """
                def f = fn () -> (
                    #@ formatter:off
                    def m = array.of(
                        1,  2,
                        #@ formatter:on
                        10,
                        20
                    )
                    def done = 1
                )
                """,
                """
                def f = fn () -> (
                #@ formatter:off
                    def m = array.of(
                        1,  2,
                #@ formatter:on
                10,
                20
                )
                def done=1
                )
                """);

        // Rest-of-file opt-out (EOF closes formatter:off), plus trailing spaces/tabs kept verbatim.
        assertFormats(
                "def a = 1\n#@ formatter:off\ndef   b = 2  \n\tdef c = 3\n",
                "def a=1\n#@ formatter:off\ndef   b = 2  \n\tdef c = 3");

        // Empty formatter:off blocks and bare EOF formatter:off stay idempotent.
        assertFormats("#@ formatter:off\n#@ formatter:on\n", "#@ formatter:off\n#@ formatter:on");
        assertFormats("#@ formatter:off\n", "#@ formatter:off");

        // Comment-only file with formatter:off .. formatter:on.
        assertFormats(
                "#@ formatter:off\n   # kept   as-is  \n\n\n#@ formatter:on\n",
                "  #@ formatter:off\n   # kept   as-is  \n\n\n  #@ formatter:on\n");
    }

    @Test
    public void testBip084OrthogonalFormatterOffAndKeepSorted() throws Exception {
        // formatter:off enclosing keep-sorted:on sorts custom-aligned table without losing
        // per-item column alignment or custom indentation.
        assertFormats(
                """
                def f = fn () -> (
                    #@ formatter:off
                    #@ keep-sorted:on
                      def alpha = 1  # a
                      def z     = 2   # z
                    #@ keep-sorted:off
                    #@ formatter:on
                )
                """,
                """
                def f = fn () -> (
                #@ formatter:off
                    #@ keep-sorted:on
                      def z     = 2   # z
                      def alpha = 1  # a
                    #@ keep-sorted:off
                #@ formatter:on
                )
                """);

        // formatter:off cleanly inside one item of an outer keep-sorted:on list travels verbatim
        // with its item.
        assertFormats(
                """
                #@ keep-sorted:on
                def a = 1
                def b = array.of(
                    #@ formatter:off
                    1,  2,
                    10, 20
                    #@ formatter:on
                )
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                def b = array.of(
                    #@ formatter:off
                    1,  2,
                    10, 20
                    #@ formatter:on
                )
                def a = 1
                #@ keep-sorted:off
                """);

        // Both formatter:off and top-level keep-sorted:on closed implicitly by EOF.
        assertFormats(
                "#@ formatter:off\n#@ keep-sorted:on\ndef a   = 1\ndef   b = 2\n",
                "#@ formatter:off\n#@ keep-sorted:on\ndef   b = 2\ndef a   = 1");

        // 3-level nesting: outer keep-sorted -> item -> formatter:off -> inner keep-sorted.
        assertFormats(
                """
                #@ keep-sorted:on
                def a = 1
                def b = list(
                    #@ formatter:off
                    #@ keep-sorted:on
                    "a",    # a
                    "z"   # z
                    #@ keep-sorted:off
                    #@ formatter:on
                )
                #@ keep-sorted:off
                """,
                """
                #@ keep-sorted:on
                def b = list(
                    #@ formatter:off
                    #@ keep-sorted:on
                    "z",   # z
                    "a"    # a
                    #@ keep-sorted:off
                    #@ formatter:on
                )
                def a = 1
                #@ keep-sorted:off
                """);

        // Open-tail match without else followed by top-level keep-sorted:on, keyword-only-only fn,
        // and interface extends typeList.
        assertFormats(
                """
                match x
                    case 1 then ("a")
                #@ keep-sorted:on
                def a = fn (
                    ...,
                    #@ keep-sorted:on
                    p: int = 1,
                    q: int = 2
                    #@ keep-sorted:off
                ) -> (p + q)
                def b = interface extends
                #@ keep-sorted:on
                Alpha,
                    Beta
                #@ keep-sorted:off
                (
                    def x
                )
                #@ keep-sorted:off
                """,
                """
                match x
                    case 1 then ("a")
                #@ keep-sorted:on
                def b = interface extends
                #@ keep-sorted:on
                Beta,
                    Alpha
                #@ keep-sorted:off
                (
                    def x
                )
                def a = fn (
                    ...,
                    #@ keep-sorted:on
                    q: int = 2,
                    p: int = 1
                    #@ keep-sorted:off
                ) -> (p + q)
                #@ keep-sorted:off
                """);
    }

    @Test
    public void testBip084DirectiveErrors() {
        // Unknown / misspelled / trailing-reason #@ directives.
        assertDirectiveError("#@ formater:off\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@ keep_sorted:on\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@ formatter:disable\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@ formatter:off  # matrix\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@ keep-sorted(\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@\ndef a = 1\n", 1, 1);

        // Inline trailing directive on a code line.
        assertDirectiveError("def a = 1  #@ formatter:off\n", 1, 12);
        assertDirectiveError("def a = 1  #@ keep-sorted:on\n", 1, 12);

        // Redundant toggles.
        assertDirectiveError("#@ formatter:on\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@ formatter:off\ndef a = 1\n#@ formatter:off\n", 3, 1);
        assertDirectiveError("#@ keep-sorted:off\ndef a = 1\n", 1, 1);
        assertDirectiveError("#@ keep-sorted:on\ndef a = 1\n#@ keep-sorted:on\ndef b = 2\n", 3, 1);

        // Unclosed keep-sorted:on inside a block / list (unlike top-level EOF).
        assertDirectiveError("(\n    #@ keep-sorted:on\n    def a = 1\n)\n", 2, 5);
        assertDirectiveError("list(\n    #@ keep-sorted:on\n    1,\n    2\n)\n", 2, 5);

        // Cross-block directive and directive inside a non-list expression.
        assertDirectiveError(
                "(\n    #@ keep-sorted:on\n    def a = 1\n)\n#@ keep-sorted:off\n", 5, 1);
        assertDirectiveError(
                "def x =\n    #@ keep-sorted:on\n    1 + 2\n    #@ keep-sorted:off\n", 2, 5);

        // Straddling ..., else, or finally.
        assertDirectiveError(
                "def f = fn (\n    #@ keep-sorted:on\n    a: int,\n    ...,\n    b: int = 1\n    #@ keep-sorted:off\n) -> (a + b)\n",
                6,
                5);
        assertDirectiveError(
                "match x\n    #@ keep-sorted:on\n    case 1 then (1)\n    else (2)\n    #@ keep-sorted:off\n",
                5,
                5);
        assertDirectiveError(
                "try (1)\n#@ keep-sorted:on\ncatch (2)\nfinally (3)\n#@ keep-sorted:off\n", 5, 1);

        // Comma between #@ keep-sorted:on and first item.
        assertDirectiveError(
                "list(\n    1\n    #@ keep-sorted:on\n    , 2,\n    3\n    #@ keep-sorted:off\n)\n",
                3,
                5);

        // Partial overlap between formatter:off and keep-sorted:on across item boundaries.
        assertDirectiveError(
                """
                #@ keep-sorted:on
                #@ formatter:off
                def b = 2
                #@ formatter:on
                def a = 1
                #@ keep-sorted:off
                """,
                2,
                1);
        assertDirectiveError(
                """
                #@ formatter:off
                #@ keep-sorted:on
                def b = 2
                #@ formatter:on
                def a = 1
                #@ keep-sorted:off
                """,
                2,
                1);

        // Regular prose comments mentioning #@ are allowed.
        Assertions.assertDoesNotThrow(
                () -> Formatter.format("# Use #@ keep-sorted:on to sort\ndef a = 1\n"));
    }

    private static void assertDirectiveError(String source, int expectedLine, int expectedCol) {
        ScriptException e =
                Assertions.assertThrows(
                        ScriptException.class, () -> Formatter.format(source, "dir.ba"), source);
        Assertions.assertEquals("dir.ba", e.getFileName(), e.getMessage());
        Assertions.assertEquals(expectedLine, e.getLineNumber(), e.getMessage());
        Assertions.assertEquals(expectedCol, e.getColumnNumber(), e.getMessage());
    }
}
