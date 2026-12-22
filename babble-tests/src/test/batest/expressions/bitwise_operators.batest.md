# Bitwise operators (BIP051-I0)

## Basic int bitwise and complement

```babble
# skip babblebabble: expects front-end warnings
assert((~0) == -1)
assert((~(-1)) == 0)
assert((~42) == -43)
assert((0 & 255) == 0)
assert((255 & 15) == 15)
assert((240 | 15) == 255)
assert((255 ^ 15) == 240)
assert((12 ^ 10) == 6)
assert((-1 & 255) == 255)
assert((-2 | 1) == -1)
```

```diagnostic
warning[W0011]: Bitwise AND with 0 ('0&255') always evaluates to 0
  --> <input>:4:9
   |
 4 | assert((0 & 255) == 0)
   |         ^^^^^^^ always evaluates to 0
```

## Basic long bitwise and widening

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def a: long = 1L << 40
def b: long = 255L
assert((~0L) == -1L)
assert((~(-1L)) == 0L)
assert(((a | b) & b) == 255L)
assert(((a | b) ^ b) == a)
assert((a | 7) is long)
assert((7 & a) is long)
assert((1 ^ 2L) is long)
```

```diagnostic
warning[W0004]: Redundant type test: long is always long
  --> <input>:7:8
   |
 7 | assert((a | 7) is long)
   |        ^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: long is always long
  --> <input>:8:8
   |
 8 | assert((7 & a) is long)
   |        ^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: long is always long
  --> <input>:9:8
   |
 9 | assert((1 ^ 2L) is long)
   |        ^^^^^^^^^^^^^^^^ always true
```

## Byte and short promote to int

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: type byte
def b: byte = 15
def s: short = 240
assert((~b) is int and (~b) == -16)
assert((b | s) is int and (b | s) == 255)
assert((b & s) is int and (b & s) == 0)
assert((b ^ s) is int and (b ^ s) == 255)
assert((b << 2) is int and (b << 2) == 60)
assert((s >> 4) is int and (s >> 4) == 15)
assert((b >>> 1) is int and (b >>> 1) == 7)
```

```diagnostic
warning[W0004]: Redundant type test: int is always int
  --> <input>:3:8
   |
 3 | assert((~b) is int and (~b) == -16)
   |        ^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:4:8
   |
 4 | assert((b | s) is int and (b | s) == 255)
   |        ^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:5:8
   |
 5 | assert((b & s) is int and (b & s) == 0)
   |        ^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:6:8
   |
 6 | assert((b ^ s) is int and (b ^ s) == 255)
   |        ^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:7:8
   |
 7 | assert((b << 2) is int and (b << 2) == 60)
   |        ^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:8:8
   |
 8 | assert((s >> 4) is int and (s >> 4) == 15)
   |        ^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:9:8
   |
 9 | assert((b >>> 1) is int and (b >>> 1) == 7)
   |        ^^^^^^^^^^^^^^^^ always true
```

## Shifts within bit width

```babble
assert((1 << 0) == 1 and (1 << 31) == -2147483648)
assert((-1 >> 1) == -1 and (-1 >>> 1) == 2147483647 and (-1 >>> 31) == 1)
assert((1L << 63) == -9223372036854775808L)
assert((-1L >>> 1) == 9223372036854775807L and (-1L >> 60) == -1L)
```

## Runtime shift count masking

```babble
def shl = fn (a: int, b: int): int -> (a << b)
def ushr = fn (a: int, b: int): int -> (a >>> b)
def shlL = fn (a: long, b: int): long -> (a << b)
assert(shl(1, 32) == 1 and shl(1, 33) == 2 and ushr(-1, 32) == -1 and shlL(1L, 64) == 1L)
```

## Shift result type depends only on left operand

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def i: int = 1
def l: long = 4L
def r1 = i << l
def r2 = i >> l
def r3 = -1 >>> l
def r4 = l << i
assert(r1 is int and r1 == 16)
assert(r2 is int and r2 == 0)
assert(r3 is int and r3 == 268435455)
assert(r4 is long and r4 == 8L)
```

```diagnostic
warning[W0004]: Redundant type test: int is always int
  --> <input>:7:8
   |
 7 | assert(r1 is int and r1 == 16)
   |        ^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:8:8
   |
 8 | assert(r2 is int and r2 == 0)
   |        ^^^^^^^^^ always true

warning[W0004]: Redundant type test: int is always int
  --> <input>:9:8
   |
 9 | assert(r3 is int and r3 == 268435455)
   |        ^^^^^^^^^ always true

