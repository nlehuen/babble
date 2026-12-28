# Bounded Scalar Soundness

Permanent `BIP032` regressions for Layer 2 bounded scalars (`BIP047-I6`, `BIP047-I7`): every place a value could enter a bounded binding without its bounds being checked, statically or at runtime, and the `-O2` CVRP seeding of bounded parameters. References: `JavaCallSolver`, `TypeCheckDiagnostics`, `org.babblelang.runtime.jvm.Types`, `HirSccpBounds.seedParamBounds`.

## Java cannot call a converted function with values outside its bounds

`IntStream.map` would call `f(0)`, and `f` is certified `nothrow` from its `int(> 0)` parameter.

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (100 // x)
println(java.util.stream.IntStream.of(1, 0).map(f).sum())
```

```diagnostic
error[E0233]: Type error: expected java.util.function.IntUnaryOperator, got (x: int(> 0)): int
  --> <input>:2:49
   |
 2 | println(java.util.stream.IntStream.of(1, 0).map(f).sum())
   |                                                 ^
```

## A bounded function is not a Java functional interface value

```babble
# skip babblebabble: expects an error outside the portable checker's scope
# skip interpreter-lean: expects a front-end error
def f = fn (x: int(> 0)): int -> (100 // x)
def op: java.util.function.IntUnaryOperator = f
```

```diagnostic
error[E0233]: Type error: expected java.util.function.IntUnaryOperator, got (x: int(> 0)): int
  --> <input>:2:47
   |
 2 | def op: java.util.function.IntUnaryOperator = f
   |                                               ^
```

## A Java interface method cannot narrow its parameter

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def C = class () implements java.util.function.IntUnaryOperator (
    def applyAsInt = fn (x: int(> 0)): int -> (100 // x)
)
```

```diagnostic
error[E0201]: Type error: expected (p0: int): int, got (x: int(> 0)): int
  --> <input>:2:5
   |
 2 |     def applyAsInt = fn (x: int(> 0)): int -> (100 // x)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Bounded array type tests are unchecked

Arrays do not record element bounds at runtime, so the test can only check `array of int`.

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'array'
def z: any = (array of int).of(0)
def ok = z is array of int(> 0)
```

```diagnostic
warning[W0003]: Unchecked cast: array of int(> 0)
  --> <input>:2:10
   |
 2 | def ok = z is array of int(> 0)
   |          ^^^^^^^^^^^^^^^^^^^^^^
```

## Guarded division inside a loop is not hoisted above its guard

```babble
def run = fn (n: int, d: int): int -> (
    var acc = 0
    for _ in 0..<n do (if d != 0 then (acc += 100 // d))
    acc
)
assert(run(3, 0) == 0 and run(2, 5) == 40)
```

## Runtime type tests guard a bounded call

```babble
# skip interpreter-lean: outside the fragment: bounded scalar types
# skip verifier-lean: Babble Core does not pass this case
def f = fn (x: int(-5..5, != 0)): int -> (100 // x)
def g = fn (a: any): int -> (if a is int(-5..5, != 0) then (f(a)) else (-1))
assert(g(0) == -1 and g(5) == 20 and g(2147483647) == -1)
```

## Minimum int passes a negative bound and wraps

```babble
# skip interpreter-lean: unsupported: 'is'
def big: any = -2147483648
def same: any = -2147483648
assert(big is int(< 0) and (same as int(< 0)) - 1 == 2147483647)
```

## Seeded parameter bounds keep floored division exact

`a: int(>= 0)` and `b: int(> 0)` let `-O2` lower `//` and `mod` to bare `idiv` and `irem`, which agree with floored division on those bounds.

```babble
def q = fn (a: int(>= 0), b: int(> 0)): int -> (a // b * 10 + a % b)
def r = fn (a: int, b: int): int -> (if a >= 0 and b > 0 then (q(a, b)) else (-1))
assert(q(7, 2) == 31 and q(0, 5) == 0 and q(2147483647, 2147483647) == 10 and r(-7, 2) == -1)
```

## Casting a bounded function from any to IntUnaryOperator still checks its bounds

```babble
# skip wasm, babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'as'
def f = fn nothrow (x: int(> 0)): int -> (100 // x)
def d: any = f
def op = d as java.util.function.IntUnaryOperator
println(op.applyAsInt(0))
```

```error
Type error: expected int(> 0), got int
```

## Casting a bounded bound method from any to IntUnaryOperator still checks its bounds

```babble
# skip wasm, babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'class'
def C = class () (
    def m = fn nothrow (x: int(> 0)): int -> (100 // x)
)
def d: any = C().m
def op = d as java.util.function.IntUnaryOperator
println(op.applyAsInt(0))
```

```error
Type error: expected int(> 0), got int
```

## Casting a bounded keyword function from any to IntUnaryOperator still checks its bounds

```babble
# skip wasm, babblebabble: uses Java classes
# skip interpreter-lean: unsupported: '...'
def f = fn nothrow (x: int(> 0), ..., k: int = 1): int -> (100 // x + k)
def d: any = f
def op = d as java.util.function.IntUnaryOperator
println(op.applyAsInt(0))
```

```error
Type error: expected int(> 0), got int
```
