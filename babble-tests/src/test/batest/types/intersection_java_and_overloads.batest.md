# Java intersections, multi-bound TypeVariables, SAM+markers, conflicts, and overload meets

References: BIP022 (D4, D6-D8)

```babble
# babble preamble
def Demo = import("org.babblelang.tests").JavaClassDemo
def dyn = fn (x: any): any -> ( x )
def Shape = interface ( def area: fn (): double )
def Named = interface ( def name: fn (): string )
def Tile = class () implements Shape, Named (
    def area = fn (): double -> ( 1.5 )
    def name = fn (): string -> ( "tile" )
)
def Disk = class () implements Shape ( def area = fn (): double -> ( 3.0 ) )
def MDisk = class (var r: int) implements Shape ( def area = fn (): double -> ( 3.0 ) )
def Note = class () implements Named ( def name = fn (): string -> ( "note" ) )
def SubShape = interface extends Shape ()
def SubTile = class () implements SubShape, Named ( def area = fn (): double -> ( 1.0 ); def name = fn (): string -> ( "s" ) )
```

```skip
babblebabble: uses Java classes; uses Babble's own Java classes; expects a front-end error; expects front-end warnings
interpreter-lean: expects a front-end error; unsupported: 'overload'; unsupported: 'type'; unsupported: 'list'; stuck: No such name: im...
```

## Collections.max translates <T extends Object & Comparable<? super T>>

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def xs: mut shared java.util.List of int = list.of(2, 9, 5)
def ss: mut shared java.util.List of string = list.of("a", "z", "m")
assert(java.util.Collections.max(xs)! + 1 == 10)
assert(java.util.Collections.max(ss) == "z")
```

## Java multi-bound TypeVariables (Number & Comparable, Comparable<? super T>, SAM+markers)

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
assert(Demo.sumAsDoubles(3, 4) == 7.0)
assert(Demo.maxPair("a", "b") == "b")
var count = 0
assert(Demo.runSerializable(fn io () -> ( count += 1 )))
assert(Demo.runSerializableSwapped(fn io () -> ( count += 2 )))
assert(count == 3)
```

## Multi-bound SAM+markers infers unannotated lambda parameter from Consumer<String> & Serializable

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var seen = ""
def res = Demo.acceptSerializable(fn io (s) -> ( seen = s + "!" ), "hi")
assert(seen == "hi!" and res == "hi:true")
```

## Eager SAM+markers across def, Babble param, and return

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def d: java.lang.Runnable & java.io.Serializable = fn () -> ()
def pass = fn (r: java.lang.Runnable & java.io.Serializable): bool -> (
    Demo.isSerializableRunnable(r)
)
def mk = fn (): java.lang.Runnable & java.io.Serializable -> ( fn () -> () )
assert(Demo.isSerializableRunnable(d) and pass(fn () -> ()) and pass(mk()))
```

## Eager SAM+markers in parameter default value

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var hits = 0
def pass = fn io (r: mut shared java.lang.Runnable & java.io.Serializable = fn io () -> ( hits += 10 )): bool -> (
    r.run(); Demo.isSerializableRunnable(r)
)
assert(pass() and hits == 10)
```

## Eager SAM+markers across local assign, as cast, and if join

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var hits = 0
var r: mut shared java.lang.Runnable & java.io.Serializable = fn () -> ()
r = if hits == 0 then ( fn io () -> ( hits += 1 ) ) else ( fn () -> () )
def cR = (fn io () -> ( hits += 2 )) as (java.lang.Runnable & java.io.Serializable)
assert(Demo.isSerializableRunnable(r) and Demo.isSerializableRunnable(cR))
r.run(); cR.run(); assert(hits == 3)
```

## Eager SAM+markers in typed for-loop variable

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var hits = 0
def F = type fn io ()
for x: mut java.lang.Runnable & java.io.Serializable in list of F(fn io () -> ( hits += 4 )) do (
    assert(Demo.isSerializableRunnable(x)); x.run()
)
assert(hits == 4)
```

## Contravariant function-typed parameter entry materializes SAM+markers on arrival

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def check = fn (r: java.lang.Runnable & java.io.Serializable): bool -> ( Demo.isSerializableRunnable(r) )
def adapted: fn (cb: fn ()): bool = check
assert(adapted(fn () -> ()))
```

## Marker interfaces with default methods, override-equivalent SAMs, and Proxy fallback

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var n = 0
def md: mut shared java.lang.Runnable & Demo.MarkerWithDefault = fn io () -> ( n += 1 )
def ss: mut shared java.lang.Runnable & Demo.SameSigRunnable = fn io () -> ( n += 2 )
md.run(); ss.run()
assert(n == 3 and md.markerTag() == 77)
assert(Demo.invokeHiddenSerializable(fn (x: int): int -> ( x * 3 ), 7) == 21)
```

## Dynamic any cast to valid SAM+markers succeeds; multi-SAM intersection fails

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ok = dyn(fn () -> ()) as (java.lang.Runnable & java.io.Serializable)
assert(Demo.isSerializableRunnable(ok))
dyn(fn () -> ()) as (java.lang.Runnable & java.lang.AutoCloseable)
```

```error
Type error: expected java.lang.Runnable & java.lang.AutoCloseable, got function
```

## Error: Not a functional interface: java.lang.Runnable & java.lang.AutoClose...

```babble
def bad: java.lang.Runnable & java.lang.AutoCloseable = fn () -> ()
```

```diagnostic
error[E0201]: Not a functional interface: java.lang.Runnable & java.lang.AutoCloseable
  --> <input>:14:57
   |
14 | def bad: java.lang.Runnable & java.lang.AutoCloseable = fn () -> ()
   |          -------------------------------------------- expected type declared here
   |                                                         ^^^^^^^^^^^
```

