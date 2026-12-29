# Soundness counterexamples for `-O2` FlashAttention fusion and GPU-aligned reductions (`BIP092`)

Adversarial parity tests across Interpreter, JVM (`-O0`/`-O1`/`-O2`), and WebAssembly:
evaluation-order preservation when `Q @ K^T` throws `TensorShapeException` before a
side-effecting `V` operand, exported module-level attention intermediates, strict rejection of
unbroadcast dynamic `mask` and `K` batch mismatches, IEEE-754 special floats (`-Inf` causal mask,
`NaN` propagation), tie-breaking across `> 256`-element `argmax`/`topk`, and `literally (...)`
bit-exactness.

```babble
# babble module=attn_helpers.ba
export def T2 = type tensor of (float, dyn, dyn)
export def T3 = type tensor of (float, dyn, dyn, dyn)
export def sdpa = fn (q: T2, k: T2, v: T2, m: T2): shared T2 -> (
    def sc = q.matmul(k.transpose(0, 1)) * 0.5f + m
    def ex = (sc - sc.max(1, true)).exp()
    (ex / ex.sum(1, true)).matmul(v)
)
export def gqa3 = fn (q: T3, k: T3, v: T3, m: T3): shared T3 -> (
    def sc = q.matmul(k.transpose(1, 2)) * 0.5f + m
    def ex = (sc - sc.max(2, true)).exp()
    (ex / ex.sum(2, true)).matmul(v)
)
```

```babble
# babble preamble
def math = import("std/math")
def ah = import("attn_helpers.ba")
def ni = -1f / 0f
def z2 = fn (r: int, c: int): shared ah.T2 -> (
    (tensor of (float, dyn, dyn)).fromArray(array of float (r * c), r, c)
)
def f3 = fn (a: int, b: int, c: int, v: float): shared ah.T3 -> (
    (tensor of (float, dyn, dyn, dyn)).fromArray(array of float (a * b * c, init: v), a, b, c)
)
def q22 = (tensor of (float, 2, 2)).of(1f, 0f, 0f, 1f)
def v22 = (tensor of (float, 2, 2)).of(2f, 4f, 6f, 8f)
def m22 = (tensor of (float, 2, 2)).zeros()
def q8: tensor of (float, 2, 2, dyn) = (tensor of (float, 2, 2, 8)).ones()
def k3: tensor of (float, 2, dyn, 4) = (tensor of (float, 2, 3, 4)).ones()
def bad7: tensor of (float, dyn) = (tensor of (float, 7)).ones()
```

```skip
babblebabble: has no tensor runtime
lean: unsupported: tensor
```

## Mismatched Q and K throws TensorShapeException before evaluating side-effecting V

```babble
def badV = fn io () -> (print("PWNED!"); z2(2, 4))
def go = fn io (q: ah.T2, k: ah.T2) -> (
    def s = q.matmul(k.transpose(0, 1))
    def e = (s - s.max(1, true)).exp()
    (e / e.sum(1, true)).matmul(badV())
)
discard(go(z2(2, 3), z2(2, 5)))
```

```error
matmul inner dimension mismatch: [2, 3] x [5, 2]
```

## Exported top-level probs binding is never dropped by FlashAttention fusion

```babble
# babble module=top_attn.ba
def q = (tensor of (float, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f)
def k = (tensor of (float, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f)
def v = (tensor of (float, 2, 2)).of(4.0f, 8.0f, 12.0f, 16.0f)
def sc = q.matmul(k.transpose(0, 1))
def ex = (sc - sc.max(1, true).broadcast of (2, 2) ()).exp()
export def probs = ex / ex.sum(1, true).broadcast of (2, 2) ()
export def out = probs.matmul(v)
```

```babble
def m = import("top_attn.ba")
assert(m.probs.get(0, 0) > 0.7f and m.probs.get(0, 1) < 0.3f)
assert(m.out.get(0, 0) > 6.0f and m.out.get(1, 1) > 13.0f)
```

## Dynamic FlashAttention 1-broadcast parity and non-1 mismatch TensorShapeException

```babble
def q = f3(2, 3, 4, 1.0f)
def k = f3(2, 5, 4, 1.0f)
def kb = f3(3, 5, 4, 1.0f)
assert(ah.gqa3(q, k, k, f3(1, 3, 5, 0.0f)).dim(0) == 2)
assert(try (discard(ah.gqa3(q, k, k, f3(3, 3, 5, 0.0f))); false) catch (true))
assert(try (discard(ah.gqa3(q, k, k, f3(2, 4, 5, 0.0f))); false) catch (true))
assert(try (discard(ah.gqa3(q, kb, kb, f3(2, 3, 5, 0.0f))); false) catch (true))
```

