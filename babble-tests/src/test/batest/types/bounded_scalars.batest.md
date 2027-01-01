# Bounded Scalar Types

Layer 2 surface bounded scalars (`BIP047-I6`, `BIP047-D9`, `BIP047-D10`): `int(> 0)`, `byte(0..<128)`, `char('a'..'z')`, `long(>= 0, != 3)`, unions of disjoint bounded scalars, bound-erasure overload collisions, array default elements, zero-friction widening of `var` bindings, the scalar conversion bound evaluator, and `E0239` for invalid or empty bounds. References: `ScalarBoundParser`, `StaticScalarBounds`, `BoundedScalarAlgebra`, `TypeAlgebra`, `OverloadSolver`, `CollectionCallChecker`.

## Every constraint form accepts its satisfying constants

```babble
def a: int(> 0) = 1
def b: int(>= 0, < 10) = 9
def c: int(<= -1) = -1
def d: int(== 4) = 4
def e: int(!= 0) = -3
def f: int(!= 3..5) = 6
def g: int(0..<100) = 99
def h: long(>= 0, != 3) = 4L
assert(a + b + c + d + e + f + g == 115 and h == 4L)
```

## Byte, short, and char bounds

```babble
# skip interpreter-lean: unsupported: char literal
def b: byte(0..<128) = 127
def s: short(-10..10) = -10
def c: char('a'..'z') = 'q'
assert(int(b) + int(s) == 117 and c == 'q')
```

## Type aliases name bounded scalars

```babble
# skip interpreter-lean: unsupported: 'type'
def Pos = type int(> 0)
def Percent = type int(0..100)
def half = fn (p: Percent): Pos -> (p // 2 + 1)
assert(half(100) == 51 and half(0) == 1)
```

## A constant outside the bound is rejected

```babble
# skip interpreter-lean: expects a front-end error
def x: int(> 0) = 0
```

```diagnostic
error[E0201]: Type error: expected int(> 0), got int
  --> <input>:1:19
   |
 1 | def x: int(> 0) = 0
   |        -------- expected type declared here
   |                   ^
```

## Contradictory constraints are an empty bound

```babble
# skip interpreter-lean: expects a front-end error
def x: int(> 10, < 5) = 7
```

```diagnostic
error[E0239]: Empty scalar bound: int(> 10, < 5)
  --> <input>:1:8
   |
 1 | def x: int(> 10, < 5) = 7
   |        ^^^^^^^^^^^^^^
```

## Bound literals must fit the base scalar

```babble
# skip interpreter-lean: expects a front-end error
def x: byte(0..300) = 1
```

```diagnostic
error[E0239]: Invalid scalar bound: literal 300 is out of range for byte (-128..127)
  --> <input>:1:16
   |
 1 | def x: byte(0..300) = 1
   |                ^^^
```

## Scalar bounds require a discrete scalar

```babble
# skip interpreter-lean: expects a front-end error
def x: float(0..10) = 1.0f
```

```diagnostic
error[E0239]: Scalar bounds require a discrete scalar type (byte, short, char, int, long), got float
  --> <input>:1:8
   |
 1 | def x: float(0..10) = 1.0f
   |        ^^^^^^^^^^^^
```

## Statically empty discrete range literals are rejected

```babble
# skip interpreter-lean: expects a front-end error
def z = 5..<5
```

```diagnostic
error[E0239]: Empty discrete range: 5..<5
  --> <input>:1:9
   |
 1 | def z = 5..<5
   |         ^^^^^
```

## Reversed inclusive range literal is empty

```babble
# skip interpreter-lean: expects a front-end error
def z = 'z'..'a'
```

```diagnostic
error[E0239]: Empty discrete range: 'z'..'a'
  --> <input>:1:9
   |
 1 | def z = 'z'..'a'
   |         ^^^^^^^^
```

## Unconstrained arguments do not satisfy a bounded parameter

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (x)
def g = fn (n: int): int -> (f(n))
```

```diagnostic
error[E0201]: Type error: expected int(> 0), got int
  --> <input>:2:32
   |
 2 | def g = fn (n: int): int -> (f(n))
   |                                ^
