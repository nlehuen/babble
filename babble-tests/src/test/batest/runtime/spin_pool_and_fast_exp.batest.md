# `SpinPool`, parallel `java.base` tensor kernels, and shared `fastExpFloat` (`BIP076-P2`)

Exercises `fastExpFloat` edge cases and strict-`exp` boundaries across contiguous and strided
`float` vs `double` tensors, nested `std/parallel` (`SpinPool` + `ForkJoinPool` fallback),
and parallel `float32` tensor elementwise, broadcast, fused, and reduction kernels.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Shared fastExpFloat two-step scaling and infinity/NaN edge cases

```babble
def pInf = 1.0f / 0.0f
def nInf = -1.0f / 0.0f
def nanV = 0.0f / 0.0f
def t = tensor.of(0.0f, -0.0f, -88.5f, -88.72283f, 88.5f, pInf, nInf, nanV)
def sig = t.sigmoid()
assert(sig.get(0) == 0.5f and sig.get(1) == 0.5f and sig.get(2) > 0.0f and sig.get(3) > 0.0f)
assert(sig.get(4) == 1.0f and sig.get(5) == 1.0f and sig.get(6) == 0.0f and sig.get(7) != sig.get(7))
```

## Shared fastExpFloat on silu and gelu edge cases

```babble
def pInf = 1.0f / 0.0f
def nanV = 0.0f / 0.0f
def t = tensor.of(0.0f, -0.0f, -88.5f, 88.5f, pInf, nanV)
def sil = t.silu()
def gel = t.gelu()
assert(sil.get(0) == 0.0f and sil.get(1) == 0.0f and sil.get(4) == pInf and sil.get(5) != sil.get(5))
assert(gel.get(0) == 0.0f and gel.get(4) == pInf and gel.get(5) != gel.get(5))
```

## Contiguous vs strided float32 activations parity

```babble
def m = (tensor of (float, 2, 3)).of(-2.5f, -0.5f, 0.0f, 0.5f, 2.5f, -88.5f)
def mt = m.transpose(0, 1)
assert(m.silu() == mt.silu().transpose(0, 1))
assert(m.sigmoid() == mt.sigmoid().transpose(0, 1))
assert(m.gelu() == mt.gelu().transpose(0, 1))
```

## Strict exp and double tensor boundaries

```babble
def fe = tensor.of(0.0f, 1.0f, 88.5f).exp()
def de = (tensor of (double, 2)).of(0.0, 1.0).silu()
assert(fe.get(0) == 1.0f and fe.get(1) > 2.718f and fe.get(2) > 1.0e38f and de.get(1) > 0.731)
```

## Nested std/parallel backed by SpinPool with ForkJoinPool fallback

```babble
def par = import("std/parallel")
def outer = par.map(0..<8, fn (i: int): int -> (
    par.reduce(0..<16, 0, fn (j: int): int -> (i * 100 + j), fn (a: int, b: int): int -> (a + b))
))
var total = 0
for v in outer do (total += v)
print(total)
```

```stdout
45760
```

## std/parallel fail-fast error propagation

```babble
def par = import("std/parallel")
def res = try (
    par.map(0..<16, fn (i: int): int -> (
        if i == 7 then (throw exception("boom-7")) else (i)
    ))
    "ok"
) catch e: exception (
    e.getMessage()
)
print(res)
```

```stdout
boom-7
```

## Parallel float32 elementwise and 2D broadcast

```babble
def a: tensor of (float, dyn, dyn) = (tensor of (float, 256, 256)).full(2.0f)
def b: tensor of (float, dyn, dyn) = (tensor of (float, 256, 256)).full(3.0f)
def rv: tensor of (float, dyn, dyn) = (tensor of (float, 1, 256)).full(1.5f)
def cv: tensor of (float, dyn, dyn) = (tensor of (float, 256, 1)).full(0.5f)
def s2d = ((a + b) + rv) * cv
assert(int(s2d.get(200, 200) * 10.0f) == 32)
```

## Parallel float32 fused silu*up

```babble
def a = (tensor of (float, 256, 256)).full(2.0f)
def b = (tensor of (float, 256, 256)).full(3.0f)
def g = a.silu() * b
assert(int(g.get(10, 10) * 10.0f) == 52)
```

## Parallel float32 axis-0 reductions

```babble
def a = (tensor of (float, 256, 256)).full(2.0f)
def axSum = a.sum(0, false)
def axMean = a.mean(0, true)
assert(axSum.get(0) == 512.0f and axSum.get(255) == 512.0f and axMean.get(0, 0) == 2.0f)
```