warning[W0004]: Redundant type test: long is always long
  --> <input>:10:8
   |
10 | assert(r4 is long and r4 == 8L)
   |        ^^^^^^^^^^ always true
```

## Non-short-circuiting bool bitwise operators

```babble
var side = 0
def bump = fn io (v: bool): bool -> (side += 1; v)
assert((false & bump(true)) == false and side == 1)
assert((true | bump(false)) == true and side == 2)
assert((true ^ bump(true)) == false and side == 3)
assert((true & true) == true and (false | false) == false and (true ^ false) == true)
```

## Java and C operator precedence

```babble
# skip babblebabble: expects front-end warnings
assert((1 + 2 << 3) == 24)
assert((16 >> 1 + 1) == 4)
assert((1 | 2 ^ 3 & 6) == 1)
assert(((1 | 2) ^ (3 & 6)) == 1)
assert((~1 & 3) == 2)
assert(((1 == 1) & (2 == 2)) == true)
assert(((1 == 2) | (2 == 2)) == true)
assert(((1 == 2) ^ (2 == 2)) == true)
assert(((not false) | false) == true)
assert((1 | 2) == 3 and (3 & 6) == 2)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between '+' and '<<'
  --> <input>:1:9
   |
 1 | assert((1 + 2 << 3) == 24)
   |         ^^^^^ wrap in '(...)' inside '<<'

warning[W0012]: Add explicit parentheses to clarify precedence between '+' and '>>'
  --> <input>:2:15
   |
 2 | assert((16 >> 1 + 1) == 4)
   |               ^^^^^ wrap in '(...)' inside '>>'

warning[W0012]: Add explicit parentheses to clarify precedence between '^' and '|'
  --> <input>:3:13
   |
 3 | assert((1 | 2 ^ 3 & 6) == 1)
   |             ^^^^^^^^^ wrap in '(...)' inside '|'

warning[W0012]: Add explicit parentheses to clarify precedence between '&' and '^'
  --> <input>:3:17
   |
 3 | assert((1 | 2 ^ 3 & 6) == 1)
   |                 ^^^^^ wrap in '(...)' inside '^'
```

## Match OR-pattern coexistence

```babble
# skip interpreter-lean: unsupported: 'match'
def classify = fn (x: int): string -> (
    match x
        case 1 or 2 then ("one-or-two")
        case (1 | 2) then ("three")
        case < 0 or > 10 then ("out")
        else ("mid")
)
assert(classify(1) == "one-or-two")
assert(classify(2) == "one-or-two")
assert(classify(3) == "three")
assert(classify(-5) == "out")
assert(classify(20) == "out")
assert(classify(5) == "mid")
```

## Compound bitwise assignments on locals

```babble
var x: int = 15
x &= 6
assert(x == 6)
x |= 8
assert(x == 14)
x ^= 5
assert(x == 11)
x <<= 2
assert(x == 44)
x >>= 1
assert(x == 22)
x >>>= 1
assert(x == 11)
x <<= 2L
assert(x == 44)
```

## Compound bitwise assignments on long, bool, and fields

```babble
var l: long = 1L
l <<= 40
l |= 7L
l &= 15L
l ^= 5L
l >>= 1
l >>>= 0L
assert(l == 1L)
var f: bool = true
f &= false
f |= true
f ^= true
assert(f == false)
def Box = class (var v: int)
def box = Box(5)
box.v |= 2
box.v <<= 1
assert(box.v == 14)
```

## Overloaded bitwise operator methods

```babble
def B = class (def v: int) (
    def bitNot = fn (): B -> (B(~this.v))
    def bitAnd = fn (o: B): B -> (B(this.v & o.v))
    def bitOr = fn (o: B): B -> (B(this.v | o.v))
    def bitXor = fn (o: B): B -> (B(this.v ^ o.v))
)
def a = B(12)
def b = B(10)
assert((~a).v == -13 and (a & b).v == 8 and (a | b).v == 14 and (a ^ b).v == 6)
var c = B(12)
c &= b
c |= B(1)
c ^= B(3)
assert(c.v == 10)
```

## Overloaded shift operator methods

```babble
def Bits = class (def v: int) (
    def shl = fn (n: int): Bits -> (Bits(this.v << n))
    def shr = fn (n: int): Bits -> (Bits(this.v >> n))
    def ushr = fn (n: int): Bits -> (Bits(this.v >>> n))
)
var a = Bits(12)
assert((a << 2).v == 48 and (a >> 1).v == 6 and (Bits(-1) >>> 28).v == 15)
a <<= 1
a >>= 2
a >>>= 1
assert(a.v == 3)
```

## Union dispatch and pure functions

```babble
def f = fn (x: int, y: int): int -> (((~x) & 255) | ((y << 2) ^ (y >>> 1)))
assert(f(0, 4) == 255)
def dynOps = fn (a: int | long, b: int | long): long -> (
    def r1 = (~a) & b
    def r2 = (a | b) ^ (a << 1)
    def r3 = (a >> 1) | (b >>> 1)
    r1 + r2 + r3
)
assert(dynOps(4, 2) == 19 and dynOps(4L, 2) == 19L)
```

## Union and frozen dispatch on operator methods

```babble
# skip interpreter-lean: stuck: No such name: freeze
def B1 = class (def v: int) (
    def bitNot = fn (): B1 -> (B1(~this.v))
    def bitOr = fn (o: B1): B1 -> (B1(this.v | o.v))
    def shl = fn (n: int): B1 -> (B1(this.v << n))
)
def g = fn (d: shared B1): int -> ((d | B1(4)).v + (~d).v + (d << 3).v)
assert(g(freeze(B1(1))) == 11)
```

## Constant folding and SCCP bounds with bitwise ops

```babble
# skip babblebabble: expects front-end warnings
def mask = fn (x: int): int -> (
    def m = x & 255
    100 // (m + 1)
)
assert(mask(-1) == 0 and mask(0) == 100 and mask(3) == 25)
def folded = (~0 & 255) | (1 << 8) ^ (16 >> 2)
assert(folded == 511)
```

```diagnostic
warning[W0012]: Add explicit parentheses to clarify precedence between '^' and '|'
  --> <input>:6:27
   |
 6 | def folded = (~0 & 255) | (1 << 8) ^ (16 >> 2)
   |                           ^^^^^^^^^^^^^^^^^^^^ wrap in '(...)' inside '|'
