# Records: structural equality, hashCode, toString, read-only fields, and invalid modifier error

References: BIP002 (value classes), BIP012-D6 (`record` keyword)

```babble
# babble preamble
def Point = record (x: int, y: double, flag: bool = true)
def AllPrimitives = record (
    b: byte, s: short, i: int, l: long, f: float, d: double, flag: bool, c: char, name: string
) (
    private def hidden = 99
    def sum = fn (): int -> ( this.i + this.hidden )
)
def mkAll = fn (f: float, d: double): AllPrimitives -> (
    AllPrimitives(byte(1), short(2), 3, 4L, f, d, true, 'z', "ok")
)
```

```skip
interpreter-lean: unsupported: char literal; expects a front-end error
```

## Case 1

```babble
def p1 = Point(3, 4.0)
def p2 = Point(3, 4.0)
def p3 = Point(3, 5.0)
assert(string(p1) == "Point(x: 3, y: 4.0, flag: true)")
assert(p1 == p2)
assert(not (p1 == p3))
assert(p1 != p3)
assert(same(p1, p2))
assert(not same(p1, p3))
assert(same(p1, p1))
```

## Case 1b: same() on records with mutable and frozen fields

```babble
def Holder = record (xs: list of int)
def fa = freeze(list(1, 2)); def fb = freeze(list(1, 2))
assert(same(Holder(fa), Holder(fa)) and not same(Holder(fa), Holder(fb)))
assert(same(fa, fa) and not same(fa, fb))
```

## Case 1c: same() on float/double record fields (NaN and -0.0)

```babble
def FloatRec = record (x: double, y: float)
def nan = 0.0 / 0.0; def fnan = float(0.0) / float(0.0)
assert(same(FloatRec(nan, fnan), FloatRec(nan, fnan)))
assert(not same(FloatRec(-0.0, float(0.0)), FloatRec(0.0, float(0.0))))
```

## Case 1d: same() on ranges

```babble
assert(same(1..5, 1..5) and not same(1..5, 1..<6))
assert(same((1..5).step(2), (1..5).step(2)) and not same((1..5).reversed(), 1..5))
assert(same(0.0..1.0, 0.0..1.0) and not same(-0.0..1.0, 0.0..1.0))
assert(same("a".."z", "a".."z") and not same("a".."z", "a"..<"z") and not same("a".."z", 1..5))
assert(not same(byte(1)..byte(5), 1..5))
```

## Case 1e: same() distinguishes different record types and non-record classes

```babble
def A = record (x: int)
def B = record (x: int)
def C = class (def x: int)
assert(not same(A(1), B(1)) and not same(A(1), C(1)) and not same(C(1), C(1)))
assert(not same(A(1), 1) and not same(null, A(1)) and not same(A(1), null) and not same(A(1), 1..5))
```

## Case 1f: nested and generic records wrapping frozen collections keep reference identity

```babble
def Leaf = record (xs: list of int)
def Top = record (l: Leaf)
def Box of T = record (v: T)
def mkT = fn (): Top -> ( Top(Leaf(freeze(list(1)))) )
def mkB = fn (): Box of (list of int) -> ( Box(freeze(list(1))) )
def mkI = fn (): Box of int -> ( Box(1) )
assert(not same(mkT(), mkT()) and not same(mkB(), mkB()) and same(mkI(), mkI()))
```

## Case 1g: immutable Java classes like Optional keep reference identity

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Optional.of
def mkOpt = fn (k: int): java.util.Optional of int -> ( java.util.Optional.of(k) )
assert(not same(mkOpt(1), mkOpt(1)))
```

## Case 2

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Objects.equals
def p1 = Point(3, 4.0)
def p2 = Point(3, 4.0)
assert(java.util.Objects.equals(p1, p2))
assert(java.util.Objects.hashCode(p1) == java.util.Objects.hashCode(p2))
```

## Case 3

```babble
def Pair = record (left: string, right: int)
def a = Pair("k", 1)
def b = Pair("k", 1)
assert(a == b)
assert(a.left == "k")
assert(a.right == 1)
```

## Error: Value members are read-only: x

```babble
# skip babblebabble: reports a different diagnostic
def p = Point(1, 2.0)
p.x = 2
```

```diagnostic
error[E0213]: Value members are read-only: x
  --> <input>:12:1
   |
12 | p.x = 2
   | ^^^^^^^
```

## BIP012-D6: only class and record exist, no modifier keywords before class

