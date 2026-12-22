# Numeric, bitwise, literal, precedence, and Unicode bidi checks

References: `BIP066-I2`, `E0005` (`UnicodeDirectionalityCharacters`), `E0237` (`BadShiftAmount`), `E0238` (`ConstantOverflow`), `W0004` (`ComparisonOutOfRange`), `W0008` (`NegativeZeroInt`), `W0009` (`FloatLiteralPrecision`), `W0010` (`IntLongMath`, `DivisionByZero`), `W0011` (`BitwiseAndZero`, `ImpossibleBitmask`, `XorPowerConfusion`), `W0012` (`OperatorPrecedence`), `SyntaxDiagnostics`, `NumericAndBitwiseBugChecker`.

## Unicode bidirectional override character in comment is rejected with E0005

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
# hidden trojan⁦ comment ⁩check
assert(true)
```

<!-- # QUESTIONABLE: Lexical error message embeds 0-based column (1:15) while span header uses 1-based column (1:16) -->

```diagnostic
error[E0005]: Lexical error at line 1:15: bidirectional Unicode control character U+2066 is disallowed (use '\u2066' inside string or char literals)
  --> <input>:1:16
   |
 1 | # hidden trojan⁦ comment ⁩check
   |                ^ bidirectional Unicode control character U+2066
   |
   = help: escape as '\u2066' if intended inside a literal
```

## Out-of-range int shift distance >= 32 reports E0237 with widening help

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x = 1 << 32
println(x)
```

```diagnostic
error[E0237]: Shift distance 32 is out of range 0..31 for 32-bit int '<<' (masked at runtime to 0)
  --> <input>:1:9
   |
 1 | def x = 1 << 32
   |         ^^^^^^^ valid shift distance is 0..31
   |
   = help: widen the left operand to long (e.g. '1L << 32')
```

## Negative and >= 64 long shift distance reports E0237

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def x = 1L >> -1
println(x)
```

```diagnostic
error[E0237]: Shift distance -1 is out of range 0..63 for 64-bit long '>>' (masked at runtime to 63)
  --> <input>:1:9
   |
 1 | def x = 1L >> -1
   |         ^^^^^^^^ valid shift distance is 0..63
```

## Constant 32-bit int multiplication overflow reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def micros = 24 * 60 * 60 * 1000 * 1000
println(micros)
```

```diagnostic
error[E0238]: Constant integer overflow: expression '24*60*60*1000*1000' overflows 32-bit int
  --> <input>:1:14
   |
 1 | def micros = 24 * 60 * 60 * 1000 * 1000
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^ overflows 32-bit int at compile time
   |
   = help: use a long literal suffix ('L') if 64-bit arithmetic was intended
```

## Constant 64-bit long addition overflow reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def over = 9223372036854775807L + 1L
println(over)
```

```diagnostic
error[E0238]: Constant integer overflow: expression '9223372036854775807L+1L' overflows 64-bit long
  --> <input>:1:12
   |
 1 | def over = 9223372036854775807L + 1L
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^ overflows 64-bit long at compile time
```

## Constant subtraction overflow reports E0238 while literally opts out

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def ok = literally (2147483647 + 1)
def bad = -2147483647 - 2
println(ok + bad)
```

```diagnostic
error[E0238]: Constant integer overflow: expression '-2147483647-2' overflows 32-bit int
  --> <input>:2:11
   |
 2 | def bad = -2147483647 - 2
   |           ^^^^^^^^^^^^^^^ overflows 32-bit int at compile time
   |
   = help: use a long literal suffix ('L') if 64-bit arithmetic was intended
```

## Out-of-range equality comparison on byte reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (b: byte): bool -> (b == 200)
assert(not bad(byte(1)))
```

```diagnostic
error[E0238]: Out-of-range comparison: byte (range -128..127) compared with 200 using '==' is always false
  --> <input>:1:34
   |
 1 | def bad = fn (b: byte): bool -> (b == 200)
   |                                  ^^^^^^^^ 'byte' is always in -128..127 (always false)
