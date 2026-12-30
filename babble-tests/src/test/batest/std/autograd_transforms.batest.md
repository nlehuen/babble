# `valueAndGrad`, `vjp`, `jvp`, and `checkGrad`

What the functions of `std/autograd` return, and how they treat the function they are given.

```babble
# babble preamble
def ag = import("std/autograd")
def Vec = type tensor of (double, 3)
def X = (tensor of (double, 3)).of(1.0, 2.0, 3.0)
```

```skip
babblebabble: has no tensor runtime; rejects a valid program
lean: unsupported: tensor
```

## The gradient function of a closure

```babble
def scaled = fn (a: double) -> (ag.grad(fn (x: double) -> (x * x * a)))
def g = scaled(1.5)
println(g(2.0))
println(g(3.0))
println(scaled(10.0)(1.0))
```

```stdout
6.0
9.0
20.0
```

## The value and gradient function of a closure

```babble
def scaled = fn (a: double) -> (ag.valueAndGrad(fn (x: double) -> (x * x * a)))
println(scaled(2.0)(3.0))
```

```stdout
tuple(18.0, 12.0)
```

## The gradient function of a plain function

```babble
def g = ag.grad(fn (x: double) -> (x * x * x))
def vg = ag.valueAndGrad(fn (x: double) -> (x * x * x))
println(g(2.0))
println(vg(2.0))
```

```stdout
12.0
tuple(8.0, 12.0)
```

## The value and the gradient of a tensor function

```babble
def (y, g) = ag.valueAndGrad(fn (x: Vec) -> ((x * x).sum().item()), X)
println(y)
println(g.get(0))
println(g.get(2))
```

```stdout
14.0
2.0
6.0
```

## The loss can be a tensor without axes

```babble
def f = fn (x: Vec) -> ((x * x).sum())
def (y, g) = ag.valueAndGrad(f, X)
println(y.item())
println(ag.sumSq(g))
println(ag.sumSq(ag.grad(f)(X)))
println(ag.checkGrad(f, X))
```

```stdout
14.0
56.0
56.0
true
```

## A pullback can be called several times

```babble
def f = fn (a: double) -> (
    def (y, pullback) = ag.vjp(fn (x: double) -> (x * x * a), 3.0)
    tuple(y, pullback(1.0), pullback(2.0))
)
println(f(2.0))
```

```stdout
tuple(18.0, 12.0, 24.0)
```

## The pullback of a tuple

```babble
def (y, pullback) = ag.vjp(fn (x: double) -> (tuple(x * x, x * 5.0)), 3.0)
println(y)
println(pullback(tuple(1.0, 0.0)))
println(pullback(tuple(0.0, 1.0)))
println(pullback(tuple(2.0, 10.0)))
```

```stdout
tuple(9.0, 15.0)
6.0
5.0
62.0
```

## Forwards, a function can return early

```babble
def f = fn (x: double): double -> (
    if x > 1.0 then (return x * x)
    x * 3.0
)
println(ag.jvp(f, 2.0, 1.0))
println(ag.jvp(f, 0.5, 1.0))
```

```stdout
tuple(4.0, 4.0)
tuple(1.5, 3.0)
```

## Forwards, a list can be changed

```babble
def f = fn (x: double) -> (
    def xs = list(x, 2.0 * x)
    xs.add(x * x)
    xs.set(0, x * 5.0)
    xs.get(0) + xs.get(1) * xs.get(2)
)
println(ag.jvp(f, 2.0, 1.0))
```

```stdout
tuple(26.0, 29.0)
```

## Forwards, a loop can depend on the input

```babble
def f = fn (x: double) -> (
    var s = x
    while s * s < 100.0 do (s = s * x)
    s
)
println(ag.jvp(f, 3.0, 1.0))
```

```stdout
tuple(27.0, 27.0)
```

## The options of checkGrad

```babble
def f = fn (x: double) -> (x * x * x)
println(ag.checkGrad(f, 2.0, 1.0e-2))
println(ag.checkGrad(f, 2.0, 1.0e-2, 1.0e-9, 1.0e-9))
println(ag.checkGrad(f, 2.0, atol: 1.0e-12, rtol: 1.0e-12))
println(ag.checkGrad(f, 2.0, eps: 1.0e-4))
```

```stdout
true
false
false
true
```

## checkGrad finds a wrong custom rule

```babble
def f = fn (x: double) -> (
    ag.customVjp(
        x,
        fn (v: double) -> (tuple(v * v, v)),
        fn (v: double, dy: double) -> (dy * v)
    )
)
println(ag.checkGrad(f, 2.0))
```

```stdout
false
```

## Without a name for the module

```babble
println(import("std/autograd").grad(fn (x: double) -> (x * x), 2.0))
```

```stdout
4.0
```

## checkGrad needs a step above zero

```babble
println(ag.checkGrad(fn (x: double) -> (x * x), 2.0, eps: 0.0))
```

```error
checkGrad requires eps > 0
```
