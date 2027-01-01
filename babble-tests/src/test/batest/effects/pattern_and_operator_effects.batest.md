# Analysis coverage specs for `BIP053-I1` canonical `TypedTree`

Covers `MatchExhaustiveness` range subsumption, `MatchEffectAnalyzer` nested pattern bindings, `ScpTerminationExtractor` pattern/expression walks, `OperatorAndLoopEffectAnalyzer` operator & iterable flows, `InitEffectAnalyzer` default-param ownership, `CallTargetResolver` union calls, and `DispatchTargetDeriver` range ops.

## Match range subsumption across double ranges

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: double): int -> (
    match x
    case 0.0..10.0 then (1)
    case 2.0..<10.0 then (2)
    else (0)
)
println(f(3.0))
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:4:5
   |
 4 |     case 2.0..<10.0 then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^
```

## Match stepped range subsumption and scalar containment

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (x: int): int -> (
    match x
    case (0..10).step(2) then (1)
    case (0..10).step(4) then (2)
    else (0)
)
println(f(4))
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:4:5
   |
 4 |     case (0..10).step(4) then (2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Match integer range with double scalar and empty range

```babble
# skip interpreter-lean: unsupported: 'match'
# skip wasm: not portable: range of Comparable
def f = fn (x: int | double, hi: int): int -> (
    match x
    case 0..10 then (1)
    case 5.5 then (2)
    case 10..hi then (3)
    else (0)
)
println(f(4, 0) + f(5.5, 0))
```

```stdout
2
```

## Match double range with half-open endpoint and empty double range

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: double): int -> (
    match x
    case 0.0..<10.0 then (1)
    case 10.0..20.0 then (2)
    case 0.0..<0.0 then (3)
    else (0)
)
println(f(5.0) + f(10.0))
```

```stdout
3
```

## Match char range on char and int range on int

```babble
# skip interpreter-lean: expects a front-end error
def fc = fn (c: char): int -> (match c case 'a'..'z' then (1) case 'a'..'m' then (2) else (0))
println(fc('b'))
```

```diagnostic
error[E0411]: Unreachable case: already matched by earlier case
  --> <input>:1:63
   |
 1 | def fc = fn (c: char): int -> (match c case 'a'..'z' then (1) case 'a'..'m' then (2) else (0))
   |                                                               ^^^^^^^^^^^^^^^^^^^^^^
```

## Match whole binding with nested record, sequence, and type-test sub-patterns

```babble
# skip interpreter-lean: unsupported: 'match'
def P = record (a: int, b: int)
def f = fn (v: P | list of int | int): int -> (
    match v
    case def w: P(1, _) then (w.a)
    case def w: P(def x, _) then (w.b + x)
    case def w: list(1, _) then (w.size())
    case def _: list(def h, ...def t) then (h + t.size())
    case def w: int then (w)
    else (0)
)
println(f(P(1, 9)) + f(P(2, 3)) + f(list(1, 8)) + f(list(4, 5)) + f(10))
```

```stdout
23
```

## SCP recursion with whole-binding record and widening return

```babble
# skip interpreter-lean: unsupported: 'match'
def Node = record (v: int, next: Node?)
def sumNodes = fn (n: Node?): double -> (
    match n
    case null then (0)
    case def _: Node(def v, def rest) then (v + sumNodes(rest))
)
println(sumNodes(Node(1, Node(2, null))))
```

```stdout
3.0
```

## SCP recursion with sequence destructuring whole binding

```babble
# skip interpreter-lean: unsupported: 'match'
def dropSeq = fn (xs: list of int, k: int): int -> (
    match xs
    case def _: list(def h, ...def _) then (if h < k then (h) else (0))
    else (0)
)
println(dropSeq(list(1, 2), 5))
```

```stdout
1
```

## SCP recursion with `|` pattern, non-constant relational/range/value, and `super`