## Error: Not a functional interface: Shape & java.lang.Runnable

```babble
def bad: Shape & java.lang.Runnable = fn () -> ()
```

```diagnostic
error[E0201]: Not a functional interface: Shape & java.lang.Runnable
  --> <input>:14:39
   |
14 | def bad: Shape & java.lang.Runnable = fn () -> ()
   |          -------------------------- expected type declared here
   |                                       ^^^^^^^^^^^
```

## Error: Not a functional interface: java.lang.Runnable & java.lang.AutoClose... (2)

```babble
def bad = (fn () -> ()) as (java.lang.Runnable & java.lang.AutoCloseable)
```

```diagnostic
error[E0201]: Not a functional interface: java.lang.Runnable & java.lang.AutoCloseable
  --> <input>:14:11
   |
14 | def bad = (fn () -> ()) as (java.lang.Runnable & java.lang.AutoCloseable)
   |           ^^^^^^^^^^^^^
```

## Java field assignment still requires explicit conversion constructor

```babble
Demo().action = fn () -> ( 1 )
```

```diagnostic
error[E0230]: Cannot assign a function to org.babblelang.tests.JavaClassDemo.action: convert it first, as Runnable(f)
  --> <input>:14:17
   |
14 | Demo().action = fn () -> ( 1 )
   |                 ^^^^^^^^^^^^^^
```

## Java-to-Java covariant agreement (LeftObj & RightStr -> string?)

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f1 = fn io (x: mut shared Demo.LeftObj & Demo.RightStr): string? -> ( x.tag() )
def f2 = fn io (x: mut shared Demo.RightStr & Demo.LeftObj): string? -> ( x.tag() )
assert(not same(f1, null) and not same(f2, null))
```

## Java-to-Java member conflict reports lazily on x.val()

```babble
def bad = fn (x: Demo.LeftInt & Demo.RightStrVal): any? -> ( x.val() )
```

```diagnostic
error[E0233]: Conflicting member val in org.babblelang.tests.JavaClassDemo$LeftInt & org.babblelang.tests.JavaClassDemo$RightStrVal
  --> <input>:14:62
   |
14 | def bad = fn (x: Demo.LeftInt & Demo.RightStrVal): any? -> ( x.val() )
   |                                                              ^^^^^
```

## Babble-to-Java member conflict reports lazily on x.tag()

```babble
def A = interface ( def tag: fn (): int )
def bad = fn (x: A & Demo.RightStr): any? -> ( x.tag() )
```

```diagnostic
error[E0233]: Conflicting member tag in A & org.babblelang.tests.JavaClassDemo$RightStr
  --> <input>:15:48
   |
15 | def bad = fn (x: A & Demo.RightStr): any? -> ( x.tag() )
   |                                                ^^^^^
```

## Compiled `is` with Java and mixed intersections

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def r: any = fn () -> () as (java.lang.Runnable & java.io.Serializable)
assert(r is java.lang.Runnable & java.io.Serializable)
assert(not (Disk() is Shape & java.io.Serializable))
```

```diagnostic
warning[W0004]: Impossible type test: Disk can never be Shape & java.io.Serializable
  --> <input>:16:13
   |
16 | assert(not (Disk() is Shape & java.io.Serializable))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always false
```

## Overload set with Shape & Named meet and union runtime split

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = overload (
    fn (s: Shape): string -> ( "S:" + s.area() ),
    fn (n: Named): string -> ( "N:" + n.name() ),
    fn (x: Shape & Named): string -> ( "SN:" + x.name() )
)
def pick = fn (k: int): Shape | Named -> ( if k == 0 then ( Disk() ) else if k == 1 then ( Note() ) else ( Tile() ) )
assert(f(pick(0)) == "S:3.0" and f(pick(1)) == "N:note" and f(pick(2)) == "SN:tile")
```

## Error: Ambiguous overloads of f: f(Shape & Named) fits fn (s: Shape): int...

```babble
def f = overload ( fn (s: Shape): int -> ( 1 ), fn (n: Named): int -> ( 2 ) )
def x: Shape & Named = Tile()
f(x)
```

```diagnostic
error[E0108]: Ambiguous overloads of f: f(Shape & Named) fits fn (s: Shape): int and fn (n: Named): int
  --> <input>:14:9
   |
14 | def f = overload ( fn (s: Shape): int -> ( 1 ), fn (n: Named): int -> ( 2 ) )
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Union callable-to-SAM+markers across def, param, and as (BIP022-D7)

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def x: (fn ()) | int = fn () -> ()
def y: (java.lang.Runnable & java.io.Serializable) | int = x
def take = fn (z: (java.lang.Runnable & java.io.Serializable) | int): bool -> (
    z is java.lang.Runnable & java.io.Serializable and Demo.isSerializableRunnable(z)
)
assert(Demo.isSerializableRunnable(y) and take(x) and take(42) == false)
```

## Dynamic any cast to union containing unique SAM / SAM+markers adapts callable

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def a = dyn(fn () -> ()) as ((java.lang.Runnable & java.io.Serializable) | int)
def b = dyn(fn () -> ()) as (java.lang.Runnable | int)
def n = dyn(42) as (java.lang.Runnable | int)
assert(Demo.isSerializableRunnable(a) and b is java.lang.Runnable and n == 42)
```