```

## MIN_VALUE shifts and complement

```babble
def mi = -2147483648
def ml: long = -9223372036854775807L - 1L
assert((mi >> 31) == -1 and (mi >>> 31) == 1 and (mi << 1) == 0 and (~mi) == 2147483647)
assert((ml >> 63) == -1L and (ml >>> 63) == 1L and (ml << 1) == 0L and (~ml) == 9223372036854775807L)
```

## Non-short-circuiting compound bool ops

```babble
var n = 0
def side = fn io (b: bool): bool -> (n += 1; b)
var bf = false
bf &= side(true)
var bt = true
bt |= side(false)
assert(n == 2 and not bf and bt)
```

## Recursive seeding for bitwise bool and integer ops

```babble
def bl = fn (n: int) -> (if n <= 0 then (true) else (bl(n - 1) & true))
def br = fn (n: int) -> (if n <= 0 then (false) else (true | br(n - 1)))
def il = fn (n: int) -> (if n <= 0 then (7) else (il(n - 1) & 3))
def ir = fn (n: int) -> (if n <= 0 then (1) else (3L ^ ir(n - 1)))
assert(bl(1) and br(1) and il(1) == 3 and ir(1) == 2L)
```

## Recursive seeding for shifts

```babble
def sl = fn (n: int) -> (if n <= 0 then (1) else (sl(n - 1) << 1))
def sr = fn (n: int) -> (if n <= 0 then (1) else (8L >> sr(n - 1)))
assert(sl(3) == 8 and sr(1) == 4L)
```

## Boxed Boolean bitwise and Long shift

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.lang.Boolean.TRUE
def bt = java.lang.Boolean.TRUE
def bf = java.lang.Boolean.FALSE
def lv = java.lang.Long.valueOf(8L)
assert((bt & bf) == false and (bt | bf) == true and (bt ^ bf) == true)
assert((lv >> 1) == 4L and (~lv) == -9L)
```

## Error propagation on left operand of &

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def a = missing & 2
```

```diagnostic
error[E0101]: No such name: missing
  --> <input>:1:9
   |
 1 | def a = missing & 2
   |         ^^^^^^^
```

## Error propagation on left operand of <<

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def a = missing << 2
```

```diagnostic
error[E0101]: No such name: missing
  --> <input>:1:9
   |
 1 | def a = missing << 2
   |         ^^^^^^^
```

## Bitwise bool mixed with int fails

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def a = true & 1
```

```diagnostic
error[E0201]: Not an integer: true
  --> <input>:1:9
   |
 1 | def a = true & 1
   |         ^^^^
