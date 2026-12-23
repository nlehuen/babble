# Tensor E-Graph Parity, Adversarial Edge Cases & Fused Kernel Fallbacks (`BIP085`)

Exercises every bit-exact runtime path and fallback of the `BIP085` fused kernels
(`CpuFusedTensorKernels` / `WasmTensorFusedGen`) alongside `BIP032` adversarial
IEEE-754 edge cases (`NaN`, `-0.0`, `±Inf`), signed-zero `(-A) @ B` guards,
non-contiguous inputs, `double`/batched fallbacks, dual-output `addLayerNormPair`,
`dyn` shape mismatch exception parity, and `literally` barriers across Interpreter,
JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## addRmsNorm 2D axis 0 with addsOne weight

```babble
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def h = x + r
    (h * ((h * h).mean(0, true) + 1.0e-5f).rsqrt()) * (w + 1.0f).unsqueeze(1)
)
def m = tensor.of(1.0f, -2.0f, 3.0f, -4.0f).reshape of (2, 2) ()
assert(f(m, m, tensor.of(0.5f, -0.25f)).get(1, 0) > 0.0f)
```

## addRmsNorm 2D axis 1 with divMode

```babble
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def h = x + r
    (h / ((h * h).mean(1, true) + 1.0e-5f).sqrt()) * w.unsqueeze(0)
)
def m = tensor.of(1.0f, -2.0f, 3.0f, -4.0f).reshape of (2, 2) ()
assert(f(m, m, tensor.of(1.5f, 0.5f)).get(0, 1) < 0.0f)
```

## addRmsNorm 1D unweighted double fallback

```babble
def f = fn (x: tensor of (double, 3), r: tensor of (double, 3)): tensor of (double, 3) -> (
    def h = x + r
    h * ((h * h).mean() + 1.0e-5).rsqrt()
)
assert(f(tensor.of(1.0, -2.0, 3.0), tensor.of(0.5, 0.5, 0.5)).get(2) > 0.0)
```

## addRmsNorm non-contiguous transposed inputs

```babble
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def h = x + r
    (h * ((h * h).mean(1, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(0)
)
def a = (tensor of (float, 4, 3)).full(1.5f)
assert(f(a.transpose(0, 1), a.transpose(0, 1), (tensor of (float, 4)).full(1.0f)).get(2, 3) > 0.9f)
```

## addRmsNorm large 2D parallel path

```babble
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def h = x + r
    (h * ((h * h).mean(1, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(0)
)
def a = (tensor of (float, 64, 8)).full(1.5f)
assert(f(a, a, (tensor of (float, 8)).full(2.0f)).get(63, 7) > 1.9f)
```

## Dual-output def addLayerNormPair

```babble
# babble large="Dual-output 2D addLayerNormPair with affine weight and bias"
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn), b: tensor of (float, dyn)): float -> (
    def h = x + r
    def d = h - h.mean(1, true)
    def y = ((d * ((d * d).mean(1, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(0)) + b.unsqueeze(0)
    h.get(0, 1) + y.get(1, 0)
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(f(m, m, tensor.of(1.0f, 2.0f), tensor.of(0.5f, -0.5f)) != 0.0f)
```

## addLayerNorm 2D axis 0 divMode unweighted

```babble
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def h = x + r
    def d = h - h.mean(0, true)
    d / ((d * d).mean(0, true) + 1.0e-5f).sqrt()
)
def m = tensor.of(1.0f, 5.0f, -3.0f, 2.0f).reshape of (2, 2) ()
assert(f(m, m).get(0, 0) != 0.0f)
```

## addLayerNorm 1D double fallback

```babble
def f = fn (x: tensor of (double, 3), r: tensor of (double, 3)): tensor of (double, 3) -> (
    def h = x + r
    def d = h - h.mean()
    d * ((d * d).mean() + 1.0e-5).rsqrt()
)
assert(f(tensor.of(1.0, 2.0, 5.0), tensor.of(0.0, 1.0, -1.0)).get(2) > 0.0)
```

## matmulNT batched 3D float

```babble
def f3 = fn (a: tensor of (float, 2, 3, 4), b: tensor of (float, 2, 2, 4)): tensor of (float, 2, 3, 2) -> (
    a.matmul(b.transpose(1, 2))
)
assert(f3((tensor of (float, 2, 3, 4)).full(1.0f), (tensor of (float, 2, 2, 4)).full(2.0f)).get(1, 2, 1) == 8.0f)
```

## matmulNT 2D double fallback

```babble
def fd = fn (a: tensor of (double, 2, 3), b: tensor of (double, 2, 3)): tensor of (double, 2, 2) -> (
    a.matmul(b.transpose(0, 1))
)
assert(fd((tensor of (double, 2, 3)).full(1.5), (tensor of (double, 2, 3)).full(2.0)).get(0, 1) == 9.0)
```