## Error: Type error: expected java.lang.Runnable | java.lang.AutoCloseable, g...

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
dyn(fn () -> ()) as (java.lang.Runnable | java.lang.AutoCloseable)
```

```error
Type error: expected java.lang.Runnable | java.lang.AutoCloseable, got function
```

## Class and static SAM-typed def with direct fn RHS materialize as fields

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def C = class (def k: int = 7) (
    def mr: mut java.util.function.IntSupplier & java.io.Serializable = fn (): int -> ( this.k )
) static (
    def sr: java.lang.Runnable & java.io.Serializable = fn () -> ()
)
assert(C().mr.getAsInt() == 7 and C().mr is java.io.Serializable and Demo.isSerializableRunnable(C.sr))
```

```diagnostic
warning[W0004]: Redundant type test: java.util.function.IntSupplier & java.io.Serializable is always java.io.Serializable
  --> <input>:19:35
   |
19 | assert(C().mr.getAsInt() == 7 and C().mr is java.io.Serializable and Demo.isSerializableRunnable(C.sr))
   |                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Object SAM-typed def with direct fn RHS materializes as field

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def o = (class () ( def orr: java.lang.Runnable & java.io.Serializable = fn () -> () ))()
assert(Demo.isSerializableRunnable(o.orr))
```

## Error: An interface default must have a function type: ir

```babble
def I = interface ( def ir: java.lang.Runnable & java.io.Serializable = fn () -> () )
```

```diagnostic
error[E0201]: An interface default must have a function type: ir
  --> <input>:14:29
   |
14 | def I = interface ( def ir: java.lang.Runnable & java.io.Serializable = fn () -> () )
   |                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Operator overload union split on shared Shape | shared Named (BIP022-D8)

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def R = record (n: string) implements Shape, Named (
    def area = fn (): double -> ( 1.0 ); def name = fn (): string -> ( this.n )
)
def B = class () ( def plus = overload ( fn (s: shared Shape): string -> ( "S" ), fn (n: shared Named): string -> ( "N" ), fn (x: shared (Shape & Named)): string -> ( "SN" ) ) )
def x: shared (Shape | Named) = R("t")
assert(B() + x == "SN")
```

## Override-equivalent multi-SAM TypeVariable propagates io effect (BIP022-D7)

```babble
def bad = fn () -> ( Demo.runSameSigGeneric(fn io () -> ( println("io") )) )
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:14:11
   |
14 | def bad = fn () -> ( Demo.runSameSigGeneric(fn io () -> ( println("io") )) )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## -O1 ConstFold/DCE/Inline preserve HirExpr.For.elemSamTarget

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def k = 1 + 2; def f1: shared (fn ()) | int = fn () -> ()
def run = fn (xs: list of ((fn ()) | int)): bool -> (
    var ok = false
    for x: (java.lang.Runnable & java.io.Serializable) | int in xs do (
        if k == 3 and x is java.lang.Runnable & java.io.Serializable then ( ok = Demo.isSerializableRunnable(x) )
    )
    ok
)
assert(run(list.of(f1, 42)))
```

## SAM loop variable does not wrap for-expression return value

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f1: shared (fn ()) | int = fn () -> ()
def res = for _: (java.lang.Runnable & java.io.Serializable) | int in list.of(f1) do (
    fn (n: int): int -> ( n + 1 )
)
assert(res!(41) == 42)
```

## For-expression result itself adapts when flowing into nullable SAM target

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var ran = false
def take = fn io (r: mut shared java.lang.Runnable?): bool -> ( if r != null then ( r.run(); true ) else ( false ) )
assert(take(for _ in list.of(1) do ( fn io () -> ( ran = true ) )) and ran)
```

## SAM-demoted field cannot use super

```babble
def Base = interface ( def f = fn (): int -> ( 1 ) )
def Sub = class () implements Base ( def run: java.lang.Runnable = fn () -> ( super.f() ) )
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:15:79
   |
15 | def Sub = class () implements Base ( def run: java.lang.Runnable = fn () -> ( super.f() ) )
   |                                                                               ^
```

## SAM-demoted field cannot satisfy Java interface abstract method

```babble
def C = class () implements java.lang.Runnable ( def run: java.lang.Runnable = fn () -> () )
```

```diagnostic
error[E0121]: C does not implement java.lang.Runnable.run
  --> <input>:14:9
   |
14 | def C = class () implements java.lang.Runnable ( def run: java.lang.Runnable = fn () -> () )
   |         ^
```

## Operator overload union split with int between Shape and Named

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def B = class () ( def plus = overload ( fn (s: Shape): string -> ( "S" ), fn (n: Named): string -> ( "N" ), fn (x: Shape & Named): string -> ( "SN" ), fn (k: int): string -> ( "I" ) ) )
def p = fn (k: int): Shape | int | Named -> ( if k == 0 then ( Disk() ) else if k == 1 then ( 7 ) else ( Tile() ) )
assert(B() + p(0) == "S" and B() + p(1) == "I" and B() + p(2) == "SN")
```

## Operator overload union split with null between Shape and Named

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def B = class () ( def plus = overload ( fn (s: Shape): string -> ( "S" ), fn (n: Named): string -> ( "N" ), fn (x: Shape & Named): string -> ( "SN" ), fn (z: null): string -> ( "Z" ) ) )
def p = fn (k: int): Shape | null | Named -> ( if k == 0 then ( Disk() ) else if k == 1 then ( null ) else ( Tile() ) )
assert(B() + p(0) == "S" and B() + p(1) == "Z" and B() + p(2) == "SN")
```

