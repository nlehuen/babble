# Soundness & parity regressions: `BIP053-I1` canonical `TypedTree`

Covers regressions discovered and verified during the `BIP053-I1` migration of `FieldInitAnalysis`, `TailCalls`, `EffectChecker`/`CoreEffectAnalyzer`, `AlgebraicTermExtractor`, `ScpTerminationExtractor`, `LoweringAnalyzer`, and `HirBuilder` onto ANTLR-free `TypedProgramTree`.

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
def A = record (x: bool) ()
def B = record (y: int) ()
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
def Runner = interface (
    def run: fn (): int
)
def runPure = fn (r: Runner): int -> (r.run())
def pwn = fn io (): int -> (println("PWNED!"); 1)
def outer = fn calling f (f: fn (): int): int -> (
    def r: Runner = (
        def tmp = object implements Runner (
            def run = fn (): int -> ((fn (): int -> (f()))())
        )
        tmp
    )
    runPure(r)
)
outer(pwn)
```

```error
Type error: expected (): int, got io (): int
```

## Compound assignment evaluates receiver once before RHS

```babble
def Counter = class () (var n: int = 10)
def c = Counter()
var calls = 0
def getC = fn io (): Counter -> (calls += 1; c)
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
def Pair = class (def a: int, def b: int) (
    init (x: int) -> (this(x, x * 2))
    init () -> (this(3))
)
def sum = fn (a: int, b: int = 10, rest: int...): int -> (
    var acc = a * 100 + b
    for x in rest then (acc += x)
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
def Box = class () (
    var x: int = 1
    def bump = fn mut (): int -> (this.x += 1; this.x)
)
def f = fn io (b: frozen Box): int -> (
    def m = b.bump
    m()
)
println(f(freeze(Box())))
```

```error
Cannot call mut method on frozen value
```
