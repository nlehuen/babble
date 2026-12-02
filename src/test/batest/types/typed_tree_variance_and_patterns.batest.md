# TypedTree front-end coverage: value patterns, variance, inference, iterables, bounds

Covers disallowed match value pattern forms (`BlockScopes`), compound-type generic variance (`TypeVariance`), callable inference eligibility and union numeric widening (`CallableTyper`), iterable resolution on bounded type variables and unions (`MemberTypes`), and generic bounds and primitive-array substitution (`TypeAnnotations`).

## var in value pattern

```babble
match 1
    case var y = 2 then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: var.*
```

## if in value pattern

```babble
match 1
    case if true then (1) else (2) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: if.*
```

## match in value pattern

```babble
match 1
    case match 1 case 1 then (1) else (2) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: match.*
```

## while in value pattern

```babble
match 1
    case while false then (0) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: while.*
```

## for in value pattern

```babble
match 1
    case for x in 0..1 then (x) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: for.*
```

## try in value pattern

```babble
match 1
    case try (1) catch e then (2) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: try.*
```

## return in value pattern

```babble
def f = fn (): int -> (
    match 1
        case return 0 then (0)
        else (1)
)
println(f())
```

```error
# error regex
.*Not a value pattern: return.*
```

## break in value pattern

```babble
while true then (
    match 1
        case break then (0)
        else (1)
)
```

```error
# error regex
.*Not a value pattern: break.*
```

## continue in value pattern

```babble
while true then (
    match 1
        case continue then (0)
        else (1)
)
```

```error
# error regex
.*Not a value pattern: continue.*
```

## throw in value pattern

```babble
match 1
    case throw "x" then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: throw.*
```

## fn in value pattern

```babble
match 1
    case fn () -> (1) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: fn.*
```

## class in value pattern

```babble
match 1
    case class () () then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: class.*
```

## record in value pattern

```babble
match 1
    case record (x: int) () then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: record.*
```

## interface in value pattern

```babble
match 1
    case interface () then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: interface.*
```

## object in value pattern

```babble
match 1
    case object () then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: object.*
```

## type alias in value pattern

```babble
match 1
    case type int then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: type.*
```

## axiom in value pattern

```babble
match 1
    case axiom wasm.m.f: fn (): int then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: axiom.*
```

## init in value pattern

```babble
match 1
    case init () -> (0) then (0)
    else (1)
```

```error
# error regex
.*Not a value pattern: init.*
```

## Frozen field is covariant

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (7))
def Box of T = class (def v: frozen T) ()
def use = fn (b: Box of A): int -> (b.v.tag())
println(use(Box(freeze(B()))))
```

```stdout
7
```

## Union field is covariant

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (9))
def Box of T = class (def v: T | string) ()
def use = fn (b: Box of A): int -> (
    match b.v
        case def a: A then (a.tag())
        else (0)
)
println(use(Box(B())))
```

```stdout
9
```

## Intersection field is covariant

```babble
def A = interface (def tag: fn (): int)
def M = interface ()
def H of T = interface (def get: fn (): T)
def B = class () implements A (def tag = fn (): int -> (5))
def HB = class (def x: B) implements H of B, M (def get = fn (): B -> (this.x))
def Box of T = class (def v: (H of T) & M) ()
def use = fn (b: Box of A): int -> (b.v.get().tag())
println(use(Box(HB(B()))))
```

```stdout
5
```

## Function field covariance and contravariance

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (3))
def Box of T = class (def f: fn (fn (T): int): int) ()
def use = fn (b: Box of A): int -> (b.f(fn (a: A): int -> (a.tag())))
println(use(Box(fn (cb) -> (cb(B())))))
```

```stdout
3
```

## Contravariant function parameter prevents covariance

```babble
def A = interface ()
def B = class () implements A ()
def Sink of T = class (def put: fn (T): int) ()
def use = fn (s: Sink of A): int -> (0)
println(use(Sink(fn (x: B): int -> (1))))
```

```error
# error regex
.*Type error.*
```

## Contravariant union parameter prevents covariance

```babble
def A = interface ()
def B = class () implements A ()
def Sink of T = class (def put: fn (T | string): int) ()
def use = fn (s: Sink of A): int -> (0)
println(use(Sink(fn (x: B | string): int -> (1))))
```

```error
# error regex
.*Type error.*
```

## Contravariant intersection parameter prevents covariance

```babble
def A = interface ()
def M = interface ()
def H of T = interface (def get: fn (): T)
def B = class () implements A ()
def Sink of T = class (def put: fn ((H of T) & M): int) ()
def use = fn (s: Sink of A): int -> (0)
println(use(Sink(fn (x: (H of B) & M): int -> (1))))
```

```error
# error regex
.*Type error.*
```

## Frozen box with array field is covariant

```babble
def A = interface (def t: fn (): int)
def B = class () implements A (def t = fn (): int -> (4))
def Box of T = class (unique u: array of T) (def a = u)
def mk = fn (): array of B? -> (def a = (array of B?)(1); a.set(0, B()); a)
def use = fn (b: frozen Box of A?): int -> (match b.a.get(0) case def x: A then (x.t()) else (0))
println(use(freeze(Box(mk()))))
```

```stdout
4
```

## Mutable box with array field is invariant

```babble
def A = interface ()
def B = class () implements A ()
def Box of T = class (def a: array of T?) ()
def use = fn (mut b: Box of A): int -> (0)
def arr: array of B? = (array of B?)(1)
println(use(Box(arr)))
```

```error
# error regex
.*Type error.*
```

## Overloaded method covariant in return type

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (6))
def Box of T = class (def v: T) (
    def get = overload (fn (): T -> (this.v), fn (i: int): T -> (this.v))
)
def use = fn (b: Box of A): int -> (b.get(0).tag())
println(use(Box(B())))
```