## Non-operator union split orders subtype before supertype across unrelated types

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = overload ( fn (x: Shape): int -> (1), fn (x: SubShape): int -> (2), fn (x: int): int -> (3), fn (x: string): int -> (4), fn (x: double): int -> (5), fn (x: null): int -> (6) )
def p: Shape | int | string | double | null | SubShape = SubTile(); assert(f(p) == 2)
```

## Non-operator union split orders Sub before Shape & Named

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def I = interface extends Shape, Named ()
def S = class () implements I ( def area = fn () -> (1.0); def name = fn () -> ("s") )
def f = overload ( fn (x: Shape): int -> (1), fn (x: Named): int -> (2), fn (x: Shape & Named): int -> (3), fn (x: I): int -> (4), fn (x: int): int -> (5), fn (x: null): int -> (6) )
def p: Shape | int | (Shape & Named) | Named | I | null = S(); assert(f(p) == 4)
```

## Two-arg non-operator union split orders (Shape & Named, SubShape) first

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def g = overload ( fn (x: Shape, y: any): int -> (1), fn (x: Named, y: any): int -> (2), fn (x: Shape & Named, y: Shape): int -> (3), fn (x: Shape & Named, y: SubShape): int -> (4), fn (x: Shape & Named, y: any): int -> (5) )
def px: Shape | Named = SubTile(); def py: double | Shape | SubShape | int = SubTile(); assert(g(px, py) == 4)
```

## Overloaded operator default-borrowed param accepts const shared and const shared union

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Op = class () ( def plus = overload ( fn (x: Shape): int -> (1), fn (x: Named): int -> (2), fn (x: Shape & Named): int -> (3), fn (x: int): int -> (4) ) )
def fs: shared Shape = Disk()
def p = fn (k: int): shared (Shape | Named) -> ( if k == 0 then ( Disk() ) else ( Tile() ) )
assert(Op() + fs == 1 and Op() + p(0) == 1 and Op() + p(1) == 3)
```

## super.m() inside nested fn within early-demoted class SAM field fails

```babble
def Base = interface ( def m = fn (): int -> ( 1 ) )
def Sub = class () implements Base ( def r: java.lang.Runnable = fn () -> ( def g = fn (): int -> ( super.m() ); () ) )
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:15:101
   |
15 | def Sub = class () implements Base ( def r: java.lang.Runnable = fn () -> ( def g = fn (): int -> ( super.m() ); () ) )
   |                                                                                                     ^
```

## super.m() inside nested fn within early-demoted record SAM field fails

```babble
def Base = interface ( def m = fn (): int -> ( 1 ) )
def Sub = record () implements Base ( def r: java.lang.Runnable = fn () -> ( def g = fn (): int -> ( super.m() ); () ) )
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:15:102
   |
15 | def Sub = record () implements Base ( def r: java.lang.Runnable = fn () -> ( def g = fn (): int -> ( super.m() ); () ) )
   |                                                                                                      ^
```

## super.m() inside nested fn within safety-net-demoted SAM field fails

```babble
def Base = interface ( def m = fn (): int -> ( 1 ) )
def Sub = class () implements Base ( def r: java.lang.Runnable | (fn (int): int) = fn () -> ( def g = fn (): int -> ( super.m() ); () ) )
```

```diagnostic
error[E0106]: super outside of a method
  --> <input>:15:119
   |
15 | def Sub = class () implements Base ( def r: java.lang.Runnable | (fn (int): int) = fn () -> ( def g = fn (): int -> ( super.m() ); () ) )
   |                                                                                                                       ^
```

## Nested class inside SAM-demoted field keeps its own super.m()

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Base = interface ( def m = fn (): int -> ( 42 ) )
var out = 0
def Sub = class () implements Base ( def r: mut java.lang.Runnable = fn io () -> ( def Inner = class () implements Base ( def g = fn (): int -> ( super.m() ) ); out = Inner().g() ) )
Sub().r.run(); assert(out == 42)
```

## Non-operator overload union split rejects const shared arg into mut parameter

```babble
def Box = class (var s: mut Shape)
def f = overload ( fn (x: mut shared Shape): Box -> ( Box(x) ), fn (x: int): Box -> ( Box(MDisk(1)) ) )
def u: shared Shape | int = freeze(MDisk(1))
f(u)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:17:3
   |
17 | f(u)
   |   ^
```

## Generic non-operator union split rejects const shared list into mut Box of T

```babble
def Box of T = class (def xs: mut list of T)
def f = overload ( fn of T (xs: mut shared list of T): Box of T -> ( Box(xs) ), fn (x: int): int -> ( x ) )
def u: shared list of int | int = freeze(list.of(1))
f(u)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:17:3
   |
17 | f(u)
   |   ^
```

## Spread const shared array into mut-element overload union split is rejected

```babble
def B = class (var s: mut Shape)
def mk = fn (xs: mut shared Shape...): B -> ( var b = B(MDisk(1)); for s in xs do ( b = B(s) ); b )
def f = overload ( fn (k: int, xs: mut shared Shape...): B -> ( mk(...xs) ), fn (k: string, xs: mut shared Shape...): B -> ( B(MDisk(1)) ) )
def u: int | string = 1; def fa: shared array of Shape = freeze((array of Shape).of(freeze(MDisk(1))))
f(u, ...fa)
```

```diagnostic
error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:18:9
   |
18 | f(u, ...fa)
   |         ^^
```

## Generic operator overload accepts const shared list in direct call

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Op = class () ( def plus = overload ( fn of T (x: list of T): int -> ( x.size() ), fn (x: int): int -> ( x ) ) )
def fl: shared list of int = freeze(list.of(4, 5))
def a: int = Op() + fl; assert(a == 2)
```

