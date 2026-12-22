# Generic function literals, bounded type parameters (F-bounds & intersections), polymorphic function types,...

References: BIP021 (D17..D21, §2.2), BIP022 (intersection bounds)

```babble
# babble module=poly_mod.ba
export def HasName = interface (
    def name: fn (): string
)
export def HasWeight = interface (
    def weight: fn (): int
)
export def maxOf of (T: java.lang.Comparable of T) = fn (a: T, b: T): T -> (
    if a.compareTo(b) > 0 then ( a ) else ( b )
)
export def describe of (T: HasName & HasWeight) = fn (x: T): string -> (
    x.name() + ":" + x.weight()
)
export def applyBoth = fn (f: fn of T (t: T): T): string -> (
    "" + f(1) + "|" + f("x")
)
export def PolyIface = interface (
    def id of T: fn (t: T): T
)
```

```babble
# babble preamble
def Plain = class ()
def Shape = interface ( def area: fn (): double )
def Named = interface ( def name: fn (): string )
def biggest of (T: java.lang.Comparable of T) = fn (a: T, b: T): T -> (
    if a.compareTo(b) > 0 then ( a ) else ( b )
)
def both = fn (f: fn of T (t: T): T): string -> ( "" + f(1) + f("a") )
```

```skip
interpreter-babble-jvm-o2: uses Java classes; expects a front-end error
interpreter-babble-wasm-o2: uses Java classes; expects a front-end error; session case (no Wasm REPL)
```

## Case 1

```babble
def id of T = fn (t: T): T -> ( t )
def swap of (A, B) = fn io (a: A, b: B): string -> ( "" + b + ":" + a )
def alias = id
assert(id(42) == 42)
assert(id("hi") == "hi")
assert(alias(true))
assert(swap(1, "two") == "two:1")
```

## Type parameters declared on both def and its function literal is an error (BIP021-D18)

```babble
# skip interpreter-lean: expects a front-end error
def id of T = fn of T (t: T): T -> ( t )
```

```diagnostic
error[E0220]: Type parameters declared twice: id
  --> <input>:8:21
   |
 8 | def id of T = fn of T (t: T): T -> ( t )
   |                     ^
```

## Type parameters declared on both def and its function type annotation is an error

```babble
# skip interpreter-lean: expects a front-end error
def id of T: fn of T (t: T): T = fn (t: T): T -> ( t )
```

```diagnostic
error[E0220]: Type parameters declared twice: id
  --> <input>:8:14
   |
 8 | def id of T: fn of T (t: T): T = fn (t: T): T -> ( t )
   |              ^^^^^^^^^^^^^^^^^
```

## Case 4

```babble
# skip interpreter-lean: unsupported: Java interfaces
def Score = record (n: int) implements java.lang.Comparable of Score (
    def compareTo = fn (o: Score): int -> ( this.n - o.n )
)
assert(biggest(3, 7) == 7)
assert(biggest("pear", "apple") == "pear")
assert(biggest(1.5, 0.5) == 1.5)
assert(biggest(Score(2), Score(9)).n == 9)
```

## Case 5

```babble
# skip interpreter-lean: unsupported: member compareTo of int
def PairMax of (T: java.lang.Comparable of T) = class (def a: T, def b: T) (
    def hi = fn (): T -> ( if this.a.compareTo(this.b) >= 0 then ( this.a ) else ( this.b ) )
)
assert(PairMax(10, 4).hi() == 10)
assert(PairMax("a", "z").hi() == "z")
```

## Error: Type error: type argument Plain does not satisfy bound java.lang.Com...

```babble
# skip interpreter-lean: expects a front-end error
biggest(Plain(), Plain())
```

```diagnostic
error[E0205]: Type error: type argument Plain does not satisfy bound java.lang.Comparable(Plain)
  --> <input>:8:1
   |
 8 | biggest(Plain(), Plain())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: type argument Plain does not satisfy bound java.lang.Com... (2)

```babble
# skip interpreter-lean: expects a front-end error
def bad = biggest of Plain
```

```diagnostic
error[E0205]: Type error: type argument Plain does not satisfy bound java.lang.Comparable(Plain)
  --> <input>:8:22
   |
 8 | def bad = biggest of Plain
   |                      ^^^^^
