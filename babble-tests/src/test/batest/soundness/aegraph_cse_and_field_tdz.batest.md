# Soundness: `-O2` AE-Graph CSE Hoist Order and Primitive Field TDZ (`BIP039`, `BIP001`)

Regression specs for `AeGraphExtractor.finalizeScope` statement-order hoist activation and `FieldInitAnalysis`/`ClassGen` primitive `var` TDZ elision.

## `-O2` CSE hoist must not rewrite earlier short-circuit statements before its definition

```babble
;; skip interpreter-lean: stuck: No such name: import
def m = import("std/math")
def nan = fn (x: double): bool -> (m.isNaN(x))
def INF = 1.0 / 0.0
def NINF = -1.0 / 0.0
assert(nan(m.pow(1.0, INF)) and nan(m.pow(1.0, NINF)))
assert(nan(m.pow(-1.0, INF)) and nan(m.pow(-1.0, NINF)))
```

## Definitely-initialized primitive `var` fields stay readable and mutable across constructors

```babble
;; skip verifier-lean: outside the fragment: default arguments
def Counter = class (initN: int = 0) (
    var n: int = initN
    var flag: bool = false
    def bump = fn mut (d: int): int -> (this.n += d; this.flag = true; this.n)
)
def c = Counter(5)
assert(c.n == 5 and not c.flag and c.bump(3) == 8 and c.flag)
```

## Forward read of uninitialized primitive `var` field in body still triggers TDZ

```babble
def Bad = class () (
    def readX = fn (): int -> (this.x)
    def first: int = this.readX()
    var x: int = 1
)
Bad()
```

```error
Member used before definition: x
```

## Escaping `this` via helper call during field initialization still triggers TDZ on later primitive `var`

```babble
def peekIt = fn (b: Bad): int -> (b.x)
def Bad = class () (
    def first: int = peekIt(this)
    var x: int = 42
)
Bad()
```

```error
Member used before definition: x
```

## CSE must not hoist field load across side-effecting block subexpression at -O2

```babble
def Box = class () (var v: int = 1)
def bump = fn (b: mut Box): int -> (b.v = 2; 10)
def f = fn (): int -> (
    def b = Box()
    def a = (bump(b); 1) + b.v
    def c = b.v
    a * 10 + c
)
println(f())
```

```stdout
32
```

## Uninitialized final top-level binding preserves TDZ throw under X * 0 (BIP032 round 27)

```babble
;; skip interpreter-lean: stuck: X is used before it is initialized
def f = fn (): int -> (X * 0)
var threw = false
try (f()) catch then (threw = true)
def X = 42
assert(threw)
```

## Interface default reading a primitive member before its definition throws on every backend (BIP032 round 28)

```babble
def HasX = interface (
    def x: int
    def twice = fn (): int -> (this.x * 2)
)
def Bad = class () implements HasX (
    def first: int = this.twice()
    var x: int = 1
)
print(Bad().first)
```

```error
Member used before definition: x
```

## Interface default reading a string member before its definition throws on every backend (BIP032 round 28)

```babble
def I = interface (def name: string; def hello = fn (): string -> ("hi " + this.name))
def C = class () implements I (def early: string = this.hello(); def name: string = "bob")
print(C().early)
```

```error
Member used before definition: name
```

## Multiplying a call that reaches a later-defined function by zero still throws (BIP032 round 29)

```babble
;; skip interpreter-lean: expects a front-end error
def w = fn (): int -> (h() + 1)
def f = fn (): int -> ( w() * 0 )
println(f())
def h = fn (): int -> (41)
```

```error
Name used before definition: h
```

## And-ing a call that reaches a later-defined function with false still throws (BIP032 round 29)

```babble
;; skip interpreter-lean: expects a front-end error
def w = fn (): bool -> (h() > 1)
def f = fn (b: bool): bool -> ( w() and b )
println(f(false))
def h = fn (): int -> (41)
```

```error
Name used before definition: h
```

## A dead def calling a function that reaches a later-defined function still throws (BIP032 round 29)

```babble
;; skip interpreter-lean: expects a front-end error
def w = fn (): int -> (h() + 1)
def f = fn (c: bool): int -> ( def v = w(); if c then (v) else (0) )
println(f(false))
def h = fn (): int -> (41)
```

```error
Name used before definition: h
```

## A dead def calling a local function that reaches a later local function still throws (BIP032 round 29)

```babble
;; skip interpreter-lean: expects a front-end error
def f = fn (c: bool): int -> (
    def w = fn (): int -> (h() + 1)
    def v = w()
    def h = fn (): int -> (41)
    if c then (v) else (0)
)
println(f(false))
```

```error
Name used before definition: h
```

## A pure def read after an always-throwing def stays defined at -O1 (BIP032 round 29)

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'string'
def ZERO = 0
def z = fn (x: int, k: int): int -> ( def a = x + 1; def b = k // ZERO; b - a )
def r = try ("" + z(1, 1)) catch e then (string(e))
assert(r == "java.lang.ArithmeticException: / by zero")
```

## An inlined call whose second argument always throws keeps its first argument defined (BIP032 round 29)

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'string'
def ZERO = 0
def sub = fn (a: int, b: int): int -> ( b - a )
def z = fn (x: int, k: int): int -> ( sub(x + 1, k // ZERO) )
def r = try ("" + z(1, 1)) catch e then (string(e))
assert(r == "java.lang.ArithmeticException: / by zero")
```

## A pure def read after a def whose operand always throws stays defined at -O1 (BIP032 round 29)

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'string'
def ZERO = 0
def z = fn (x: int, k: int): int -> ( def a = x + 1; def b = k // ZERO + 1; b - a )
def r = try ("" + z(1, 1)) catch e then (string(e))
assert(r == "java.lang.ArithmeticException: / by zero")
```

## A pure def read after an assignment whose operand always throws stays defined at -O1 (BIP032 round 29)

```babble
;; skip babblebabble: uses Java classes
;; skip interpreter-lean: unsupported: 'string'
def ZERO = 0
def z = fn (x: int, k: int): int -> ( def a = x + 1; var b = 0; b = 2 * (k // ZERO); b - a )
def r = try ("" + z(1, 1)) catch e then (string(e))
assert(r == "java.lang.ArithmeticException: / by zero")
```

## A discarded call to a method defined below its field initializer still fails (BIP032 round 29)

```babble
def K = class () (
    def a: int = (def _ = this.w(); 0)
    def w = fn (): int -> (41)
)
println(K().a)
```

```error
Member used before definition: w
```