## Generic operator overload instantiates T in union split

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def OpT = class () ( def plus = overload ( fn of T (x: list of T): T -> ( x.get(0) ), fn (x: int): int -> ( x ) ) )
def p1 = fn (b: bool): shared list of int | int -> ( if b then ( freeze(list.of(4)) ) else ( 9 ) )
def p2 = fn (b: bool): list of int | int -> ( if b then ( list.of(7) ) else ( 9 ) )
def b: int = OpT() + p1(true); def c: int = OpT() + p2(true)
assert(b == 4 and c == 7)
```

## Spread const shared array of int copies via TO_ARRAY without mutating source

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Box = class (def xs: mut array of int)
def f = overload ( fn (k: int, xs: mut shared array of int): mut Box -> ( Box(xs) ), fn (k: string, xs: mut shared array of int): int -> ( 0 ) )
def fa: shared array of int = freeze(array.of(5, 6))
def u: int | string = 1; def r = f(u, ...fa)
if r is Box then ( r.xs.set(0, 99) ); assert(fa.get(0) == 5)
```

## Spread const shared array of string copies via TO_ARRAY without mutating source

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def B = class (def xs: mut array of string)
def f = overload ( fn (k: int, xs: mut shared array of string): mut B -> ( B(xs) ), fn (k: string, xs: mut shared array of string): int -> ( 0 ) )
def fs: shared array of string = freeze(array.of("ok", "b")); def u: int | string = 1
def r = f(u, ...fs); if r is B then ( r.xs.set(0, "pwned") )
assert(fs.get(0) == "ok")
```

## Spread const shared list of int copies via TO_LIST_COPY without mutating source

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Box = class (def xs: mut list of int)
def f = overload ( fn (k: int, xs: mut shared list of int): mut Box -> ( Box(xs) ), fn (k: string, xs: mut shared list of int): int -> ( 0 ) )
def fl: shared list of int = freeze(list(5, 6)); def u: int | string = 1
def r = f(u, ...fl); if r is Box then ( r.xs.set(0, 99) )
assert(fl.get(0) == 5)
```

## Spread const shared list of MutA copies via TO_LIST_COPY without clearing source

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def MutA = class (var v: int)
def f = overload ( fn of T (k: int, xs: mut list of T): mut list of T -> ( xs ), fn of T (k: string, xs: mut list of T): int -> ( 0 ) )
def fl: shared list of MutA = freeze(list(MutA(5))); def u: int | string = 1
def r = f(u, ...fl); if not (r is int) then ( r.clear() )
assert(fl.size() == 1 and fl.get(0).v == 5)
```

## Direct spread of const shared array/list into mutable-returning fn copies cleanly

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def id of T = fn (xs: mut list of T): mut list of T -> ( xs )
def gs = fn (xs: mut array of string): mut array of string -> ( xs )
def fa: shared array of int = freeze(array.of(5, 6))
def fs: shared array of string = freeze(array.of("ok", "b"))
def ra = id(...fa); ra.set(0, 99); gs(...fs).set(0, "x")
assert(fa.get(0) == 5 and ra.get(0) == 99 and fs.get(0) == "ok")
```

## Spread const shared list of string copies via TO_LIST_COPY (union split and direct)

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = overload ( fn (k: int, xs: mut list of string): mut list of string -> ( xs ), fn (k: string, xs: mut list of string): int -> ( 0 ) )
def fl: shared list of string = freeze(list("ok", "b")); def u: int | string = 1
def r = f(u, ...fl); if not (r is int) then ( r.add("pwned") )
assert(fl.size() == 2 and fl.get(0) == "ok")
```

## Spread const shared list into mut shared Iterable copies without mutating source

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def I = type java.lang.Iterable of int
def leak = fn (xs: mut shared I): mut I -> ( xs )
def gen of T = fn (xs: mut shared java.lang.Iterable of T): mut java.lang.Iterable of T -> ( xs )
def fl: shared list of int = freeze(list(10, 20, 30))
def i1 = leak(...fl).iterator(); i1.next(); i1.remove()
def i2 = gen(...fl).iterator(); i2.next(); i2.remove()
assert(fl.size() == 3 and fl.get(0) == 10)
```

## Spread const shared MutA list into mut shared Iterable of const shared MutA copies safely

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def M = class (var v: int)
def leak = fn (xs: mut shared java.lang.Iterable of M): mut java.lang.Iterable of M -> ( xs )
def fl: shared list of M = freeze(list(M(10), M(20)))
def it = leak(...fl).iterator(); it.next(); it.remove()
assert(fl.size() == 2 and fl.get(0).v == 10)
```

## Spread const shared list into mut shared Iterable of mutable M is rejected

```babble
def M = class (var v: int)
def leak = fn (xs: mut shared java.lang.Iterable of mut M): mut java.lang.Iterable of mut M -> ( xs )
def fl: shared list of M = freeze(list(M(10)))
leak(...fl)
```

```diagnostic
error[E0303]: Type error: expected mut M elements, got M
  --> <input>:17:9
   |
17 | leak(...fl)
   |         ^^

error[E0312]: Cannot pass const shared value to mut shared parameter
  --> <input>:17:9
   |
17 | leak(...fl)
   |         ^^
```

## Spread const shared list into shared T... rest view rejects iterator remove

```babble
def leakRest = fn (xs: shared int...): java.lang.Iterable of int -> ( xs )
def fl: shared list of int = freeze(list(10, 20, 30))
def it = leakRest(...fl).iterator(); it.next(); it.remove()
```

```diagnostic
error[E0306]: Cannot call mut method it.remove on iterator over const borrowed value
  --> <input>:16:49
   |
16 | def it = leakRest(...fl).iterator(); it.next(); it.remove()
   |                                                 ^^^^^^^^^^^
