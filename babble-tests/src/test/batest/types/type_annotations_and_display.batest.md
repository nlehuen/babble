# Type annotations, runtime is/array checks, structural traversal, and type display

References: `BIP008` (typing), `BIP012` (`of` syntax), `BIP022` (intersections), `analysis.TypeAnnotations`, `analysis.TypeChecker` (`resolveIsTarget`, `isArrayTypeErasedAtRuntime`), `analysis.Type`, `analysis.TypeDisplay`.

```babble
# babble module=arr_mod.ba
export def ArrAlias of T = type array of T
export def BoxArr of T = class (_: array of T)
export def notAType = 42
```

```babble
# babble module=cyc_a.ba
def b = import("cyc_b.ba")
export def A = class (x: b.B)
```

```babble
# babble module=cyc_b.ba
def a = import("cyc_a.ba")
export def B = class (x: a.A)
```

```babble
# babble preamble
def tests = import("org.babblelang.tests")
def IA = interface (def x: fn (): int)
def IB = interface (def y: fn (): int)
def IC = interface (def z: fn (): int)
def Box of T = class (def v: T)
def MutBox of T = class (var v: T)
def ArrT of T = type array of T
def BoxT of T = type Box of T
def IAB = type IA & IB
```

```skip
babblebabble: expects a front-end error; uses Babble's own Java classes; uses Java classes; expects front-end warnings
interpreter-lean: virtual modules
```

## Generic Babble interface extending Java array interface rejects primitive type argument

```babble
def MyArr of T = interface extends tests.JavaClassDemo.ArrayTransformer of T ()
def fail: MyArr? of int = null
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of E
  --> <input>:11:21
   |
11 | def fail: MyArr? of int = null
   |                     ^^^
```

## Generic Babble sub-interface inheriting Babble interface array method rejects primitive argument

```babble
def BaseArr of T = interface ( def data: fn (): array of T )
def SubArr of T = interface extends BaseArr of T ()
def bad: SubArr? of int = null
```

```diagnostic
error[E0306]: Type error: type argument int cannot be a primitive in array of borrowed T
  --> <input>:12:21
   |
12 | def bad: SubArr? of int = null
   |                     ^^^
```

## Imported generic class with array field rejects primitive type argument

```babble
def m = import("arr_mod.ba")
def ok: m.BoxArr? of int? = null
def fail: m.BoxArr? of int = null
```

```diagnostic
error[E0306]: Type error: type argument int cannot be a primitive in array of borrowed T
  --> <input>:12:24
   |
12 | def fail: m.BoxArr? of int = null
   |                        ^^^
```

## Local class alias via def, void, javax package, and raw generic alias is test

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def C = class (def v: int)
def C2 = C
def x: C2 = C(5)
def v: void = null
def ds: javax.sql.DataSource? = null
def b: any = Box(1)
assert(x.v == 5 and v == null and ds == null and (b is BoxT))
```

## Intersection with java.lang.Object and intersection type alias

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def m = (class () implements IA, IB, IC (
    def x = fn (): int -> ( 1 )
    def y = fn (): int -> ( 2 )
    def z = fn (): int -> ( 3 )
))()
def i1: IA & java.lang.Object = m
def i2: IAB & IC = m
assert(i1.x() == 1 and i2.z() == 3)
```

## Type argument on type variable is rejected

```babble
def bad of T = fn (x: T of int) -> ( x )
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 0, got 1
  --> <input>:10:23
   |
10 | def bad of T = fn (x: T of int) -> ( x )
   |                       ^^^^^^^^
```

## Type argument on scalar type is rejected

```babble
def x: int of string = 1
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 0, got 1
  --> <input>:10:8
   |
10 | def x: int of string = 1
   |        ^^^^^^^^^^^^^
```

## Bare array annotation without type argument is rejected

```babble
def x: array = null
```

```diagnostic
error[E0202]: Missing type arguments: array
  --> <input>:10:8
   |
10 | def x: array = null
   |        ^^^^^
```

## Array annotation with two type arguments is rejected

