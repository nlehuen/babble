# Tensor E-Graph Linear, Einsum, Integral Ring & Dual-Output Fusion Laws (`BIP085`)

Exercises Cluster 3 (`TensorLinearRules`), Cluster 4 (`TensorIntegralRules`),
and Stage 2 / post-extraction dual-output fusion (`TensorFusionRules`,
`TensorO2Optimizer`) across Interpreter, JVM `-O0`/`-O1`/`-O2`, and
WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Unary einsum lowering for identity and 3D permute

```babble
def fId = fn (x: tensor of (int, 2, 3)): tensor of (int, 2, 3) -> (
    tensor.einsum("ij->ij", x)
)
def fP3 = fn (x: tensor of (int, 2, 3, 4)): tensor of (int, 4, 2, 3) -> (
    tensor.einsum("ijk->kij", x)
)
assert(fId((tensor of (int, 2, 3)).full(2)).get(1, 2) == 2)
assert(fP3((tensor of (int, 2, 3, 4)).full(3)).get(3, 1, 2) == 3)
```

## Unary einsum lowering for axis sum and full sum

```babble
def fS1 = fn (x: tensor of (int, 2, 3)): tensor of (int, 2) -> (
    tensor.einsum("ij->i", x)
)
def fS0 = fn (x: tensor of (int, 2, 3)): tensor of (int) -> (
    tensor.einsum("ij->", x)
)
def m = (tensor of (int, 2, 3)).full(2)
assert(fS1(m).get(1) == 6 and fS0(m).item() == 12)
```

## Binary einsum lowering for matmulTN

```babble
def fTn = fn (a: tensor of (double, 3, 2), b: tensor of (double, 3, 2)): tensor of (double, 2, 2) -> (
    tensor.einsum("ki,kj->ij", a, b)
)
assert(fTn((tensor of (double, 3, 2)).full(2.0), (tensor of (double, 3, 2)).full(3.0)).get(1, 0) == 18.0)
```

## Binary einsum lowering for elementwise mul

```babble
def fMul = fn (a: tensor of (int, 2, 3), b: tensor of (int, 2, 3)): tensor of (int, 2, 3) -> (
    tensor.einsum("ij,ij->ij", a, b)
)
assert(fMul((tensor of (int, 2, 3)).full(4), (tensor of (int, 2, 3)).full(5)).get(1, 2) == 20)
```

## Binary einsum lowering for dot product

```babble
def fDot = fn (a: tensor of (double, 3), b: tensor of (double, 3)): tensor of (double) -> (
    tensor.einsum("i,i->", a, b)
)
assert(fDot(tensor.of(1.0, 2.0, 3.0), tensor.of(4.0, 5.0, 6.0)).item() == 32.0)
```

## Batched 3D einsum lowering for matmul

```babble
def fB = fn (a: tensor of (double, 2, 2, 3), b: tensor of (double, 2, 3, 2)): tensor of (double, 2, 2, 2) -> (
    tensor.einsum("bij,bjk->bik", a, b)
)
assert(fB((tensor of (double, 2, 2, 3)).full(1.0), (tensor of (double, 2, 3, 2)).full(2.0)).get(1, 1, 1) == 6.0)
```

## Batched 3D einsum lowering for matmulNT and matmulTN

```babble
def fBNt = fn (a: tensor of (double, 2, 2, 3), b: tensor of (double, 2, 2, 3)): tensor of (double, 2, 2, 2) -> (
    tensor.einsum("bij,bkj->bik", a, b)
)
assert(fBNt((tensor of (double, 2, 2, 3)).full(2.0), (tensor of (double, 2, 2, 3)).full(3.0)).get(0, 1, 0) == 18.0)
```

## Batched 3D einsum lowering for matmulTN

```babble
def fBTn = fn (a: tensor of (double, 2, 3, 2), b: tensor of (double, 2, 3, 2)): tensor of (double, 2, 2, 2) -> (
    tensor.einsum("bji,bjk->bik", a, b)
)
assert(fBTn((tensor of (double, 2, 3, 2)).full(2.0), (tensor of (double, 2, 3, 2)).full(2.0)).get(1, 0, 1) == 12.0)
```

## Matmul transpose law (A^T @ B)^T

```babble
def f1 = fn (a: tensor of (float, 3, 2), b: tensor of (float, 3, 2)): tensor of (float, 2, 2) -> (
    (a.transpose(0, 1).matmul(b)).transpose(0, 1)
)
assert(f1((tensor of (float, 3, 2)).full(2.0f), (tensor of (float, 3, 2)).full(3.0f)).get(1, 0) == 18.0f)
```

## Dot commutativity CSE

```babble
def f3 = fn (a: tensor of (float, 3), b: tensor of (float, 3)): float -> (
    a.dot(b).item() + b.dot(a).item()
)
assert(f3(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(2.0f, 3.0f, 4.0f)) == 40.0f)
```

## Integral neg-matmul sign hoisting

```babble
def f2 = fn (a: tensor of (int, 2, 2), b: tensor of (int, 2, 2)): tensor of (int, 2, 2) -> (
    (-a).matmul(b) + a.matmul(-b)
)
assert(f2((tensor of (int, 2, 2)).full(2), (tensor of (int, 2, 2)).full(3)).get(0, 1) == -24)
```