```

## First-class Callable#call rest spread from const shared list rejects iterator remove

```babble
def leakRest = fn (xs: shared int...): java.lang.Iterable of int -> ( xs )
def g: fn (xs: shared int...): java.lang.Iterable of int = leakRest
def fl: shared list of int = freeze(list(10, 20, 30))
def it = g(...fl).iterator(); it.next(); it.remove()
```

```diagnostic
error[E0306]: Cannot call mut method it.remove on iterator over const borrowed value
  --> <input>:17:42
   |
17 | def it = g(...fl).iterator(); it.next(); it.remove()
   |                                          ^^^^^^^^^^^
```

## Spread Babble callable list into array of Runnable propagates ScriptRuntime

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
var ran = false
def F = type fn io ()
def take = fn io (xs: mut array of mut java.lang.Runnable): mut array of mut java.lang.Runnable -> ( xs )
def rs = list of F(fn io () -> ( ran = true ))
def ar = take(...rs); ar.get(0).run()
assert(ran)
```

## Spread array/list of int into array of boxed nullable double?/long? widens elements

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def takeD = fn (xs: array of (double?)): array of (double?) -> ( xs )
def takeL = fn (xs: array of (long?)): array of (long?) -> ( xs )
def ai = array.of(1, 2); def li = list.of(3, 4)
def d1 = takeD(...ai); def d2 = takeD(...li); def l1 = takeL(...ai)
assert(d1.get(0) == 1.0 and d2.get(1) == 4.0 and l1.get(1) == 2L)
```

## 0-arg overloaded neg operator checks ownVars completeness

```babble
def Op = class () ( def neg = overload ( fn of T (): T? -> ( null ), fn (x: int): int -> ( -x ) ) )
def x = -Op()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for Op().neg
  --> <input>:15:9
   |
15 | def x = -Op()
   |         ^^^^^
```

## 0-arg overloaded neg returning list of T checks ownVars completeness

```babble
def OpL = class () ( def neg = overload ( fn of T (): list of T -> ( list.of() ), fn (x: int): int -> ( -x ) ) )
def xs = -OpL()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for OpL().neg
  --> <input>:15:10
   |
15 | def xs = -OpL()
   |          ^^^^^^
```

## Spread const shared array/list into unique parameter succeeds via fresh copy

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def takeU = fn (xs: mut unique list of int): mut unique list of int -> ( xs.set(0, 77); move(xs) )
def fa: shared array of int = freeze(array.of(10, 20))
def fl: shared list of int = freeze(list(30, 40))
def u1 = takeU(...fa); def u2 = takeU(...fl)
assert(u1.get(0) == 77 and fa.get(0) == 10 and u2.get(0) == 77 and fl.get(0) == 30)
```

## Post-spread origin in deriveCallReturnOrigin allows mutating fresh spread copy

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def idL = fn (xs: mut list of int): mut list of int -> ( xs )
def copyMut = fn (xs: int...): int -> ( def l = idL(...xs); l.add(99); l.size() )
assert(copyMut(1, 2) == 3)
```

## Custom Babble Iterable spreads into list and list(from:) in all modes

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def It = class (var n: int = 0) implements java.lang.Iterable of int (
    def iterator = fn (): mut java.util.Iterator of int -> ( list(1, 2, 3).iterator() )
)
def sumL = fn (xs: shared list of int): int -> ( var s = 0; for x in xs do ( s += x ); s )
def m = It(); assert(sumL(...m) == 6 and list(from: m).size() == 3)
```

## Frozen/mutable Iterable in rest and for

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def It = class (var n: int = 0) implements java.lang.Iterable of int (
    def iterator = fn (): mut java.util.Iterator of int -> ( list(2, 4).iterator() )
)
def sumR = fn (xs: shared int...): int -> ( var s = 0; for x in xs do ( s += x ); s )
def fm = freeze(It()); var t = 0; for x in fm do ( t += x )
assert(sumR(...It()) == 6 and sumR(...fm) == 6 and t == 6)
```

## Java SAM+markers varargs/array spreads and hidden SAM+markers spreads

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fns = list(fn () -> (), fn () -> ())
def hfns = list(fn (x: int): int -> ( x + 1 ), fn (x: int): int -> ( x + 2 ))
assert(Demo.runSerVarargs(...fns) == 2)
assert(Demo.runSerArray(...fns) == 2)
assert(Demo.sumHiddenSer(...hfns) == 23)
```

## Babble SAM+markers array spreads adapt callables eagerly

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fns = list(fn () -> ()); def fa = (array of (fn ())).of(fn () -> ())
def chk = fn (xs: shared array of (java.lang.Runnable & java.io.Serializable)): bool -> (
    xs.get(0) is java.lang.Runnable and xs.get(0) is java.io.Serializable
)
assert(chk(...fns) and chk(...fa))
```

```diagnostic
warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.lang.Runnable
  --> <input>:16:5
   |
16 |     xs.get(0) is java.lang.Runnable and xs.get(0) is java.io.Serializable
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.io.Serializable
  --> <input>:16:41
   |
16 |     xs.get(0) is java.lang.Runnable and xs.get(0) is java.io.Serializable
   |                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Babble SAM and SAM+markers list spreads adapt callables eagerly

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fns = list(fn () -> ())
def chkL = fn (xs: shared list of java.lang.Runnable): bool -> ( xs.get(0) is java.lang.Runnable )
def chkB = fn (xs: list of (java.lang.Runnable & java.io.Serializable)): bool -> (
    xs.get(0) is java.io.Serializable
)
assert(chkL(...fns) and chkB(...fns))
```

```diagnostic
warning[W0004]: Redundant type test: java.lang.Runnable is always java.lang.Runnable
  --> <input>:15:66
   |
15 | def chkL = fn (xs: shared list of java.lang.Runnable): bool -> ( xs.get(0) is java.lang.Runnable )
   |                                                                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.io.Serializable
  --> <input>:17:5
   |
