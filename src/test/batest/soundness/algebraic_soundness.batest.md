# Soundness regressions: `verifiers` (`A1`, `A2`) algebraic properties & floating-point monotonicity

Promoted from `BIP032` quarantine (`verifiers_a2_monotone_double_zero_mul.batest.md`, `verifiers_a1_forward_mut_call_ignores_args.batest.md`, `verifiers_a2_monotone_double_neg_and_add.batest.md`, `verifiers_a1_extractors_return_and_nested_var.batest.md`, `verifiers_a1_throwing_idempotent_absorption.batest.md`, `verifiers_a2_injective_receiver_and_secondary_init.batest.md`) and sister vectors covering `AlgebraicVerifier`, `EffectAstExtractors`, and `HirEGraphCodec`.

## Double multiplication by -0.0 must not be certified monotone

```babble
def f = fn monotone (x: double): double -> (x * (-0.0))
```

```error
Function f declared monotone violates monotone guarantee
```

## Double multiplication by +0.0 must not be certified monotone

```babble
def f = fn monotone (x: double): double -> (x * 0.0)
```

```error
Function f declared monotone violates monotone guarantee
```

## Float multiplication by -0.0f and 0.0f must not be certified monotone

```babble
def f = fn monotone (x: float): float -> (x * (-0.0f))
```

```error
Function f declared monotone violates monotone guarantee
```

## Double addition with non-finite constant must not be certified monotone

```babble
def f = fn monotone (x: double): double -> (x + (0.0 / 0.0))
```

```error
Function f declared monotone violates monotone guarantee
```

## Strictly non-zero finite affine double expressions remain monotone

```babble
def f = fn monotone (x: double): double -> (x * 2.0 + 1.0)
def g = fn monotone (x: double): double -> (x / 2.0 - 3.0)
assert(f(1.0) == 3.0 and g(4.0) == -1.0)
```

## Forwarding to mut idempotent method with state-dependent argument must not be idempotent

```babble
def Box = class (var v: int) (
    def setVal = fn mut idempotent (x: int) -> (this.v = x)
)
def evil = fn idempotent (mut b: Box, x: int) -> (b.setVal(b.v + x))
```

```error
Function evil declared idempotent violates idempotent guarantee
```

## Forwarding to mut commutative method with state-dependent argument must not be commutative

```babble
def Box = class (var v: int) (
    def addVal = fn mut commutative (x: int) -> (this.v += x)
)
def evil = fn commutative (mut b: Box, x: int) -> (b.addVal(b.v * 10 + x))
```

```error
Function evil declared commutative violates commutative guarantee
```

## Negated clamped double expression must not be certified monotone due to NaN

```babble
def badMono = fn monotone (x: double): double -> (
    -(if -x < 0.0 then (-x) else (0.0))
)
```

```error
Function badMono declared monotone violates monotone guarantee
```

## Float max-pattern ite must not be certified monotone due to NaN falling to else

```babble
def badMax = fn monotone (x: double): double -> (
    if x > 0.0 then (x) else (0.0)
)
```

```error
Function badMax declared monotone violates monotone guarantee
```

## Two-parameter double addition must not be certified monotone due to -Inf + Inf = NaN

```babble
def badAdd = fn monotone (x: double, y: double): double -> (x + y)
```

```error
Function badAdd declared monotone violates monotone guarantee
```

## Double addition with captured non-finite double must not be certified monotone

```babble
def inf = 1.0 / 0.0
def f = fn monotone (x: double): double -> (x + inf)
```

```error
Function f declared monotone violates monotone guarantee
```

## Non-tail return in subexpression must not be certified idempotent

```babble
def badIdem = fn idempotent (x: int): int -> (
    def t = (if x == 1 then (return 2) else (0))
    1
)
def run = fn (x: int): int -> (badIdem(badIdem(x)))
assert(run(0) == 2)
```

```error
Function badIdem declared idempotent violates idempotent guarantee
```

## Nested block reassigning outer var must not be certified idempotent

```babble
def badIdem = fn idempotent (x: int): int -> (
    var r = 1
    def _ = (r = x + 1; 0)
    r
)
def run = fn (x: int): int -> (badIdem(badIdem(x)))
assert(run(0) == 2)
```

```error
Function badIdem declared idempotent violates idempotent guarantee
```

## Throwing function must not be certified idempotent by exception-dropping absorption

```babble
def f = fn idempotent (x: int): int -> (0 * (10 // x))
def run = fn (x: int): int -> (f(f(x)))
println(run(1))
```

```error
Function f declared idempotent violates idempotent guarantee
```

## Instance method injective in parameter must not certify receiver as injective

```babble
def Box = record (v: int) (
    def f = fn injective (y: int): int -> (y + 1)
)
def bad = fn injective (x: int): int -> (Box(x).f(0))
def check = fn (a: int, b: int): bool -> (bad(a) == bad(b))
assert(check(1, 2))
```

```error
Function bad declared injective violates injective guarantee
```

## Secondary record init constructor must not be certified injective

```babble
def Box = record (tag: string) (
    init (x: int) -> (this("const"))
)
def bad = fn injective (x: int): Box -> (Box(x))
def check = fn (a: int, b: int): bool -> (bad(a) == bad(b))
assert(check(1, 2))
```

```error
Function bad declared injective violates injective guarantee
```

## Record inline field initializer must not escape this via closure (BIP032 round 20)

```babble
def Loop = record (n: int) (
    def self: Loop = (fn (): Loop -> ( this ))()
)
```

```error
this cannot escape a value class under construction
```

## Record inline field initializer must not escape this via bound method reference (BIP032 round 20)

```babble
def Loop = record (n: int) (
    def getSelf = fn (): Loop -> ( this )
    def self: Loop = (this.getSelf)()
)
```

```error
this cannot escape a value class under construction
```