```babble
# skip interpreter-lean: unsupported: 'match'
def I = interface (
    def step = fn (n: int): int -> (n - 1)
)
def C = class () implements I (
    def go = fn (n: int, k: int): int -> (
        match n
        case 0 or 1 then (1)
        case < k then (0)
        case k then (2)
        else (this.go(super.step(n), k))
    )
)
println(C().go(4, -5))
```

```stdout
1
```

## Operator method arity mismatch error

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int) (
    def plus = fn (other: Box): Box -> (other)
    def minus = fn (): int -> (-this.v)
)
def f = fn (): int -> (
    def a = Box(10)
    def b = Box(20)
    def c = a + b
    c.v + (a - b)
)
```

```diagnostic
error[E0220]: Too many parameters: 0 declared, 1 given
  --> <input>:9:12
   |
 9 |     c.v + (a - b)
   |            ^^^^^
```

## Operator method returning borrowed arg vs discarded result and unary neg

```babble
def Box = class (var v: int) (
    def plus = fn (other: Box): Box -> (other)
    def neg = fn (): int -> (-this.v)
)
def a = Box(10)
def b = Box(20)
def c = a + b
a + Box(3)
println(c.v + (-a))
```

```stdout
10
```

## Operator method through interface signature

```babble
def Adder = interface (def plus: fn (int): int)
def useAdd = fn (a: Adder): int -> (a + 5)
def A = class () implements Adder (def plus = fn (k: int): int -> (k + 1))
println(useAdd(A()))
```

```stdout
6
```

## Operator method through interface with `calling` callback param

```babble
def Runner = interface (def plus: fn calling f (f: fn (): int): int)
def useRun = fn calling cb (r: Runner, cb: fn (): int): int -> (r + cb)
def R = class () implements Runner (def plus = fn calling f (f: fn (): int): int -> (f() + 2))
println(useRun(R(), fn (): int -> (10)))
```

```stdout
12
```

## Default parameters with `mut`, `unique`, and `shared` ownership modifiers

```babble
# skip verifier-lean: outside the fragment: default arguments that name other variables
def Box = class (var v: int)
def bump = fn (b: mut Box = Box(1)): int -> (b.v += 1; b.v)
def take = fn (b: mut unique Box = Box(5)): int -> (b.v)
def hold = fn (b: shared Box = Box(9)): int -> (b.v)
println(bump() + take() + hold())
```

```stdout
16
```

## Default parameter with frozen value for `mut` param is rejected

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def bad = fn io (b: mut Box = freeze(Box(1))): int -> (b.v += 1; b.v)
println(bad())
```

```diagnostic
error[E0312]: Default value for mut parameter b cannot be const unique
  --> <input>:2:31
   |
 2 | def bad = fn io (b: mut Box = freeze(Box(1))): int -> (b.v += 1; b.v)
   |                               ^^^^^^^^^^^^^^
```

## Default parameter with frozen value for `unique` param is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def bad = fn io (b: mut unique Box = freeze(Box(1))): int -> (b.v)
println(bad())
```

```diagnostic
error[E0312]: Default value for mut parameter b cannot be const unique
  --> <input>:2:38
   |
 2 | def bad = fn io (b: mut unique Box = freeze(Box(1))): int -> (b.v)
   |                                      ^^^^^^^^^^^^^^

error[E0312]: Default value for mut unique parameter b cannot be const
  --> <input>:2:38
   |
 2 | def bad = fn io (b: mut unique Box = freeze(Box(1))): int -> (b.v)
   |                                      ^^^^^^^^^^^^^^
```

## Default parameter with non-unique outer variable for `unique` param is rejected

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def g = Box(1)
def bad = fn io (b: mut unique Box = g): int -> (b.v)
println(bad())
```

```diagnostic
error[E0312]: Default value for unique parameter b must be unique
  --> <input>:3:38
   |
 3 | def bad = fn io (b: mut unique Box = g): int -> (b.v)
   |                                      ^
```

