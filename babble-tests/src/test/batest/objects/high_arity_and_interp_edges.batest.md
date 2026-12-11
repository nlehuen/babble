# High-arity non-spec callables, enums, and interpreter edge cases

Covers functions, methods, constructors, and interface bridges with more than eight parameters (non-`$spec` lowering), constant-initialized value enums across primitive types, and interpreter spread/interface/enum paths.

## Spread adaptation on arrays and non-nominal elements

```babble
;; skip interpreter-lean: unsupported: 'array'
def Pt = class (def x: int) ()
def takeAny = fn (xs: array of any): int -> (xs.size())
def takePt = fn (xs: array of Pt): int -> (xs.size() + xs.get(0).x)
def arr: array of Pt = (array of Pt).of(Pt(7), Pt(9))
assert(takeAny(...list.of(1, "a")) == 2 and takePt(...arr) == 9)
```

## Implementing prelude Closer and shadowing Send

```babble
;; skip interpreter-lean: stuck: No such name: Closer
def Send = interface (
    def tag: fn (): string
)
def Res = class () implements Closer, Send (
    var closed = false
    def close = fn mut (): null -> (this.closed = true; null)
    def tag = fn (): string -> ("ok")
)
def r = Res()
def c: mut Closer = r
c.close()
assert(r.closed and r.tag() == "ok")
```

## Enum bare-ident initializer and selector initializer

```babble
def Box = class (def v: int) ()
def b = Box(10)
def BASE = 3
def E = enum of int (
    def A = BASE
    def B = A
    def C = b.v
)
assert(E.A.value == 3 and E.B == E.A and E.C.value == 10)
```

## Constant-initialized value enums for byte, short, and long

```babble
;; skip interpreter-lean: unsupported: type byte
def Eb = enum of byte (def A = byte(1); def B = byte(2))
def Es = enum of short (def A = short(3); def B = short(4))
def El = enum of long (def A = 10L; def B = 20L)
assert(Eb.B.value == byte(2) and Es.A.value == short(3) and El.B.value == 20L)
```

## Constant-initialized value enums for char, bool, and nullable int

```babble
;; skip interpreter-lean: unsupported: char literal
def Ec = enum of char (def A = 'a'; def B = 'z')
def Ebool = enum of bool (def T = true; def F = false)
def En = enum of int? (def N = null; def V = 5)
assert(Ec.B.value == 'z' and Ebool.T.value and not Ebool.F.value and En.N.value == null and En.V.value == 5)
```

## High-arity function with defaults and keyword-only widening

```babble
;; skip interpreter-lean: unsupported: keyword-only parameters
def sum9 = fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, i: int = 9): int -> (
    a + b + c + d + e + f + g + h + i
)
def kw9 = fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, ..., k: long = 10L): long -> (
    a + b + c + d + e + f + g + h + k
)
assert(sum9(1, 2, 3, 4, 5, 6, 7, 8) == 45 and kw9(1, 2, 3, 4, 5, 6, 7, 8, k: 5) == 41L)
```

## High-arity function with rest parameter

```babble
;; skip interpreter-lean: unsupported: variadic parameters
def rest9 = fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, r: int...): int -> (
    var n = a + b + c + d + e + f + g + h
    for x in r then (n += x)
    n
)
assert(rest9(1, 2, 3, 4, 5, 6, 7, 8, 9, 10) == 55)
```

## High-arity constructor and interface bridge

```babble
;; skip verifier-lean: outside the fragment: default arguments
def I9 = interface (def f: fn (int, int, int, int, int, int, int, int, int): int)
def C9 = class (_: int, _: int, _: int, _: int, _: int, _: int, _: int, _: int, def i: int = 9) implements I9 (
    def f = fn (a: int, _: int, _: int, _: int, _: int, _: int, _: int, _: int, i: int): int -> (a + i + this.i)
)
def itf: I9 = C9(1, 2, 3, 4, 5, 6, 7, 8)
assert(itf.f(1, 1, 1, 1, 1, 1, 1, 1, 2) == 12)
```

## High-arity class method with rest parameter

```babble
;; skip interpreter-lean: unsupported: variadic parameters
def M9 = class () (
    def restM = fn (a: int, b: int, c: int, d: int, e: int, f: int, g: int, h: int, r: int...): int -> (
        var n = a + b
        for x in r then (n += x)
        n
    )
)
assert(M9().restM(2, 3, 0, 0, 0, 0, 0, 0, 7, 8) == 20)
```