```babble
def x: array of (int, string) = null
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:10:8
   |
10 | def x: array of (int, string) = null
   |        ^^^^^^^^^^^^^^^^^^^^^^
```

## Unknown local type annotation is rejected

```babble
def x: NoSuchType = 1
```

```diagnostic
error[E0203]: Unknown type: NoSuchType
  --> <input>:10:8
   |
10 | def x: NoSuchType = 1
   |        ^^^^^^^^^^
```

## Unknown type through imported Java package is rejected

```babble
def u = import("java.util")
def x: u.NoSuchClass = null
```

```diagnostic
error[E0203]: Unknown type: u.NoSuchClass
  --> <input>:11:8
   |
11 | def x: u.NoSuchClass = null
   |        ^^^^^^^^^^^^^
```

## Unknown type through fully qualified java path is rejected

```babble
def x: java.lang.NoSuchClass = null
```

```diagnostic
error[E0203]: Unknown type: java.lang.NoSuchClass
  --> <input>:10:8
   |
10 | def x: java.lang.NoSuchClass = null
   |        ^^^^^^^^^^^^^^^^^^^^^
```

## Non-type module export used as type annotation is rejected

```babble
def m = import("arr_mod.ba")
def x: m.notAType = 1
```

```diagnostic
error[E0203]: Unknown type: m.notAType
  --> <input>:11:8
   |
11 | def x: m.notAType = 1
   |        ^^^^^^^^^^
```

## Cyclic type parameter bound is rejected

```babble
def bad of (T: T) = fn (x: T): T -> ( x )
```

```diagnostic
error[E0205]: Type error: cyclic bound for type parameter T
  --> <input>:10:16
   |
10 | def bad of (T: T) = fn (x: T): T -> ( x )
   |                ^
```

## Cyclic module import type reference reports missing type

```babble
def a = import("cyc_a.ba")
assert(a != null)
```

<!-- # QUESTIONABLE: Import cycle emits 3 cascading E0120 diagnostics with raw JSR-223 'at line number' text leaked into message -->

```diagnostic
error[E0120]: Missing type: A (import cycle with cyc_a.ba)
  --> cyc_b.ba:2:26
   |
 2 | export def B = class (x: a.A)
   |                          ^^^

error[E0120]: Missing type: A (import cycle with cyc_a.ba) in cyc_b.ba at line number 2 at column number 26
  --> cyc_a.ba:1:9
   |
 1 | def b = import("cyc_b.ba")
   |         ^^^^^^^^^^^^^^^^^^

error[E0120]: Missing type: A (import cycle with cyc_a.ba) in cyc_b.ba at line number 2 at column number 26 in cyc_a.ba at line number 1
  --> <input>:10:9
   |
10 | def a = import("cyc_a.ba")
   |         ^^^^^^^^^^^^^^^^^^
```

## Nested overload type annotation flattens cleanly

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f: overload (overload (fn (int): int, fn (string): string), fn (bool): bool) =
    overload (fn (x: int): int -> ( x ), fn (s: string): string -> ( s ), fn (b: bool): bool -> ( b ))
assert(f(1) == 1 and f("a") == "a" and f(true))
```

## Non-function operand in overload type annotation is rejected

```babble
def f: overload (int, fn (string): string) = null
```

```diagnostic
error[E0201]: Type error: expected function type, got int
  --> <input>:10:18
   |
10 | def f: overload (int, fn (string): string) = null
   |                  ^^^
```

## Ambiguous overload type annotation in class parameter names the parameter

```babble
def C = class (cb: overload (fn (int): int, fn (int): string))
```

```diagnostic
error[E0108]: Ambiguous overloads of cb: cb(int) fits fn (p0: int): int and fn (p0: int): string
  --> <input>:10:20
   |
10 | def C = class (cb: overload (fn (int): int, fn (int): string))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Ambiguous overload type annotation in function type parameter names the parameter

```babble
def f: fn (cb: overload (fn (int): int, fn (int): string)): int = null
```

