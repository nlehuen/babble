# Gradients of tensor reductions and products

Every case checks the reverse gradient of `f` with finite differences, the forward
derivative against the reverse one, and does both again for the gradient of `f`.

```babble
# babble preamble
def ag = import("std/autograd")
def X = (tensor of (double, 2, 3)).of(1.2, -0.7, 1.9, 0.5, 2.4, -1.1)
def P = (tensor of (double, 2, 3)).of(1.2, 0.7, 1.9, 0.5, 2.4, 1.1)
def I = (tensor of (int, 3)).of(0, 0, 0)
def Z = (tensor of (double, 2, 3)).of(1.2, 0.0, 1.9, 0.0, 2.4, 0.0)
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

## Sum over an axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sum(0) * x.sum(0)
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

## Sum over all axes

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sum() * x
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

## Mean over an axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.mean(1)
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

## Mean that keeps its axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.mean(1, keepDims: true).broadcast of (2, 3) () * x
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

## Maximum over an axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.max(1) * x.max(1)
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

## Minimum over an axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.min(0)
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

## Product over an axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.prod(1)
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

## Product over all axes

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.prod()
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

## Product with zeros

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.prod(1)
    (r * r).sum().item()
)
def g = fn (x: tensor of (double, 2, 3)) -> (ag.sumSq(ag.grad(f, x)))
def (_, t) = ag.jvp(f, Z, V)
def (_, u) = ag.jvp(g, Z, V)
println(ag.checkGrad(f, Z) and near(t, ag.grad(f, Z)))
println(ag.checkGrad(g, Z) and near(u, ag.grad(g, Z)))
```

```stdout
true
true
```

## Matrix by matrix

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.matmul(x.transpose(0, 1))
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

## Matrix by vector

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.matmul(x.select(0, 0))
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

## Vector by matrix

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.select(1, 0).matmul(x)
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

## dot

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.select(0, 0).dot(x.select(0, 1))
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

## Batched matrix product

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.unsqueeze(0).matmul(x.transpose(0, 1))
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

## Einsum matrix product

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.einsum("ik,jk->ij", x, x)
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

## Einsum sum over an axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.einsum("ij->j", x)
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

## Einsum full contraction

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.einsum("ij,ij->", x, x)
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

## Einsum diagonal

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.einsum("ii->i", x.matmul(x.transpose(0, 1)))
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

## Einsum with an ellipsis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.einsum("...k,jk->...j", x, x)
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

## Einsum with implicit output

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.einsum("ik,jk", x, x)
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

## Product with a transposed tensor

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.transpose(0, 1).matmul(x)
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

## matmulIndexed

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.transpose(0, 1).unsqueeze(0).matmulIndexed(I, x)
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

## Dot product as a number

```babble
def a = (tensor of (double, 3)).of(1.0, 2.0, 3.0)
def f = fn (x: tensor of (double, 3)): double -> (x.dotScalar(a) * 2.0)
println(ag.grad(f, a).get(2))
println(ag.jvp(f, a, a))
```

```stdout
6.0
tuple(28.0, 28.0)
```

## Same-batch 3-D matrix product

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.unsqueeze(0).matmul(x.transpose(0, 1).unsqueeze(0))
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
