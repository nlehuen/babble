# Tensor E-Graph Cross-View Commutation, Lowering & Direct-Call Coalescing (`BIP085`)

Exercises remaining Cluster 1–4 e-graph commutation paths, HIR lowering of
every lifted `TENSOR_*` op under cost-reducing rewrites, factory constant
folding across all four numeric dtypes, and post-extraction `DirectBabbleCall`
residual+norm coalescing across Interpreter, JVM `-O0`/`-O1`/`-O2`, and
WebAssembly 3.0.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Self-transpose, identity permute, and double contiguous elimination

```babble
def f = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    def c = x.transpose(0, 1).contiguous().contiguous()
    c.transpose(0, 1).transpose(0, 0).permute(0, 1)
)
assert(f((tensor of (float, 2, 3)).full(3.0f)).get(1, 2) == 3.0f)
```

## Cross-view commutation for unsqueeze with transpose and permute

```babble
def f1 = fn (x: tensor of (float, 2, 3)): tensor of (float, 1, 3, 2) -> (
    x.unsqueeze(0).transpose(1, 2)
)
def f2 = fn (x: tensor of (float, 2, 3)): tensor of (float, 3, 2, 1) -> (
    x.permute(1, 0).unsqueeze(2)
)
def m = (tensor of (float, 2, 3)).full(2.0f)
assert(f1(m).get(0, 2, 1) == 2.0f and f2(m).get(2, 1, 0) == 2.0f)
```

## Cross-view commutation for squeeze after permute

```babble
def f3 = fn (x: tensor of (float, 2, 1, 3)): tensor of (float, 2, 3) -> (
    x.permute(0, 2, 1).squeeze(2)
)
assert(f3((tensor of (float, 2, 1, 3)).full(4.0f)).get(1, 2) == 4.0f)
```

## Cross-view commutation for slice across transpose and permute

```babble
def f1 = fn (x: tensor of (float, 2, 4, 3)): tensor of (float, 2, 2, 3) -> (
    x.transpose(0, 1).slice(0, 1, 3, 1).transpose(0, 1)
)
def f2 = fn (x: tensor of (float, 2, 4, 3)): tensor of (float, 2, 2, 4) -> (
    x.permute(2, 0, 1).slice(0, 0, 2, 1)
)
def t = (tensor of (float, 2, 4, 3)).full(5.0f)
assert(f1(t).get(1, 1, 2) == 5.0f and f2(t).get(1, 1, 3) == 5.0f)
```

## Cross-view broadcast after unsqueeze and squeeze before transpose

```babble
def f1 = fn (x: tensor of (float, 2, 3)): tensor of (float, 4, 2, 3) -> (
    x.unsqueeze(0).broadcast of (4, 2, 3) ()
)
def f2 = fn (x: tensor of (float, 1, 2, 3)): tensor of (float, 3, 2) -> (
    x.squeeze(0).transpose(0, 1)
)
assert(f1((tensor of (float, 2, 3)).full(3.0f)).get(3, 1, 2) == 3.0f)
assert(f2((tensor of (float, 1, 2, 3)).full(6.0f)).get(2, 1) == 6.0f)
```

## Unary, cast, and clamp commutation across squeeze and broadcast

```babble
def f1 = fn (x: tensor of (float, 2, 1, 3)): tensor of (float, 2, 3) -> (
    x.squeeze(1).abs()
)
def f2 = fn (x: tensor of (float, 3)): tensor of (double, 4, 3) -> (
    x.broadcast of (4, 3) ().clamp(-1.0f, 1.0f).cast of double ()
)
assert(f1((tensor of (float, 2, 1, 3)).full(-2.0f)).get(1, 2) == 2.0f)
assert(f2(tensor.of(-5.0f, 0.5f, 5.0f)).get(3, 2) == 1.0)
```

## Binary commutation across reshape and scalar-transpose sub

```babble
def f1 = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 6) -> (
    a.reshape of (6) () + b.reshape of (6) () + 1.0f
)
def f2 = fn (a: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    2.0f - a.transpose(0, 1)
)
def m = (tensor of (float, 2, 3)).full(3.0f)
assert(f1(m, m).get(5) == 7.0f and f2(m).get(2, 1) == -1.0f)
```

## Scalar-slice mul and binary squeeze add

```babble
def f1 = fn (a: tensor of (float, 2, 1, 3), b: tensor of (float, 2, 1, 3)): tensor of (float, 2, 3) -> (
    a.squeeze(1) + b.squeeze(1)
)
def f3 = fn (a: tensor of (float, 6)): tensor of (float, 3) -> (
    a.slice(0, 0, 6, 2) * 2.0f
)
def t = (tensor of (float, 2, 1, 3)).full(2.0f)
assert(f1(t, t).get(1, 2) == 4.0f and f3((tensor of (float, 6)).full(4.0f)).get(2) == 8.0f)
```

