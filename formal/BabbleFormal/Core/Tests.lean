/-
  BabbleFormal.Core.Tests
  Build-time checks (`#guard`) of the parts of Babble Core the `.batest.md` specifications reach
  only indirectly: `Double.toString` and `Double.parseDouble`, whose expected strings below were
  produced by the JVM (JDK 21+), and a few end-to-end programs.
-/
import BabbleFormal.Core.Run

namespace BabbleFormal.Core.Tests

open Double in
/-- Literal text and Java's `Double.toString(Double.parseDouble(text))`. -/
def doubleCases : List (String × String) :=
  [("1.0", "1.0"), ("100.0", "100.0"), ("1e7", "1.0E7"), ("1234567.0", "1234567.0"),
   ("12345678.0", "1.2345678E7"), ("0.001", "0.001"), ("1e-4", "1.0E-4"), ("1e-5", "1.0E-5"),
   ("0.1", "0.1"), ("0.3", "0.3"), ("4.35", "4.35"), ("3.14159", "3.14159"),
   ("123456789.0", "1.23456789E8"), ("2.0e23", "2.0E23"), ("1e21", "1.0E21"),
   ("1e22", "1.0E22"), ("1e23", "1.0E23"), ("9007199254740993", "9.007199254740992E15"),
   ("5e-324", "4.9E-324"), ("2.2250738585072014E-308", "2.2250738585072014E-308"),
   ("1.7976931348623157e308", "1.7976931348623157E308"), ("1e309", "Infinity")]

#guard doubleCases.all fun (lit, java) =>
  (Double.parseLiteral lit).map Double.toJavaString == some java

-- Arithmetic results, as printed by the JVM.
#guard Double.toJavaString ((Double.parseLiteral "0.1").get! + (Double.parseLiteral "0.2").get!)
  == "0.30000000000000004"
#guard Double.toJavaString (1.0 / 3.0) == "0.3333333333333333"
#guard Double.toJavaString (100.0 / 3.0) == "33.333333333333336"
#guard Double.toJavaString (2.0 / 3.0 * 1e-310) == "6.666666666667E-311"
#guard Double.toJavaString (Double.ofInt (-7)) == "-7.0"
#guard Double.toJavaString (0.0 / 0.0) == "NaN"
#guard Double.toJavaString Double.negZero == "-0.0"

-- End-to-end programs.
#guard (run "println(7 // -2, \" \", -7 mod 3, \" \", 1 << 33L, \" \", 1L << 33)").1 == "-4 2 2 8589934592\n"
#guard (run "def f = fn (n: int, acc: long): long -> (if n == 0 then (acc) else (recurse(n - 1, acc + n)))
println(f(100000, 0L))").1 == "5000050000\n"
#guard match run "def f = fn (n: int): int -> (1 + f(n))\nf(0)" with
  | (_, .uncaught m) => m == "Stack overflow"
  | _ => false
#guard match run "try ( 1 // 0 ) catch e: exception then ( 0 )" with
  | (_, .uncaught m) => m == "java.lang.ArithmeticException: / by zero"
  | _ => false

-- Objects (`BIP002`, `BIP056`): operator methods, record equality and `toString`, interface
-- defaults and `super`, statics, `this.m` tail calls, `var` function fields, enums, and singletons.
-- The expected output is the JVM's, in both the interpreter and the compiler.
def objectsProgram : String := "def P = record (x: int, y: double) (
    def plus = fn (o: P): P -> ( P(this.x + o.x, this.y + o.y) )
    def neg = fn (): P -> ( P(-this.x, -this.y) )
)
println(P(1, 2.5) + P(2, 0.5), \" \", -P(1, 0), \" \", P(1, 0.0 / 0.0) == P(1, 0.0 / 0.0), \" \", P(0, -0.0) == P(0, 0.0))
def Named = interface ( def tag = fn (): string -> ( \"N\" ) )
def Tagged = interface extends Named ( def tag = fn (): string -> ( super.tag() + \"T\" ) )
def C = class (def k: int, step: int = 2) implements Tagged (
    private def n = this.k * step
    def tag = fn (): string -> ( super.tag() + \"C\" + this.n )
    def count = fn (i: int, acc: int): int -> ( if i == 0 then ( acc ) else ( this.count(i - 1, acc + 1) ) )
    var cb = fn (): int -> ( 1 )
) static (
    def make = fn (): mut unique C -> ( this(this.base) )
    def base = 5
)
def c = C.make()
c.cb = fn (): int -> ( 2 )
println(c.tag(), \" \", c.count(100000, 0), \" \", c.cb(), \" \", c.k, \" \", C.base, \" \", c.tag == c.tag)
def Color = enum (
    def RED
    def GRAY
    def GREY = GRAY
)
def Level = enum ( def LOW; def MID ) static ( def ALL = MID )
def Code = enum of int ( def A = 10; def B = A.value * 2 )
println(Color.GREY, \" \", Color.RED < Color.GREY, \" \", Level.ALL.ordinal, \" \", Code.fromValue(20), \" \", Code.valueOf(\"Z\"), \" \", Code.B.compareTo(Code.A))
def o = object ( var hits = 0; def hit = fn mut (): int -> ( this.hits += 1; this.hits ) )
o.hit(); o.hit()
println(o.hits, \" \", \"s\" + P(1, 1.0))
"

#guard (run objectsProgram).1 == "P(x: 3, y: 3.0) P(x: -1, y: -0.0) true false
NTC10 100000 2 5 5 true
GRAY true 1 B null 1
2 sP(x: 1, y: 1.0)
"

/-- The message of the exception a program ends with. -/
def uncaught (src : String) : Option String :=
  match run src with
  | (_, .uncaught m) => some m
  | _ => none

#guard uncaught "def Bad = class () (\n    def a = this.b\n    def b = 1\n)\nBad()"
  == some "Member used before definition: b"
#guard uncaught "def P = record (x: int) ()\nP(1).x = 2" == some "Value members are read-only: x"
#guard uncaught "def C = class (def x: int) ()\nC(1).x = 2" == some "Cannot assign to def member: x"
#guard uncaught "def E = class () ()\nE() + 1" == some "No such member: plus"
#guard uncaught "def E = enum of int ( def A = 1; def B = 0 + 1 )\nE.A"
  == some "Duplicate enum value: 1"

end BabbleFormal.Core.Tests