```

## Out-of-range relational comparison on byte reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def check = fn (b: byte): bool -> (b < 200)
assert(check(byte(1)))
```

```diagnostic
error[E0238]: Out-of-range comparison: byte (range -128..127) compared with 200 using '<' is always true
  --> <input>:1:36
   |
 1 | def check = fn (b: byte): bool -> (b < 200)
   |                                    ^^^^^^^ 'byte' is always in -128..127 (always true)
```

## Out-of-range relational comparison on int versus long literal reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def check = fn (n: int): bool -> (5000000000L > n)
assert(check(3))
```

```diagnostic
error[E0238]: Out-of-range comparison: int (range -2147483648..2147483647) compared with 5000000000 using '>' is always true
  --> <input>:1:35
   |
 1 | def check = fn (n: int): bool -> (5000000000L > n)
   |                                   ^^^^^^^^^^^^^^^ 'int' is always in -2147483648..2147483647 (always true)
```

## Negative integer zero emits W0008 while -0.0 stays clean

```babble
# skip babblebabble: expects front-end warnings
def z1 = -0
def z2 = -0L
def fz = -0.0
assert(z1 + z2 == 0L and fz == 0.0)
```

```diagnostic
warning[W0008]: Negative integer zero '-0' is identical to '0' (only floating-point '-0.0' has a negative zero)
  --> <input>:1:10
   |
 1 | def z1 = -0
   |          ^^ integer '-0' equals '0'

warning[W0008]: Negative integer zero '-0L' is identical to '0L' (only floating-point '-0.0' has a negative zero)
  --> <input>:2:10
   |
 2 | def z2 = -0L
   |          ^^^ integer '-0L' equals '0L'
```

## Lowercase l long suffix is rejected as a syntax error

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def a = 23l
println(a)
```

```diagnostic
error[E0004]: Syntax error: unexpected 'l'
  --> <input>:1:11
   |
 1 | def a = 23l
   |           ^ unexpected 'l'
```

## Float and double literals losing precision emit W0009

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: float literal
def f = 1.23456789f
def d = 0.1234567890123456789012345
assert(f > 1.0f and d > 0.1)
```

```diagnostic
warning[W0009]: Floating-point literal loses precision as float: rounds to '1.2345679f'
  --> <input>:1:9
   |
 1 | def f = 1.23456789f
   |         ^^^^^^^^^^^ cannot be represented with this precision in 32-bit float
   |
   = help: write '1.2345679f' (or use a double literal)

warning[W0009]: Floating-point literal loses precision as double: rounds to '0.12345678901234568'
  --> <input>:2:9
   |
 2 | def d = 0.1234567890123456789012345
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^ cannot be represented with this precision in 64-bit double
   |
   = help: write '0.12345678901234568'
```

## 32-bit int arithmetic widened to long emits W0010 unless explicitly widened first

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'long'
def takeLong = fn (v: long): long -> (v)
def check = fn (a: int, b: int): long -> (
    def bad1: long = a + b
    def bad2: long = a * 1000
    def bad3: long = 1 << a
    def ok1: long = long(a) + b
    bad1 + bad2 + bad3 + ok1 + takeLong(a - b)
)
assert(check(2, 3) == 2013L)
```