## Binary float division across matching transpose

```babble
def f2 = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    a.transpose(0, 1) / b.transpose(0, 1)
)
assert(f2((tensor of (float, 2, 3)).full(8.0f), (tensor of (float, 2, 3)).full(2.0f)).get(2, 1) == 4.0f)
```

## KeepDims reduction commutation across transpose and permute

```babble
def f1 = fn (x: tensor of (float, 2, 3)): tensor of (float, 1, 2) -> (
    x.transpose(0, 1).sum(0, true)
)
def f2 = fn (x: tensor of (float, 2, 3, 4)): tensor of (float, 4, 1, 3) -> (
    x.permute(2, 0, 1).max(1, true)
)
assert(f1((tensor of (float, 2, 3)).full(2.0f)).get(0, 1) == 6.0f)
assert(f2((tensor of (float, 2, 3, 4)).full(3.0f)).get(3, 0, 2) == 3.0f)
```

## Reduction prod commutation across 3D permute

```babble
def f3 = fn (x: tensor of (int, 2, 3, 4)): tensor of (int, 4, 2) -> (
    x.permute(2, 0, 1).prod(2)
)
assert(f3((tensor of (int, 2, 3, 4)).full(2)).get(3, 1) == 8)
```

## Lowering of silu, sigmoid, gelu, sqrt, log, exp, and pow under rewrite

```babble
def f1 = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    (-(-x)).silu().sigmoid().gelu()
)
def f2 = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    (-(-x)).exp().log().sqrt().pow(3.0f)
)
assert(f1(tensor.of(1.0f, 2.0f, 3.0f)).get(1) > 0.0f)
assert(f2(tensor.of(4.0f, 9.0f, 16.0f)).get(0) > 7.9f)
```

## Lowering of dot and unlowered trace einsum under rewrite

```babble
def f1 = fn (a: tensor of (float, 3), b: tensor of (float, 3)): float -> (
    (-(-a)).dot(b).item()
)
def f3 = fn (x: tensor of (float, 2, 2)): float -> (
    tensor.einsum("ii->", -(-x)).item()
)
assert(f1(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(2.0f, 3.0f, 4.0f)) == 20.0f)
assert(f3((tensor of (float, 2, 2)).full(3.0f)) == 6.0f)
```

## Lowering of where and concat under rewrite

```babble
def f2 = fn (c: tensor of (bool, 2), a: tensor of (int, 2), b: tensor of (int, 2)): tensor of (int, 4) -> (
    tensor.concat(0, tensor.where(c, -(-a), b), b)
)
assert(f2(tensor.of(true, false), tensor.of(1, 2), tensor.of(3, 4)).get(0) == 1)
```

## Factory constant folding on float sub, div, max, and min

```babble
def ff = fn (): tensor of (float, 2) -> (
    ((tensor of (float, 2)).full(10.0f) - (tensor of (float, 2)).full(2.0f)) / (tensor of (float, 2)).full(4.0f)
)
def fm = fn (): tensor of (float, 2) -> (
    (tensor of (float, 2)).full(3.0f).max((tensor of (float, 2)).full(7.0f)).min((tensor of (float, 2)).full(5.0f))
)
assert(ff().get(0) == 2.0f and fm().get(1) == 5.0f)
```

## Factory constant folding on double neg, abs, max, and min

```babble
def fd = fn (): tensor of (double, 2) -> (
    (-(tensor of (double, 2)).full(-4.0)).abs().max((tensor of (double, 2)).full(2.0)).min((tensor of (double, 2)).full(3.0))
)
assert(fd().get(0) == 3.0)
```

## Factory constant folding on long mul, div, sub, max, and min

```babble
def fl = fn (): tensor of (long, 2) -> (
    (((tensor of (long, 2)).full(6L) * (tensor of (long, 2)).full(3L) - (tensor of (long, 2)).full(4L)) / (tensor of (long, 2)).full(2L)).max((tensor of (long, 2)).zeros()).min((tensor of (long, 2)).full(10L))
)
assert(fl().get(1) == 7L)
```

## Lossless cast chains for byte->long->double->byte and int->long->int

```babble
def f1 = fn (x: tensor of (byte, 2)): tensor of (byte, 2) -> (
    x.cast of long ().cast of double ().cast of byte ()
)
def f3 = fn (x: tensor of (int, 2)): tensor of (int, 2) -> (
    x.cast of long ().cast of int ()
)
assert(f1((tensor of (byte, 2)).full(byte(9))).get(0) == byte(9) and f3(tensor.of(100, 200)).get(1) == 200)
```

