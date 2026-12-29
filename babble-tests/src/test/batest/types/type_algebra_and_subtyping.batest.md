# Type algebra, function subtyping, array variance, castability, and normalization

References: `BIP008` (typing), `BIP022` (intersections), `BIP026` (overloads), `analysis.TypeAlgebra`, `analysis.Type`.

```babble
# babble preamble
def IA = interface (def x: fn (): int)
def IB = interface extends IA ()
def IC = interface (def y: fn (): int)
def Box = class (def v: int)
def Impl = record (v: int) implements IB, IC (
    def x = fn (): int -> ( this.v )
    def y = fn (): int -> ( this.v + 1 )
)
def Other = record (v: int)
def MyRun = class () implements java.lang.Runnable (
    def run = fn () -> ( null )
)
def ImmRec = record (v: int) implements IA (
    def x = fn (): int -> ( this.v )
)
def passInt = fn (x: int): int -> ( x )
def passStr = fn (s: string): string -> ( s )
```

```skip
babblebabble: uses Java classes; expects an error outside the portable checker's scope
interpreter-lean: expects a front-end error; unsupported: Java interfaces
```

## Polymorphic function literal instantiates to monomorphic target with bound

```babble
# skip wasm: not portable: java.lang.Runnable
def f: fn (Impl): Impl = fn of (T: IA) (v: T): T -> ( v )
def g: fn (int): int = fn of T (v: T): T -> ( v )
assert(f(Impl(3)).v == 3 and g(9) == 9)
```

## Polymorphic function literal rejected when monomorphic target violates bound

```babble
def f: fn (Other): Other = fn of (T: IA) (v: T): T -> ( v )
```

```diagnostic
error[E0201]: Type error: expected (p0: Other): Other, got fn of (T: IA) (v: T): T
  --> <input>:18:28
   |
18 | def f: fn (Other): Other = fn of (T: IA) (v: T): T -> ( v )
   |        ----------------- expected type declared here
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Polymorphic function literal rejected when type parameter is unconstrained

```babble
def f: fn (int): int = fn of T (x: int): int -> ( x )
```

```diagnostic
error[E0201]: Type error: expected (p0: int): int, got fn of T (x: int): int
  --> <input>:18:24
   |
18 | def f: fn (int): int = fn of T (x: int): int -> ( x )
   |        ------------- expected type declared here
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Polymorphic function literal rejected on primitive array substitution

```babble
def f: fn (int, fn (any): int): int =
    fn of T (x: T, g: fn (array of T): int): int -> ( 0 )
```

```diagnostic
error[E0306]: Type error: expected (p0: int, p1: (p0: any): int): int, got fn of T (x: T, g: (p0: array of borrowed T): int): int
  --> <input>:19:5
   |
19 |     fn of T (x: T, g: fn (array of T): int): int -> ( 0 )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic target rejects source with fewer keyword-only parameters

```babble
def bad: fn (xs: int..., k: int = ...): int = fn (xs: int...): int -> ( 0 )
```

```diagnostic
error[E0222]: Type error: expected (xs: int..., k: int = ...): int, got (xs: int...): int
  --> <input>:18:47
   |
18 | def bad: fn (xs: int..., k: int = ...): int = fn (xs: int...): int -> ( 0 )
   |                                               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic target rejects required parameter for optional positional parameter

```babble
def bad: fn (a: int = ..., xs: int...): int = fn (a: int, xs: int...): int -> ( a )
```

```diagnostic
error[E0222]: Type error: expected (a: int = ..., xs: int...): int, got (a: int, xs: int...): int
  --> <input>:18:47
   |
18 | def bad: fn (a: int = ..., xs: int...): int = fn (a: int, xs: int...): int -> ( a )
   |                                               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic target rejects required keyword-only for optional keyword-only parameter

```babble
def bad: fn (xs: int..., k: int = ...): int = fn (xs: int..., k: int): int -> ( k )
```

```diagnostic
error[E0222]: Type error: expected (xs: int..., k: int = ...): int, got (xs: int..., k: int): int
  --> <input>:18:47
   |