```diagnostic
warning[W0010]: Expression of type int ('a+b') is evaluated in 32-bit arithmetic before widening to long and may overflow
  --> <input>:3:22
   |
 3 |     def bad1: long = a + b
   |                      ^^^^^ 32-bit int '+' widened to long
   |
   = help: widen an operand first (e.g. 'long(x)' or an 'L' literal suffix), or write 'long(a+b)' if 32-bit wrap-around is intended

warning[W0010]: Expression of type int ('a*1000') is evaluated in 32-bit arithmetic before widening to long and may overflow
  --> <input>:4:22
   |
 4 |     def bad2: long = a * 1000
   |                      ^^^^^^^^ 32-bit int '*' widened to long
   |
   = help: widen an operand first (e.g. 'long(x)' or an 'L' literal suffix), or write 'long(a*1000)' if 32-bit wrap-around is intended

warning[W0010]: Expression of type int ('1<<a') is evaluated in 32-bit arithmetic before widening to long and may overflow
  --> <input>:5:22
   |
 5 |     def bad3: long = 1 << a
   |                      ^^^^^^ 32-bit int '<<' widened to long
   |
   = help: widen an operand first (e.g. 'long(x)' or an 'L' literal suffix), or write 'long(1<<a)' if 32-bit wrap-around is intended

warning[W0010]: Expression of type int ('a-b') is evaluated in 32-bit arithmetic before widening to long and may overflow
  --> <input>:7:41
   |
 7 |     bad1 + bad2 + bad3 + ok1 + takeLong(a - b)
   |                                         ^^^^^ 32-bit int '-' widened to long
   |
   = help: widen an operand first (e.g. 'long(x)' or an 'L' literal suffix), or write 'long(a-b)' if 32-bit wrap-around is intended
```

## Integer floor-division and modulo by constant zero warn

```babble
# skip babblebabble: expects front-end warnings
def divZero = fn (x: int, lx: long): long -> (
    var caught = 0L
    try (caught += x // 0) catch _ (caught += 1L)
    try (caught += lx % 0L) catch _ (caught += 2L)
    caught
)
assert(divZero(5, 9L) == 3L)
```

<!-- # QUESTIONABLE: Division/modulo by zero is misclassified as W0004 (Redundant null check or always-true type test) -->

```diagnostic
warning[W0004]: Division by zero: always throws java.lang.ArithmeticException
  --> <input>:3:20
   |
 3 |     try (caught += x // 0) catch _ (caught += 1L)
   |                    ^^^^^^

warning[W0004]: Modulo by zero: always throws java.lang.ArithmeticException
  --> <input>:4:20
   |
 4 |     try (caught += lx % 0L) catch _ (caught += 2L)
   |                    ^^^^^^^
```

## Bitwise AND with zero and XOR power confusion emit W0011

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'int'
def check = fn (x: int, lx: long): int -> (
    def z = (x & 0) + int(0L & lx)
    def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
    z + p1
)
assert(check(7, 7L) > 0)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('x&0') always evaluates to 0
  --> <input>:2:14
   |
 2 |     def z = (x & 0) + int(0L & lx)
   |              ^^^^^ always evaluates to 0

warning[W0011]: Bitwise AND with 0 ('0L&lx') always evaluates to 0
  --> <input>:2:27
   |
 2 |     def z = (x & 0) + int(0L & lx)
   |                           ^^^^^^^ always evaluates to 0

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '2 ^ 8' evaluates to 10 (use '1 << 8' for powers of 2)
  --> <input>:3:15
   |
 3 |     def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
   |               ^^^^^ bitwise XOR evaluates to 10
   |
   = help: use '1 << 8' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '2 ^ 32' evaluates to 34 (use '1L << 32' for powers of 2)
  --> <input>:3:25
   |
 3 |     def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
   |                         ^^^^^^ bitwise XOR evaluates to 34
   |
   = help: use '1L << 32' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '2 ^ 63' evaluates to 61 (use 'java.lang.Math.pow(2.0, 63)' for powers of 2)
  --> <input>:3:39
   |
 3 |     def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
   |                                       ^^^^^^^ bitwise XOR evaluates to 61
   |
   = help: use 'java.lang.Math.pow(2.0, 63)' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '10 ^ 3' evaluates to 9 (use '1000' for powers of 10)
  --> <input>:3:51
   |
 3 |     def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
   |                                                   ^^^^^^ bitwise XOR evaluates to 9
   |
   = help: use '1000' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '10 ^ 12' evaluates to 6 (use '1000000000000L' for powers of 10)
  --> <input>:3:62
   |
 3 |     def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
   |                                                              ^^^^^^^ bitwise XOR evaluates to 6
   |
   = help: use '1000000000000L' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '10 ^ 20' evaluates to 30 (use '1e20' for powers of 10)
  --> <input>:3:77
   |
 3 |     def p1 = (2 ^ 8) + (2 ^ 32) + int(2L ^ 63) + (10 ^ 3) + (10 ^ 12) + int(10L ^ 20)
   |                                                                             ^^^^^^^^ bitwise XOR evaluates to 30
   |
   = help: use '1e20' for exponentiation
