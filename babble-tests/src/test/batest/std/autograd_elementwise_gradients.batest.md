# Gradients of elementwise tensor operations

Every case checks the reverse gradient of `f` with finite differences, the forward
derivative against the reverse one, and does both again for the gradient of `f`.

```babble
# babble preamble
def ag = import("std/autograd")
def X = (tensor of (double, 2, 3)).of(1.2, -0.7, 1.9, 0.5, 2.4, -1.1)
def P = (tensor of (double, 2, 3)).of(1.2, 0.7, 1.9, 0.5, 2.4, 1.1)
def V = (tensor of (double, 2, 3)).of(0.3, 0.1, -0.4, 1.0, 0.7, 0.2)
def near = fn (t: double, d: tensor of (double, 2, 3)) -> (
    def e = t - (d * V).sum().item()
    e * e < 1.0e-9
)
```

```skip
babblebabble: has no tensor runtime
lean: unsupported: tensor
```

## Negation

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = -x
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## exp

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.exp()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## log

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.log()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## sqrt

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sqrt()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## rsqrt

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.rsqrt()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## abs

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.abs()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## sin

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sin()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## cos

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.cos()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## tanh

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.tanh()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## sigmoid

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sigmoid()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## silu

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.silu()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## gelu

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.gelu()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## sign

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sign() * x
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Addition

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x + x
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Subtraction

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x * x - x
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Multiplication

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x * x.transpose(0, 1).transpose(0, 1)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Division

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x / (x * x + 1.0)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## Scalar on the left

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = 1.0 / x - (2.0 - x)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## Power of two tensors

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.pow(x)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## Power with a scalar exponent

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.pow(2.5)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, P, V)
def (_, u) = ag.jvp(g, P, V)
println(ag.checkGrad(f, P) and near(t, ag.grad(f, P)))
println(ag.checkGrad(g, P) and near(u, ag.grad(g, P)))
```

```stdout
true
true
```

## Elementwise maximum

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.max(-x)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Maximum with a constant tensor

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.max(P * 0.4)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Elementwise minimum

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.min(x * x)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## broadcast

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x * x.sliceAxis(0, 0..<1).broadcast of (2, 3) ()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## clamp

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.clamp(-1.0, 1.5) * x
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Cast to float and back

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = (x.cast of float ()).cast of double ()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## full

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = (tensor of (double, 2)).full(x.get(0, 1) * x.get(1, 1))
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Tensor built from elements

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = (tensor of (double, 2)).of(x.get(0, 1), x.get(1, 2) * 2.0)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```

## Scalar read with item

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x * x.sum().item()
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, X, V)
def (_, u) = ag.jvp(g, X, V)
println(ag.checkGrad(f, X) and near(t, ag.grad(f, X)))
println(ag.checkGrad(g, X) and near(u, ag.grad(g, X)))
```

```stdout
true
true
```
