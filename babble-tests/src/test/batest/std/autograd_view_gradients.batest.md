# Gradients of tensor views and joins

Every case checks the reverse gradient of `f` with finite differences, the forward
derivative against the reverse one, and does both again for the gradient of `f`.

```babble
# babble preamble
def ag = import("std/autograd")
def X = (tensor of (double, 2, 3)).of(1.2, -0.7, 1.9, 0.5, 2.4, -1.1)
def M = (tensor of (bool, 2, 3)).of(true, false, true, false, false, true)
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

## reshape

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.reshape of (3, 2) ()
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

## flatten

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.flatten(0, 1)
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

## transpose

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

## permute

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.permute(1, 0)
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

## Unsqueeze and squeeze

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.unsqueeze(1).squeeze(1)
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

## contiguous

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.transpose(0, 1).contiguous()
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

## Slice with a step

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sliceAxis(1, (0..<3).step(2))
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

## Product of two selected rows

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.select(0, 1) * x.select(0, 0)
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

## unfold

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.unfold(1, 2, 1)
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

## repeatInterleave

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.repeatInterleave(1, 2)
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

## sliceUpdate

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sliceUpdate(1, 1, x.sliceAxis(1, 0..<2))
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

## concat

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.concat(0, x, x * x)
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

## stack

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.stack(1, x, x * x)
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

## where

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = tensor.where(M, x * x, x)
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

## Gather with a 1-D index

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.gather(1, (tensor of (int, 4)).of(2, 0, 2, 1))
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

## Gather with a 2-D index

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.gather(0, (tensor of (int, 2, 2)).of(1, 0, 1, 1))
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

## scatterAdd

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.scatterAdd(1, (tensor of (int, 3)).of(2, 0, 2), x * x)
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

## topk

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.topk(1, 2).get(0)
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

## Topk over the first axis

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.topk(0, 1).get(0)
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

## select

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.select(0, 1)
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

## Slice with selectors

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.slice(_, 1)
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

## SliceAxis with a range

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.sliceAxis(1, 0..<2)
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

## Element read with at

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = (tensor of (double, 1)).of(x.at(0, 2) * x.at(0, 2))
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

## Labeled-axis broadcast product

```babble
def f = fn (x: tensor of (double, 2, 3)) -> (
    def r = x.relabel of (b: 2, s: 3) () * x.select(1, 0).relabel of (b: 2) ()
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