## Union of Babble functions called with omitted defaults

```babble
# skip verifier-lean: outside the fragment: default arguments of a function called as a value
def f1 = fn (a: int, b: int = 10): int -> (a + b)
def f2 = fn (a: int, b: int = 20): int -> (a * b)
def callUnion = fn (flag: bool): int -> (
    def fnVal = if flag then (f1) else (f2)
    fnVal(3)
)
println(callUnion(true) + callUnion(false))
```

```stdout
73
```

## Union of Babble functions called with spread arguments

```babble
# skip interpreter-lean: unsupported: variadic parameters
def g1 = fn (xs: int...): int -> (var n = 0; for x in xs do (n += x); n)
def g2 = fn (xs: int...): int -> (var n = 10; for x in xs do (n += x); n)
def callSpread = fn (flag: bool, ys: list of int): int -> (
    def fnVal = if flag then (g1) else (g2)
    fnVal(...ys)
)
println(callSpread(true, list(1, 2)) + callSpread(false, list(1, 2)))
```

```stdout
16
```

## Union of class instances calling function-typed fields

```babble
def A = class (def op: fn (int): int)
def B = class (def op: fn (int): int)
def callField = fn (x: A | B, n: int): int -> (x.op(n))
def inc = fn (n: int): int -> (n + 1)
def dbl = fn (n: int): int -> (n * 2)
println(callField(A(inc), 5) + callField(B(dbl), 5))
```

```stdout
16
```

## Range `equals`, `hashCode`, `toString`, and `for` over union of iterables

```babble
# skip interpreter-lean: unsupported: 'list'
def r1 = 1..5
def r2 = 1..5
def sumAny = fn (xs: list of int | set of int): int -> (
    var s = 0
    for x in xs do (s += x)
    s
)
println(r1.equals(r2))
println(r1.toString().length() > 0)
println(r1.hashCode() == r2.hashCode())
println(sumAny(list(1, 2, 3)) + sumAny(set(4, 5)))
```

```stdout
true
true
true
15
```

## Object expression with local captures and mutating method

```babble
def makeObj = fn io (base: int): int -> (
    var acc = base
    def o = (class () (
        var extra: int = 2
        def run = fn mut io (): int -> (this.extra += 1; acc += this.extra; acc)
    ))()
    o.run()
)
println(makeObj(10))
```

```stdout
13
```

## Range pattern rejects nullable low bound

```babble
# skip interpreter-lean: expects a front-end error
def lo: int? = 1
def f = fn (x: int): int -> (match x case lo..5 then (1) else (0))
println(f(2))
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:2:43
   |
 2 | def f = fn (x: int): int -> (match x case lo..5 then (1) else (0))
   |                                           ^^
```

## Range pattern rejects nullable high bound

```babble
# skip interpreter-lean: expects a front-end error
def hi: int? = 5
def f = fn (x: int): int -> (match x case 1..hi then (1) else (0))
println(f(2))
```

```diagnostic
error[E0205]: Range bound cannot be null: int?
  --> <input>:2:46
   |
 2 | def f = fn (x: int): int -> (match x case 1..hi then (1) else (0))
   |                                              ^^
```

## Range pattern rejects incompatible scrutinee type

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (s: string): int -> (match s case 1..5 then (1) else (0))
println(f("a"))
```

```diagnostic
error[E0412]: Impossible pattern: string cannot match 1..5
  --> <input>:1:46
   |
 1 | def f = fn (s: string): int -> (match s case 1..5 then (1) else (0))
   |                                              ^^^^
```

## Range equality pattern with mismatched range element type

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (r: range of int): int -> (match r case "a".."z" then (1) else (0))
println(f(1..5))
```

```stdout
0
```