17 |     xs.get(0) is java.io.Serializable
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Union-split overload preserves per-branch SpreadAdapt

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = overload (
    fn (s: Shape, xs: mut list of int): mut list of int -> ( xs ),
    fn (n: Named, xs: mut unique list of int): mut unique list of int -> ( xs.add(7); move(xs) ),
    fn (sn: Shape & Named, xs: mut unique list of int): mut unique list of int -> ( xs.add(8); move(xs) )
)
def u: Shape | Named = Tile(); def fa = freeze(array.of(1, 2))
assert(f(u, ...fa).size() == 3)
```

## Union-split overload preserves localFresh

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def f = overload (
    fn (s: Shape, xs: mut list of int): mut list of int -> ( xs ),
    fn (n: Named, xs: mut list of int): mut list of int -> ( xs ),
    fn (sn: Shape & Named, xs: mut list of int): mut list of int -> ( xs )
)
def go = fn (xs: int...): int -> ( def u: Shape | Named = Tile(); def l = f(u, ...xs); l.add(9); l.size() )
assert(go(1, 2) == 3)
```

## Non-overloaded generic operator methods infer binary plus and reject uninferable 0-arg neg

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def OpPlus = class () ( def plus of T = fn (x: T): T -> ( x ) )
assert((OpPlus() + 42) == 42)
```

## Non-overloaded generic 0-arg neg rejects uninferable TypeVar

```babble
def OpNeg = class () ( def neg of T = fn (): T? -> ( null ) )
def bad = -OpNeg()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for OpNeg().neg
  --> <input>:15:11
   |
15 | def bad = -OpNeg()
   |           ^^^^^^^^
```

## Variadic SAM and SAM+markers rest spreads and forwarding

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fns = list(fn io () -> ()); var n = 0
def rs = fn io (xs: mut shared (java.lang.Runnable & java.io.Serializable)...): bool -> (
    for x in xs do ( x.run(); n += 1 ); true
)
def fwd = fn io (xs: mut shared (java.lang.Runnable & java.io.Serializable)...): bool -> ( rs(...xs) )
assert(rs(...fns) and fwd(...fns) and n == 2)
```

## Borrowed SAM+markers rest spread accepts frozen callable list

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ffns = freeze(list(fn io () -> ()))
def chk = fn (xs: (java.lang.Runnable & java.io.Serializable)...): bool -> (
    var ok = false
    for x in xs do ( ok = x is java.lang.Runnable and x is java.io.Serializable )
    ok
)
assert(chk(...ffns))
```

```diagnostic
warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.lang.Runnable
  --> <input>:17:27
   |
17 |     for x in xs do ( ok = x is java.lang.Runnable and x is java.io.Serializable )
   |                           ^^^^^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.io.Serializable
  --> <input>:17:55
   |
17 |     for x in xs do ( ok = x is java.lang.Runnable and x is java.io.Serializable )
   |                                                       ^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Union-split overload non-spread and mixed TO_SAM rest adaptation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def fns = list(fn io () -> ()); var n = 0
def ov = overload (
    fn io (k: int, xs: mut shared (java.lang.Runnable & java.io.Serializable)...): int -> ( 0 ),
    fn io (k: string, xs: mut shared (java.lang.Runnable & java.io.Serializable)...): int -> ( for x in xs do ( x.run(); n += 1 ); n )
)
def u: int | string = "s"
assert(ov(u, fn io () -> (), ...fns) == 2 and ov(u, fn io () -> ()) == 3)
```

## Union-split overload non-generic non-rest TO_SAM adaptation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def ov = overload (
    fn io (k: int, r: mut shared java.lang.Runnable & java.io.Serializable): bool -> ( false ),
    fn io (k: string, r: mut shared java.lang.Runnable & java.io.Serializable): bool -> (
        r.run(); r is java.lang.Runnable and r is java.io.Serializable
    )
)
def u: int | string = "s"; assert(ov(u, fn io () -> ()))
```

```diagnostic
warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.lang.Runnable
  --> <input>:17:18
   |
17 |         r.run(); r is java.lang.Runnable and r is java.io.Serializable
   |                  ^^^^^^^^^^^^^^^^^^^^^^^ always true

warning[W0004]: Redundant type test: java.lang.Runnable & java.io.Serializable is always java.io.Serializable
  --> <input>:17:46
   |
17 |         r.run(); r is java.lang.Runnable and r is java.io.Serializable
   |                                              ^^^^^^^^^^^^^^^^^^^^^^^^^ always true
```

## Generic union-split overload SAM+markers rest adaptation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def RS = type java.lang.Runnable & java.io.Serializable
def fns = list(fn io () -> ()); def u: int | string = "s"; var n = 0
def ovG = overload (
    fn of (T: RS) io (k: int, xs: mut shared T...): int -> ( 0 ),
    fn of (T: RS) io (k: string, xs: mut shared T...): int -> ( for x in xs do ( x.run(); n += 1 ); n )
)
assert(ovG(u, ...fns) == 1)
```

## Generic union-split overload SAM+markers non-rest adaptation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def RS = type java.lang.Runnable & java.io.Serializable
def u: int | string = "s"; var n = 0
def ovN = overload (
    fn of (T: RS) io (k: int, r: mut shared T): int -> ( 0 ),
    fn of (T: RS) io (k: string, r: mut shared T): int -> ( r.run(); n += 1; n )
)
assert(ovN(u, fn io () -> ()) == 1)
```