```

## Bitwise complement constants in nothrow division and mod

```babble
def divConst = fn nothrow (x: int): int -> (
    def a = x // ~0
    def b = x // ~1
    def c = x % -2
    a + b + c
)
def divLongConst = fn nothrow (x: long): long -> (
    def a = x // 2L
    def b = x // -2L
    def c = x // ~0L
    def d = x % ~1L
    a + b + c + d
)
var m = 10
m //= 3
assert(divConst(10) == -15 and divLongConst(10L) == -10L and m == 3)
```

## Operator method with calling callback effect forwarding

```babble
def Runner = class (def base: int) (
    def plus = fn calling f (f: fn io (): int): int -> (this.base + f())
)
def pureRun = fn (r: Runner): int -> (r + (fn (): int -> (5)))
def ioRun = fn io (r: Runner): int -> (r + (fn io (): int -> (println("hi"); 7)))
assert(pureRun(Runner(10)) == 15)
assert(ioRun(Runner(10)) == 17)
```

```stdout
hi
```

## Operator method with unique parameter consumes unique local and unique param

```babble
def Box = class (var v: int)
def Consumer = class () (
    def bitOr = fn (b: mut unique Box): int -> (b.v)
)
def takeLocal = fn (c: Consumer): int -> (
    def b = Box(42)
    c | b
)
def takeUniqueParam = fn (c: Consumer, b: mut unique Box): int -> (c | b)
assert(takeLocal(Consumer()) == 42 and takeUniqueParam(Consumer(), Box(7)) == 7)
```

## Operator method on interface

```babble
def Combiner = interface (
    def bitAnd: fn (other: int): int
)
def Mask = class (def bits: int) implements Combiner (
    def bitAnd = fn (other: int): int -> (this.bits & other)
)
def runIface = fn (c: Combiner, x: int): int -> (c & x)
assert(runIface(Mask(15), 6) == 6)
```

## Overloaded bitwise operator method

```babble
# skip interpreter-lean: unsupported: 'overload'
def PolyOp = class (def base: int) (
    def bitOr = overload (
        fn (n: int): int -> (this.base | n),
        fn (s: string): string -> (s + ":" + this.base)
    )
)
def runPoly = fn (p: PolyOp): string -> ((p | "k") + ":" + (p | 4))
assert(runPoly(PolyOp(3)) == "k:3:7")
```

## Operator method with mut receiver and non-borrowed arg

```babble
# skip interpreter-lean: unsupported: 'list'
def Bucket = class () (
    def items: mut list of int = list()
    def plus = fn mut (xs: shared list of int): Bucket -> (
        for x in xs do (this.items.add(x))
        this
    )
)
def run = fn (): int -> (
    def b = Bucket()
    def a = list(1, 2)
    def r = b + freeze(move(a))
    r.items.size()
)
assert(run() == 2)
```

## Bitwise complement and negated int patterns in match

```babble
# skip interpreter-lean: unsupported: 'match'
def matchInt = fn (x: int, k: int): int -> (
    match x
        case ~0 then (1)
        case ~1 then (2)
        case -(3) then (3)
        case ~k then (4)
        case -k then (5)
        else (0)
)
assert(matchInt(-1, 9) == 1 and matchInt(-2, 9) == 2 and matchInt(-3, 9) == 3)
assert(matchInt(-10, 9) == 4 and matchInt(-9, 9) == 5)
```

## Bitwise complement and negated long patterns in match

```babble
# skip interpreter-lean: unsupported: 'match'
def matchLong = fn (x: long): int -> (
    match x
        case ~0L then (1)
        case -(2L) then (2)
        else (0)
)
assert(matchLong(-1L) == 1 and matchLong(-2L) == 2)
```

## Negated float and double patterns in match

```babble
# skip interpreter-lean: unsupported: float literal
def mf = fn (x: float): int -> (
    match x
        case -(1.5f) then (1)
        else (0)
)
def md = fn (x: double): int -> (
    match x
        case -(2.5) then (1)
        else (0)
)
assert(mf(-1.5f) == 1 and md(-2.5) == 1)
```

## Negated parenthesized and non-constant divisors in nothrow check

```babble
def f = fn nothrow (x: int): int -> (
    def a = x // -(2)
    def b = x // ~(1)
    a + b
)
def g = fn (x: int, y: int): int -> (
    def a = x // -y
    def b = x // ~y
    a + b
)
assert(f(10) == -10 and g(10, 2) == -9)
```