## Causal -Inf mask and literally bit-exact parity

```babble
def q = tensor.of(1f, 0.5f, -0.25f, 0.75f).reshape of (2, 2) ()
def k = tensor.of(0.5f, -0.5f, 0.25f, 1f, 99f, 99f).reshape of (3, 2) ()
def v = tensor.of(2f, 8f, 10f, 16f, 99f, 99f).reshape of (3, 2) ()
def m = tensor.of(0f, ni, ni, 0f, 0f, ni).reshape of (2, 3) ()
def y = ah.sdpa(q, k, v, m)
assert(y == literally (ah.sdpa(q, k, v, m)) and y.get(0, 0) == 2f and y.get(0, 1) == 8f)
```

## NaN propagation in FlashAttention affects only the tainted query row

```babble
def nf = 0.0f / 0.0f
def m: ah.T2 = (tensor of (float, 2, 3)).of(0.0f, nf, 0.0f, 0.0f, 0.0f, 0.0f)
def y = ah.sdpa(z2(2, 2) + 1.0f, z2(3, 2) + 1.0f, z2(3, 2) + 2.0f, m)
assert(math.isNaN(double(y.get(0, 0))) and y.get(1, 0) == 2.0f)
```

## Tie-breaking in > 256-element argmax and topk prefers lowest index

```babble
def b = (tensor of (float, 517)).builder()
for i in 0..<517 do (b.set(i, float(i % 17)))
b.set(37, 100.0f); b.set(300, 100.0f); b.set(510, 100.0f)
b.set(12, 99.5f); b.set(401, 99.5f)
def t = b.build()
def (vs, ix) = t.topk(0, 5)
assert(t.argmax().item() == 37 and ix.get(0) == 37 and ix.get(1) == 300)
assert(ix.get(2) == 510 and ix.get(3) == 12 and ix.get(4) == 401 and vs.get(3) == 99.5f)
```

## Unscaled static FlashAttention variant

```babble
def f1 = fn (a, b) -> (
    def s = a.matmul(a.transpose(1, 0))
    def e = (s - s.max(1, true).broadcast of (2, 2) ()).exp()
    (e / e.sum(1, true).broadcast of (2, 2) ()).matmul(b)
)
assert(f1(q22, v22).get(0, 0) > 2.5f)
```

## Unscaled-masked static FlashAttention variant

```babble
def f2 = fn (a, b, c) -> (
    def s = a.matmul(a.transpose(0, 1)) + c
    def e = (s - s.max(1, true).broadcast of (2, 2) ()).exp()
    (e / e.sum(1, true).broadcast of (2, 2) ()).matmul(b)
)
assert(f2(q22, v22, m22).get(0, 0) > 2.5f)
```

## Left-masked static FlashAttention variant

```babble
def f3m = fn (a, b, c) -> (
    def s = c + a.matmul(a.transpose(0, 1)) * 0.5f
    def e = (s - s.max(1, true).broadcast of (2, 2) ()).exp()
    (e / e.sum(1, true).broadcast of (2, 2) ()).matmul(b)
)
assert(f3m(q22, v22, m22).get(0, 0) > 2.4f)
```

## Left-pre-scaled static FlashAttention variant

```babble
def f4m = fn (a, b, sc: float) -> (
    def s = (sc * a).matmul(a.transpose(0, 1))
    def e = (s - s.max(1, true).broadcast of (2, 2) ()).exp()
    (e / e.sum(1, true).broadcast of (2, 2) ()).matmul(b)
)
assert(f4m(q22, v22, 0.5f).get(0, 0) > 2.4f)
```

## Multi-def static FlashAttention across intervening pure scalar def

```babble
def chainSep = fn (a, b, c): float -> (
    def sc = c + a.matmul(a.transpose(1, 0)) * 0.5f
    def sep = 7
    def ex = (sc - sc.max(1, true).broadcast of (2, 2) ()).exp()
    def pr = ex / ex.sum(1, true).broadcast of (2, 2) ()
    pr.matmul(b).get(0, 0) + float(sep)
)
assert(chainSep((tensor of (float, 2, 2)).ones(), (tensor of (float, 2, 2)).full(2f), m22) == 9f)
```

## Non-fusible softmax axis 0

```babble
def nf0 = fn (a) -> (
    def e = (a - a.max(0, true).broadcast of (2, 2) ()).exp()
    (e / e.sum(0, true).broadcast of (2, 2) ()).matmul(a)
)
assert(nf0((tensor of (float, 2, 2)).ones()).get(0, 0) == 1f)
```