## Lossless cast chain for short->int->long->short

```babble
def f2 = fn (x: tensor of (short, 2)): tensor of (short, 2) -> (
    x.cast of int ().cast of long ().cast of short ()
)
assert(f2((tensor of (short, 2)).full(short(12))).get(1) == short(12))
```

## Einsum axis-0 sum and float transpose guard

```babble
def f1 = fn (x: tensor of (int, 2, 3)): tensor of (int, 3) -> (
    tensor.einsum("ij->j", x)
)
def f2 = fn (x: tensor of (float, 2, 3)): tensor of (float, 3, 2) -> (
    tensor.einsum("ij->ji", x)
)
assert(f1((tensor of (int, 2, 3)).full(3)).get(2) == 6 and f2((tensor of (float, 2, 3)).full(2.0f)).get(2, 1) == 2.0f)
```

## Matmul transpose law (A @ B^T)^T

```babble
def f3 = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 2, 2) -> (
    (a.matmul(b.transpose(0, 1))).transpose(0, 1)
)
assert(f3((tensor of (float, 2, 3)).full(1.0f), (tensor of (float, 2, 3)).full(2.0f)).get(1, 0) == 6.0f)
```

## Integral full-sum linearity

```babble
def f1 = fn (a: tensor of (int, 2, 3), b: tensor of (int, 2, 3), s: int): int -> (
    (a * s).sum().item() + (s * a).sum().item() + (-a).sum().item() + (a + b).sum().item() + (a - b).sum().item()
)
def m = (tensor of (int, 2, 3)).full(2)
assert(f1(m, m, 3) == 84)
```

## Integral long sum-of-full and zeros sum

```babble
def f2 = fn (): long -> (
    (tensor of (long, 2, 3)).full(5L).sum(1).get(0) + (tensor of (long, 2, 3)).zeros().sum(0).get(0)
)
assert(f2() == 15L)
```

## Integral scalar-matmul hoist-in when output is larger than input

```babble
def f3 = fn (a: tensor of (int, 8, 2), b: tensor of (int, 2, 8), k: int): tensor of (int, 8, 8) -> (
    a.matmul(b) * k
)
assert(f3((tensor of (int, 8, 2)).full(1), (tensor of (int, 2, 8)).full(2), 3).get(7, 7) == 12)
```

## Integral long matmul left-distributivity subtraction

```babble
def f1 = fn (a: tensor of (long, 2, 2), b: tensor of (long, 2, 2), c: tensor of (long, 2, 2)): tensor of (long, 2, 2) -> (
    c.matmul(a) - c.matmul(b)
)
def lm = (tensor of (long, 2, 2)).full(2L)
assert(f1(lm, (tensor of (long, 2, 2)).full(1L), lm).get(1, 1) == 4L)
```

## Integral elementwise left-factoring subtraction

```babble
def f2 = fn (a: tensor of (int, 3), b: tensor of (int, 3), c: tensor of (int, 3)): tensor of (int, 3) -> (
    c * a - c * b
)
assert(f2(tensor.of(5, 6, 7), tensor.of(1, 2, 3), tensor.of(2, 2, 2)).get(2) == 8)
```

## Fused bias-on-left matmulBias

```babble
def fBiasL = fn (a: tensor of (float, dyn, dyn), b: tensor of (float, dyn, dyn), c: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    c.unsqueeze(0) + a.matmul(b)
)
def m = (tensor of (float, 2, 2)).full(2.0f)
assert(fBiasL(m, m, tensor.of(1.0f, 3.0f)).get(0, 1) == 11.0f)
```

## Fused logSoftmax 1D log(softmax) mode

```babble
def fLs = fn (x: tensor of (float, 3)): tensor of (float, 3) -> (
    def s = x - x.max()
    (s.exp() / s.exp().sum()).log()
)
assert(fLs(tensor.of(1.0f, 2.0f, 3.0f)).get(0) < -2.0f)
```

## DirectBabbleCall residual + RMSNorm coalescing with non-inlined helper

```babble
# babble large="Non-inlined RMSNorm helper (>40 pre-O2 HIR nodes) verifying matchDirectCallNorm & substituteVars"
def heavyNorm = fn (xMat: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, mode: int): tensor of (float, dyn, dyn) -> (
    def wEff = if mode == 1 then (w + 1.0f) else if mode == 2 then (w + 2.0f) else if mode == 3 then (w + 3.0f) else if mode == 4 then (w + 4.0f) else if mode == 5 then (w + 5.0f) else (w)
    def sq = (xMat * xMat).mean(0, true)
    def inv = (sq + eps).rsqrt()
    (xMat * inv) * wEff.unsqueeze(1)
)
def driver = fn (x0: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, mode: int): float -> (
    var x = x0
    var acc = 0.0f
    for _ in 0..<2 do (
        x = x + r
        def n1 = heavyNorm(x, w, eps + 0.0f, mode)
        acc = acc + n1.get(0, 0) + x.get(1, 1)
    )
    acc
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(driver(m, m, tensor.of(0.5f, 1.5f), 1.0e-5f, 1) > 0.0f)
```