<!-- # QUESTIONABLE: Unresolved overload(...) in function type annotation cascades into E0201 with malformed signature string -->

```diagnostic
error[E0108]: Ambiguous overloads of cb: cb(int) fits fn (p0: int): int and fn (p0: int): string
  --> <input>:10:16
   |
10 | def f: fn (cb: overload (fn (int): int, fn (int): string)): int = null
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected (cb): int, got null
  --> <input>:10:67
   |
10 | def f: fn (cb: overload (fn (int): int, fn (int): string)): int = null
   |        -------------------------------------------------------- expected type declared here
   |                                                                   ^^^^
```

## Ambiguous overload type annotation in return type uses overload owner name

```babble
def f: fn (): overload (fn (int): int, fn (int): string) = null
```

<!-- # QUESTIONABLE: Unresolved overload(...) in function type annotation cascades into E0201 with malformed signature string -->

```diagnostic
error[E0108]: Ambiguous overloads of overload: overload(int) fits fn (p0: int): int and fn (p0: int): string
  --> <input>:10:15
   |
10 | def f: fn (): overload (fn (int): int, fn (int): string) = null
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected (), got null
  --> <input>:10:60
   |
10 | def f: fn (): overload (fn (int): int, fn (int): string) = null
   |        ------------------------------------------------- expected type declared here
   |                                                            ^^^^
```

## Array aliases in is tests and reified nullable primitive and string arrays

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def m = import("arr_mod.ba")
def a: any = array.of(1)
def aIntN: any = (array of int?).of(1, null)
def aStrN: any = (array of string?).of("a", null)
def aAnyN: any = (array of any?).of(1, null)
assert((a is ArrT of int) and (a is m.ArrAlias of int) and (aIntN is array of int?) and
    (aStrN is array of string?) and (aAnyN is array of any?))
```

```diagnostic
warning[W0004]: Redundant type test: array of int is always array of int
  --> <input>:15:32
   |