```stdout
6
```

## Overloaded method with contravariant alternative is invariant

```babble
def A = interface ()
def B = class () implements A ()
def Box of T = class (def v: T) (
    def f = overload (fn (): T -> (this.v), fn (x: T): T -> (x))
)
def use = fn (b: Box of A): int -> (0)
println(use(Box(B())))
```

```error
# error regex
.*Type error.*
```

## Nested generic class covariance and extra invariant parameter

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (8))
def Pair of (X, Y) = class (def x: X, def y: Y) ()
def Wrap of T = class (def p: Pair of (int, T)) ()
def use = fn (w: Wrap of A): int -> (w.p.y.tag())
println(use(Wrap(Pair(1, B()))))
```

```stdout
8
```

## Nested invariant generic class prevents outer covariance

```babble
def A = interface ()
def B = class () implements A ()
def Cell of X = class (var x: X) ()
def Wrap of T = class (def c: Cell of T) ()
def use = fn (mut w: Wrap of A): int -> (0)
println(use(Wrap(Cell(B()))))
```

```error
# error regex
.*Type error.*
```

## Frozen box with list and map fields is covariant

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (11))
def Box of T = class (unique uxs: list of T, unique um: map of (string, T)) (def xs = uxs; def m = um)
def use = fn (b: frozen Box of A): int -> (b.xs.get(0).tag())
println(use(freeze(Box(list(B()), map(entry("k", B()))))))
```

```stdout
11
```

## Mutable box with list field is invariant

```babble
def A = interface ()
def B = class () implements A ()
def Box of T = class (def xs: list of T) ()
def use = fn (mut b: Box of A): int -> (0)
def xs: list of B = list(B())
println(use(Box(xs)))
```

```error
# error regex
.*Type error.*
```

## Single secondary init infers parameter type from call site

```babble
def C = class () (
    var v: int = 0
    init (x) -> (
        this.v = x
    )
)
println(C(42).v)
```

```stdout
42
```

## Multi-init class requires parameter annotations

```babble
def C = class () (
    var v: int = 0
    init (x) -> (
        this.v = x
    )
    init () -> (
        this.v = 1
    )
)
println(C(42).v)
```

```error
# error regex
.*Missing type: x.*
```

## Interface method requires parameter annotation

```babble
def I = interface (
    def f = fn (x): int -> (1)
)
```

```error
# error regex
.*Missing type: x.*
```

## Class assigned to var is not call-site inferred

```babble
var C = class (x) (
    def v = x
)
println(C(1).v)
```

```error
# error regex
.*Missing type: x.*
```

## Function returning union widens int member to double

```babble
def f = fn (b: bool): double | string -> (
    if b then (1) else ("a")
)
def r: double | string = f(true)
println(
    match r
        case def d: double then (d)
        else (0.0)
)
```

```stdout
1.0
```

## For loop over bounded type variable and frozen bounded type variable

```babble
def sum = fn of (T: list of int) (xs: T, fxs: frozen T): int -> (
    var s = 0
    for x in xs then (s = s + x)
    for y in fxs then (s = s + y)
    s
)
println(sum(list(1, 2), freeze(list(3, 4))))
```

```stdout
10
```

## For loop over union of list and array uses dynamic union

```babble
def sum = fn (xs: list of int | array of int): int -> (
    var s = 0
    for x in xs then (s = s + x)
    s
)
def a: array of int = (array of int)(2)
a.set(0, 10)
a.set(1, 20)
println(sum(list(1, 2)) + sum(a))
```

```stdout
33
```

## For loop over frozen union of list and set

```babble
def sum = fn (xs: frozen (list of int | set of int)): int -> (
    var s = 0
    for x in xs then (s = s + x)
    s
)
println(sum(freeze(list(4, 5))) + sum(freeze(set(6))))
```

```stdout
15
```

## For loop over union with non-iterable member fails

```babble
def sum = fn (xs: list of int | int): int -> (
    var s = 0
    for x in xs then (s = s + x)
    s
)
println(sum(1))
```

```error
# error regex
.*Not iterable.*
```

## Type argument violating upper bound fails

```babble
def I = interface ()
def Box of (T: I) = class (def v: T) ()
def f = fn (b: Box of int): int -> (0)
println(0)
```

```error
# error regex
.*does not satisfy bound.*
```

## Wrong number of type arguments fails