## DirectBabbleCall residual + LayerNorm coalescing with non-inlined helper

```babble
# babble large="Non-inlined LayerNorm helper (>40 pre-O2 HIR nodes) verifying matchDirectCallNorm on OP_LAYER_NORM"
def heavyLn = fn (xMat: tensor of (float, dyn, dyn), w: tensor of (float, dyn), b: tensor of (float, dyn), eps: float, mode: int): tensor of (float, dyn, dyn) -> (
    def wEff = if mode == 1 then (w + 1.0f) else if mode == 2 then (w + 2.0f) else if mode == 3 then (w + 3.0f) else if mode == 4 then (w + 4.0f) else if mode == 5 then (w + 5.0f) else (w)
    def d = xMat - xMat.mean(1, true)
    ((d * ((d * d).mean(1, true) + eps).rsqrt()) * wEff.unsqueeze(0)) + b.unsqueeze(0)
)
def runLn = fn (x0: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn), b: tensor of (float, dyn), eps: float, mode: int): float -> (
    def h = x0 + r
    def y = heavyLn(h, w, b, eps + 0.0f, mode)
    h.get(0, 1) + y.get(1, 0)
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(runLn(m, m, tensor.of(1.0f, 2.0f), tensor.of(0.5f, -0.5f), 1.0e-5f, 1) != 0.0f)
```

## Double unary einsum sum, float 1D dot einsum, and bias-only LayerNorm

```babble
def fEs = fn (x: tensor of (double, 2, 3)): tensor of (double, 2) -> (
    tensor.einsum("ij->i", x)
)
def fEd = fn (a: tensor of (float, 3), b: tensor of (float, 3)): tensor of (float) -> (
    tensor.einsum("i,i->", a, b)
)
assert(fEs((tensor of (double, 2, 3)).full(2.0)).get(1) == 6.0)
assert(fEd(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(2.0f, 3.0f, 4.0f)).item() == 20.0f)
```

## Bias-only LayerNorm without weight

```babble
def fLnB = fn (x: tensor of (float, dyn, dyn), b: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def d = x - x.mean(1, true)
    (d * ((d * d).mean(1, true) + 1.0e-5f).rsqrt()) + b.unsqueeze(0)
)
assert(fLnB(tensor.of(1.0f, 3.0f, -2.0f, 4.0f).reshape of (2, 2) (), tensor.of(0.5f, -0.5f)).get(0, 1) != 0.0f)
```

## Non-identity squeeze after permute

```babble
def fSp = fn (x: tensor of (float, 1, 2, 3)): tensor of (float, 3, 2) -> (
    x.permute(2, 0, 1).squeeze(1)
)
assert(fSp((tensor of (float, 1, 2, 3)).full(7.0f)).get(2, 1) == 7.0f)
```

## Lossless byte/short double-to-float cast collapsing

```babble
def f1 = fn (x: tensor of (byte, 2)): tensor of (float, 2) -> (
    x.cast of double ().cast of float ()
)
def f2 = fn (x: tensor of (short, 2)): tensor of (float, 2) -> (
    x.cast of double ().cast of float ()
)
assert(f1((tensor of (byte, 2)).full(byte(3))).get(0) == 3.0f)
assert(f2((tensor of (short, 2)).full(short(5))).get(1) == 5.0f)
```

## Lossless byte/short long-to-int cast collapsing

```babble
def f3 = fn (x: tensor of (byte, 2)): tensor of (int, 2) -> (
    x.cast of long ().cast of int ()
)
def f4 = fn (x: tensor of (short, 2)): tensor of (int, 2) -> (
    x.cast of long ().cast of int ()
)
assert(f3((tensor of (byte, 2)).full(byte(7))).get(1) == 7)
assert(f4((tensor of (short, 2)).full(short(9))).get(0) == 9)
```

## Lossless float16 and bfloat16 double-to-float cast collapsing

```babble
def f1 = fn (x: tensor of (float16, 2)): tensor of (float, 2) -> (
    x.cast of double ().cast of float ()
)
def f2 = fn (x: tensor of (bfloat16, 2)): tensor of (float, 2) -> (
    x.cast of double ().cast of float ()
)
assert(f1((tensor of (float16, 2)).full(float16(2.0f))).get(0) == 2.0f)
assert(f2((tensor of (bfloat16, 2)).full(bfloat16(3.0f))).get(1) == 3.0f)
```

