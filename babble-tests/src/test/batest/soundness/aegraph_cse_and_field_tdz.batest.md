# Soundness: `-O2` AE-Graph CSE Hoist Order and Primitive Field TDZ (`BIP039`, `BIP001`)

Regression specs for `AeGraphExtractor.finalizeScope` statement-order hoist activation and `FieldInitAnalysis`/`ClassGen` primitive `var` TDZ elision.

## `-O2` CSE hoist must not rewrite earlier short-circuit statements before its definition

```babble
def m = import("std/math")
def nan = fn (x: double): bool -> (m.isNaN(x))
def INF = 1.0 / 0.0
def NINF = -1.0 / 0.0
assert(nan(m.pow(1.0, INF)) and nan(m.pow(1.0, NINF)))
assert(nan(m.pow(-1.0, INF)) and nan(m.pow(-1.0, NINF)))
```

## Definitely-initialized primitive `var` fields stay readable and mutable across constructors

```babble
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