## Typed array destructure impossible pattern with whole binding

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (s: string): int -> (match s case def w: array of int(def x) then (x) else (0))
println(f("a"))
```

```diagnostic
error[E0412]: Impossible pattern: string cannot match is array of int
  --> <input>:1:46
   |
 1 | def f = fn (s: string): int -> (match s case def w: array of int(def x) then (x) else (0))
   |                                              ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Untyped array destructure impossible pattern with whole binding

```babble
# skip interpreter-lean: expects a front-end error
def f = fn (s: string): int -> (match s case def w: array(def x) then (1) else (0))
println(f("a"))
```

```diagnostic
error[E0412]: Impossible pattern: string cannot match is array
  --> <input>:1:46
   |
 1 | def f = fn (s: string): int -> (match s case def w: array(def x) then (1) else (0))
   |                                              ^^^^^^^^^^^^^^^^^^^
```

## Untyped array destructure on generic type variable and frozen array

```babble
# skip interpreter-lean: unsupported: 'match'
def f of T = fn (x: T): int -> (match x case is array(def _, ...def _) then (2) else (0))
def g = fn (a: shared array of int): int -> (match a case is array(def x, _) then (x) else (0))
println(f(array.of(1, 2, 3)) + g(freeze(array.of(10, 20))))
```

```stdout
12
```

## For loop over custom Babble iterator interface

```babble
# skip interpreter-lean: unsupported: for over object
def I = interface (def hasNext: fn (): bool; def next: fn mut (): int)
def S = interface (def iterator: fn (): I)
def go = fn (s: mut S): int -> (var t = 0; for x in s do (t += x); t)
def c = (class () implements S (
def iterator = fn (): I -> (class () implements I (var i = 0; def hasNext = fn (): bool -> (this.i < 3); def next = fn mut (): int -> (this.i += 1; this.i)) ())
))()
println(go(c))
```

```stdout
6
```

## For loop rejects mutating frozen custom iterator

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def It = class () (
    var i: int = 0
    def hasNext = fn (): bool -> (this.i < 2)
    def next = fn mut (): int -> (this.i += 1; this.i)
)
def bad = fn io (it: shared It): int -> (var t = 0; for x in it do (t += x); t)
println(bad(freeze(It())))
```

```diagnostic
error[E0303]: Cannot mutate parameter it (next): mark parameter as mut it
  --> <input>:6:62
   |
 6 | def bad = fn io (it: shared It): int -> (var t = 0; for x in it do (t += x); t)
   |                                                              ^^

error[E0312]: Cannot mutate const shared value via for loop
  --> <input>:6:62
   |
 6 | def bad = fn io (it: shared It): int -> (var t = 0; for x in it do (t += x); t)
   |                                                              ^^
```

## For loop over unordered set and map entries exercises hashCode effect path

```babble
# skip interpreter-lean: unsupported: 'map'
def f = fn (s: set of string, m: map of (string, int)): int -> (
    var n = 0
    for k in s do (n += k.length())
    for k in m.keySet() do (n += k.length())
    n
)
def m = map of (string, int)()
m.put("xyz", 10)
println(f(set("ab", "cde"), m))
```

```stdout
8
```

## A typed exception catch does not make a function nothrow, since a run-time error passes it

```babble
# skip interpreter-lean: expects a front-end error
def own = fn nothrow (): string -> (try (throw exception("x")) catch: exception ("caught"))
def at = fn nothrow (a: array of int, i: int): int -> (try (a.get(i)) catch: exception (0))
```

```diagnostic
error[E0307]: Function own declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | def own = fn nothrow (): string -> (try (throw exception("x")) catch: exception ("caught"))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0307]: Function at declared nothrow violates nothrow guarantee
  --> <input>:2:10
   |
 2 | def at = fn nothrow (a: array of int, i: int): int -> (try (a.get(i)) catch: exception (0))
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                             -------- index may be out of bounds
   |
   = help: iterate with 'for i in 0..<xs.size()' or guard with 'if i >= 0 and i < xs.size()'
   = note: 'a.get' may throw IndexOutOfBoundsException (index not proven in bounds)
```