## Double 1.0 / x non-sqrt guard

```babble
def f3 = fn (x: tensor of (double, 2)): tensor of (double, 2) -> (
    1.0 / x
)
assert(f3(tensor.of(2.0, 4.0)).get(1) == 0.25)
```

## Identity reshape through flatten and roundtrip reshape cancellation

```babble
def f1 = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    x.reshape of (6) ().reshape of (2, 3) ()
)
def f2 = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    x.flatten(0, 1).reshape of (2, 3) ()
)
def m = (tensor of (float, 2, 3)).full(4.5f)
assert(f1(m).get(1, 2) == 4.5f and f2(m).get(0, 1) == 4.5f)
```

## Single-output addLayerNorm weighted-only without bias

```babble
def f1 = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn)): tensor of (float, dyn, dyn) -> (
    def h = x + r
    def d = h - h.mean(1, true)
    (d * ((d * d).mean(1, true) + 1.0e-5f).rsqrt()) * w.unsqueeze(0)
)
def m = tensor.of(1.0f, 3.0f, -2.0f, 4.0f).reshape of (2, 2) ()
assert(f1(m, m, tensor.of(1.0f, 2.0f)).get(0, 1) != 0.0f)
```

## Single-output addRmsNorm unweighted divMode

```babble
def f2 = fn (x: tensor of (float, 4), r: tensor of (float, 4)): tensor of (float, 4) -> (
    def h = x + r
    h / ((h * h).mean() + 1.0e-5f).sqrt()
)
assert(f2(tensor.of(1.0f, 2.0f, 3.0f, 4.0f), tensor.of(0.5f, 0.5f, 0.5f, 0.5f)).get(3) > 0.0f)
```

## Einsum float matmulTN lowering

```babble
def fTn = fn (a: tensor of (float, 3, 2), b: tensor of (float, 3, 2)): tensor of (float, 2, 2) -> (
    tensor.einsum("ki,kj->ij", a, b)
)
assert(fTn((tensor of (float, 3, 2)).full(2.0f), (tensor of (float, 3, 2)).full(3.0f)).get(1, 0) == 18.0f)
```

## Fused 2D axis-0 direct logSoftmax

```babble
def fLs0 = fn (x: tensor of (float, dyn, dyn)): tensor of (float, dyn, dyn) -> (
    def s = x - x.max(0, true)
    s - s.exp().sum(0, true).log()
)
assert(fLs0(tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()).get(0, 1) < 0.0f)
```

## Integral add/sub/mul ring laws with 3D views and scalar left/right

```babble
def f1 = fn (a: tensor of (int, 2, 3), b: tensor of (int, 2, 3)): tensor of (int, 2, 3) -> (
    (a + 1) + (b + 2)
)
def f2 = fn (a: tensor of (int, 2, 3)): tensor of (int, 2, 3) -> (
    (a * 2) * 3 - (0 + a)
)
def m = (tensor of (int, 2, 3)).full(2)
assert(f1(m, m).get(1, 2) == 7 and f2(m).get(0, 1) == 10)
```

## Integer division broadcast commutation

```babble
def fDiv = fn (a: tensor of (int, 3), b: tensor of (int, 3)): tensor of (int, 4, 3) -> (
    a.broadcast of (4, 3) () / b.broadcast of (4, 3) () / 2
)
assert(fDiv(tensor.of(12, 16, 20), tensor.of(2, 4, 5)).get(3, 0) == 3)
```

## Byte and short einsum transpose lowering

```babble
def fBs = fn (x: tensor of (byte, 2, 3), y: tensor of (short, 2, 3)): int -> (
    int(tensor.einsum("ij->ji", x).get(2, 1)) + int(tensor.einsum("ij->ji", y).get(2, 1))
)
assert(fBs((tensor of (byte, 2, 3)).full(byte(3)), (tensor of (short, 2, 3)).full(short(4))) == 7)
```

## Residual+norm self-overwrite conflict guard

```babble
def fOverwrite = fn (x: tensor of (float, 4), r: tensor of (float, 4)): float -> (
    var h = x + r
    h = h * ((h * h).mean() + 1.0e-5f).rsqrt()
    h.get(0)
)
def v = tensor.of(1.0f, 2.0f, 3.0f, 4.0f)
assert(fOverwrite(v, v) > 0.0f)
```

## Residual+norm argument reads h conflict guard

```babble
def fArgConflict = fn (x: tensor of (float, 4), r: tensor of (float, 4)): float -> (
    def h = x + r
    def y = (h * ((h * h).mean() + 1.0e-5f).rsqrt()) * h
    h.get(0) + y.get(1)
)
def v = tensor.of(1.0f, 2.0f, 3.0f, 4.0f)
assert(fArgConflict(v, v) > 0.0f)
```

