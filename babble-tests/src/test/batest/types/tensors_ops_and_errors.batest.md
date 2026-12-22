# Tensor operations, derived dims, and compile-time diagnostics (`BIP033`)

Exercises all tensor factories, metadata, unary math, reductions, views,
parameter-derivable `dim` expressions, and static shape/dtype/einsum errors.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Factories: arange 1-arg, 2-arg, 3-arg, rand, and eye

```babble
def a1 = tensor.arange(4)
def a2 = tensor.arange(2, 6)
def a3 = tensor.arange(0, 10, 3)
def r1 = (tensor of (float, 2, 2)).rand()
def r2 = (tensor of (float, 2, 2)).rand(42L)
def r3 = (tensor of (float, 2, 2)).rand(42L)
def e = (tensor of (float, 2, 2)).eye()
assert(a1.size() == 4L and a2.get(0) == 2 and a3.get(3) == 9)
assert(r1.size() == 4L and r2 == r3 and e.sum().item() == 2.0f)
```

## Factories: dynamic fromArray and fromUnique

```babble
def t1 = (tensor of (float, dyn)).fromArray(array.of(1.0f, 2.0f, 3.0f))
def u = array.of(4.0f, 5.0f)
def t2 = (tensor of (float, dyn)).fromUnique(move(u))
print(int(t1.sum().item() + t2.sum().item()))
```

```stdout
15
```

## Factories: dynamic fromMmap with trailing runtime dims

```babble
def io = import("std/io")
def raw = (array of byte).of(byte(0), byte(0), byte(-128), byte(63), byte(0), byte(0), byte(0), byte(64))
def reg = io.BytesMappedRegion(freeze(move(raw)))
def t3 = (tensor of (float, dyn, dyn)).fromMmap(reg, 0L, "f32", 1, 2)
print(int(t3.sum().item()))
```

```stdout
3
```

## Metadata: shape, isContiguous, and dynamic dim(axis)

```babble
def m = (tensor of (float, 2, 3)).ones()
def mt = m.transpose(0, 1)
def dm: tensor of (float, dyn...) = m
var ax = 1
def sh = m.shape()
print("" + sh.size() + "," + sh.get(0) + "," + sh.get(1) + "," + m.isContiguous() + "," + mt.isContiguous() + "," + dm.dim(ax))
```

```stdout
2,2,3,true,false,3
```

## Unary math ops: abs, sqrt, rsqrt, exp, log, sin, cos, tanh

```babble
def x = tensor.of(-1.0f, 4.0f)
def p = tensor.of(1.0f, 4.0f)
assert(x.abs().get(0) == 1.0f and p.sqrt().get(1) == 2.0f)
assert(p.rsqrt().get(1) == 0.5f and p.exp().get(0) > 2.7f)
assert(p.log().get(0) == 0.0f and p.sin().get(0) > 0.8f)
assert(p.cos().get(0) > 0.5f and p.tanh().get(0) > 0.7f)
```

## Unary activations: gelu, sigmoid, silu

```babble
def p = tensor.of(1.0f, 2.0f)
assert(p.gelu().get(0) > 0.8f and p.sigmoid().get(0) > 0.7f and p.silu().get(0) > 0.7f)
```

## Reductions: sum, mean, max, min, prod, argmax with axis and keepDims

```babble
def m = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(4.0f, 5.0f, 6.0f))
assert(m.mean().item() == 3.5f and m.min().item() == 1.0f)
assert(m.prod().item() == 720.0f and m.argmax().item() == 5L)
def r = m.sum(axis: 1, keepDims: true)
print("" + r.rank() + "," + r.dim(1) + "," + m.min(axis: 0).get(2) + "," + m.prod(axis: 0).get(1) + "," + m.argmax(axis: 1).get(0))
```

```stdout
2,1,3.0,10.0,2
```

## Views: broadcast, stepped slice, flatten, unfold, and clamp

```babble
def b = tensor.of(1.0f, 2.0f, 3.0f).broadcast of (2, 3) ()
def s = tensor.of(0, 1, 2, 3, 4, 5).slice(0, 0, 6, 2)
def u = tensor.of(1.0f, 2.0f, 3.0f, 4.0f).unfold(0, 2, 1)
def cl = tensor.of(-5.0f, 2.0f, 9.0f).clamp(0.0f, 5.0f)
print("" + b.dim(0) + "," + s.get(2) + "," + b.flatten().size() + "," + u.dim(0) + "," + cl.get(0) + "," + cl.get(2))
```