```

## Error: Type error: type argument Plain does not satisfy bound java.lang.Com... (3)

```babble
# skip interpreter-lean: expects a front-end error
def SortedBox of (T: java.lang.Comparable of T) = class (def v: T)
def bad: SortedBox of Plain = SortedBox(Plain())
```

```diagnostic
error[E0205]: Type error: type argument Plain does not satisfy bound java.lang.Comparable(Plain)
  --> <input>:9:23
   |
 9 | def bad: SortedBox of Plain = SortedBox(Plain())
   |                       ^^^^^

error[E0205]: Type error: type argument Plain does not satisfy bound java.lang.Comparable(Plain)
  --> <input>:9:31
   |
 9 | def bad: SortedBox of Plain = SortedBox(Plain())
   |                               ^^^^^^^^^^^^^^^^^^
```

## Case 9

```babble
def Box = record (n: string, a: double) implements Shape, Named (
    def area = fn (): double -> ( this.a )
    def name = fn (): string -> ( this.n )
)
def tag of (T: Shape & Named) = fn (x: T): string -> ( x.name() + "=" + x.area() )
assert(tag(Box("sq", 9.0)) == "sq=9.0")
```

## Error: Type error: type argument OnlyShape does not satisfy bound Shape & N...

```babble
# skip interpreter-lean: expects a front-end error
def OnlyShape = class () implements Shape ( def area = fn (): double -> ( 1.0 ) )
def tag of (T: Shape & Named) = fn (x: T): string -> ( x.name() + "=" + x.area() )
tag(OnlyShape())
```

```diagnostic
error[E0205]: Type error: type argument OnlyShape does not satisfy bound Shape & Named
  --> <input>:10:1
   |
10 | tag(OnlyShape())
   | ^^^^^^^^^^^^^^^^
```

## Polymorphic function type parameter with named generic, explicit generic lambda, and unannotated rigid lambda

```babble
def id of T = fn (t: T): T -> ( t )
assert(both(id) == "1a")
assert(both(fn of U (u: U): U -> ( u )) == "1a")
assert(both(fn (t) -> ( t )) == "1a")
```

## Error: Type error: expected fn of T (t: T): T, got fn (t: int): int

```babble
# skip interpreter-lean: expects a front-end error
both(fn (t: int): int -> ( t ))
```

```diagnostic
error[E0201]: Type error: expected fn of T (t: T): T, got fn (t: int): int
  --> <input>:8:6
   |
 8 | both(fn (t: int): int -> ( t ))
   |      ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unannotated lambda checked with rigid type parameter rejects non-polymorphic body

```babble
# skip interpreter-lean: expects a front-end error
both(fn (t) -> ( t + 1 ))
```

```diagnostic
error[E0208]: Not a number: t
  --> <input>:8:18
   |
 8 | both(fn (t) -> ( t + 1 ))
   |                  ^
```

## Unbounded polymorphic function satisfies bounded polymorphic function type

```babble
def unb of T = fn (t: T): T -> ( t )
def bnd: fn of (U: Shape) (u: U): U = unb
def Sq = class () implements Shape ( def area = fn (): double -> ( 4.0 ) )
assert(bnd(Sq()).area() == 4.0)
```

## Bounded polymorphic function does not satisfy unbounded polymorphic function type

```babble
# skip interpreter-lean: expects a front-end error
def bnd of (T: Shape) = fn (t: T): T -> ( t )
def unb: fn of U (u: U): U = bnd
```

```diagnostic
error[E0201]: Type error: expected fn of U (u: U): U, got fn of (T: Shape) (t: T): T
  --> <input>:9:30
   |
 9 | def unb: fn of U (u: U): U = bnd
   |          ----------------- expected type declared here
   |                              ^^^
```

## Case 16

```babble
def Mapper = interface (
    def id of T: fn (t: T): T
    def wrap: fn of U (u: U): U
)
def Impl = class () implements Mapper (
    def id of A = fn (a: A): A -> ( a )
    def wrap of B = fn (b: B): B -> ( b )
)
def m: Mapper = Impl()
assert(m.id(7) == 7)
assert(m.id("ok") == "ok")
assert(not m.wrap(false))
```

