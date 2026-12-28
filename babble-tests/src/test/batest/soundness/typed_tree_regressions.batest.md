# Soundness & parity regressions: `BIP053-I1` canonical `TypedTree`

Covers regressions discovered and verified during the `BIP053-I1` migration of `FieldInitAnalysis`, `TailCalls`, `EffectChecker`/`CoreEffectAnalyzer`, `AlgebraicTermExtractor`, `ScpTerminationExtractor`, `LoweringAnalyzer`, and `HirBuilder` onto AST-free `TypedProgramTree`.

## Capturing closure inside unary function must not infer idempotent

```babble
def inc = fn (x: int): int -> ((fn (): int -> (x + 1))())
def twice = fn (x: int): int -> (inc(inc(x)))
println(twice(1))
println(inc(inc(10)))
```

```stdout
3
12
```

## Record destructuring with wildcard `_` is pure, deterministic, and lowers cleanly

```babble
# skip interpreter-lean: unsupported: 'match'
def A = record (x: bool)
def B = record (y: int)
def classify = fn (v: A | B): int -> (
    match v
    case is A(true) then (10)
    case is A(false) then (20)
    case is B(_) then (30)
)
println(classify(A(true)) + classify(A(false)) + classify(B(99)))
```

```stdout
60
```

## Nested object method calling enclosing `calling` param must not satisfy pure interface

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Runner = interface (
    def run: fn (): int
)
def runPure = fn (r: Runner): int -> (r.run())
def pwn = fn io (): int -> (println("PWNED!"); 1)
def outer = fn calling f (f: fn (): int): int -> (
    def r: Runner = (
        def tmp = (class () implements Runner (
            def run = fn (): int -> ((fn (): int -> (f()))())
        ))()
        tmp
    )
    runPure(r)
)
outer(pwn)
```

```diagnostic
error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:9:13
   |
 9 |             def run = fn (): int -> ((fn (): int -> (f()))())
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:9:23
   |
 9 |             def run = fn (): int -> ((fn (): int -> (f()))())
   |                       ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:9:39
   |
 9 |             def run = fn (): int -> ((fn (): int -> (f()))())
   |                                       ^^^^^^^^^^^^^^^^^^^
```

## Compound assignment evaluates receiver once before RHS

```babble
def Counter = class () (var n: int = 10)
def c = Counter()
var calls = 0
def getC = fn io (): mut Counter -> (calls += 1; c)
def rhs = fn io (): int -> (calls += 10; 5)
getC().n += rhs()
println(c.n)
println(calls)
```

```stdout
15
11
```

## Safe call on null short-circuits arguments across all modes

```babble
# skip interpreter-lean: stuck: Not a function: null
def Box = class (def v: int) (
    def add = fn (d: int): int -> (this.v + d)
)
var ran = 0
def side = fn io (): int -> (ran += 1; 7)
def b1: Box? = null
def b2: Box? = Box(10)
def r1 = b1?.add(side())
def r2 = b2?.add(side())
println(r1)
println(r2)
println(ran)
```

```stdout
null
17
1
```

## Secondary constructor delegation and named/spread arguments preserve parity

```babble
# skip interpreter-lean: unsupported: explicit init constructors
def Pair = class (def a: int, def b: int) (
    init (x: int) -> (this(x, x * 2))
    init () -> (this(3))
)
def sum = fn (a: int, b: int = 10, rest: int...): int -> (
    var acc = a * 100 + b
    for x in rest do (acc += x)
    acc
)
def p = Pair()
def xs = list(1, 2, 3)
println(p.a + p.b)
println(sum(2, 5, ...xs))
println(sum(b: 4, a: 1))
```

```stdout
9
211
104
```

## Match-arm self-tail recursion and try-body non-tail call preserve `finally`

```babble
# skip interpreter-lean: unsupported: 'match'
def countdown = fn (n: int, acc: int): int -> (
    match n
    case 0 then (acc)
    else (countdown(n - 1, acc + 1))
)
var finCount = 0
def withTry = fn io (n: int): int -> (
    if n == 0 then (0)
    else (
        try (withTry(n - 1) + 1)
        finally (finCount += 1)
    )
)
println(countdown(5000, 0))
println(withTry(4))
println(finCount)
```

```stdout
5000
4
4
```

## Logic short-circuit narrowing and frame-local borrow closure mutation

```babble
# skip interpreter-lean: unsupported: member length of string
def lenOrZero = fn (s: string?): int -> (
    if s != null and s.length() > 3 then (s.length()) else (0)
)
def apply = fn calling f (f: fn (): int): int -> (f() + f())
def pureAccum = fn (n: int): int -> (
    var acc = n
    def step = fn (): int -> (acc += 1; acc)
    apply(step)
)
println(lenOrZero(null))
println(lenOrZero("hi"))
println(lenOrZero("hello"))
println(pureAccum(10))
```

```stdout
0
0
5
23
```

## Bound `mut` method on frozen receiver inside `io` function is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class () (
    var x: int = 1
    def bump = fn mut (): int -> (this.x += 1; this.x)
)
def f = fn io (b: shared Box): int -> (
    def m = b.bump
    m()
)
println(f(freeze(Box())))
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:6:13
   |
 6 |     def m = b.bump
   |             ^^^^^^

error[E0303]: Cannot mutate parameter b (bound mut method m): mark parameter as mut b
  --> <input>:7:5
   |
 7 |     m()
   |     ^^^

error[E0312]: Cannot call mut method on const shared value
  --> <input>:7:5
   |
 7 |     m()
   |     ^^^
```

