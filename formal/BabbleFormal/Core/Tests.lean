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

end BabbleFormal.Core.Tests