18 | def bad: fn (xs: int..., k: int = ...): int = fn (xs: int..., k: int): int -> ( k )
   |                                               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic target rejects extra required keyword-only parameter

```babble
def bad: fn (xs: int...): int = fn (xs: int..., k: int): int -> ( k )
```

```diagnostic
error[E0222]: Type error: expected (xs: int...): int, got (xs: int..., k: int): int
  --> <input>:18:33
   |
18 | def bad: fn (xs: int...): int = fn (xs: int..., k: int): int -> ( k )
   |                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic source satisfies non-variadic target when trailing keyword param is optional

```babble
# skip wasm: not portable: java.lang.Runnable
def f: fn (int): int = fn (xs: int..., k: int = 5): int -> ( k )
assert(f(1) == 5)
```

## Variadic source cannot satisfy non-variadic target with keyword-only parameter

```babble
def bad: fn (..., k: int): int = fn (xs: int...): int -> ( 0 )
```

```diagnostic
error[E0222]: Type error: expected (..., k: int): int, got (xs: int...): int
  --> <input>:18:34
   |
18 | def bad: fn (..., k: int): int = fn (xs: int...): int -> ( 0 )
   |                                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic source cannot satisfy non-variadic target with required pre-rest parameter

```babble
def bad: fn (int): int = fn (a: int, b: int, xs: int...): int -> ( a + b )
```

```diagnostic
error[E0222]: Type error: expected (p0: int): int, got (a: int, b: int, xs: int...): int
  --> <input>:18:26
   |
18 | def bad: fn (int): int = fn (a: int, b: int, xs: int...): int -> ( a + b )
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Variadic source cannot satisfy non-variadic target with required trailing keyword

```babble
def bad: fn (int): int = fn (xs: int..., k: int): int -> ( k )
```

```diagnostic
error[E0222]: Type error: expected (p0: int): int, got (xs: int..., k: int): int
  --> <input>:18:26
   |
18 | def bad: fn (int): int = fn (xs: int..., k: int): int -> ( k )
   |                          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Single wide function satisfies overload type

```babble
# skip wasm: not portable: java.lang.Runnable
def wide: overload (fn (int): any, fn (string): any) = fn (x: any): any -> ( x )
assert(wide(1) == 1 and wide("a") == "a")
```

## Function fails overload type when one required signature mismatches

```babble
def bad: overload (fn (int): int, fn (string): string) = fn (x: any): int -> ( 0 )
```

```diagnostic
error[E0221]: Type error: expected overload (fn (p0: int): int, fn (p0: string): string), got (x: any): int
  --> <input>:18:58
   |
18 | def bad: overload (fn (int): int, fn (string): string) = fn (x: any): int -> ( 0 )
   |                                                          ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Non-callable value fails overload type

```babble
def bad: overload (fn (int): int, fn (string): string) = 42
```

```diagnostic
error[E0221]: Type error: expected overload (fn (p0: int): int, fn (p0: string): string), got int
  --> <input>:18:58
   |
18 | def bad: overload (fn (int): int, fn (string): string) = 42
   |                                                          ^^
```

## Overload set fails Java SAM when no alternative matches

```babble
def ov = overload (passInt, passStr)
def bad: java.lang.Runnable = ov
```

```diagnostic
error[E0221]: Type error: expected java.lang.Runnable, got overload (fn (x: int): int, fn (s: string): string)
  --> <input>:19:31
   |
19 | def bad: java.lang.Runnable = ov
   |                               ^^
```

## Overload set fails wider overload type when an alternative is missing

```babble
def ov = overload (passInt, passStr)
def bad: overload (fn (int): int, fn (bool): bool) = ov
```

```diagnostic
error[E0221]: Type error: expected overload (fn (p0: int): int, fn (p0: bool): bool), got overload (fn (x: int): int, fn (s: string): string)
  --> <input>:19:54
   |
19 | def bad: overload (fn (int): int, fn (bool): bool) = ov
   |                                                      ^^