```

## Narrowing satisfies a bounded parameter

```babble
def f = fn (x: int(> 0)): int -> (x * 2)
def g = fn (n: int): int -> (if n > 0 then (f(n)) else (0))
assert(g(4) == 8 and g(-4) == 0)
```

## Immutable definitions carry their constant value

```babble
def f = fn (x: int(> 0)): int -> (x)
def n: int = 3
assert(f(n) == 3)
```

## Bounded byte widens to an equally bounded int

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(> 0)): int -> (x)
def b: byte(> 0) = byte(3)
assert(f(b) == 3)
```

## Unbounded byte does not widen to a bounded int

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (x)
def g = fn (b: byte): int -> (f(b))
```

```diagnostic
error[E0201]: Type error: expected int(> 0), got byte
  --> <input>:2:33
   |
 2 | def g = fn (b: byte): int -> (f(b))
   |                                 ^
```

## Narrower bounds are subtypes of wider bounds

```babble
def wide = fn (x: int(0..100)): int -> (x)
def narrow = fn (y: int(10..20)): int -> (wide(y))
assert(narrow(15) == 15)
```

## Wider bounds are not subtypes of narrower bounds

```babble
# skip interpreter-lean: expects a front-end error
def narrow = fn (y: int(10..20)): int -> (y)
def wide = fn (x: int(0..100)): int -> (narrow(x))
```

```diagnostic
error[E0201]: Type error: expected int(10..20), got int(0..100)
  --> <input>:2:48
   |
 2 | def wide = fn (x: int(0..100)): int -> (narrow(x))
   |                                                ^
```

## Disjoint bounded scalars form a union

```babble
# skip interpreter-lean: unsupported: 'type'
def Code = type int(0..9) | int(20..29)
def bucket = fn (c: Code): int -> (if c < 10 then (1) else (2))
assert(bucket(3) == 1 and bucket(25) == 2)
```

## Overloads differing only in scalar bounds collide

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (1)
def g = fn (x: int(< 0)): int -> (2)
def o = overload (f, g)
```

```diagnostic
error[E0108]: Ambiguous overloads of o: o(int) fits fn (x: int(> 0)): int and fn (x: int(< 0)): int
  --> <input>:3:9
   |
 3 | def o = overload (f, g)
   |         ^^^^^^^^^^^^^^^
```

## Arrays of bounded scalars need 0 as default element

```babble
# skip interpreter-lean: expects a front-end error
def a = array of int(> 0) (3)
```

```diagnostic
error[E0122]: No default element: array of int(> 0) does not include 0
  --> <input>:1:9
   |
 1 | def a = array of int(> 0) (3)
   |         ^^^^^^^^^^^^^^^^^^^^^
```

## Arrays of bounded scalars including 0 zero-fill

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int(>= 0) (3)
a.set(1, 7)
assert(a.get(0) == 0 and a.get(1) == 7)
```

## Var bindings widen to the unbounded base type

```babble
def x: int(0..9) = 3
var w = x
w = -5
var v: int = 0
v = x
assert(v + w == -2)
```

## String length is a non-negative int

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def n: int(>= 0) = "hello".length()
assert(n == 5)
```

## Masked expressions satisfy their bound at assignment

```babble
def low = fn (n: int): int(0..255) -> (n & 255)
def m: int(0..9) = 1234 % 10
assert(low(-1) == 255 and low(256) == 0 and m == 4)
```

## Scalar conversions of constants carry their bounds

```babble
# skip interpreter-lean: unsupported: char literal
def b: byte(<= -1) = byte(-100)
def c: char('A'..'Z') = char(65 + 2)
assert(int(b) == -100 and c == 'C')
```

## Bitwise and shift expressions satisfy their bounds

```babble
def ops = fn (n: int): int -> (
    def a: int(0..15) = n & 15
    def b: int(0..31) = a ^ 16
    def c: int(0..60) = a << 2
    def d: int(0..7) = a >> 1
    def e: int(-16..-1) = ~a
    def g: int(-15..0) = -a
    def h: int(16..31) = a | 16
    a + b + c + d + e + g + h
)
assert(ops(5) == 58)
```

## Conditional expressions and conversions satisfy their bounds

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def pick = fn (f: bool, n: int): int -> (
    def i: int(1..2) = if f then (1) else (2)
    def j: int(0..3) = if f then (n & 1) else (n & 3)
    def l: long(0..15) = long(n & 15)
    def s: byte(0..15) = byte(n & 15)
    i + j + int(l) + int(s)
)
assert(pick(true, 5) == 12 and pick(false, 7) == 19)
```

## Overloads mixing a bounded scalar and another type

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(> 0)): int -> (1)
def g = fn (s: string): int -> (2)
def o = overload (f, g)
assert(o(5) + o("a") == 3)
```

