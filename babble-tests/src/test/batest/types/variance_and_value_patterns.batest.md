# TypedTree front-end coverage: value patterns, variance, inference, iterables, bounds

Covers disallowed match value pattern forms (`BlockScopes`), compound-type generic variance (`TypeVariance`), callable inference eligibility and union numeric widening (`CallableTyper`), iterable resolution on bounded type variables and unions (`MemberTypes`), and generic bounds and primitive-array substitution (`TypeAnnotations`).

## var in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case var y = 2 then (0)
    else (1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'var'
  --> <input>:2:10
   |
 2 |     case var y = 2 then (0)
   |          ^^^ unexpected 'var'
```

## if in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case if true then (1) else (2) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: if. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case if true then (1) else (2) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## match in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case match 1 case 1 then (1) else (2) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: match. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case match 1 case 1 then (1) else (2) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## while in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case while false do (0) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: while. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case while false do (0) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## for in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case for x in 0..1 do (x) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: for. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case for x in 0..1 do (x) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## try in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case try (1) catch e (2) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: try. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case try (1) catch e (2) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## return in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def f = fn (): int -> (
    match 1
        case return 0 then (0)
        else (1)
)
println(f())
```

```diagnostic
error[E0010]: Syntax error: unexpected 'return'
  --> <input>:3:14
   |
 3 |         case return 0 then (0)
   |              ^^^^^^ unexpected 'return'
```

## break in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
while true then (
    match 1
        case break then (0)
        else (1)
)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'then'
  --> <input>:1:12
   |
 1 | while true then (
   |            ^^^^ expected 'do'
   |
   = help: use 'do' before a 'while' or 'for' loop body: 'while <cond> do ( ... )'
```

## continue in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
while true then (
    match 1
        case continue then (0)
        else (1)
)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'then'
  --> <input>:1:12
   |
 1 | while true then (
   |            ^^^^ expected 'do'
   |
   = help: use 'do' before a 'while' or 'for' loop body: 'while <cond> do ( ... )'
```

## throw in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case throw "x" then (0)
    else (1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'throw'
  --> <input>:2:10
   |
 2 |     case throw "x" then (0)
   |          ^^^^^ unexpected 'throw'
```

## fn in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case fn () -> (1) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: fn. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case fn () -> (1) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## class in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case class () then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: class. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case class () then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^
```

## record in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case record (x: int) then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: record. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case record (x: int) then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## interface in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case interface () then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: interface. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case interface () then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## object in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case object () then (0)
    else (1)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: object. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 |     case object () then (0)
   |     ^^^^^^^^^^^^^^^^^^^^^^^
```

## type alias in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case type int then (0)
    else (1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'type'
  --> <input>:2:10
   |
 2 |     case type int then (0)
   |          ^^^^ unexpected 'type'
```

## axiom in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case axiom wasm.m.f: fn (): int then (0)
    else (1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'axiom'
  --> <input>:2:10
   |
 2 |     case axiom wasm.m.f: fn (): int then (0)
   |          ^^^^^ unexpected 'axiom'
```

## init in value pattern

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
match 1
    case init () -> (0) then (0)
    else (1)
```

```diagnostic
error[E0010]: Syntax error: unexpected 'init'
  --> <input>:2:10
   |
 2 |     case init () -> (0) then (0)
   |          ^^^^ unexpected 'init'
```

## Const shared field is covariant

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (7))
def Box of T = class (def v: T)
def use = fn (b: Box of A): int -> (b.v.tag())
println(use(Box(B())))
```

```stdout
7
```

## Union field is covariant

```babble
# skip interpreter-lean: unsupported: 'match'
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (9))
def Box of T = class (def v: T | string)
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
def Box of T = class (def v: (H of T) & M)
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
def Box of T = class (def f: fn (fn (T): int): int)
def use = fn (b: Box of A): int -> (b.f(fn (a: A): int -> (a.tag())))
println(use(Box(fn (cb) -> (cb(B())))))
```

```stdout
3
```

## Contravariant function parameter prevents covariance

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def B = class () implements A
def Sink of T = class (def put: fn (T): int)
def use = fn (s: Sink of A): int -> (0)
println(use(Sink(fn (x: B): int -> (1))))
```

```diagnostic
error[E0201]: Type error: expected Sink(A), got Sink(B)
  --> <input>:5:13
   |
 5 | println(use(Sink(fn (x: B): int -> (1))))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Contravariant union parameter prevents covariance

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def B = class () implements A
def Sink of T = class (def put: fn (T | string): int)
def use = fn (s: Sink of A): int -> (0)
println(use(Sink(fn (x: B | string): int -> (1))))
```

```diagnostic
error[E0201]: Type error: expected Sink(A), got Sink(B | string)
  --> <input>:5:13
   |
 5 | println(use(Sink(fn (x: B | string): int -> (1))))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Contravariant intersection parameter prevents covariance

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def M = interface ()
def H of T = interface (def get: fn (): T)
def B = class () implements A
def Sink of T = class (def put: fn ((H of T) & M): int)
def use = fn (s: Sink of A): int -> (0)
println(use(Sink(fn (x: (H of B) & M): int -> (1))))
```

```diagnostic
error[E0201]: Type error: expected Sink(A), got Sink(B)
  --> <input>:7:13
   |
 7 | println(use(Sink(fn (x: (H of B) & M): int -> (1))))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Const shared box with array field is covariant

```babble
# skip interpreter-lean: unsupported: 'array'
def A = interface (def t: fn (): int)
def B = class () implements A (def t = fn (): int -> (4))
def Box of T = class (def a: array of T)
def mk = fn (): mut unique array of B? -> (def a = (array of B?)(1); a.set(0, B()); move(a))
def use = fn (b: shared Box of A?): int -> (match b.a.get(0) case def x: A then (x.t()) else (0))
println(use(Box(freeze(mk()))))
```

```stdout
4
```

## Mutable box with array field is invariant

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def B = class () implements A
def Box of T = class (def a: array of T?)
def use = fn (b: mut Box of A): int -> (0)
def arr: array of B? = (array of B?)(1)
println(use(Box(arr)))
```

```diagnostic
error[E0201]: Type error: expected Box(A), got Box(B?)
  --> <input>:6:13
   |
 6 | println(use(Box(arr)))
   |             ^^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:17
   |
 6 | println(use(Box(arr)))
   |                 ^^^
```

## Overloaded method covariant in return type

```babble
# skip interpreter-lean: unsupported: 'overload'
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
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def B = class () implements A
def Box of T = class (def v: T) (
    def f = overload (fn (): T -> (this.v), fn (x: T): T -> (x))
)
def use = fn (b: Box of A): int -> (0)
println(use(Box(B())))
```

```diagnostic
error[E0201]: Type error: expected Box(A), got Box(B)
  --> <input>:7:13
   |
 7 | println(use(Box(B())))
   |             ^^^^^^^^
```

## Nested generic class covariance and extra invariant parameter

```babble
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (8))
def Pair of (X, Y) = class (def x: X, def y: Y)
def Wrap of T = class (def p: Pair of (int, T))
def use = fn (w: Wrap of A): int -> (w.p.y.tag())
println(use(Wrap(Pair(1, B()))))
```

```stdout
8
```

## Nested invariant generic class prevents outer covariance

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def B = class () implements A
def Cell of X = class (var x: X)
def Wrap of T = class (def c: Cell of T)
def use = fn (w: mut Wrap of A): int -> (0)
println(use(Wrap(Cell(B()))))
```

```diagnostic
error[E0201]: Type error: expected Wrap(A), got Wrap(B)
  --> <input>:6:13
   |
 6 | println(use(Wrap(Cell(B()))))
   |             ^^^^^^^^^^^^^^^
```

## Const shared box with list and map fields is covariant

```babble
# skip interpreter-lean: unsupported: 'list'
def A = interface (def tag: fn (): int)
def B = class () implements A (def tag = fn (): int -> (11))
def Box of T = class (def xs: list of T, def m: map of (string, T))
def use = fn (b: shared Box of A): int -> (b.xs.get(0).tag())
println(use(Box(freeze(list(B())), freeze(map(entry("k", B()))))))
```

```stdout
11
```

## Mutable box with list field is invariant

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def A = interface ()
def B = class () implements A
def Box of T = class (def xs: list of T)
def use = fn (b: mut Box of A): int -> (0)
def xs: list of B = list(B())
println(use(Box(xs)))
```

```diagnostic
error[E0201]: Type error: expected Box(A), got Box(B)
  --> <input>:6:13
   |
 6 | println(use(Box(xs)))
   |             ^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:17
   |
 6 | println(use(Box(xs)))
   |                 ^^
```

## Single secondary init infers parameter type from call site

```babble
# skip interpreter-lean: unsupported: explicit init constructors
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
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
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

```diagnostic
error[E0202]: Missing type: x
  --> <input>:3:11
   |
 3 |     init (x) -> (
   |           ^
```

## Interface method requires parameter annotation

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def I = interface (
    def f = fn (x): int -> (1)
)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:2:17
   |
 2 |     def f = fn (x): int -> (1)
   |                 ^
```

## Class assigned to var is not call-site inferred

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
var C = class (x) (
    def v = x
)
println(C(1).v)
```

```diagnostic
error[E0202]: Missing type: x
  --> <input>:1:16
   |
 1 | var C = class (x) (
   |                ^
```

## Function returning union widens int member to double

```babble
# skip interpreter-lean: unsupported: 'match'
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

## For loop over bounded type variable and shared bounded type variable

```babble
# skip interpreter-lean: unsupported: 'list'
def sum of (T: list of int) = fn (xs: T, fxs: shared T): int -> (
    var s = 0
    for x in xs do (s = s + x)
    for y in fxs do (s = s + y)
    s
)
println(sum(list(1, 2), freeze(list(3, 4))))
```

```stdout
10
```

## For loop over union of list and array uses dynamic union

```babble
# skip interpreter-lean: unsupported: 'array'
def sum = fn (xs: list of int | array of int): int -> (
    var s = 0
    for x in xs do (s = s + x)
    s
)
def a: mut array of int = (array of int)(2)
a.set(0, 10)
a.set(1, 20)
println(sum(list(1, 2)) + sum(a))
```

```stdout
33
```

## For loop over shared union of list and set

```babble
# skip interpreter-lean: unsupported: 'list'
def sum = fn (xs: shared (list of int | set of int)): int -> (
    var s = 0
    for x in xs do (s = s + x)
    s
)
println(sum(freeze(list(4, 5))) + sum(freeze(set(6))))
```

```stdout
15
```

## For loop over union with non-iterable member fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def sum = fn (xs: list of int | int): int -> (
    var s = 0
    for x in xs do (s = s + x)
    s
)
println(sum(1))
```

```diagnostic
error[E0201]: Not iterable: list(int) | int
  --> <input>:3:14
   |
 3 |     for x in xs do (s = s + x)
   |              ^^
```

## Type argument violating upper bound fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def I = interface ()
def Box of (T: I) = class (def v: T)
def f = fn (b: Box of int): int -> (0)
println(0)
```

```diagnostic
error[E0205]: Type error: type argument int does not satisfy bound I
  --> <input>:3:23
   |
 3 | def f = fn (b: Box of int): int -> (0)
   |                       ^^^
```

## Wrong number of type arguments fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def Box of T = class (def v: T)
def f = fn (b: Box of (int, int)): int -> (0)
println(0)
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:2:16
   |
 2 | def f = fn (b: Box of (int, int)): int -> (0)
   |                ^^^^^^^^^^^^^^^^^
```

## Generic class with array of T rejects primitive type argument

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def Buf of T = class (def a: array of T)
def f = fn (b: Buf of int): int -> (0)
println(0)
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of T
  --> <input>:2:23
   |
 2 | def f = fn (b: Buf of int): int -> (0)
   |                       ^^^
```

## Generic class with array of T accepts reference type argument

```babble
# skip interpreter-lean: unsupported: 'array'
def Buf of T = class (def a: array of T)
def a = (array of string?)(1)
a.set(0, "hi")
def b: Buf of string? = Buf(freeze(move(a)))
println(b.a.get(0))
```

```stdout
hi
```

## Range pattern diagnostics and range equality

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def x: any = 2
println(match x case 1..5 then (1) else (0))
```

```diagnostic
error[E0412]: Ambiguous range pattern: any. Use case in lo..hi or case == (lo..hi)
  --> <input>:2:22
   |
 2 | println(match x case 1..5 then (1) else (0))
   |                      ^^^^
```

## Ambiguous range pattern on union with range

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def f = fn (x: int | range of int): int -> (match x case 1..5 then (1) else (0))
println(f(2))
```

```diagnostic
error[E0412]: Ambiguous range pattern: int | range(int). Use case in lo..hi or case == (lo..hi)
  --> <input>:1:58
   |
 1 | def f = fn (x: int | range of int): int -> (match x case 1..5 then (1) else (0))
   |                                                          ^^^^
```

## Pure range scrutinee uses range equality

```babble
# skip interpreter-lean: unsupported: 'match'
def r = 1..5
println(match r case 1..5 then (1) else (0))
```

```stdout
1
```

## Range pattern with nullable lower bound fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def lo: int? = 1
println(match 2 case lo..5 then (1) else (0))
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:2:22
   |
 2 | println(match 2 case lo..5 then (1) else (0))
   |                      ^^
```

## Range pattern with nullable upper bound fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def hi: int? = 5
println(match 2 case 1..hi then (1) else (0))
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:2:25
   |
 2 | println(match 2 case 1..hi then (1) else (0))
   |                         ^^
```

## Range pattern on incomparable scrutinee fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
println(match "a" case 1..5 then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: string cannot match 1..5
  --> <input>:1:24
   |
 1 | println(match "a" case 1..5 then (1) else (0))
   |                        ^^^^
```

## Range pattern with non-integer step fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
println(match 2 case (1..5).step(1.5) then (1) else (0))
```

```diagnostic
error[E0201]: Not an integer: 1.5
  --> <input>:1:34
   |
 1 | println(match 2 case (1..5).step(1.5) then (1) else (0))
   |                                  ^^^
```

## Array destructure on non-array scrutinee fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def x: int = 1
println(match x case def a: array of string(def h) then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is array of string
  --> <input>:2:22
   |
 2 | println(match x case def a: array of string(def h) then (1) else (0))
   |                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Bare array destructure on non-array scrutinee fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def x: int = 1
println(match x case def a: array(def h) then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is array
  --> <input>:2:22
   |
 2 | println(match x case def a: array(def h) then (1) else (0))
   |                      ^^^^^^^^^^^^^^^^^^^
```

## Bare array destructure on any, shared any, and array union

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: any, fx: shared any, u: array of int | array of string): int -> (
    def a = match x case is array(def _) then (1) else (0)
    def b = match fx case is array(def _) then (2) else (0)
    def c = match u case def _: array(def _) then (3) else (0)
    a + b + c
)
def ai = (array of int)(1)
ai.set(0, 7)
def fa: shared any = freeze((array of int)(1))
println(f(ai, fa, ai))
```

```stdout
6
```

## Relational equality pattern on incompatible type fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
println(match 1 case == "a" then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match =="a"
  --> <input>:1:22
   |
 1 | println(match 1 case == "a" then (1) else (0))
   |                      ^^^^^^
```

## Relational ordering pattern with nullable rhs fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def f = fn io (b: int?): int -> (match 1 case < b then (1) else (0))
println(f(2))
```

<!-- # QUESTIONABLE: Impossible relational pattern inside fn io emits spurious E0303 (Case expression must be pure) alongside E0412 -->

```diagnostic
error[E0303]: Case expression must be pure: performs I/O or external mutation
  --> <input>:1:47
   |
 1 | def f = fn io (b: int?): int -> (match 1 case < b then (1) else (0))
   |                                               ^^^

error[E0412]: Impossible pattern: int cannot match <b
  --> <input>:1:47
   |
 1 | def f = fn io (b: int?): int -> (match 1 case < b then (1) else (0))
   |                                               ^^^
```

## Relational ordering pattern on incomparable type fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
println(match "a" case < 1 then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: string cannot match <1
  --> <input>:1:24
   |
 1 | println(match "a" case < 1 then (1) else (0))
   |                        ^^^
```

## Relational ordering pattern on null scrutinee fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def f = fn io (x: null): int -> (match x case < 1 then (1) else (0))
println(f(null))
```

<!-- # QUESTIONABLE: Impossible relational pattern inside fn io emits spurious E0303 (Case expression must be pure) alongside E0412 -->

```diagnostic
error[E0303]: Case expression must be pure: performs I/O or external mutation
  --> <input>:1:47
   |
 1 | def f = fn io (x: null): int -> (match x case < 1 then (1) else (0))
   |                                               ^^^

error[E0412]: Impossible pattern: null cannot match <1
  --> <input>:1:47
   |
 1 | def f = fn io (x: null): int -> (match x case < 1 then (1) else (0))
   |                                               ^^^
```

## List destructure on non-list scrutinee with binding fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def x: int = 1
println(match x case def w: list(def h) then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match is list(any?)
  --> <input>:2:22
   |
 2 | println(match x case def w: list(def h) then (1) else (0))
   |                      ^^^^^^^^^^^^^^^^^^
```

## Named argument in list sequence pattern fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
println(match list(1) case is list(a: def h) then (1) else (0))
```

```diagnostic
error[E0412]: Named argument not allowed in sequence pattern
  --> <input>:1:36
   |
 1 | println(match list(1) case is list(a: def h) then (1) else (0))
   |                                    ^^^^^^^^
```

## List destructure with bad element pattern fails

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
println(match list(1) case is list("bad") then (1) else (0))
```

```diagnostic
error[E0412]: Impossible pattern: int cannot match "bad"
  --> <input>:1:36
   |
 1 | println(match list(1) case is list("bad") then (1) else (0))
   |                                    ^^^^^
```

## List destructure with rest-only pattern and shared list and shared any

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (u: list of int | string, fl: shared list of int, fa: shared any): int -> (
    def a = match u case is list(...def rest) then (rest.size()) case def s: string then (s.length())
    def b = match fl case is list(def h) then (h) else (0)
    def c = match fa case is list(def _) then (1) else (0)
    a + b + c
)
println(f(list(1, 2), freeze(list(10)), freeze(list(5))))
```

```stdout
13
```

## Generic class secondary init with array of T rejects primitive type argument

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def Buf of T = class () (
    init (a: array of T) -> ()
)
def f = fn (b: Buf of int): int -> (0)
println(0)
```

```diagnostic
error[E0220]: Type error: type argument int cannot be a primitive in array of T
  --> <input>:4:23
   |
 4 | def f = fn (b: Buf of int): int -> (0)
   |                       ^^^
```

## Generic class member with array of T rejects primitive type argument

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def Buf of T = class () (
    def m = fn (): array of T? -> (null)
)
def f = fn (b: Buf of int): int -> (0)
println(0)
```

```diagnostic
error[E0306]: Type error: expected array of borrowed T?, got null
  --> <input>:2:36
   |
 2 |     def m = fn (): array of T? -> (null)
   |                                    ^^^^
```

## Generic class inheriting generic interface with array of T rejects primitive type argument

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: regex expectation
def Base of T = interface (def m: fn (): array of T?)
def Sub of T = class () implements Base of T (
    def m = fn (): array of T? -> (null)
)
def f = fn (b: Sub of int): int -> (0)
println(0)
```

```diagnostic
error[E0306]: Type error: expected array of borrowed T?, got null
  --> <input>:3:36
   |
 3 |     def m = fn (): array of T? -> (null)
   |                                    ^^^^
```