## Unique-owned move(x) triggers in-place reuse on addRmsNormPair

```babble
def fReuse = fn (x: const unique tensor of (float, 4), r: tensor of (float, 4), w: tensor of (float, 4)): float -> (
    def h = move(x) + r
    def y = (h * ((h * h).mean() + 1.0e-5f).rsqrt()) * w
    h.get(0) + y.get(1)
)
def r = tensor.of(1.0f, 2.0f, 3.0f, 4.0f)
assert(fReuse((tensor of (float, 4)).full(2.0f), r, r) > 0.0f)
```

## Double identities (-1, 1, -0.0, *2) and squeeze-unsqueeze cancellation

```babble
def fD = fn (x: tensor of (double, 2)): tensor of (double, 2) -> (
    (x * 1.0 + (-0.0)) * (-1.0) / (-1.0) + x * 2.0
)
def fSu = fn (x: tensor of (float, 2, 1, 3)): tensor of (float, 2, 1, 3) -> (
    x.squeeze(1).unsqueeze(1)
)
assert(fD(tensor.of(2.0, 3.0)).get(1) == 9.0)
assert(fSu((tensor of (float, 2, 1, 3)).full(5.0f)).get(1, 0, 2) == 5.0f)
```

## 2D RMSNorm with explicit (D, 1) column weight

```babble
def fColW = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn, 1)): tensor of (float, dyn, dyn) -> (
    (x * ((x * x).mean(0, true) + 1.0e-5f).rsqrt()) * w
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(fColW(m, tensor.of(1.0f, 2.0f).reshape of (2, 1) ()).get(1, 0) > 0.0f)
```

## 2D RMSNorm with explicit (1, D) row weight

```babble
def fRowW = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, 1, dyn)): tensor of (float, dyn, dyn) -> (
    (x * ((x * x).mean(1, true) + 1.0e-5f).rsqrt()) * w
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(fRowW(m, tensor.of(1.0f, 2.0f).reshape of (1, 2) ()).get(0, 1) > 0.0f)
```

## Factory constant folding on int abs/neg and double mul/add

```babble
def fI = fn (): tensor of (int, 2) -> (
    (-(tensor of (int, 2)).full(-3)).abs() + (tensor of (int, 2)).full(2) * (tensor of (int, 2)).full(4)
)
def fD = fn (): tensor of (double, 2) -> (
    (tensor of (double, 2)).full(3.0) * (tensor of (double, 2)).full(4.0) + (tensor of (double, 2)).full(1.0)
)
assert(fI().get(0) == 11 and fD().get(1) == 13.0)
```

## Non-inlined var LayerNorm pair and RMSNormDiv pair

```babble
# babble large="Verifies VarAssign + OP_ADD_LAYER_NORM_PAIR and DirectBabbleCall OP_ADD_RMS_NORM_DIV_PAIR"
def heavyDiv = fn (xMat: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, mode: int): tensor of (float, dyn, dyn) -> (
    def wEff = if mode == 1 then (w + 1.0f) else if mode == 2 then (w + 2.0f) else if mode == 3 then (w + 3.0f) else if mode == 4 then (w + 4.0f) else if mode == 5 then (w + 5.0f) else (w)
    (xMat / ((xMat * xMat).mean(0, true) + eps).sqrt()) * wEff.unsqueeze(1)
)
def runDiv = fn (x0: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn), eps: float, mode: int): float -> (
    var x = x0
    var acc = 0.0f
    for _ in 0..<2 do (
        x = x + r
        def n = heavyDiv(x, w, eps, mode)
        acc = acc + n.get(0, 0) + x.get(1, 1)
    )
    acc
)
def m = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).reshape of (2, 2) ()
assert(runDiv(m, m, tensor.of(0.5f, 1.5f), 1.0e-5f, 2) > 0.0f)
```

## Float16 exact scalar identities

```babble
def f16 = fn (x: tensor of (float16, 2)): tensor of (float16, 2) -> (
    (x * float16(1.0f) + float16(-0.0f)) * float16(-1.0f) / float16(-1.0f) + x * float16(2.0f)
)
assert(float(f16((tensor of (float16, 2)).full(float16(2.0f))).get(0)) == 6.0f)
```

## BFloat16 exact scalar identities

```babble
def bf16 = fn (x: tensor of (bfloat16, 2)): tensor of (bfloat16, 2) -> (
    (x * bfloat16(1.0f) + bfloat16(-0.0f)) * bfloat16(-1.0f) / bfloat16(-1.0f) + x * bfloat16(2.0f)
)
assert(float(bf16((tensor of (bfloat16, 2)).full(bfloat16(2.0f))).get(1)) == 6.0f)
```

