# Gradients of 16-bit floating-point numbers

```babble
# babble preamble
def ag = import("std/autograd")
def nn = import("std/nn")
def T = tuple(float16(1.5), bfloat16(2.0), 3.0f, 4.0)
```

```skip
babblebabble: behaves differently at run time; has no tensor runtime
lean: unsupported: tensor
```

## float16

```babble
def f = fn (x: float16) -> (x * x * float16(3.0) + x / float16(2.0))
println(ag.grad(f, float16(2.0)))
println(ag.jvp(f, float16(2.0), float16(1.0)))
```

```stdout
12.5
tuple(13.0, 12.5)
```

## bfloat16

```babble
def f = fn (x: bfloat16) -> (x * x * bfloat16(3.0) - x)
println(ag.grad(f, bfloat16(2.0)))
println(ag.jvp(f, bfloat16(2.0), bfloat16(1.0)))
```

```stdout
11.0
tuple(10.0, 11.0)
```

## Tensor of float16

```babble
def X = (tensor of (float16, 3)).of(1.0, -2.0, 3.0)
def f = fn (x: tensor of (float16, 3)) -> ((x * x * x).sum().item())
println(ag.sumSq(ag.grad(f, X)))
println(ag.jvp(f, X, X))
println(ag.checkGrad(f, X, eps: 0.1, rtol: 0.05))
```

```stdout
882.0
tuple(20.0, 60.0)
true
```

## Tensor of bfloat16

```babble
def X = (tensor of (bfloat16, 3)).of(1.0, -2.0, 3.0)
def f = fn (x: tensor of (bfloat16, 3)) -> ((x * x * x).sum().item())
println(ag.sumSq(ag.grad(f, X)))
println(ag.jvp(f, X, X))
```

```stdout
882.0
tuple(20.0, 60.0)
```

## Tree with a leaf of each kind

```babble
println(ag.zerosLike(T))
println(ag.onesLike(T))
println(ag.sumSq(T))
```

```stdout
tuple(0.0, 0.0, 0.0, 0.0)
tuple(1.0, 1.0, 1.0, 1.0)
31.25
```

## Arithmetic on such a tree

```babble
println(ag.add(T, T))
println(ag.sub(T, ag.onesLike(T)))
println(ag.mul(T, T))
println(ag.max(T, ag.scale(ag.onesLike(T), 2.5)))
println(ag.scale(T, 2.0))
```

```stdout
tuple(3.0, 4.0, 6.0, 8.0)
tuple(0.5, 1.0, 2.0, 3.0)
tuple(2.25, 4.0, 9.0, 16.0)
tuple(2.5, 2.5, 3.0, 4.0)
tuple(3.0, 4.0, 6.0, 8.0)
```

## Updates of such a tree

```babble
println(ag.clamp(T, 1.75, 3.5))
println(ag.axpby(T, 2.0, T, -1.0))
println(ag.emaSq(T, 0.5, T))
def w = ag.adamStep(T, 1.0, T, T, -0.5, 1.0, 0.0)
println(w.get(1) > bfloat16(1.28) and w.get(1) < bfloat16(1.31))
println(w.get(3))
```

```stdout
tuple(1.75, 2.0, 3.0, 3.5)
tuple(1.5, 2.0, 3.0, 4.0)
tuple(1.875, 3.0, 6.0, 10.0)
true
3.0
```

## Function of such a tree

```babble
def f = fn (t: tuple of (float16, bfloat16, float, double)) -> (
    double(t.get(0) * t.get(0)) * t.get(3) + double(t.get(1)) * double(t.get(2))
)
println(ag.grad(f, T))
println(ag.jvp(f, T, T))
```

```stdout
tuple(12.0, 3.0, 2.0, 2.25)
tuple(15.0, 39.0)
```