15 | assert((a is ArrT of int) and (a is m.ArrAlias of int) and (aIntN is array of int?) and
   |                                ^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Reified nullable Java List and nested nullable string array is checks

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def L = type java.util.List? of any?
def S = type array? of string?
def aListN: any = (array of L).of(list of any?(1))
def a2: any = (array of S).of((array of string?).of("x"))
assert((aListN is array of L) and (a2 is array of S))
```

## Unchecked array warnings for erased Java generic, nested non-null, and generic element arrays

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (x: any): bool -> (
    def a = x is array? of (java.util.List of string)
    def b = x is array? of (array of string)
    def c = if false then ( (x as array of (Box of int)).size() ) else ( 0 )
    a or b or c > 0
)
assert(not f(1))
```

```diagnostic
warning[W0003]: Unchecked cast: (array of (list(string)))?
  --> <input>:11:13
   |
11 |     def a = x is array? of (java.util.List of string)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0003]: Unchecked cast: (array of (array of string))?
  --> <input>:12:13
   |
12 |     def b = x is array? of (array of string)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

warning[W0003]: Unchecked cast: array of (Box(int))
  --> <input>:13:30
   |
13 |     def c = if false then ( (x as array of (Box of int)).size() ) else ( 0 )
   |                              ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Disallowed is void target

```babble
def f = fn (x: any) -> ( x is void )
```

```diagnostic
error[E0201]: Type error: cannot test 'is void'
  --> <input>:10:31
   |
10 | def f = fn (x: any) -> ( x is void )
   |                               ^^^^
```

## Disallowed is with erased generic type alias arguments

```babble
def f = fn (x: any) -> ( x is BoxT of int )
```

```diagnostic
error[E0230]: Cannot test erased type arguments with 'is': use 'is BoxT'
  --> <input>:10:31
   |
10 | def f = fn (x: any) -> ( x is BoxT of int )
   |                               ^^^^^^^^^^^
```

## Disallowed is with capability type

```babble
def f = fn (x: any) -> ( x is shared IA )
```

```diagnostic
error[E0312]: Cannot test capability with 'is'
  --> <input>:10:31
   |
10 | def f = fn (x: any) -> ( x is shared IA )
   |                               ^^^^^^^^^
```

## Disallowed is with mut capability type

```babble
def f = fn (x: any) -> ( x is mut IA )
```

```diagnostic
error[E0312]: Cannot test capability with 'is'
  --> <input>:10:31
   |
10 | def f = fn (x: any) -> ( x is mut IA )
   |                               ^^^^^^
```

## Disallowed is with function type

```babble
def f = fn (x: any) -> ( x is (fn (int): int) )
```

```diagnostic
error[E0230]: Cannot test a function type with 'is'
  --> <input>:10:31
   |
10 | def f = fn (x: any) -> ( x is (fn (int): int) )
   |                               ^^^^^^^^^^^^^^^
```

## Structural type traversal across overload, collection, Java method, and array.of variants

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ov = overload (fn (x: int): int -> ( x ), fn (s: string): string -> ( s ))
def s1 = fn (x) -> ( 1 ); def s2 = fn (x) -> ( 1 ); def s3 = fn (x) -> ( 1 )
def s4 = fn (x) -> ( 1 ); def s5 = fn (x) -> ( 1 )
def r = if false then ( s4(array.of) + s5((array of int).of) ) else ( 0 )
assert(s1(ov) + s2(list of int) + s3(java.lang.Math.abs) + r == 3)
```

## Structural type traversal across class value, module, and Java class variants

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def m = import("arr_mod.ba")
def s6 = fn (x) -> ( 1 ); def s7 = fn (x) -> ( 1 ); def s8 = fn (x) -> ( 1 )
assert(s6(Box) + s7(m) + s8(java.lang.String) == 3)
```

## Generic substitution maps over Box, Map, and Overloaded members

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Gen of (T: IA) = class (def f: Box of T, def mp: map of (string, T)) (
    def ov = overload (fn (x: T): T -> (x), fn (b: bool): bool -> (b))
)
def I = record (v: int) implements IA ( def x = fn (): int -> (this.v) )
def g = Gen of I(Box(I(1)), map of (string, I)(entry("k", I(2))))
assert(g.ov(I(3)).v == 3 and g.ov(true) and g.mp.get("k")!.v == 2 and g.f.v.v == 1)
```

## Generic substitution maps over ArrayOfFactory and JavaMethod members

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Gen of T = class (def al: mut java.util.ArrayList of T) (
    def mkArr = fn () -> ( (array of T).of )
    def mkRaw = fn () -> ( array.of )
    def adder = fn mut shared () -> ( this.al.add )
)
def g = Gen of string(java.util.ArrayList of string())
assert(g.adder()("y") and g.al.size() == 1)
```

## Type formatting for sortedset mismatch

```babble
def x: int = sortedset of int(1)
```

```diagnostic
error[E0201]: Type error: expected int, got sortedset(int)
  --> <input>:10:14
   |
10 | def x: int = sortedset of int(1)
   |        --- expected type declared here
   |              ^^^^^^^^^^^^^^^^^^^
```

## Type formatting for sortedmap mismatch

```babble
def x: int = sortedmap of (string, int)("a", 1)
```

```diagnostic
error[E0201]: Type error: expected int, got sortedmap(string, int)
  --> <input>:10:14
   |
10 | def x: int = sortedmap of (string, int)("a", 1)
   |        --- expected type declared here
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected entry(string, int), got string
  --> <input>:10:41
   |
10 | def x: int = sortedmap of (string, int)("a", 1)
   |                                         ^^^

error[E0201]: Type error: expected entry(string, int), got int
  --> <input>:10:46
   |
10 | def x: int = sortedmap of (string, int)("a", 1)
   |                                              ^
```

## Type formatting for exception mismatch

```babble
def x: int = exception("e")
```

```diagnostic
error[E0201]: Type error: expected int, got exception
  --> <input>:10:14
   |
10 | def x: int = exception("e")
   |        --- expected type declared here
   |              ^^^^^^^^^^^^^^
```

## Type formatting for typed ArrayOfFactory mismatch

```babble
def x: int = (array of int).of
```

```diagnostic
error[E0232]: Type error: expected int, got (array of int).of
  --> <input>:10:14
   |
10 | def x: int = (array of int).of
   |              ^^^^^^^^^^^^^^^^^
```

## Type formatting for CoreCollection constructor mismatch

```babble
def x: int = list of int
```

```diagnostic
error[E0201]: Type error: expected int, got list(int)
  --> <input>:10:14
   |
10 | def x: int = list of int
   |        --- expected type declared here
   |              ^^^^^^^^^^^
```

## Type formatting for Babble ClassValue mismatch

```babble
def x: int = Box of int
```

```diagnostic
error[E0201]: Type error: expected int, got class Box(int)
  --> <input>:10:14
   |
10 | def x: int = Box of int
   |        --- expected type declared here
   |              ^^^^^^^^^^
```

## Type formatting for JavaClassValue mismatch

```babble
def x: int = java.util.ArrayList of int
```

```diagnostic
error[E0201]: Type error: expected int, got class java.util.ArrayList(int)
  --> <input>:10:14
   |
10 | def x: int = java.util.ArrayList of int
   |        --- expected type declared here
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## TypeDisplay renders typed array.of result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
assert((array of int).of(1).size() == 1)
if false then ( (array of int).of ) else ( 1 )
```

## TypeDisplay renders untyped array.of result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
assert(array.of(1).size() == 1)
if false then ( array.of ) else ( 1 )
```

## TypeDisplay renders bare list constructor result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
assert(list(1).size() == 1)
list
```

## TypeDisplay renders typed list constructor result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
assert((list of int)(1).size() == 1)
list of int
```

## TypeDisplay renders union inside intersection result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def m = (class () implements IA, IC (
    def x = fn (): int -> ( 1 )
    def z = fn (): int -> ( 2 )
))()
def v: (IA | IB) & IC = m
assert(v.z() == 2)
v
```

## TypeDisplay renders shared intersection result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def m = (class () implements IA, IB (
    def x = fn (): int -> ( 1 )
    def y = fn (): int -> ( 2 )
))()
def v: shared (IA & IB) = m
assert(v.x() == 1)
v
```