```

## Covariant JVM reference arrays for Babble and Java interfaces

```babble
# skip wasm: not portable: array of java.lang.Runnable
def a1: array of IB = (array of Impl).of(Impl(1))
def a2: array of java.lang.Runnable = (array of MyRun).of(MyRun())
def a5: array of java.lang.CharSequence = (array of string).of("hi")
def c: java.lang.Cloneable = a1
def s: java.io.Serializable = a1
assert(a1.size() == 1 and a2.size() == 1 and a5.size() == 1 and not same(c, null) and not same(s, null))
```

## Covariant nested primitive arrays assignable to Cloneable and Serializable arrays

```babble
# skip wasm: not portable: array of java.lang.Cloneable
def a3: array of java.lang.Cloneable = (array of (array of int)).of(array.of(1))
def a4: array of java.io.Serializable = (array of (array of int)).of(array.of(2))
assert(a3.size() == 1 and a4.size() == 1)
```

## Mutable non-null array is not assignable to nullable array

```babble
def a = (array of string).of("x")
def b: mut array of string? = a
```

```diagnostic
error[E0232]: Type error: expected array of string?, got array of (string, 1)
  --> <input>:19:31
   |
19 | def b: mut array of string? = a
   |                               ^
```

## Mutable erased Object array is not assignable to wider array of any

```babble
def a: mut array of (int | string) = (array of (int | string)).of(1, "a")
def b: mut array of any = a
```

```diagnostic
error[E0232]: Type error: expected array of any, got array of (int | string)
  --> <input>:19:27
   |
19 | def b: mut array of any = a
   |                           ^
```

## Nested array of int is not assignable to array of Comparable

```babble
def a = (array of (array of int)).of(array.of(1))
def b: array of (java.lang.Comparable of int) = a
```

```diagnostic
error[E0306]: Type error: expected array of borrowed (java.lang.Comparable(int)), got array of (shared array of int, 1)
  --> <input>:19:49
   |
19 | def b: array of (java.lang.Comparable of int) = a
   |                                                 ^
```

## Array of Babble class not implementing Java interface is rejected

```babble
def a = (array of Other).of(Other(1))
def b: array of java.lang.Runnable = a
```

```diagnostic
error[E0306]: Type error: expected array of borrowed java.lang.Runnable, got array of (Other, 1)
  --> <input>:19:38
   |
19 | def b: array of java.lang.Runnable = a
   |                                      ^
```

## Valid casts across interfaces, const shared values, and Java interfaces

```babble
# skip wasm: not portable: java.lang.Runnable
def check = fn (x: IB & IC, r: java.lang.Runnable, fa: shared any, imm: ImmRec, run: bool): bool -> (
    def c1 = x as IA
    def c3 = fa as int
    def c4 = imm as shared IA
    if run then ( discard(r as IA) )
    c1.x() == 2 and c3 == 1 and c4.x() == 2
)
assert(check(Impl(2), MyRun(), 1 as any, ImmRec(2), false))
```

```diagnostic
warning[W0004]: Redundant cast: IA
  --> <input>:19:14
   |
19 |     def c1 = x as IA
   |              ^^^^^^^

warning[W0004]: Redundant cast: any
  --> <input>:25:32
   |
25 | assert(check(Impl(2), MyRun(), 1 as any, ImmRec(2), false))
   |                                ^^^^^^^^
```

## Valid casts across erased union arrays and non-final Java classes

```babble
# skip wasm: not portable: java.util.ArrayList
def check = fn (u: array of (int | string), j: java.util.AbstractList of any?): bool -> (
    def c5 = u as array of (string | bool)
    def c6 = j as java.io.Serializable
    c5.size() == 1 and not same(c6, null)
)
def al = java.util.ArrayList of any?()
def arr: array of (int | string) = (array of (int | string)).of("k")
assert(check(arr, al))
```

```diagnostic
warning[W0003]: Unchecked cast: array of (string | bool)
  --> <input>:19:14
   |
19 |     def c5 = u as array of (string | bool)
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Final Java class cannot cast to unrelated interface

```babble
def f = fn (s: string) -> ( s as java.lang.Runnable )
```

```diagnostic
error[E0233]: Type error: expected java.lang.Runnable, got string
  --> <input>:18:29
   |
18 | def f = fn (s: string) -> ( s as java.lang.Runnable )
   |                             ^
```

## Primitive array cannot cast to different primitive array