## Non-fusible non-matmul additive scores

```babble
def nfAdd = fn (a) -> (
    def s = a + a
    def e = (s - s.max(1, true).broadcast of (2, 2) ()).exp()
    (e / e.sum(1, true).broadcast of (2, 2) ()).matmul(a)
)
assert(nfAdd((tensor of (float, 2, 2)).ones()).get(0, 0) == 1f)
```

## Non-fusible 3-D non-last transpose and double attention

```babble
def q3 = (tensor of (float, 2, 2, 2)).ones()
def qd = (tensor of (double, 2, 2)).ones()
def nf3 = fn (a) -> (
    def s = a.matmul(a.transpose(0, 1))
    def e = (s - s.max(2, true).broadcast of (2, 2, 2) ()).exp()
    (e / e.sum(2, true).broadcast of (2, 2, 2) ()).matmul(a)
)
assert(nf3(q3).get(0, 0, 0) == 1f and qd.matmul(qd.transpose(0, 1)).get(0, 0) == 2.0)
```

## E-graph lifter does not sink throwing score matmul past intervening throwing reshape

```babble
def ordSeg = fn (qBad, k, vBad: tensor of (float, dyn)) -> (
    def sc = qBad.matmul(k.transpose(1, 2)) * 0.5f
    def vV = vBad.reshape of (2, 3, 4) ()
    def ex = (sc - sc.max(2, true)).exp()
    (ex / ex.sum(2, true)).matmul(vV)
)
discard(ordSeg(q8, k3, bad7))
```

```error
matmul inner dimension mismatch: [2, 2, 8] x [2, 4, 3]
```

## FlashAttention fusion does not hoist throwing inline V reshape ahead of Q @ K^T

```babble
def ordV = fn (qBad, k, vBad: tensor of (float, dyn)) -> (
    def sc = qBad.matmul(k.transpose(1, 2)) * 0.5f
    def ex = (sc - sc.max(2, true)).exp()
    (ex / ex.sum(2, true)).matmul(vBad.reshape of (2, 3, 4) ())
)
discard(ordV(q8, k3, bad7))
```

```error
matmul inner dimension mismatch: [2, 2, 8] x [2, 4, 3]
```

## FlashAttention fusion does not sink throwing attention chain past unrelated throwing matmul

```babble
def ordMid = fn (qBad: ah.T3, k: ah.T3, v: ah.T3, aBad: ah.T3): float -> (
    def sc = qBad.matmul(k.transpose(1, 2)) * 0.5f
    def ex = (sc - sc.max(2, true)).exp()
    def probs = ex / ex.sum(2, true)
    def other = aBad.matmul(k.transpose(1, 2))
    other.get(0, 0, 0) + probs.matmul(v).get(0, 0, 0)
)
discard(ordMid(f3(2, 2, 8, 1f), f3(2, 3, 4, 1f), f3(2, 3, 4, 1f), f3(2, 2, 6, 1f)))
```

```error
matmul inner dimension mismatch: [2, 2, 8] x [2, 4, 3]
```

## FlashAttention fusion does not hoist throwing slice divisor ahead of Q @ K^T

```babble
def ordDiv = fn (qBad: ah.T3, kc: ah.T3, vc: ah.T3, endK: int, z: int) -> (
    def kV = kc.slice(0, 1, endK).transpose(0, 1)
    def sc = qBad.matmul(kV.transpose(1, 2)) * 0.5f
    def ex = (sc - sc.max(2, true)).exp()
    (ex / ex.sum(2, true)).matmul(vc.slice(0, 1, vc.dim(0) // z).transpose(0, 1))
)
discard(ordDiv(f3(2, 2, 8, 1f), f3(5, 2, 4, 1f), f3(5, 2, 4, 1f), 3, 0))
```

```error
matmul inner dimension mismatch: [2, 2, 8] x [2, 4, 2]
```

## E-graph lifter does not sink throwing def into right operand of throwing expression

```babble
def ordRhs = fn (v1: tensor of (float, dyn), v2: tensor of (float, dyn)) -> (
    def a = v1.reshape of (2, 2) ()
    v2.reshape of (2, 2) ().transpose(0, 1).transpose(0, 1) + a
)
def t3: tensor of (float, dyn) = (tensor of (float, 3)).ones()
def t5: tensor of (float, dyn) = (tensor of (float, 5)).ones()
discard(ordRhs(t3, t5))
```

```error
Cannot reshape [3] to [2, 2]
```