```stdout
2,4,6,3,0.0,5.0
```

## Derived dim expressions: scaled and shifted linear inversions

```babble
def f1 of (N: dim) = fn (x: tensor of (float, N * 2)): int -> ( N )
def f2 of (N: dim) = fn (x: tensor of (float, N + 1)): int -> ( N )
def f3 of (N: dim) = fn (x: tensor of (float, 1 + N)): int -> ( N )
def f4 of (N: dim) = fn (x: tensor of (float, N - 1)): int -> ( N )
def o = (tensor of (float, 5)).ones()
print("" + f1((tensor of (float, 6)).ones()) + "," + f2(o) + "," + f3(o) + "," + f4(o))
```

```stdout
3,4,4,6
```

## Derived dim expressions: product inversion solving left factor

```babble
def f5 of (H: dim, D: dim) = fn (x: tensor of (float, H * D), d: tensor of (float, D)): int -> (
    H * 10 + D
)
print(f5((tensor of (float, 12)).ones(), (tensor of (float, 4)).ones()))
```

```stdout
34
```

## Dim arithmetic in target shapes: add, sub, mul, div

```babble
def grow of (N: dim) = fn (x: tensor of (float, N)): int -> (
    def a = (tensor of (float, N + 1)).zeros()
    def b = (tensor of (float, N - 1)).zeros()
    def c = (tensor of (float, N * 2)).zeros()
    def d = (tensor of (float, N / 2)).zeros()
    a.dim(0) * 1000 + b.dim(0) * 100 + c.dim(0) * 10 + d.dim(0)
)
print(grow((tensor of (float, 4)).ones()))
```

```stdout
5382
```

## Labeled-subset broadcast both directions and batched ellipsis einsum

```babble
def a = (tensor of (float, r: 2, c: 3)).ones()
def b = (tensor of (float, c: 3)).of(1.0f, 2.0f, 3.0f)
def s1 = a + b
def s2 = b + a
def x = (tensor of (float, 2, 2, 3)).ones()
def y = (tensor of (float, 2, 3, 2)).ones()
def z = tensor.einsum("...ij,...jk->...ik", x, y)
print("" + int(s1.sum().item()) + "," + int(s2.sum().item()) + "," + int(z.sum().item()))
```

```stdout
18,18,24
```

## Error: Invalid tensor dtype

```babble
def t: tensor of (string, 3) = (tensor of (string, 3)).zeros()
```

```error
Invalid tensor dtype: string (expected byte, short, int, long, float16, bfloat16, float, double, or bool)
```

## Error: Negative static tensor dimension

```babble
def t = (tensor of (float, 2 - 5)).zeros()
```

```error
Negative tensor dimension: -3
```

## Error: Duplicate axis label in tensor shape

```babble
def t = (tensor of (float, x: 2, x: 3)).zeros()
```

```error
Duplicate axis label in tensor shape: x
```

## Error: Einsum mismatched shared dimension

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4, 5)).ones()
tensor.einsum("ij,jk->ik", a, b)
```

```error
Einsum subscript 'j' dimension mismatch: 3 vs 4
```

## Error: Einsum wrong operand count

```babble
def a = (tensor of (float, 2, 3)).ones()
tensor.einsum("ij,jk->ik", a)
```

```error
Einsum expects 2 tensor operand(s) for 'ij,jk->ik', got 1
```

## Error: Einsum invalid output subscript

```babble
def a = (tensor of (float, 2, 3)).ones()
tensor.einsum("ij->iz", a)
```

```error
Einsum output subscript 'z' not present in inputs
```

## Error: Unlabeled broadcast mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 3)).ones()
a + b
```

```error
Tensor shape mismatch: cannot broadcast (2, 3) and (3) (use .broadcast of (...) () explicitly)
```

## Error: Labeled broadcast incompatible labels

```babble
def a = (tensor of (float, x: 2, y: 3)).ones()
def b = (tensor of (float, z: 3)).ones()
a + b
```

```error
Tensor shape mismatch: labeled shapes (x: 2, y: 3) and (z: 3) are neither equal nor a label subset of the other
```

