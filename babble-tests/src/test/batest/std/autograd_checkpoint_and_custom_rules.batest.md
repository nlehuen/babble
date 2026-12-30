# `checkpoint` and `customVjp` over captured variables

A checkpoint has the gradient of its function, also for the variables that the function captures. A
custom rule says what the gradient of its argument is, and says nothing about captured variables.

```babble
# babble preamble
def ag = import("std/autograd")
def rule = fn (z: double): double -> (
    def k = z * 2.0
    def fwd = fn (x: double) -> (tuple(x * k, x))
    ag.customVjp(z, fwd, fn (r: double, c: double) -> (c * r * k))
)
```

```skip
babblebabble: behaves differently at run time
interpreter-lean: unsupported: 'tuple'
```

## The gradient of a checkpoint reaches a captured variable

```babble
def f = fn (z: double): double -> (ag.checkpoint(fn (x: double) -> (x * x * z), z))
println(ag.grad(f, 3.0))
println(ag.jvp(f, 3.0, 1.0))
println(ag.checkGrad(f, 3.0))
```

```stdout
27.0
tuple(27.0, 27.0)
true
```

## A recursive checkpoint

```babble
def f = fn (z: double): double -> (
    def rec = fn (x: double): double -> (
        if x > 100.0 then (x * z) else (ag.checkpoint(rec, x * x))
    )
    rec(z)
)
println(ag.grad(f, 3.0))
println(ag.checkGrad(f, 3.0))
```

```stdout
59049.0
true
```

## A checkpoint outside of a derivative

```babble
def k = 2.0
println(ag.checkpoint(fn (x: double) -> (x * k), 3.0))
println(ag.checkpoint(fn (t: tuple of (double, double)) -> (t.get(0) * t.get(1)), tuple(3.0, 4.0)))
```

```stdout
6.0
12.0
```

## A checkpoint of a function of a tuple

```babble
def f = fn (t: tuple of (double, double)): double -> (
    ag.checkpoint(fn (u: tuple of (double, double)) -> (u.get(0) * u.get(1)), t) * t.get(0)
)
println(ag.grad(f, tuple(3.0, 4.0)))
println(ag.jvp(f, tuple(3.0, 4.0), tuple(1.0, 0.0)))
```

```stdout
tuple(24.0, 9.0)
tuple(36.0, 24.0)
```

## Backwards, a custom rule replaces the gradient

```babble
println(rule(3.0))
println(ag.grad(rule, 3.0))
println(ag.valueAndGrad(rule, 3.0))
```

```stdout
18.0
18.0
tuple(18.0, 18.0)
```

## Forwards, a custom rule has the derivative of its forward function

```babble
println(ag.jvp(rule, 3.0, 1.0))
```

```stdout
tuple(18.0, 12.0)
```

## The result of a custom rule is a tuple

```babble
def f = fn (z: double): double -> (
    def fwd = fn (x: double) -> (tuple(tuple(x, x * x), x))
    def bwd = fn (r: double, c: tuple of (double, double)) -> (c.get(0) + c.get(1) * r * 10.0)
    def (a, b) = ag.customVjp(z, fwd, bwd)
    a * b
)
println(ag.grad(f, 3.0))
```

```stdout
99.0
```

## A custom rule for an argument that is not differentiated

```babble
def f = fn (z: double): double -> (z * ag.customVjp(2.0, fn (x: double) -> (tuple(x * x, x)), fn (r: double, c: double) -> (c * r)))
println(ag.grad(f, 3.0))
println(ag.jvp(f, 3.0, 1.0))
```

```stdout
4.0
tuple(12.0, 4.0)
```