```

## Impossible bitmask equality comparison emits W0011

```babble
# skip babblebabble: expects front-end warnings
def bad = fn (x: int): bool -> ((x & 15) == 16)
assert(not bad(7))
```

```diagnostic
warning[W0011]: Impossible bitmask comparison: (x & 15) can never equal 16 (always false for '==')
  --> <input>:1:33
   |
 1 | def bad = fn (x: int): bool -> ((x & 15) == 16)
   |                                 ^^^^^^^^^^^^^^ bitmask excludes bits required by 16
```

## Unparenthesized mixed boolean, bitwise, and shift/additive precedence emits W0012

```babble
# skip babblebabble: expects front-end warnings
def check = fn (a: bool, b: bool, c: bool, x: int): int -> (
    def l = if a and b or c then (1) else (0)
    def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
    l + bw
)
assert(check(true, false, true, 3) > 0)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between 'and' and 'or'
  --> <input>:2:16
   |
 2 |     def l = if a and b or c then (1) else (0)
   |                ^^^^^^^ wrap in '(...)' inside 'or'

warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '|'
  --> <input>:3:15
   |
 3 |     def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
   |               ^^^^^ wrap in '(...)' inside '|'

warning[W0012]: Add explicit parentheses to clarify precedence between '^' and '|'
  --> <input>:3:29
   |
 3 |     def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
   |                             ^^^^^ wrap in '(...)' inside '|'

warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '^'
  --> <input>:3:43
   |
 3 |     def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
   |                                           ^^^^^ wrap in '(...)' inside '^'

warning[W0012]: Add explicit parentheses to clarify precedence between '+' and '<<'
  --> <input>:3:57
   |
 3 |     def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
   |                                                         ^^^^^ wrap in '(...)' inside '<<'

warning[W0012]: Add explicit parentheses to clarify precedence between '-' and '>>'
  --> <input>:3:72
   |
 3 |     def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
   |                                                                        ^^^^^ wrap in '(...)' inside '>>'

warning[W0012]: Add explicit parentheses to clarify precedence between '+' and '>>>'
  --> <input>:3:87
   |
 3 |     def bw = (x & 1 | 2) + (x ^ 3 | 4) + (x & 5 ^ 6) + (x + 1 << 2) + (x - 1 >> 1) + (x + 2 >>> 1)
   |                                                                                       ^^^^^ wrap in '(...)' inside '>>>'
```

## Constant int overflow across bitwise, shift, unary, floor-div, and mod subexpressions reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = ((1 << 29) | (16 >> 1) | (32 >>> 1) | (~0 & 3) | (7 ^ 2) + (-1) + (10 // 3) + (9 % 4)) * 8
println(bad)
```

```diagnostic
error[E0238]: Constant integer overflow: expression '((1<<29)|(16>>1)|(32>>>1)|(~0&3)|(7^2)+(-1)+(10//3)+(9%4))*8' overflows 32-bit int
  --> <input>:1:11
   |
 1 | def bad = ((1 << 29) | (16 >> 1) | (32 >>> 1) | (~0 & 3) | (7 ^ 2) + (-1) + (10 // 3) + (9 % 4)) * 8
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ overflows 32-bit int at compile time
   |
   = help: use a long literal suffix ('L') if 64-bit arithmetic was intended
```