## Generic union-split overload SAM+markers list spread adaptation

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def RS = type java.lang.Runnable & java.io.Serializable
def fns = list(fn io () -> ()); def u: int | string = "s"; var n = 0
def ovL = overload (
    fn of (T: RS) io (k: int, xs: mut shared list of mut T): int -> ( 0 ),
    fn of (T: RS) io (k: string, xs: mut shared list of mut T): int -> ( for x in xs do ( x.run(); n += 1 ); n )
)
assert(ovL(u, ...fns) == 1)
```

## Generic overloaded operator promotes TypeVar to SAM+markers bound

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def Op = class () (
    def plus = overload (
        fn of (T: java.lang.Runnable & java.io.Serializable) (r: T): bool -> (
            r is java.lang.Runnable and r is java.io.Serializable
        ),
        fn (x: int): int -> ( x + 1 )
    )
)
assert((Op() + (fn () -> ())) == true and (Op() + 41) == 42)
```

## Generic mixed RS + callable + spread and Java varargs

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def RS = type java.lang.Runnable & java.io.Serializable
def e: mut shared RS = fn io () -> (); def fns = list(fn io () -> ())
def g of (T: RS) = fn io (xs: mut shared T...): int -> ( for x in xs do ( assert(Demo.runSerializable(x)) ); 1 )
assert(g(e, fn io () -> (), ...fns) == 1 and Demo.runSerVarargs(e, fn () -> ()) == 2)
```

## Generic union-split mixed RS + fn + spread

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def R = type java.lang.Runnable & java.io.Serializable
def e: R = fn io () -> (); def f = list(fn io () -> ()); def u: int | string = "s"
def o = overload ( fn of (T: R) io (k: int, xs: T...): int -> ( 0 ), fn of (T: R) io (k: string, xs: T...): int -> ( for x in xs do ( assert(x is R) ); 3 ) )
assert(o(u, e, fn io () -> (), ...f) == 3)
```

## TypeVar->SAM on (fn io ())|RS and (fn io ())?

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def R = type java.lang.Runnable & java.io.Serializable
def f1 of (T: R) = fn io (r: T): bool -> ( Demo.isSerializableRunnable(r) )
def f2 of (T: R?) = fn io (r: mut shared T): mut shared T -> ( r )
def u: (fn io ()) | R = fn io () -> (); def o: shared ((fn io ())?) = fn io () -> ()
def n: mut shared R = f2(fn () -> ()); assert(f1(u) and f2(o) != null and Demo.runSerializable(n))
```

## Mixed C and fn into T: RS, array, field

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def R = type java.lang.Runnable & java.io.Serializable
def C = class () implements java.lang.Runnable, java.io.Serializable ( def run = fn () -> () )
def f of (T: R) = fn (a: shared T, b: shared T): shared R -> ( b ); def r: shared R = f(C(), fn () -> ())
def d = Demo(); d.action = r; d.runAction(); assert(Demo.runSerArray(...list.of(r)) == 1)
```

## Mixed C and fn into Java varargs T...

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def C = class () implements java.lang.Runnable, java.io.Serializable ( def run = fn () -> () )
assert(Demo.runSerVarargs(C(), fn () -> ()) == 2)
```

## Mixed C|(fn ()) in generic op and Java call

```babble
# babble large="axiom + mixed C|(fn ()) union"
# skip wasm: not portable: Java package import: org.babblelang.tests
axiom org.babblelang.tests.JavaClassDemo.runSerializable: fn io (r: java.lang.Runnable!): bool
def R = type java.lang.Runnable & java.io.Serializable
def C = class () implements java.lang.Runnable, java.io.Serializable (def run = fn () -> ())
def u: shared (C | (fn ())) = fn () -> ()
def O = class () (def plus = overload (fn of (T: R) (x: T): bool -> (x is R), fn (x: int): int -> (1)))
assert((O() + u) and Demo.runSerializable(u))
```

## Mixed C, fn split

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def R = type java.lang.Runnable & java.io.Serializable
def C = class () implements java.lang.Runnable, java.io.Serializable ( def run = fn () -> () )
def k: int | string = "s"
def o = overload ( fn of (T: R) (k: int, xs: T...): int -> ( 0 ), fn of (T: R) (k: string, xs: T...): int -> ( for x in xs do ( assert(x is R) ); 1 ) )
assert(o(k, C(), fn () -> ()) == 1)
```

## Unbounded TypeVar preserves (fn ())|int union without SAM promotion

```babble
# skip wasm: not portable: Java package import: org.babblelang.tests
def idT of T = fn (x: T): T -> ( x )
def u: (fn ()) | int = fn () -> (); def r: (fn ()) | int = idT(u); assert(not (r is int))
```

## TypeVar with SAM+markers bound rejects any without spurious promotion

```babble
def RS = type java.lang.Runnable & java.io.Serializable
def f of (T: RS) = fn (x: T): bool -> ( true ); def a: any = fn () -> (); f(a)
```

```diagnostic
error[E0205]: Type error: type argument any does not satisfy bound java.lang.Runnable & java.io.Serializable
  --> <input>:15:75
   |
15 | def f of (T: RS) = fn (x: T): bool -> ( true ); def a: any = fn () -> (); f(a)
   |                                                                           ^^^^
```

## TypeVar with SAM+markers bound rejects (fn ())|int without spurious promotion

```babble
def RS = type java.lang.Runnable & java.io.Serializable
def f of (T: RS) = fn (x: T): bool -> ( true ); def u: (fn ()) | int = fn () -> (); f(u)
```

```diagnostic
error[E0205]: Type error: type argument ((): any?) | int does not satisfy bound java.lang.Runnable & java.io.Serializable
  --> <input>:15:85
   |
15 | def f of (T: RS) = fn (x: T): bool -> ( true ); def u: (fn ()) | int = fn () -> (); f(u)
   |                                                                                     ^^^^
```