## matmulTN int and non-contiguous fallback

```babble
def fi = fn (a: tensor of (int, 3, 2), b: tensor of (int, 3, 2)): tensor of (int, 2, 2) -> (
    a.transpose(0, 1).matmul(b)
)
assert(fi((tensor of (int, 3, 2)).full(2), (tensor of (int, 3, 2)).full(3)).get(1, 0) == 18)
```

## matmulBias column bias and double same-shape bias

```babble
def fCol = fn (a: tensor of (float, dyn, dyn), b: tensor of (float, dyn, dyn), c: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    a.matmul(b) + c.unsqueeze(1)
)
def m = (tensor of (float, 2, 2)).full(2.0f)
assert(fCol(m, m, tensor.of(1.0f, 3.0f)).get(1, 0) == 11.0f)
```

## matmulBias double same-shape fallback

```babble
def fSame = fn (a: tensor of (double, 2, 2), b: tensor of (double, 2, 2), c: tensor of (double, 2, 2)): tensor of (double, 2, 2) -> (
    a.matmul(b) + c
)
def dm = (tensor of (double, 2, 2)).full(2.0)
assert(fSame(dm, dm, (tensor of (double, 2, 2)).full(0.5)).get(0, 1) == 8.5)
```

## matmulScale scalar-on-left and signed zero

```babble
def fL = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2), s: float): tensor of (float, 2, 2) -> (
    s * a.matmul(b)
)
def z = (tensor of (float, 2, 2)).zeros()
assert(java.lang.Float.floatToRawIntBits(fL(z, z, -1.0f).get(0, 0)) == -2147483648)
```

## matmulScale double fallback

```babble
def fD = fn (a: tensor of (double, 2, 2), b: tensor of (double, 2, 2), s: double): tensor of (double, 2, 2) -> (
    a.matmul(b) * s
)
assert(fD((tensor of (double, 2, 2)).full(2.0), (tensor of (double, 2, 2)).full(3.0), 0.5).get(1, 1) == 6.0)
```

## logSoftmax 1D overflow-safe and double fallback

```babble
def f1 = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    def s = x - x.max()
    s - s.exp().sum().log()
)
def fd = fn (x: tensor of (double, 3)): tensor of (double, 3) -> (
    def s = x - x.max()
    s - s.exp().sum().log()
)
assert(f1(tensor.of(1000.0f, 1001.0f, 1002.0f)).get(2) < 0.0f)
assert(fd(tensor.of(1.0, 2.0, 3.0)).get(0) < -2.0)
```

## logSoftmax 2D axis 0 log(softmax) mode

```babble
def f0 = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def s = x - x.max(0, true)
    (s.exp() / s.exp().sum(0, true)).log()
)
assert(f0(tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()).get(1, 0) < 0.0f)
```

## Adversarial IEEE-754 signed-zero guard on (-A) @ B vs -(A @ B)

```babble
def fNegA = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2)): tensor of (float, 2, 2) -> (
    (-a).matmul(b)
)
def a = tensor.of(0.0f, 0.0f, 1.0f, 2.0f).reshape of (2, 2) ()
def b = (tensor of (float, 2, 2)).zeros()
assert(java.lang.Float.floatToRawIntBits(fNegA(a, b).get(0, 0)) == 0)
```

## Adversarial NaN, -0.0, and Inf through clamp and cast

```babble
def f = fn (x: tensor of (float, 4)): tensor of (float, 4) -> (
    (-(-x) * 1.0f).cast of double ().cast of float ().clamp(-10.0f, 10.0f).clamp(-5.0f, 5.0f)
)
def r = f(tensor.of(0.0f / 0.0f, -0.0f, 1.0f / 0.0f, -1.0f / 0.0f))
assert(java.lang.Float.isNaN(r.get(0)))
assert(java.lang.Float.floatToRawIntBits(r.get(1)) == -2147483648)
assert(r.get(2) == 5.0f and r.get(3) == -5.0f)
```

## Adversarial dyn shape mismatch exception parity on fused matmulNT

```babble
def f = fn (a: tensor of (float, dyn, dyn), b: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    a.matmul(b.transpose(0, 1))
)
f((tensor of (float, 2, 3)).zeros(), (tensor of (float, 2, 4)).zeros())
```

```error
# error regex
.*(shape|matmul|dimension|mismatch).*
```

## Adversarial literally barrier blocks e-graph rewrite while preserving result

```babble
def f = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    literally (x.transpose(0, 1).transpose(0, 1))
)
assert(f((tensor of (float, 2, 3)).full(7.5f)).get(1, 2) == 7.5f)
```