```babble
def f = fn (a: array of int) -> ( a as array of double )
```

```diagnostic
error[E0232]: Type error: expected array of double, got array of int
  --> <input>:18:35
   |
18 | def f = fn (a: array of int) -> ( a as array of double )
   |                                   ^
```

## Babble interface cannot cast to unrelated final Java class

```babble
def f = fn (x: IA) -> ( x as java.lang.StringBuilder )
```

```diagnostic
error[E0233]: Type error: expected java.lang.StringBuilder, got IA
  --> <input>:18:25
   |
18 | def f = fn (x: IA) -> ( x as java.lang.StringBuilder )
   |                         ^
```

## Mutable any cannot cast to const shared mutable class

```babble
def MBox = class (var v: int)
def f = fn (x: mut any) -> ( x as shared MBox )
```

```diagnostic
error[E0306]: Cannot cast mut borrowed to const shared
  --> <input>:19:30
   |
19 | def f = fn (x: mut any) -> ( x as shared MBox )
   |                              ^^^^^^^^^^^^^^^^
```

## Function cannot cast to intersection of two Java interfaces

```babble
def f = fn () -> ( (fn (x: int): int -> ( x )) as (java.lang.Runnable & java.io.Serializable) )
```

```diagnostic
error[E0233]: Type error: expected java.lang.Runnable & java.io.Serializable, got (x: int): int
  --> <input>:18:20
   |
18 | def f = fn () -> ( (fn (x: int): int -> ( x )) as (java.lang.Runnable & java.io.Serializable) )
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Reassigning pure function to io and shared merges signatures

```babble
# skip wasm: not portable: java.lang.Runnable
var f = fn (x: Box): int -> ( x.v )
f = fn io (x: Box): int -> ( x.v + 1 )
var g = fn (x: Box): int -> ( x.v )
g = fn (x: shared Box): int -> ( x.v + 2 )
assert(f(Box(1)) == 2 and g(Box(1)) == 3)
```

## Joining calling-forwarded functions across if branches merges signatures

```babble
# skip wasm: not portable: java.lang.Runnable
def h = fn (b: bool) -> (
    if b then ( fn calling cb (cb: fn (): int): int -> ( cb() ) )
    else ( fn calling cb (cb: fn (): int): int -> ( cb() + 1 ) )
)
assert(h(false)(fn (): int -> ( 4 )) == 5)
```

## Reassignment widening to nullable and joining byte, short, and int

```babble
# skip wasm: not portable: java.lang.Runnable
def w = fn (b: bool): int -> (
    var x = 1
    x = if b then ( 2 ) else ( null )
    def s = if b then ( byte(1) ) else ( short(2) )
    def i = if b then ( short(2) ) else ( 3 )
    def v = if x != null then ( x ) else ( 0 )
    v + int(s) + i
)
assert(w(true) == 5 and w(false) == 5)
```

## Union normalization with shared capability and any types

```babble
# skip wasm: not portable: java.lang.Runnable
def MBox = class (var v: int)
def f = fn (b: bool, x: shared MBox, y: any, z: shared any) -> (
    def u1: any | MBox = if b then ( y ) else ( x )
    def u2: shared any = if b then ( z ) else ( x )
    assert(not same(u1, null) and not same(u2, null) and x.v == 1)
)
f(true, freeze(MBox(1)), 1, freeze(MBox(2)))
```

## Intersection normalization with duplicates, any, and Java interfaces

```babble
# skip wasm: not portable: java.lang.Runnable
def i1: IA & IA = Impl(1)
def i2: any & any = 1
def i3: java.util.List of int & java.util.Collection of int = list of int(1)
assert(i1.x() == 1 and i2 == 1 and i3.size() == 1)
```

## Function mismatch diagnostics format volatile, keyword-only, and unique return

```babble
def bad: fn (..., k: int): unique Box = fn volatile (..., k: int): unique Box -> ( Box(k) )
```

```diagnostic
error[E0302]: Type error: expected (..., k: int): unique Box, got volatile (..., k: int): unique Box
  --> <input>:18:41
   |
18 | def bad: fn (..., k: int): unique Box = fn volatile (..., k: int): unique Box -> ( Box(k) )
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