## Error: Matmul inner dimension mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4, 5)).ones()
a.matmul(b)
```

```error
matmul inner dimension mismatch: 3 vs 4
```

## Error: Matmul dtype mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (double, 3, 2)).ones()
a.matmul(b)
```

```error
Tensor dtype mismatch in matmul: float vs double
```

## Error: Reshape element count mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
a.reshape of (4, 2) ()
```

```error
Tensor reshape element-count mismatch: cannot reshape (2, 3) to (4, 2)
```

## Error: Squeeze non-unit axis

```babble
def a = (tensor of (float, 2, 3)).ones()
a.squeeze(0)
```

```error
Cannot squeeze axis 0 of non-unit dim 2
```

## Error: Permute duplicate axis

```babble
def a = (tensor of (float, 2, 3)).ones()
a.permute(0, 0)
```

```error
Duplicate axis in permute: 0
```

## Error: Where requires bool condition

```babble
def c = (tensor of (int, 2)).ones()
def a = (tensor of (float, 2)).ones()
tensor.where(c, a, a)
```

```error
tensor.where expects a bool tensor condition, got tensor of (int, 2)
```

## Error: Topk k exceeds axis size

```babble
def a = (tensor of (float, 3)).ones()
a.topk(0, 5)
```

```error
topk k=5 exceeds axis dimension 3
```

## Error: Gather requires integer index tensor

```babble
def a = (tensor of (float, 3)).ones()
def idx = (tensor of (float, 2)).ones()
a.gather(0, idx)
```

```error
gather requires an int or long index tensor, got tensor of (float, 2)
```

## Error: Concat mismatched non-concat dimension

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 2, 4)).ones()
tensor.concat(0, a, b)
```

```error
tensor.concat non-concat axis 1 mismatch: 3 vs 4
```

## Error: Stack mismatched tensor shapes

```babble
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
tensor.stack(0, a, b)
```

```error
tensor.stack shape mismatch: Dimension mismatch: expected 2, got 3
```