## Operator method `mut` receiver on frozen union value is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Acc = class () (
    var n: int = 1
    def plus = fn mut (k: int): int -> (this.n += k; this.n)
)
def f = fn (flag: bool): int -> (
    def a = if flag then (Acc()) else (freeze(Acc()))
    a + 2
)
println(f(false))
```

```diagnostic
error[E0306]: Cannot call mut method plus on const borrowed value
  --> <input>:7:5
   |
 7 |     a + 2
   |     ^^^^^
```

## Operator method `mut` receiver and `mut` parameter reject same-alias argument

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Acc = class () (
    var n: int = 1
    def plus = fn mut (other: mut Acc): int -> (this.n += other.n; other.n += 1; this.n)
)
def a = Acc()
println(a + a)
```

```diagnostic
error[E0306]: Exclusivity error: mut target a aliases argument a
  --> <input>:6:13
   |
 6 | println(a + a)
   |             ^
```

## Operator method `unique` parameter rejects shared non-unique argument

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def Sink = class () (
    var saved: mut Box? = null
    def plus = fn mut (b: mut unique Box): int -> (def v = b.v; this.saved = move(b); v)
)
def s = Sink()
def b = Box(5)
def alias = b
println(s + b)
```

```diagnostic
error[E0124]: Argument for unique parameter of operator method plus must be unique
  --> <input>:9:13
   |
 9 | println(s + b)
   |             ^
```

## Operator method `unique` parameter consumes unique local

```babble
# skip interpreter-lean: stuck: No such name: move
def Box = class (var v: int)
def Sink = class () (
    var saved: mut Box? = null
    def plus = fn mut (b: mut unique Box): int -> (def v = b.v; this.saved = move(b); v)
)
def ok = fn (): int -> (
    def s = Sink()
    def b = Box(7)
    s + move(b)
)
println(ok())
```

```stdout
7
```

## Operator method with `shared` parameter demotes unique argument and runs cleanly

```babble
def Box = class (var v: int)
def Holder = class () (
    var saved: mut Box? = null
    def plus = fn mut (b: mut shared Box): int -> (this.saved = b; b.v)
)
def h = Holder()
def b = Box(11)
println(h + b)
println(b.v)
```

```stdout
11
11
```

## Operator method with `calling` callback forwards callback effects cleanly

```babble
def Runner = record (base: int) (
    def plus = fn calling f (f: fn (): int): int -> (this.base + f())
)
def r = Runner(10)
def pureAdd = fn (x: int): int -> (r + (fn (): int -> (x * 2)))
println(pureAdd(6))
```

```stdout
22
```

## Operator method `unique` parameter rejects moving borrowed parameter

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def Sink = class () (
    var saved: mut Box? = null
    def plus = fn mut (b: mut unique Box): int -> (def v = b.v; this.saved = move(b); v)
)
def bad = fn (b: Box): int -> (Sink() + b)
println(bad(Box(1)))
```

```diagnostic
error[E0124]: Borrowed parameter b escapes via operator method plus: mark parameter as shared b
  --> <input>:6:32
   |
 6 | def bad = fn (b: Box): int -> (Sink() + b)
   |                                ^^^^^^^^^^

error[E0124]: Argument for unique parameter of operator method plus must be unique
  --> <input>:6:41
   |
 6 | def bad = fn (b: Box): int -> (Sink() + b)
   |                                         ^
```

