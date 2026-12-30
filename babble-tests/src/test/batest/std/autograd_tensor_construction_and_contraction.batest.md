# Gradients of tensor construction and contraction

Tensors made from scalars and from other tensors, and contractions over axes of size one,
batch axes and indexed matrices.

```babble
# babble preamble
def ag = import("std/autograd")
def m = import("std/math")
```

```skip
babblebabble: rejects a valid program; behaves differently at run time
lean: unsupported: tensor
```

## Tensor of tensors

```babble
def f = fn (x: double): tensor of double -> (
    def a = tensor.of(x, 1.0)
    tensor.of(tensor.of(a, a), tensor.of(a, a)).sum()
)
println(ag.jvp(f, 3.0, 1.0).get(1).item() - ag.grad(f, 3.0))
```

```stdout
0.0
```

## Rows with different elements

```babble
def f = fn (x: double) -> (tensor.of(tensor.of(x, 1.0), tensor.of(2.0, x)))
def (_, dy) = ag.jvp(f, 3.0, 2.0)
println(dy.flatten().toArray())
```

```stdout
[2.0, 0.0, 0.0, 2.0]
```

## Einsum with batch axes

```babble
def f = fn (t: tensor of (double, 2, 3)) -> (tensor.einsum("...i,...i->...", t, t).sum())
def x = (tensor of (double, 2, 3)).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
println(ag.grad(f, x).flatten().toArray())
```

```stdout
[2.0, 4.0, 6.0, 8.0, 10.0, 12.0]
```

## Einsum with batch axes of unknown number

```babble
def f = fn (t: tensor of (double, 2, dyn..., 3)) -> (tensor.einsum("a...i,a...i->a...", t, t).sum())
def x = (tensor of (double, 2, 1, 3)).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
println(ag.grad(f, x).flatten().toArray())
```

```stdout
[2.0, 4.0, 6.0, 8.0, 10.0, 12.0]
```

## Einsum over an axis of size one

```babble
def f = fn (t: tensor of (double, 1, 3)) -> (tensor.einsum("ij,ij->j", t, t).sum())
def x = (tensor of (double, 1, 3)).of(1.0, 2.0, 3.0)
println(ag.grad(f, x).flatten().toArray())
```

```stdout
[2.0, 4.0, 6.0]
```

## Product over an empty tensor

```babble
def f = fn (t: tensor of (double, 0, 3)) -> (t.prod(1).sum())
println(ag.grad(f, (tensor of (double, 0, 3)).zeros()).size())
```

```stdout
0
```

## Indexed matrices and one vector

```babble
def f = fn (w: tensor of (double, 2, 1, 2)) -> (w.matmulIndexed(tensor.of(1, 0), tensor.of(3.0, 4.0)).sum())
println(ag.grad(f, (tensor of (double, 2, 1, 2)).ones()).flatten().toArray())
```

```stdout
[3.0, 4.0, 3.0, 4.0]
```

## Indexed matrices and one vector for each

```babble
def f = fn (w: tensor of (double, 2, 1, 2)) -> (
    def x = tensor.of(tensor.of(3.0, 4.0), tensor.of(5.0, 6.0))
    w.matmulIndexed(tensor.of(1, 0), x).sum()
)
println(ag.grad(f, (tensor of (double, 2, 1, 2)).ones()).flatten().toArray())
```

```stdout
[4.0, 6.0, 3.0, 5.0]
```

## Rows of indexed matrices

```babble
def f = fn (w: tensor of (double, 2, 1, 2)) -> (
    def ids = tensor.of(tensor.of(1), tensor.of(0))
    def x = tensor.of(tensor.of(3.0), tensor.of(5.0))
    w.matmulIndexed(ids, x).sum()
)
println(ag.grad(f, (tensor of (double, 2, 1, 2)).ones()).flatten().toArray())
```

```stdout
[3.0, 5.0, 3.0, 5.0]
```

## Vector of indexed matrices

```babble
def f = fn (x: tensor of (double, 2)) -> (
    def w = (tensor of (double, 2, 2, 2)).ones()
    w.matmulIndexed(tensor.of(1, 0), x).sum()
)
println(ag.grad(f, tensor.of(3.0, 4.0)).toArray())
```

```stdout
[4.0, 4.0]
```

## Power of tensors with a base of zero

```babble
def f = fn (t: tuple of (tensor of (double, 2), tensor of (double, 2))) -> (t.get(0).pow(t.get(1)).sum())
def (a, b) = ag.grad(f, tuple(tensor.of(0.0, 2.0), tensor.of(2.0, 3.0)))
println(a.toArray())
println(b.at(0))
```

```stdout
[0.0, 12.0]
0.0
```

## Power of numbers with a base of zero

```babble
def f = fn (t: tuple of (double, double)) -> (m.pow(t.get(0), t.get(1)))
println(ag.grad(f, tuple(0.0, 2.0)))
```

```stdout
tuple(0.0, 0.0)
```

## Hypotenuse at zero

```babble
def f = fn (x: double) -> (m.hypot(x, 0.0))
println(ag.grad(f, 0.0))
```

```stdout
0.0
```

## Scalar result of a sum and an index

```babble
def f = fn (t: tensor of (double, 2)) -> (t.sum() * t.at(t.argmax(0).item()))
println(ag.grad(f, tensor.of(1.0, 2.0)).toArray())
```

```stdout
[2.0, 5.0]
```

## Conversion to a list

```babble
# skip wasm: rejected at compile time
def f = fn (x: double) -> (tensor.of(x, 1.0).toList().get(0))
println(ag.grad(f, 3.0))
```

```error
# error regex
Cannot differentiate tensor operation toList at line \d+
```