## Overloads mixing a bounded int and a long

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(> 0)): int -> (1)
def g = fn (x: long): int -> (2)
def o = overload (f, g)
assert(o(5) + o(5L) == 3)
```

## Unannotated conditional definitions carry both branch values

```babble
def g = fn (x: int(1..2)): int -> (x * 10)
def h = fn (f: bool): int -> (
    def i = if f then (1) else (2)
    g(i)
)
assert(h(true) == 10 and h(false) == 20)
```

## Overloads with disjoint bounded scalars of different widths

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(> 0)): int -> (1)
def g = fn (x: long(< 0)): int -> (2)
def o = overload (f, g)
assert(o(5) + o(-5L) == 3)
```

## Overloads differing only in char bounds collide

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (c: char('a'..'m')): int -> (1)
def g = fn (c: char('n'..'z')): int -> (2)
def o = overload (f, g)
```

```diagnostic
error[E0108]: Ambiguous overloads of o: o(char) fits fn (c: char('a'..'m')): int and fn (c: char('n'..'z')): int
  --> <input>:3:9
   |
 3 | def o = overload (f, g)
   |         ^^^^^^^^^^^^^^^
```

## Overloads accept a bounded byte argument

```babble
# skip interpreter-lean: unsupported: type byte
def f = fn (x: byte(> 0)): int -> (1)
def g = fn (s: string): int -> (2)
def o = overload (f, g)
def b: byte(> 0) = byte(4)
assert(o(b) + o("z") == 3)
```

## Conversion from double carries no bound

```babble
# skip interpreter-lean: expects a front-end error
def x: int(0..9) = int(2.5)
```

```diagnostic
error[E0201]: Type error: expected int(0..9), got int
  --> <input>:1:20
   |
 1 | def x: int(0..9) = int(2.5)
   |        --------- expected type declared here
   |                    ^^^^^^^^
```

## Chained conditional definitions carry every branch value

```babble
def g = fn (x: int(1..3)): int -> (x)
def h = fn (n: int): int -> (
    def i = if n < 0 then (1) else if n == 0 then (2) else (3)
    g(i)
)
assert(h(-5) == 1 and h(0) == 2 and h(9) == 3)
```

## Overloads widen an int argument to a bounded long

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: long(> 0L)): int -> (1)
def g = fn (s: string): int -> (2)
def o = overload (f, g)
assert(o(5) + o(5L) + o("a") == 4)
```

## Collection literals take bounded element hints

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def xs: list of int(> 0) = list(1, 2, 3)
def ys = list of int(0..9)(4, 5)
def zs: set of int(0..9) = set(1, 2)
assert(xs.size() + ys.size() + zs.size() == 7)
```

## Bounded operands mix with long arithmetic

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(0..9)): long -> (long(x) & 255L)
def g = fn (x: long(0L..9L)): long -> (x << 2)
def h = fn (x: int(0..9)): long -> (x * 1000000L)
assert(f(3) + g(3L) == 15L and h(9) == 9000000L)
```

## Out-of-range equality on a bounded int is false

```babble
def f = fn (x: int(0..9)): bool -> (x == 300)
assert(not f(3))
```

## Out-of-range equality on a bounded byte is reported

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (b: byte(0..9)): bool -> (b == 300)
```

```diagnostic
error[E0238]: Out-of-range comparison: byte(0..9) (range -128..127) compared with 300 using '==' is always false
  --> <input>:1:38
   |
 1 | def f = fn (b: byte(0..9)): bool -> (b == 300)
   |                                      ^^^^^^^^ 'byte(0..9)' is always in -128..127 (always false)
```

## A string argument does not satisfy a bounded parameter

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (x)
f("a")
```

```diagnostic
error[E0201]: Type error: expected int(> 0), got string
  --> <input>:2:3
   |
 2 | f("a")
   |   ^^^
```

## A default argument outside its parameter's bounds is rejected

```babble
# skip interpreter-lean: expects a front-end error
def build = fn (gridRadius: int(0..10) = 11): int -> (gridRadius)
build(3)
```

```diagnostic
error[E0201]: Type error: expected int(0..10), got int
  --> <input>:1:42
   |
 1 | def build = fn (gridRadius: int(0..10) = 11): int -> (gridRadius)
   |                                          ^^
```