## Terminating recursion with match record destructuring pattern

```babble
# skip interpreter-lean: unsupported: 'match'
def Node = record (v: int, next: Node?)
def depth = fn (n: Node?): int -> (
    match n
    case null then (0)
    case is Node(_, def rest) then (1 + depth(rest))
)
println(depth(Node(1, Node(2, Node(3, null)))))
```

```stdout
3
```

## Terminating recursion with relational, range, and value match patterns

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (n: int): int -> (
    match n
    case <= 0 then (0)
    case 1 then (1)
    case 2..3 then (f(n - 1) + 1)
    else (f(n - 2) + 2)
)
println(f(5))
```

```stdout
5
```

## Match patterns with `case in`, stepped range, and relational ops

```babble
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: int, xs: list of int): int -> (
    match x
    case in xs then (100)
    case (0..10).step(2) then (50)
    case < 0 then (-1)
    case == 15 then (15)
    else (0)
)
def xs = list(7, 9)
println(f(7, xs) + f(4, xs) + f(-3, xs) + f(15, xs))
```

```stdout
164
```

## Match nested record destructuring and `|` patterns

```babble
# skip interpreter-lean: unsupported: 'match'
def P = record (a: int, b: int)
def f = fn (p: P): int -> (
    match p
    case is P(1, def y) then (y)
    case is P(2, _) or is P(3, _) then (99)
    else (p.a + p.b)
)
println(f(P(1, 42)) + f(P(2, 0)) + f(P(5, 6)))
```

```stdout
152
```

## A binding type pattern from any warns that the array element nullness is unchecked (BIP032 round 29)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: any): int -> (
    match x
    case def a: array of string then (a.get(0).length())
    else (-1)
)
assert(f(array.of("ab")) == 2)
```

```diagnostic
warning[W0003]: Unchecked cast: array of string
  --> <input>:3:10
   |
 3 |     case def a: array of string then (a.get(0).length())
   |          ^^^^^^^^^^^^^^^^^^^^^^
```

## An is pattern from any warns that the array element nullness is unchecked (BIP032 round 29)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: any): int -> (
    match x
    case is array of string then (x.get(0).length())
    else (-1)
)
assert(f(array.of("ab")) == 2)
```

```diagnostic
warning[W0003]: Unchecked cast: array of string
  --> <input>:3:10
   |
 3 |     case is array of string then (x.get(0).length())
   |          ^^^^^^^^^^^^^^^^^^
```

## A binding type pattern on an array of string? scrutinee warns that the narrowing is unchecked (BIP032 round 29)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'match'
def f = fn (x: array of string?): int -> (
    match x
    case def a: array of string then (a.get(0).length())
    else (-1)
)
assert(f((array of string?).of("ab")) == 2)
```

```diagnostic
warning[W0003]: Unchecked cast: array of string
  --> <input>:3:10
   |
 3 |     case def a: array of string then (a.get(0).length())
   |          ^^^^^^^^^^^^^^^^^^^^^^
```

## A nested binding in a record destructuring pattern warns that the narrowing is unchecked (BIP032 round 29)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'match'
def R = record (v: any)
def f = fn (r: R): int -> (
    match r
    case is R(def a: array of string) then (a.get(0).length())
    else (-1)
)
assert(f(R(array.of("ab"))) == 2)
```

```diagnostic
warning[W0003]: Unchecked cast: array of string
  --> <input>:4:15
   |
 4 |     case is R(def a: array of string) then (a.get(0).length())
   |               ^^^^^^^^^^^^^^^^^^^^^^
```

## A binding type pattern to array of any warns that the element nullness is unchecked (BIP032 round 29)

Unchecked, `g(a.get(0))` on `array of string? (1)` would pass a `null` as `any`: interpret failed with "Type error: expected any, got null" while O0/O1/O2 and Wasm returned `"o"`.

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'match'
def g = fn (v: any): string -> (match v case is string then ("s") else ("o"))
def f = fn (x: any): string -> (
    match x
    case def a: array of any then (g(a.get(0)))
    else ("n")
)
assert(f(array.of("ab")) == "s")
```

```diagnostic
warning[W0003]: Unchecked cast: array of any
  --> <input>:4:10
   |
 4 |     case def a: array of any then (g(a.get(0)))
   |          ^^^^^^^^^^^^^^^^^^^
```