## Case 17

```babble
# skip verifier-lean: outside the fragment: named arguments
def withDef of T = fn (a: T, b: T = a): T -> ( b )
def withNull of T = fn (a: T, b: T? = null): T? -> ( b )
assert(withDef(3) == 3)
assert(withDef(3, 9) == 9)
assert(withDef(b: 8, a: 1) == 8)
assert(withNull("x") == null)
assert(withNull("x", "y") == "y")
```

## Case 18

```babble
# skip verifier-lean: outside the fragment: named arguments
def pairStr of (A, B) = fn io (first: A, second: B): string -> ( "" + first + "-" + second )
assert(pairStr(second: 2, first: "one") == "one-2")
```

## Error: Type error: expected T, got null

```babble
# skip interpreter-lean: expects a front-end error
def bad of T = fn (a: T, b: T = null): T -> ( b )
```

```diagnostic
error[E0201]: Type error: expected T, got null
  --> <input>:8:33
   |
 8 | def bad of T = fn (a: T, b: T = null): T -> ( b )
   |                                 ^^^^
```

## Type variable determined only by omitted optional argument needs expected type (never uses bound)

```babble
# skip interpreter-lean: expects a front-end error
def f of (T: java.lang.Comparable of T) = fn (x: T? = null): T? -> ( x )
f()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for f
  --> <input>:9:1
   |
 9 | f()
   | ^^^
```

## Case 21

```babble
# skip interpreter-lean: unsupported: 'list'
def countAll of (S: java.lang.Iterable of int) = fn (xs: S): int -> (
    var total = 0
    for x in xs do (
        total += x
    )
    total
)
assert(countAll(list.of(10, 20, 30)) == 60)
```

## Case 22

```babble
# skip interpreter-lean: virtual modules
def m = import("poly_mod.ba")
def MyPoly = class () implements m.PolyIface (
    def id of X = fn (x: X): X -> ( x )
)
def p: m.PolyIface = MyPoly()
assert(m.maxOf(5, 9) == 9)
assert(m.maxOf("b", "a") == "b")
assert(m.applyBoth(fn of T (t: T): T -> ( t )) == "1|x")
assert(p.id(123) == 123)
assert(p.id("abc") == "abc")
```

## Case 23

```babble
# skip interpreter-lean: virtual modules
def m = import("poly_mod.ba")
def Item = record (n: string, w: int) implements m.HasName, m.HasWeight (
    def name = fn (): string -> ( this.n )
    def weight = fn (): int -> ( this.w )
)
assert(m.describe(Item("stone", 42)) == "stone:42")
```

## Error: Type error: type argument Plain does not satisfy bound java.lang.Com... (4)

```babble
# skip interpreter-lean: virtual modules
def m = import("poly_mod.ba")
m.maxOf(Plain(), Plain())
```

```diagnostic
error[E0205]: Type error: type argument Plain does not satisfy bound java.lang.Comparable(Plain)
  --> <input>:9:1
   |
 9 | m.maxOf(Plain(), Plain())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## REPL session persistence of bounded generics and polymorphic values

```babble
# babble session
# skip interpreter-lean: session
# skip wasm: session case (no Wasm REPL)
def maxOf of (T: java.lang.Comparable of T) = fn (a: T, b: T): T -> (
    if a.compareTo(b) > 0 then ( a ) else ( b )
)
def id of T = fn (t: T): T -> ( t )
```

```babble
# babble session
assert(maxOf(4, 9) == 9)
assert(maxOf("x", "a") == "x")
assert(id(1) == 1)
assert(id("ok") == "ok")
```

## Exercises boxed primitive interface dispatch across all 9 scalar types

```babble
# skip interpreter-lean: unsupported: float literal
assert(biggest(byte(2), byte(5)) == byte(5))
assert(biggest(short(3), short(1)) == short(3))
assert(biggest(4, 9) == 9)
assert(biggest(10L, 2L) == 10L)
assert(biggest(1.5f, 2.5f) == 2.5f)
assert(biggest(3.5, 1.5) == 3.5)
assert(biggest(false, true))
assert(biggest('a', 'z') == 'z')
assert(biggest("cat", "ant") == "cat")
```