```babble
def Bad = final class (x: int) ()
```

```diagnostic
error[E0010]: Syntax error: unexpected 'class'
  --> <input>:11:17
   |
11 | def Bad = final class (x: int) ()
   |                 ^^^^^ expected end of input, ';', or newline
```

## Record with all 8 primitives, private hidden field, and toString

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Objects.toString
def a = mkAll(0.0f / 0.0f, 0.0 / 0.0)
def exp = "AllPrimitives(b: 1, s: 2, i: 3, l: 4, f: NaN, d: NaN, flag: true, c: z, name: ok)"
assert(("" + a) == exp)
assert(java.util.Objects.toString(a) == exp)
assert(a.sum() == 102)
```

## Record floating-point equality: NaN equals NaN and -0.0 differs from 0.0

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Objects.equals
def a = mkAll(0.0f / 0.0f, 0.0 / 0.0)
def b = mkAll(0.0f / 0.0f, 0.0 / 0.0)
def nz = mkAll(0.0f, -0.0)
def pz = mkAll(0.0f, 0.0)
assert(a == b and java.util.Objects.equals(a, b))
assert(java.util.Objects.hashCode(a) == java.util.Objects.hashCode(b))
assert(nz != pz and not java.util.Objects.equals(nz, pz))
```

## Record cross-numeric equality on any field and custom toString override

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def O = java.util.Objects
def Box = record (n: any)
def b1 = Box(1); def b2 = Box(1.0)
assert(b1 == b2 and O.equals(b1, b2) and O.hashCode(b1) == O.hashCode(b2))
def Named = record (x: int) (
    def toString = fn (): string -> ( "Named<" + this.x + ">" )
)
assert(("" + Named(7)) == "Named<7>" and O.toString(Named(7)) == "Named<7>")
```

## Closure-generated record classes have distinct nominal identity

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Objects.equals
def mk = fn (offset: int) -> (
    record (x: int) (
        def tag = fn (): int -> ( this.x + offset )
    )
)
def R1 = mk(1)
def R2 = mk(2)
assert(R1(5) != R2(5))
assert(not java.util.Objects.equals(R1(5), R2(5)))
assert(R1(5).tag() + R2(5).tag() == 13)
```

## Patterns skip a private field with an underscore or an ellipsis

```babble
def Acc = record (id: int, private pin: int) (def ok = fn (p: int): bool -> (this.pin == p))
def a = Acc(7, 42)
def Acc(x, _) = a
def Acc(y, ...) = a
def Acc(pin: _, id: z) = a
assert(x == 7 and y == 7 and z == 7 and a.ok(42))
assert((match a case is Acc(def i, _) then (i)) == 7)
assert((match a case is Acc(pin: def _, id: def i) then (i)) == 7)
```

## Error: a def pattern can't read a private field

```babble
# skip babblebabble: reports a different diagnostic
def Acc = record (id: int, private _pin: int) ()
def a = Acc(7, 42)
def Acc(x, p) = a
def Acc(_pin: q, ...) = a
```

```diagnostic
error[E0211]: _pin is private
  --> <input>:13:12
   |
13 | def Acc(x, p) = a
   |            ^

error[E0211]: _pin is private
  --> <input>:14:9
   |
14 | def Acc(_pin: q, ...) = a
   |         ^^^^^^^
```

## Error: a match pattern can't read or test a private field

```babble
# skip babblebabble: reports a different diagnostic
def Acc = record (id: int, private _pin: int) ()
def f = fn (a: Acc): int -> (
    match a
        case is Acc(_, 42) then (1)
        case is Acc(_pin: def p, ...) then (p)
        else (0)
)
```

```diagnostic
error[E0211]: _pin is private
  --> <input>:14:24
   |
14 |         case is Acc(_, 42) then (1)
   |                        ^^

error[E0211]: _pin is private
  --> <input>:15:21
   |
15 |         case is Acc(_pin: def p, ...) then (p)
   |                     ^^^^^^^^^^^
```

## Error: a record's own method reads its private field through this, not a pattern

```babble
# skip babblebabble: reports a different diagnostic
def Acc = record (id: int, private pin: int) (
    def same = fn (o: Acc): bool -> (
        def Acc(_, p) = o
        p == this.pin
    )
)
```

```diagnostic
error[E0211]: pin is private
  --> <input>:13:20
   |
13 |         def Acc(_, p) = o
   |                    ^
```