## A constructor default outside its parameter's bounds is rejected

```babble
# skip interpreter-lean: expects a front-end error
def Grid = class (radius: int(0..10)? = -1) ()
Grid(3)
```

```diagnostic
error[E0201]: Type error: expected int(0..10)?, got int
  --> <input>:1:41
   |
 1 | def Grid = class (radius: int(0..10)? = -1) ()
   |                                         ^^
```

## A default argument of another type is rejected

```babble
# skip interpreter-lean: expects a front-end error
def twice = fn (n: int = "2"): int -> (n * 2)
twice(3)
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:1:26
   |
 1 | def twice = fn (n: int = "2"): int -> (n * 2)
   |                          ^^^
```

## Bounded default arguments that fit their parameter are accepted

```babble
# skip verifier-lean: outside the fragment: default arguments that name other variables
def LIMIT: int(0..10) = 10
def f = fn (a: int(0..10) = 10, b: int(0..10)? = null, c: int(0..10) = LIMIT, d: int(0..10) = 5 + 4): int -> (a + (b otherwise 0) + c + d)
def Box = class (def size: int(> 0) = 1, def name: string? = null) ()
assert(f() == 29 and f(b: 1) == 30)
assert(Box().size == 1 and Box().name == null)
```

## Default arguments that widen or take their parameter's type are accepted

```babble
# skip interpreter-lean: unsupported: type byte
def g = fn (a: byte = 1, b: byte = 0xFF, c: long = 2, d: double = 3): double -> (a + b + c + d)
def h = fn of T (x: T, orElse: T? = null, xs: list of int = list(), k: fn (int): int = fn (n) -> (n + 1)): int -> (k(xs.size()))
assert(g() == 5.0)
assert(h("a") == 1)
```

## Modulo and masking bound a value about which nothing is known

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def next = fn (x: int): int -> (x * 31 + 7)
def percent = fn (x: double): int(0..<100) -> (int(x) % 100)
def bucket = fn (x: int): int(0..<8) -> (next(x) % 8)
def lowByte = fn (x: int): int(0..255) -> (next(x) & 0xFF)
assert(percent(-1.0) == 99 and bucket(-3) == 2 and lowByte(-3) == 170)
```

## Masking with a negative number does not bound the result

```babble
# skip interpreter-lean: expects a front-end error
def next = fn (x: int): int -> (x * 31 + 7)
def f = fn (x: int): int(>= 0) -> (next(x) & -2)
```

```diagnostic
error[E0201]: Type error: expected int(>= 0), got int
  --> <input>:2:36
   |
 2 | def f = fn (x: int): int(>= 0) -> (next(x) & -2)
   |                                    ^^^^^^^^^^^^
```

## Arithmetic on fields follows their bounds

```babble
def Color = record (r: int(0..255), g: int(0..255), b: int(0..255)) (
    def pack = fn (): int(0..0xFFFFFF) -> (this.r << 16 | this.g << 8 | this.b)
)
def redAndGreen = fn (c: Color): int(0..510) -> (c.r + c.g)
assert(Color(1, 2, 3).pack() == 0x010203 and redAndGreen(Color(255, 255, 0)) == 510)
```

## A checked sum can be stored back in a bounded field

```babble
def Counter = class () (
    private var n: int(0..3) = 0
    def bump = fn mut (): bool -> (
        def up = this.n + 1
        if up > 3 then (return false)
        this.n = up
        true
    )
)
def c = Counter()
for _ in 0..<3 do (assert(c.bump()))
assert(not c.bump())
```

## Arithmetic on fields that can leave the bounds is rejected

```babble
# skip interpreter-lean: expects a front-end error
def Color = record (r: int(0..255), g: int(0..255))
def f = fn (c: Color): int(0..255) -> (c.r + c.g)
```

```diagnostic
error[E0201]: Type error: expected int(0..255), got int
  --> <input>:2:40
   |
 2 | def f = fn (c: Color): int(0..255) -> (c.r + c.g)
   |                                        ^^^^^^^^^
```

## The last expression of a function uses the bounds of its locals

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def Size = record (w: int(0..9), h: int(0..9))
def sum = fn (s: Size): int(0..18) -> (
    def Size(w, h) = s
    w + h
)
def next = fn (n: int(0..9)): int(1..10) -> (
    def m = n
    m + 1
)
assert(sum(Size(4, 5)) == 9 and next(9) == 10 and next(0) == 1)
```
