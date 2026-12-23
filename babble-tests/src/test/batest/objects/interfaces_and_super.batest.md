# Interfaces, multiple inheritance, default methods, super / super(Interface), and interface errors

References: BIP002 (interfaces, default methods, super dispatch)

## Case 1

```babble
# skip babblebabble: expects front-end warnings
# skip interpreter-lean: unsupported: 'is'
def Shape = interface (
    def area: fn (): double
    def describe = fn (): string -> ( "area=" + this.area() )
)
def Rect = class (def w: double, def h: double) implements Shape (
    def area = fn (): double -> ( this.w * this.h )
)
def s: Shape = Rect(3.0, 4.0)
assert(s.area() == 12.0)
assert(s.describe() == "area=12.0")
assert(s is Shape)
assert(s is Rect)
```

```diagnostic
warning[W0004]: Redundant type test: Shape is always Shape
  --> <input>:11:8
   |
11 | assert(s is Shape)
   |        ^^^^^^^^^^ always true
```

## Case 2

```babble
def Named = interface (
    def tag = fn (): string -> ( "Named" )
)
def Tagged = interface extends Named (
    def tag = fn (): string -> ( super.tag() + "+Tagged" )
)
def Both = class () implements Tagged (
    def tag = fn (): string -> ( super.tag() + "+Both" )
)
assert(Both().tag() == "Named+Tagged+Both")
```

## Case 3

```babble
def Left = interface (
    def side = fn (): string -> ( "L" )
)
def Right = interface (
    def side = fn (): string -> ( "R" )
)
def Both = class () implements Left, Right (
    def side = fn (): string -> ( super(Left).side() + ":" + super(Right).side() )
)
assert(Both().side() == "L:R")
```

## Case 4

```babble
def Greeter = interface (
    def hello = fn (): string -> ( "hi" )
)
def loud = (class () implements Greeter (
    def hello = fn (): string -> ( super.hello() + "!" )
))()
assert(loud.hello() == "hi!")
```

## Case 5

```babble
def Printable = interface (
    def show: fn (): string
) static (
    def prefix = "[P]"
)
def Item = class (def s: string) implements Printable (
    def show = fn (): string -> ( Printable.prefix + this.s )
)
assert(Item("ok").show() == "[P]ok")
```

## Case 6: inline interface defaults with self-recursion, overloads, and dynamic dispatch

```babble
# skip interpreter-lean: unsupported: 'overload'
def M = interface (
    def f = fn (n: int, a: int = 1): int -> ( if n <= 1 then ( a ) else ( recurse(n - 1, a * n) ) )
    def g = overload ( fn (x: int): string -> ( "i" + x ), fn (x: string): string -> ( "s" + x ) )
)
def w: M = (class () implements M)()
def fnRef = w.f
assert(w.f(5) == 120 and w.f(4, 2) == 48 and fnRef(4) == 24 and w.g(7) == "i7" and w.g("z") == "sz")
```

## Case 7: nested lambdas inside diamond interface defaults calling super(I)

```babble
def L = interface ( def s = fn (): string -> ( "L" ) )
def R = interface ( def s = fn (): string -> ( "R" ) )
def D = interface extends L, R (
    def s = fn (): string -> ( super(L).s() + (fn (): string -> ( super(R).s() ))() )
)
assert((class () implements D)().s() == "LR")
```

## Case 8: nested lambdas inside constructors and class methods calling super

```babble
# skip interpreter-lean: unsupported: explicit init constructors
def r = fn (h: fn (): string): string -> ( h() )
def B = interface ( def s = fn (): string -> ( "B" ) )
def W = class (var t: string) implements B (
    init () -> ( this(""); this.t = r(fn (): string -> ( this.s() )) )
    def s = fn (): string -> ( r(fn (): string -> ( r(fn (): string -> ( super(B).s() + "W" )) )) )
)
assert(W().t == "BW" and W().s() == "BW")
```

## Case 9: lexical closure-capturing interface defaults, adaptation bridges, and super

```babble
# skip interpreter-lean: unsupported: 'as'
def mk = fn io (var c: int) -> (
    def W = interface ( def b: fn io (d: int): any )
    def S = interface extends W ( def b = fn io (d = 1) -> ( c += d; c ) )
    def C = class () implements S ( def b = fn io (d = 1) -> ( (fn io () -> ( super.b(d) * 10 ))() ) )
    def u: W = C(); def v: W = (class () implements S)()
    C().b(2) + (u.b(3) as int) + (v.b(4) as int)
)
assert(mk(1) == 100)
```

## Error: Bad does not implement I.run

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def I = interface ( def run: fn (): int )
def Bad = class () implements I
```

```diagnostic
error[E0121]: Bad does not implement I.run
  --> <input>:2:11
   |
 2 | def Bad = class () implements I
   |           ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Ambiguous super.m: A, B. Write super(A).m()

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def A = interface ( def m = fn (): int -> ( 1 ) )
def B = interface ( def m = fn (): int -> ( 2 ) )
def C = class () implements A, B (
    def m = fn (): int -> ( super.m() )
)
```

```diagnostic
error[E0122]: Ambiguous super.m: A, B. Write super(A).m()
  --> <input>:4:29
   |
 4 |     def m = fn (): int -> ( super.m() )
   |                             ^^^^^
```

## Error: I is not callable

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def I = interface ( def m = fn (): int -> ( 1 ) )
print(I())
```

```diagnostic
error[E0214]: I is not callable
  --> <input>:2:7
   |
 2 | print(I())
   |       ^^^
```

## Diamond super(Parent) inside two-level nested closures in interface default

```babble
def B = interface (def f = fn (x: int): int -> (x))
def L = interface extends B (def f = fn (x: int): int -> (x + 10))
def R = interface extends B (def f = fn (x: int): int -> (x + 100))
def J = interface extends L, R (
    def f = fn (x: int): int -> ((fn (a: int) -> ((fn (b: int) -> (super(L).f(a) + super(R).f(b)))(a + 1)))(x))
)
def C = class () implements J
assert(C().f(2) == 115)
```