## Error: SliceUpdate rank mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def p = (tensor of (float, 3)).ones()
a.sliceUpdate(0, 0, p)
```

```error
sliceUpdate rank mismatch
```

## Error: Item requires single element tensor

```babble
def a = (tensor of (float, 2)).ones()
a.item()
```

```error
item() requires a 0-D scalar tensor, got tensor of (float, 2)
```

## Error: Tensor axis out of bounds

```babble
def a = (tensor of (float, 2, 3)).ones()
a.dim(5)
```

```error
Axis 5 out of bounds for rank 2
```

## Chained reshape, non-identity permute compose, and dynamic tensor narrowing

```babble
def f = fn (x: tensor of (float, 2, 3, 4)): float -> (
    def r = x.reshape of (6, 4) ().reshape of (4, 6) ()
    def p = x.permute(1, 2, 0).permute(1, 2, 0)
    def d: tensor of (float, dyn, 3, 4) = x
    def c = d as tensor of (float, 2, 3, 4)
    r.get(0, 0) + p.get(0, 0, 0) + c.get(0, 0, 0)
)
print(f((tensor of (float, 2, 3, 4)).full(2.0f)))
```

```stdout
6.0
```

## Fused chain with scalar broadcast, unary ops, and non-contiguous transpose kept

```babble
def f = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2)): float -> (
    def u = ((a + 1.0f) * b - 0.5f).abs().sqrt()
    def tr = a.transpose(0, 1).contiguous()
    u.sum().item() + tr.sum().item()
)
def x = (tensor of (float, 2, 2)).full(3.0f)
def y = (tensor of (float, 2, 2)).full(1.0f)
print(int(f(x, y) * 10.0f))
```

```stdout
194
```

## Static dtype folding and dynamic shape non-folding

```babble
def f = fn (x: tensor of (float, dyn, 3)): string -> (
    def dt = x.dtype()
    "" + dt + ":" + x.rank() + ":" + x.size() + ":" + x.dim(0) + ":" + x.dim(1)
)
def t: tensor of (float, dyn, 3) = (tensor of (float, 2, 3)).ones()
print(f(t))
```

```stdout
float:2:6:2:3
```

## Contractions: matmulAccum, dot, dotScalar, and TensorBuilder.shape

```babble
def a = (tensor of (float, 2, 3)).full(2.0f)
def b = (tensor of (float, 3, 2)).full(3.0f)
def mm = a.matmulAccum of double (b)
def u = tensor.of(1.0f, 2.0f, 3.0f)
def v = tensor.of(4.0f, 5.0f, 6.0f)
def tb = (tensor of (float, 2, 2)).builder()
def sh = tb.shape()
print("" + int(mm.get(0, 0)) + "," + int(u.dot(v).item()) + "," + int(u.dotScalar(v)) + "," + sh.size() + "," + sh.get(1))
```

```stdout
18,32,32,2,2
```

## Optimizer TensorOptPass: static as-cast elision across exact, dyn, and dyn...

```babble
def c1 = fn (v: any) -> ( v as tensor of (float, 2, 3) )
def c2 = fn (v: any) -> ( v as tensor of (float, dyn, 3) )
def c3 = fn (v: any) -> ( v as tensor of (float, dyn...) )
def t = (tensor of (float, 2, 3)).ones()
print(int(c1(t).sum().item() + c2(t).sum().item() + c3(t).sum().item()))
```

```stdout
18
```

## Optimizer TensorOptPass: identity permute and reversed transpose cancel

```babble
def t = (tensor of (float, 2, 3)).ones()
def r = t.permute(0, 1).transpose(1, 0).transpose(0, 1)
print(int(r.sum().item()))
```

```stdout
6
```

## Optimizer TensorOptPass: scalar-left fusion, binary max/min/pow, and equality

```babble
def f = fn (a: tensor of (float, 3), b: tensor of (float, 3)): float -> (
    def k = -(2.0f * (a + b))
    def m = a.max(b).min(b).pow(2.0f)
    def lt = a.lt(b)
    def c = a.cast of double ()
    k.sum().item() + m.sum().item() + float(c.sum().item()) + (if a == b or lt.get(0) then (1.0f) else (0.0f))
)
print(int(f(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(1.0f, 1.0f, 1.0f))))
```

```stdout
-9
```

## Runtime is/as checks across tensor descriptors

```babble
def chk = fn (x: any): string -> (
    "" + (x is tensor of (float, 2, 3)) + "," + (x is tensor of (float, dyn, 3)) + "," + (x is tensor of (float, dyn...)) + "," + (x is tensor of (double, 2, 3)) + "," + (x is tensor of (float, 2, 4)) + "," + (x is tensor of float)
)
print(chk((tensor of (float, 2, 3)).ones()) + "|" + chk(42))
```

```stdout
true,true,true,false,false,false|false,false,false,false,false,false
```

## Unboxed 1D and 2D tensor get across float, double, int, and long

```babble
def f = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def m = (tensor of (int, 2, 2)).of(10, 20, 30, 40)
def d = (tensor of (double, 2)).of(1.5, 2.5)
def lg = (tensor of (long, 2)).of(100L, 200L)
print(int(f.get(1, 0) + f.get(-1, -1)) + m.get(1, 0) + m.get(-1, -1) + int(d.get(1) * 2.0) + int(lg.get(1)))
```

```stdout
282
```

## Fused 1D float kernels: RMSNorm, Gemma norm, SiLU*up, and softmax exp (`BIP075-I9`)

```babble
def x = (tensor of (float, 3)).of(1.0f, 2.0f, 3.0f)
def w = (tensor of (float, 3)).of(2.0f, 3.0f, 4.0f)
def r1 = (x * 0.5f) * w
def r2 = (x * 0.5f) * (w + 1.0f)
def sg = x.silu() * w
def ex = (x - 3.0f).exp()
print("" + int(r1.sum().item()) + "," + int(r2.sum().item()) + "," + int(sg.sum().item() * 10.0f) + "," + int(ex.sum().item() * 100.0f))
```

```stdout
10,13,181,150
```

## Fused 2D broadcast RMSNorm and axis-0 reductions (`BIP075-I9`)

```babble
def w: tensor of (float, dyn) = (tensor of (float, 3)).of(2.0f, 3.0f, 4.0f)
def m: tensor of (float, dyn, dyn) = (tensor of (float, 3, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def v = ((m * m).mean(0, true) + 1e-5f).rsqrt()
def n = (m * v) * w.unsqueeze(1)
print("" + int(m.sum(0, false).get(1)) + "," + int(n.sum().item() * 10.0f))
```

```stdout
12,183
```
