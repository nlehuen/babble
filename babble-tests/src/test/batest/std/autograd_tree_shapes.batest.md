# Trees with different shapes

Functions over two trees need the same structure in both. A length or a size that the types leave
open is checked at run time.

```babble
# babble preamble
def ag = import("std/autograd")
def nn = import("std/nn")
```

```skip
babblebabble: behaves differently at run time; has no tensor runtime
lean: unsupported: tensor
```

## Lists of different lengths

```babble
println(ag.add(list(1.0, 2.0), list(1.0)))
```

```error
Parameter tree list length mismatch
```

## Arrays of different lengths

```babble
def a: array of double = array.of(1.0, 2.0)
def b: array of double = array.of(1.0)
println(ag.sub(a, b))
```

```error
Parameter tree array length mismatch
```

## A null in one tree

```babble
def a: double? = 1.0
def b: double? = null
println(ag.add(tuple(a), tuple(b)))
```

```error
Parameter tree nullability mismatch across tree arguments
```

## Tensors of different sizes

```babble
def a: tensor of (double, dyn) = tensor.of(1.0, 2.0)
def b: tensor of (double, dyn) = tensor.of(1.0)
println(ag.add(a, b))
```

```error
Tensor shape mismatch in parameter tree: dimension changed
```

## Tensors of different sizes in a weighted sum

```babble
def a: tensor of (double, dyn) = tensor.of(1.0, 2.0)
def b: tensor of (double, dyn) = tensor.of(1.0)
println(ag.axpby(a, 1.0, b, 2.0))
```

```error
Tensor shape mismatch in parameter tree: dimension changed
```

## Tensors with a different number of axes

```babble
def a: tensor of (double, dyn...) = tensor.of(1.0, 2.0)
def b: tensor of (double, dyn...) = tensor.of(tensor.of(1.0, 2.0), tensor.of(1.0, 2.0))
println(ag.add(a, b))
```

```error
Tensor shape mismatch in parameter tree: rank changed
```

## Tensors of the same size

```babble
def a: tensor of (double, dyn) = tensor.of(1.0, 2.0)
println(ag.axpby(a, 1.0, a, 2.0).toArray())
```

```stdout
[3.0, 6.0]
```

## Norm of a list

```babble
println(nn.globalNorm(list(3.0, 4.0)))
```

```stdout
5.0
```

## Norm of an array

```babble
println(nn.globalNorm(array.of(3.0, 4.0)))
```

```stdout
5.0
```

## Norm of a record with an integer tensor

```babble
def P = record (w: double, n: tensor of (int, 2))
println(nn.globalNorm(P(3.0, tensor.of(1, 2))))
```

```stdout
3.0
```

## Scale by a number that depends on the input

```babble
def f = fn (x: double) -> (ag.scale(tuple(2.0, tensor.of(3.0, x)), x))
def (_, d) = ag.jvp(f, 3.0, 1.0)
println(d.get(0))
println(d.get(1).toArray())
```

```stdout
2.0
[3.0, 6.0]
```

## Clamp

```babble
def f = fn (x: double) -> (ag.clamp(tuple(x, x * x), 0.0, 5.0))
println(ag.jvp(f, 3.0, 1.0))
```

```stdout
tuple(tuple(3.0, 5.0), tuple(1.0, 0.0))
```

## Output that does not depend on the input

```babble
def f = fn (x: double) -> (tuple(x * x, 2.0))
println(ag.jvp(f, 3.0, 1.0))
println(ag.vjp(f, 3.0).get(1)(tuple(1.0, 5.0)))
```

```stdout
tuple(tuple(9.0, 2.0), tuple(6.0, 0.0))
6.0
```

## Custom rule for a value that is not used

```babble
def f = fn (x: double) -> (
    def _y = ag.customVjp(
        x,
        fn (v: double) -> (tuple(v * v, v)),
        fn (v: double, dy: double) -> (dy * 100.0)
    )
    x + 1.0
)
println(ag.grad(f, 3.0))
```

```stdout
1.0
```

## Gradient function under another name

```babble
def g = ag.grad
println(g(fn (x: double) -> (x * x), 3.0))
```

```stdout
6.0
```

## Finite difference lost to rounding

```babble
println(ag.checkGrad(fn (x: double) -> (x * 0.0), 1.0e17, 1.0e-3))
```

```stdout
true
```