## TypeDisplay renders nullable generic list result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def v: list? of int = null
assert(v == null)
v
```

## TypeDisplay renders function inside union result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def v: (fn (int): int) | string = "a"
assert(v == "a")
v
```

## TypeDisplay renders keyword-only unique return function result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (..., k: int = 1): mut unique MutBox of int -> ( MutBox(k) )
assert(f(k: 2).v == 2)
f
```

## TypeDisplay renders nullable rest parameter function result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (a: int?...): int -> ( var n = 0; for _ in a do ( n += 1 ); n )
assert(f(1, null) == 2)
f
```

## TypeDisplay renders union rest parameter function result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (a: (int | string)...): int -> ( var n = 0; for _ in a do ( n += 1 ); n )
assert(f(1, "a") == 2)
f
```

## TypeDisplay renders intersection rest parameter function result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (a: (IA & IB)...): int -> ( var n = 0; for _ in a do ( n += 1 ); n )
assert(f() == 0)
f
```

## TypeDisplay renders function rest parameter function result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (a: (fn (int): int)...): int -> ( var n = 0; for _ in a do ( n += 1 ); n )
assert(f() == 0)
f
```

## TypeDisplay renders shared rest parameter function result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = fn (a: (shared IA)...): int -> ( var n = 0; for _ in a do ( n += 1 ); n )
assert(f() == 0)
f
```

## TypeDisplay renders single-arg simple Java class list result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def v = list of java.lang.StringBuilder()
assert(v.size() == 0)
v
```

## TypeDisplay renders nested generic list result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def v = list of (list of int)()
assert(v.size() == 0)
v
```

## TypeDisplay renders nullable scalar list result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def v = list of int?()
assert(v.size() == 0)
v
```

## TypeDisplay renders array element list result

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def v = list of (array of int)()
assert(v.size() == 0)
v
```
