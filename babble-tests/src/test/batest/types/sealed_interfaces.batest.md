# Sealed interfaces (BIP099-D1, BIP099-D2)

## Contextual keyword: sealed remains a valid identifier

```babble
def sealed = 42
def f = fn (sealed: int): int -> (sealed + 1)
assert(sealed == 42 and f(sealed) == 43)
```

## Exhaustive match on sealed interface with records and classes

```babble
# skip interpreter-lean: unsupported: 'match'
def E = sealed interface ()
def N = record (v: int) implements E
def A = record (l: E, r: E) implements E
def Z = class () implements E

def ev = fn (e: E): int -> (
    match e
    case is N(def v) then (v)
    case is A(def l, def r) then (ev(l) + ev(r))
    case is Z then (0)
)

assert(ev(A(N(10), A(Z(), N(32)))) == 42)
```

## Nested sealed interface hierarchy flattens to concrete leaf variants

```babble
# skip interpreter-lean: unsupported: 'match'
def N = sealed interface ()
def S = sealed interface extends N ()
def L = record (x: int) implements N
def P = record (m: string) implements S
def R = record (v: int) implements S

def d = fn (n: N): int -> (
    match n
    case is L(def x) then (x)
    case is P(def m) then (m.length())
    case is R(def v) then (v * 2)
)

assert(d(L(1)) == 1 and d(P("ab")) == 2 and d(R(7)) == 14)
```

## Generic sealed interface with specialized subtype pruning

```babble
# skip interpreter-lean: unsupported: 'match'
def Box of _T = sealed interface ()
def IB = record (v: int) implements Box of int
def SB = record (s: string) implements Box of string
def AB of T = record (x: T) implements Box of T

def f = fn (b: Box of string): string -> (
    match b
    case is SB(def s) then (s)
    case is AB(def x) then (x)
)

assert(f(SB("a")) == "a" and f(AB of string ("b")) == "b")
```

## Flow-sensitive narrowing and subtraction on sealed interface

```babble
# skip interpreter-lean: unsupported: 'is'
def Shape = sealed interface ()
def Circle = record (r: int) implements Shape
def Square = record (s: int) implements Shape

def measure = fn (sh: Shape): int -> (
    if sh is Circle then (sh.r * 2) else (sh.s * 4)
)

assert(measure(Circle(5)) == 10)
assert(measure(Square(3)) == 12)
```

## Recursive immutable sealed interface is deeply immutable and Sync

```babble
# skip interpreter-lean: unsupported: 'parallel'
def Tree = sealed interface ()
def Leaf = record (v: int) implements Tree
def Br = record (l: Tree, r: Tree) implements Tree

def sum = fn (t: Tree): int -> (
    if t is Leaf then (t.v) else (sum(t.l) + sum(t.r))
)

def root: Tree = Br(Leaf(10), Br(Leaf(20), Leaf(12)))
def total = parallel (def a = sum(root); def b = sum(root)) then (a + b)
assert(total == 84)
```

## Cross-module exhaustive match on exported sealed interface

```babble
# babble module=adt.ba
export def Option = sealed interface ()
export def Some = record (v: int) implements Option
export def None = record () implements Option
```

```babble
# skip interpreter-lean: unsupported: 'match'
def adt = import("adt.ba")
def unwrapOr = fn (o: adt.Option, fallback: int): int -> (
    match o
    case is adt.Some(def v) then (v)
    case is adt.None then (fallback)
)
assert(unwrapOr(adt.Some(9), 0) == 9)
assert(unwrapOr(adt.None(), 5) == 5)
```

## Error: non-exhaustive match on sealed interface names missing subtype

```babble
# skip interpreter-lean: static type error
def Color = sealed interface ()
def Red = record () implements Color
def Blue = record () implements Color

def f = fn (c: Color): int -> (
    match c
    case is Red then (1)
)
```

```diagnostic
error[E0410]: Non-exhaustive match: missing Blue
  --> <input>:6:5
   |
 6 | |     match c
 7 | |     case is Red then (1)
   | |^
   |
   = help: add a matching arm for Blue or an 'else' branch
```

## Error: cannot implement sealed interface outside its declaring module

```babble
# babble module=closed.ba
export def Sealed = sealed interface ()
export def A = record () implements Sealed
```

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: static type error
def closed = import("closed.ba")
def Sneaky = record () implements closed.Sealed
```

```diagnostic
error[E0122]: Cannot implement sealed interface Sealed outside its declaring module
  --> <input>:2:14
   |
 2 | def Sneaky = record () implements closed.Sealed
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: open sub-interface cannot extend sealed interface

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: static type error
def Base = sealed interface ()
def OpenSub = interface extends Base ()
```

```diagnostic
error[E0122]: Interface OpenSub extending sealed interface Base must also be sealed
  --> <input>:2:15
   |
 2 | def OpenSub = interface extends Base ()
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: anonymous class cannot implement top-level sealed interface

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: static type error
def Top = sealed interface ()
def A = record () implements Top
def make = fn (): Top -> ((class () implements Top ())())
```

```diagnostic
error[E0122]: Local or anonymous type cannot implement top-level sealed interface Top
  --> <input>:3:28
   |
 3 | def make = fn (): Top -> ((class () implements Top ())())
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: exported sealed interface exposes non-exported subtype

```babble
# babble module=bad_export.ba
export def Pub = sealed interface ()
def Secret = record () implements Pub
```

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: static type error
def bad = import("bad_export.ba")
```

```diagnostic
error[E0125]: Exported sealed interface Pub exposes non-exported subtype Secret: export Secret
  --> bad_export.ba:2:14
   |
 2 | def Secret = record () implements Pub
   |              ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Soundness: sealed interface with mutable subtype is not deeply immutable

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: static type error
def Node = sealed interface ()
def Imm = record (x: int) implements Node
def Mut = class (var x: int) implements Node

def hold = fn (n: Node): shared Node -> (n)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:5:41
   |
 5 | def hold = fn (n: Node): shared Node -> (n)
   |                                         ^^^
```

## Generic sealed interface prunes disjoint and bounded subtypes

```babble
# skip interpreter-lean: unsupported: 'match'
def Expr of _T = sealed interface ()
def IntLit = record (v: int) implements Expr of int
def StrLit = record (s: string) implements Expr of string
def BoolBox of (B: bool) = record (b: B) implements Expr of B
def eval = fn (e: Expr of int): int -> (match e case is IntLit(def v) then (v))
assert(eval(IntLit(3)) == 3)
```

## Generic sealed interface prunes repeated and phantom type-variable subtypes

```babble
# skip interpreter-lean: unsupported: 'match'
def Val of _T = sealed interface ()
def PairVal of (A: int | string) = record (a: A, b: A) implements Val of A
def Phantom of (_U: int | string) = record (tag: int) implements Val of int
def sum = fn (e: Val of int): int -> (
    match e
    case is PairVal(def a: int, def b: int) then (a + b)
    case is Phantom(def t) then (t)
)
assert(sum(PairVal(4, 5)) == 9 and sum(Phantom of int (7)) == 7)
```

## Generic two-parameter sealed interface prunes repeated type-variable mismatch

```babble
# skip interpreter-lean: unsupported: 'match'
def Bi of (_A, _B) = sealed interface ()
def Same of T = record (a: T, b: T) implements Bi of (T, T)
def Diff of (A, B) = record (a: A, b: B) implements Bi of (A, B)
def pick = fn (x: Bi of (int, string)): string -> (
    match x case is Diff(def a: int, def b: string) then (b + a)
)
assert(pick(Diff(2, "ok")) == "ok2")
```