## Integral ring factoring across sub and left-commuted mul

```babble
def f1 = fn (a: tensor of (int, 3), b: tensor of (int, 3), c: tensor of (int, 3)): tensor of (int, 3) -> (
    (a * c - b * c) + (c * a + c * b)
)
def v = tensor.of(1, 2, 3)
assert(f1(v, v, v).get(2) == 18)
```

## Integral constant reassociation, zero sub, and long self-add

```babble
def f2 = fn (a: tensor of (int, 3)): tensor of (int, 3) -> (
    ((a + 2) + 3) + ((a * 2) * 3) + (0 - a) + (a * 0)
)
def f3 = fn (a: tensor of (long, 3)): tensor of (long, 3) -> (
    (a + 0L) - a + (a + a)
)
assert(f2(tensor.of(1, 2, 3)).get(1) == 17 and f3(tensor.of(2L, 3L, 4L)).get(2) == 8L)
```

## Integral matmul distributivity across left, right, and sub

```babble
def f1 = fn (a: tensor of (int, 2, 2), b: tensor of (int, 2, 2), c: tensor of (int, 2, 2)): tensor of (int, 2, 2) -> (
    (a.matmul(c) - b.matmul(c)) + (c.matmul(a) + c.matmul(b))
)
def m = (tensor of (int, 2, 2)).full(2)
assert(f1(m, m, m).get(0, 0) == 16)
```

## Integral left-eye identity and zeros matmul annihilation

```babble
def f2 = fn (a: tensor of (int, 2, 2)): tensor of (int, 2, 2) -> (
    (tensor of (int, 2, 2)).eye().matmul(a) + a.matmul((tensor of (int, 2, 2)).zeros()) + (tensor of (int, 2, 2)).zeros().matmul(a)
)
assert(f2((tensor of (int, 2, 2)).full(2)).get(1, 1) == 2)
```

## Integral scalar-matmul hoisting

```babble
def f1 = fn (a: tensor of (int, 2, 8), b: tensor of (int, 8, 2), k: int): tensor of (int, 2, 2) -> (
    (k * a).matmul(b) + a.matmul(b * k)
)
assert(f1((tensor of (int, 2, 8)).full(1), (tensor of (int, 8, 2)).full(2), 3).get(1, 1) == 96)
```

## Integral right-to-left matmul chain reassociation

```babble
def f2 = fn (a: tensor of (int, 2, 8), b: tensor of (int, 8, 2), c: tensor of (int, 2, 8)): tensor of (int, 2, 8) -> (
    a.matmul(b.matmul(c))
)
def a = (tensor of (int, 2, 8)).full(1)
assert(f2(a, (tensor of (int, 8, 2)).full(2), a).get(1, 7) == 32)
```

## Integral reduction linearity across add, sub, and neg

```babble
def f1 = fn (a: tensor of (int, 2, 3), b: tensor of (int, 2, 3)): tensor of (int, 2) -> (
    (a + b).sum(1) + (a - b).sum(1) + (-a).sum(1)
)
def m = (tensor of (int, 2, 3)).full(2)
assert(f1(m, m).get(1) == 6)
```

## Integral nested sum and constant-fill sum folding

```babble
def f2 = fn (a: tensor of (int, 2, 3)): int -> (
    a.sum(1).sum(0).item() + (tensor of (int, 2, 3)).full(4).sum().item()
)
def f3 = fn (): tensor of (int, 2) -> (
    (tensor of (int, 2, 3)).full(5).sum(1)
)
assert(f2((tensor of (int, 2, 3)).full(2)) == 36 and f3().get(0) == 15)
```

## Dual-output residual + norm coalescing with intervening def and divMode

```babble
def f = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): float -> (
    def h = x + r
    def tag = 2.0f
    def y = (h / ((h * h).mean(0, true) + 1.0e-5f).sqrt()) * (w + 1.0f).unsqueeze(1)
    h.get(0, 0) * tag + y.get(1, 0)
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(f(m, m, tensor.of(0.5f, 1.5f)) > 0.0f)
```

## Dual-output residual + norm coalescing through non-inlined helper call

```babble
# babble large="Non-inlined norm helper with conditional branch coalesced with loop residual add"
def bigNorm = fn (xMat: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, add1: bool, flag: bool): tensor of (float, dyn, dyn) -> (
    def sq = (xMat * xMat).mean(0, true)
    def inv = (sq + eps).rsqrt()
    def wEff = if add1 then (w + 1.0f) else (w)
    def res = (xMat * inv) * wEff.unsqueeze(1)
    if flag then (res) else (xMat)
)
def run = fn (x0: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): float -> (
    var x = x0
    var s = 0.0f
    for _ in 0..<2 do (
        x = x + r
        def n = bigNorm(x, w, 1.0e-5f, true, true)
        s = s + n.get(0, 0) + x.get(1, 1)
    )
    s
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(run(m, m, tensor.of(0.5f, 1.5f)) > 0.0f)
```