## 2D axis-1 slice-of-concat

```babble
def fCat1 = fn (a: tensor of (int, 2, 2), b: tensor of (int, 2, 3)): tensor of (int, 2, 2) -> (
    tensor.concat(1, a, b).slice(1, 2, 4, 1)
)
assert(fCat1((tensor of (int, 2, 2)).full(1), (tensor of (int, 2, 3)).full(9)).get(1, 1) == 9)
```

## 1D explicit axis-0 RMSNorm

```babble
def fRms1 = fn (x: tensor of (float, dyn), w: tensor of (float, dyn)): tensor of (float, dyn) -> (
    (x * ((x * x).mean(0, true) + 1.0e-5f).rsqrt()) * w
)
assert(fRms1(tensor.of(1.0f, 2.0f, 3.0f, 4.0f), tensor.of(1.0f, 1.0f, 1.0f, 1.0f)).get(3) > 0.0f)
```

## Integral x - 0 identity, identity reshape after rewrite, and inverted clamp

```babble
def fSub0 = fn (x: tensor of (int, 3)): tensor of (int, 3) -> (
    x - 0
)
def fRes = fn (x: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    (-(-x)).reshape of (2, 3) ()
)
assert(fSub0(tensor.of(4, 5, 6)).get(1) == 5)
assert(fRes((tensor of (float, 2, 3)).full(2.5f)).get(1, 2) == 2.5f)
```

## Slice-of-concat on different axis guard

```babble
def fDiff = fn (a: tensor of (int, 2, 3), b: tensor of (int, 2, 3)): tensor of (int, 4, 2) -> (
    tensor.concat(0, a, b).slice(1, 0, 2, 1)
)
assert(fDiff((tensor of (int, 2, 3)).full(1), (tensor of (int, 2, 3)).full(2)).get(3, 1) == 2)
```

## Slice-of-concat spanning and strided guards

```babble
def fSpan = fn (a: tensor of (int, 2), b: tensor of (int, 2)): tensor of (int, 2) -> (
    tensor.concat(0, a, b).slice(0, 1, 3, 1)
)
def fStep = fn (a: tensor of (int, 2), b: tensor of (int, 2)): tensor of (int, 2) -> (
    tensor.concat(0, a, b).slice(0, 0, 4, 2)
)
def a = tensor.of(1, 2)
def b = tensor.of(3, 4)
assert(fSpan(a, b).get(1) == 3 and fStep(a, b).get(1) == 3)
```

## Attention output-permuted einsum lowering

```babble
def fAttnOut = fn (a: tensor of (float, 1, 2, 2, 2), b: tensor of (float, 1, 2, 2, 3)): tensor of (float, 1, 2, 2, 3) -> (
    tensor.einsum("bhqk,bkhd->bqhd", a, b)
)
assert(fAttnOut((tensor of (float, 1, 2, 2, 2)).full(1.0f), (tensor of (float, 1, 2, 2, 3)).full(2.0f)).get(0, 1, 1, 2) == 4.0f)
```

## Unlowered binary Hadamard einsum guard

```babble
def fHad = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2)): tensor of (float, 2, 2) -> (
    tensor.einsum("ij,ij->ij", a, b)
)
assert(fHad((tensor of (float, 2, 2)).full(3.0f), (tensor of (float, 2, 2)).full(2.0f)).get(0, 0) == 6.0f)
```

## Unlowered binary einsum with unused free index

```babble
def fFree = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2)): tensor of (float, 2) -> (
    tensor.einsum("ij,jk->i", a, b)
)
assert(fFree((tensor of (float, 2, 2)).full(1.0f), (tensor of (float, 2, 2)).full(2.0f)).get(0) == 8.0f)
```

## Unlowered binary einsum with double contraction

```babble
def fTwoK = fn (a: tensor of (float, 2, 2, 2), b: tensor of (float, 2, 2, 2)): tensor of (float, 2, 2) -> (
    tensor.einsum("ijk,jkl->il", a, b)
)
assert(fTwoK((tensor of (float, 2, 2, 2)).full(1.0f), (tensor of (float, 2, 2, 2)).full(2.0f)).get(1, 1) == 8.0f)
```

## Residual+norm intervening-var conflict guard

```babble
def fIntf = fn (x: tensor of (float, 4), r: tensor of (float, 4), w: tensor of (float, 4)): float -> (
    def h = x + r
    def w2 = w + 1.0f
    def y = (h * ((h * h).mean() + 1.0e-5f).rsqrt()) * w2
    h.get(0) + y.get(1)
)
def v = tensor.of(1.0f, 2.0f, 3.0f, 4.0f)
assert(fIntf(v, v, v) > 0.0f)
```