## Constant long overflow across bitwise, shift, and unary subexpressions reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def badL = ((1L << 61) | (16L >> 1) | (32L >>> 1) | (~0L & 3L) + (-1L)) * 8L
println(badL)
```

```diagnostic
error[E0238]: Constant integer overflow: expression '((1L<<61)|(16L>>1)|(32L>>>1)|(~0L&3L)+(-1L))*8L' overflows 64-bit long
  --> <input>:1:12
   |
 1 | def badL = ((1L << 61) | (16L >> 1) | (32L >>> 1) | (~0L & 3L) + (-1L)) * 8L
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ overflows 64-bit long at compile time
```

## Out-of-range byte and short comparisons across !=, >, <, >=, and <= report E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def chk = fn (b: byte, s: short): bool -> (
    (b != 300) and (b > -200) and (-200 < b) and (300 >= b) and (-40000 <= s)
)
assert(chk(byte(1), short(2)))
```

```diagnostic
error[E0238]: Out-of-range comparison: byte (range -128..127) compared with 300 using '!=' is always true
  --> <input>:2:6
   |
 2 |     (b != 300) and (b > -200) and (-200 < b) and (300 >= b) and (-40000 <= s)
   |      ^^^^^^^^ 'byte' is always in -128..127 (always true)

error[E0238]: Out-of-range comparison: byte (range -128..127) compared with -200 using '>' is always true
  --> <input>:2:21
   |
 2 |     (b != 300) and (b > -200) and (-200 < b) and (300 >= b) and (-40000 <= s)
   |                     ^^^^^^^^ 'byte' is always in -128..127 (always true)

error[E0238]: Out-of-range comparison: byte (range -128..127) compared with -200 using '<' is always true
  --> <input>:2:36
   |
 2 |     (b != 300) and (b > -200) and (-200 < b) and (300 >= b) and (-40000 <= s)
   |                                    ^^^^^^^^ 'byte' is always in -128..127 (always true)

error[E0238]: Out-of-range comparison: byte (range -128..127) compared with 300 using '>=' is always true
  --> <input>:2:51
   |
 2 |     (b != 300) and (b > -200) and (-200 < b) and (300 >= b) and (-40000 <= s)
   |                                                   ^^^^^^^^ 'byte' is always in -128..127 (always true)

error[E0238]: Out-of-range comparison: short (range -32768..32767) compared with -40000 using '<=' is always true
  --> <input>:2:66
   |
 2 |     (b != 300) and (b > -200) and (-200 < b) and (300 >= b) and (-40000 <= s)
   |                                                                  ^^^^^^^^^^^ 'short' is always in -32768..32767 (always true)
```

## Compound XorPower leaves, return int-to-long widening, and mul/floorDiv/mod shift precedence emit warnings

```babble
# skip babblebabble: expects front-end warnings
def mulRet = fn (a: int, b: int): long -> (return a * b)
def prec = fn (x: int): int -> (
    (1 + 2 ^ 16) + (2 ^ 16 + 1) + (x * 2 << 1) + (x // 2 << 1) + (x % 3 << 1)
)
assert(mulRet(2, 3) + prec(5) > 0)
```