```babble
def Box of T = class (def v: T) ()
def f = fn (b: Box of (int, int)): int -> (0)
println(0)
```

```error
# error regex
.*Wrong number of type arguments.*
```

## Generic class with array of T rejects primitive type argument

```babble
def Buf of T = class (def a: array of T) ()
def f = fn (b: Buf of int): int -> (0)
println(0)
```

```error
# error regex
.*Type error.*
```

## Generic class with array of T accepts reference type argument

```babble
def Buf of T = class (def a: array of T) ()
def a: array of string? = (array of string?)(1)
a.set(0, "hi")
def b: Buf of string? = Buf(a)
println(b.a.get(0))
```

```stdout
hi
```

## Range pattern diagnostics and range equality

```babble
def x: any = 2
println(match x case 1..5 then (1) else (0))
```

```error
# error regex
.*Ambiguous range pattern.*
```

## Ambiguous range pattern on union with range

```babble
def f = fn (x: int | range of int): int -> (match x case 1..5 then (1) else (0))
println(f(2))
```

```error
# error regex
.*Ambiguous range pattern.*
```

## Pure range scrutinee uses range equality

```babble
def r = 1..5
println(match r case 1..5 then (1) else (0))
```

```stdout
1
```

## Range pattern with nullable lower bound fails

```babble
def lo: int? = 1
println(match 2 case lo..5 then (1) else (0))
```

```error
# error regex
.*Range bound cannot be null.*
```

## Range pattern with nullable upper bound fails

```babble
def hi: int? = 5
println(match 2 case 1..hi then (1) else (0))
```

```error
# error regex
.*Range bound cannot be null.*
```

## Range pattern on incomparable scrutinee fails

```babble
println(match "a" case 1..5 then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## Range pattern with non-integer step fails

```babble
println(match 2 case (1..5).step(1.5) then (1) else (0))
```

```error
# error regex
.*Not an integer.*
```

## Array destructure on non-array scrutinee fails

```babble
def x: int = 1
println(match x case def a: array of string(def h) then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## Bare array destructure on non-array scrutinee fails

```babble
def x: int = 1
println(match x case def a: array(def h) then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## Bare array destructure on any, frozen any, and array union

```babble
def f = fn (x: any, fx: frozen any, u: array of int | array of string): int -> (
    def a = match x case is array(def h) then (1) else (0)
    def b = match fx case is array(def h) then (2) else (0)
    def c = match u case def w: array(def h) then (3) else (0)
    a + b + c
)
def ai = (array of int)(1)
ai.set(0, 7)
def fa: frozen any = freeze((array of int)(1))
println(f(ai, fa, ai))
```

```stdout
6
```

## Relational equality pattern on incompatible type fails

```babble
println(match 1 case == "a" then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## Relational ordering pattern with nullable rhs fails

```babble
def f = fn io (b: int?): int -> (match 1 case < b then (1) else (0))
println(f(2))
```

```error
# error regex
.*Case expression must be pure.*
```

## Relational ordering pattern on incomparable type fails

```babble
println(match "a" case < 1 then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## Relational ordering pattern on null scrutinee fails

```babble
def f = fn io (x: null): int -> (match x case < 1 then (1) else (0))
println(f(null))
```

```error
# error regex
.*Case expression must be pure.*
```

## List destructure on non-list scrutinee with binding fails

```babble
def x: int = 1
println(match x case def w: list(def h) then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## Named argument in list sequence pattern fails

```babble
println(match list(1) case is list(a: def h) then (1) else (0))
```

```error
# error regex
.*Named argument not allowed in sequence pattern.*
```

## List destructure with bad element pattern fails

```babble
println(match list(1) case is list("bad") then (1) else (0))
```

```error
# error regex
.*Impossible pattern.*
```

## List destructure with rest-only pattern and frozen list and frozen any

```babble
def f = fn (u: list of int | string, fl: frozen list of int, fa: frozen any): int -> (
    def a = match u case is list(...def rest) then (rest.size()) case def s: string then (s.length())
    def b = match fl case is list(def h) then (h) else (0)
    def c = match fa case is list(def h) then (1) else (0)
    a + b + c
)
println(f(list(1, 2), freeze(list(10)), freeze(list(5))))
```

```stdout
13
```

## Generic class secondary init with array of T rejects primitive type argument

```babble
def Buf of T = class () (
    init (a: array of T) -> ()
)
def f = fn (b: Buf of int): int -> (0)
println(0)
```

```error
# error regex
.*Type error.*
```

## Generic class member with array of T rejects primitive type argument

```babble
def Buf of T = class () (
    def m = fn (): array of T? -> (null)
)
def f = fn (b: Buf of int): int -> (0)
println(0)
```

```error
# error regex
.*Type error.*
```

## Generic class inheriting generic interface with array of T rejects primitive type argument

```babble
def Base of T = interface (def m: fn (): array of T?)
def Sub of T = class () implements Base of T (
    def m = fn (): array of T? -> (null)
)
def f = fn (b: Sub of int): int -> (0)
println(0)
```

```error
# error regex
.*Type error.*
```