## Residual+norm non-matching target guard

```babble
def fOther = fn (x: tensor of (float, 4), r: tensor of (float, 4), w: tensor of (float, 4)): float -> (
    def h = x + r
    def y = (r * ((r * r).mean() + 1.0e-5f).rsqrt()) * w
    h.get(0) + y.get(1)
)
def v = tensor.of(1.0f, 2.0f, 3.0f, 4.0f)
assert(fOther(v, v, v) > 0.0f)
```

## Mutable variable shape merging across branches

```babble
def fPoison = fn (a: tensor of (float, 2, 2), b: tensor of (float, 3, 3), flag: bool): float -> (
    var x: tensor of (float, dyn, dyn) = a
    if flag then (
        x = b
    )
    x.get(0, 0)
)
assert(fPoison((tensor of (float, 2, 2)).full(1.0f), (tensor of (float, 3, 3)).full(2.0f), true) == 2.0f)
```

## Mutable variable dtype poisoning to any

```babble
def fPoisonUnion = fn (a: tensor of (float, 2), b: tensor of (int, 2), flag: bool): int -> (
    var u: any = a
    if flag then (
        u = b
    )
    if u is tensor of (int, 2) then (u.get(0)) else (0)
)
assert(fPoisonUnion((tensor of (float, 2)).full(1.0f), (tensor of (int, 2)).full(7), true) == 7)
```

## Self-add x + x across float, double, int, and long

```babble
def f1 = fn (x: tensor of (float, 2), y: tensor of (double, 2)): double -> (
    double((x + x).get(0)) + (y + y).get(1)
)
def f2 = fn (x: tensor of (int, 2), y: tensor of (long, 2)): long -> (
    long((x + x).get(0)) + (y + y).get(1)
)
assert(f1(tensor.of(1.5f, 2.0f), tensor.of(3.0, 4.5)) == 12.0)
assert(f2(tensor.of(3, 4), tensor.of(5L, 6L)) == 18L)
```

## Non-norm DirectBabbleCall after residual add is left untouched

```babble
# babble large="Non-inlined non-norm helper (>40 HIR nodes) verifying matchDirectCallNorm rejects non-norm tail"
def nonNorm = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn), mode: int): tensor of (float, dyn, dyn) -> (
    def wEff = if mode == 1 then (w + 1.0f) else if mode == 2 then (w + 2.0f) else if mode == 3 then (w + 3.0f) else if mode == 4 then (w + 4.0f) else if mode == 5 then (w + 5.0f) else (w)
    x + wEff.unsqueeze(1)
)
def runNon = fn (x: tensor of (float, dyn, dyn), r: tensor of (float, dyn, dyn), w: tensor of (float, dyn), mode: int): float -> (
    def h = x + r
    def y = nonNorm(h, w, mode)
    h.get(0, 0) + y.get(1, 0)
)
def m = (tensor of (float, 2, 2)).full(1.0f)
assert(runNon(m, m, tensor.of(1.0f, 2.0f), 1) == 7.0f)
```

## 3D batched matmul transpose law

```babble
def f1 = fn (a: tensor of (float, 2, 2, 3), b: tensor of (float, 2, 3, 2)): tensor of (float, 2, 2, 2) -> (
    a.matmul(b).transpose(1, 2)
)
assert(f1((tensor of (float, 2, 2, 3)).full(1.0f), (tensor of (float, 2, 3, 2)).full(2.0f)).get(1, 1, 0) == 6.0f)
```

## 3D permute inverse and keepDims squeeze reduction

```babble
def f2 = fn (x: tensor of (float, 2, 3, 4)): tensor of (float, 2, 3, 4) -> (
    x.permute(2, 0, 1).permute(1, 2, 0)
)
def f3 = fn (x: tensor of (float, 2, 3)): tensor of (float, 3) -> (
    x.sum(0, true).squeeze(0)
)
assert(f2((tensor of (float, 2, 3, 4)).full(9.0f)).get(1, 2, 3) == 9.0f)
assert(f3((tensor of (float, 2, 3)).full(3.0f)).get(2) == 6.0f)
```

## Where factoring across mul and sub

```babble
def f1 = fn (c: tensor of (bool, 2), a: tensor of (float, 2), b: tensor of (float, 2), k: tensor of (float, 2)): tensor of (float, 2) -> (
    tensor.where(c, a * k, b * k) + tensor.where(c, a - k, b - k)
)
assert(f1(tensor.of(true, false), tensor.of(4.0f, 5.0f), tensor.of(6.0f, 7.0f), tensor.of(2.0f, 2.0f)).get(0) == 10.0f)
```