```diagnostic
warning[W0010]: Expression of type int ('a*b') is evaluated in 32-bit arithmetic before widening to long and may overflow
  --> <input>:1:51
   |
 1 | def mulRet = fn (a: int, b: int): long -> (return a * b)
   |                                                   ^^^^^ 32-bit int '*' widened to long
   |
   = help: widen an operand first (e.g. 'long(x)' or an 'L' literal suffix), or write 'long(a*b)' if 32-bit wrap-around is intended

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '2 ^ 16' evaluates to 18 (use '1 << 16' for powers of 2)
  --> <input>:3:6
   |
 3 |     (1 + 2 ^ 16) + (2 ^ 16 + 1) + (x * 2 << 1) + (x // 2 << 1) + (x % 3 << 1)
   |      ^^^^^^^^^^ bitwise XOR evaluates to 18
   |
   = help: use '1 << 16' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '2 ^ 16' evaluates to 18 (use '1 << 16' for powers of 2)
  --> <input>:3:21
   |
 3 |     (1 + 2 ^ 16) + (2 ^ 16 + 1) + (x * 2 << 1) + (x // 2 << 1) + (x % 3 << 1)
   |                     ^^^^^^^^^^ bitwise XOR evaluates to 18
   |
   = help: use '1 << 16' for exponentiation

warning[W0012]: Add explicit parentheses to clarify precedence between '*' and '<<'
  --> <input>:3:36
   |
 3 |     (1 + 2 ^ 16) + (2 ^ 16 + 1) + (x * 2 << 1) + (x // 2 << 1) + (x % 3 << 1)
   |                                    ^^^^^ wrap in '(...)' inside '<<'

warning[W0012]: Add explicit parentheses to clarify precedence between '//' and '<<'
  --> <input>:3:51
   |
 3 |     (1 + 2 ^ 16) + (2 ^ 16 + 1) + (x * 2 << 1) + (x // 2 << 1) + (x % 3 << 1)
   |                                                   ^^^^^^ wrap in '(...)' inside '<<'

warning[W0012]: Add explicit parentheses to clarify precedence between '%' and '<<'
  --> <input>:3:67
   |
 3 |     (1 + 2 ^ 16) + (2 ^ 16 + 1) + (x * 2 << 1) + (x // 2 << 1) + (x % 3 << 1)
   |                                                                   ^^^^^ wrap in '(...)' inside '<<'
```

## Constant overflow with Java Short/Byte constants and long XOR reports E0238

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad1 = java.lang.Short.MAX_VALUE + java.lang.Byte.MAX_VALUE + 2147483600
def bad2 = (1L ^ 2L) + 9223372036854775807L
assert(bad1 + bad2 > 0)
```

```diagnostic
error[E0238]: Constant integer overflow: expression '(1L^2L)+9223372036854775807L' overflows 64-bit long
  --> <input>:2:12
   |
 2 | def bad2 = (1L ^ 2L) + 9223372036854775807L
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ overflows 64-bit long at compile time
```

## Long XorPower suggestions and explicit-d double literal precision warnings emit W0011 and W0009

```babble
# skip babblebabble: expects front-end warnings
def p2 = 2L ^ 16
def p10 = 10L ^ 6
def d = 0.12345678901234567890d
assert(p2 + p10 > 0L and d > 0.0)
```

```diagnostic
warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '2 ^ 16' evaluates to 18 (use '1L << 16' for powers of 2)
  --> <input>:1:10
   |
 1 | def p2 = 2L ^ 16
   |          ^^^^^^^ bitwise XOR evaluates to 18
   |
   = help: use '1L << 16' for exponentiation

warning[W0011]: Operator '^' is bitwise XOR, not exponentiation: '10 ^ 6' evaluates to 12 (use '1000000L' for powers of 10)
  --> <input>:2:11
   |
 2 | def p10 = 10L ^ 6
   |           ^^^^^^^ bitwise XOR evaluates to 12
   |
   = help: use '1000000L' for exponentiation

warning[W0009]: Floating-point literal loses precision as double: rounds to '0.12345678901234568d'
  --> <input>:3:9
   |
 3 | def d = 0.12345678901234567890d
   |         ^^^^^^^^^^^^^^^^^^^^^^^ cannot be represented with this precision in 64-bit double
   |
   = help: write '0.12345678901234568d'
```

## Literally guards skip W0008 and W0009

```babble
# skip interpreter-lean: unsupported: float literal
def z = literally (-0)
def f = literally (0.123456789012345f)
def d = literally (0.12345678901234567890123456789)
assert(z == 0 and f > 0.0f and d > 0.0)
```
