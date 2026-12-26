# Tensor operations, derived dims, and compile-time diagnostics (`BIP033`)

Exercises all tensor factories, metadata, unary math, reductions, views,
parameter-derivable `dim` expressions, and static shape/dtype/einsum errors.

```skip
lean: unsupported: tensor
```

## Factories: arange 1-arg, 2-arg, 3-arg, rand, and eye

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def io = import("std/io")
def raw = (array of byte).of(byte(0), byte(0), byte(-128), byte(63), byte(0), byte(0), byte(0), byte(64))
def reg = io.BytesMappedRegion(freeze(raw))
def t3 = (tensor of (float, dyn, dyn)).fromMmap(reg, 0L, "f32", 1, 2)
print(int(t3.sum().item()))
```

```stdout
3
```

## Factories: MXFP4 quantized fromMmap and matmul

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip wasm: mxfp4 mmap format is not supported in Wasm fromMmap
def io = import("std/io")
def mx = array of byte (17)
mx.set(0, byte(127))
for i in 0..<16 do (mx.set(1 + i, byte(-94)))
def reg = io.BytesMappedRegion(freeze(mx))
def w = (tensor of (float, 1, 32)).fromMmap(reg, 0L, "mxfp4")
assert(w.get(0, 0) == 1.0f and w.get(0, 16) == -1.0f)
assert(w.matmul((tensor of (float, 32)).ones()).get(0) == 0.0f)
```

## Factories: Q2_K quantized fromMmap and matmul

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip wasm: q2_k mmap format is not supported in Wasm fromMmap
def io = import("std/io")
def q2 = array of byte (84)
for i in 0..<16 do (q2.set(i, byte(1)))
for i in 0..<64 do (q2.set(16 + i, byte(0x55)))
q2.set(81, byte(0x3C))
def reg = io.BytesMappedRegion(freeze(q2))
def w = (tensor of (float, 1, 256)).fromMmap(reg, 0L, "q2_k")
assert(w.get(0, 0) == 1.0f and w.matmul((tensor of (float, 256)).ones()).get(0) == 256.0f)
```

## Metadata: shape, isContiguous, and dynamic dim(axis)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = tensor.of(-1.0f, 4.0f)
def p = tensor.of(1.0f, 4.0f)
assert(x.abs().get(0) == 1.0f and p.sqrt().get(1) == 2.0f)
assert(p.rsqrt().get(1) == 0.5f and p.exp().get(0) > 2.7f)
assert(p.log().get(0) == 0.0f and p.sin().get(0) > 0.8f)
assert(p.cos().get(0) > 0.5f and p.tanh().get(0) > 0.7f)
```

## Unary activations: gelu, sigmoid, silu

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def p = tensor.of(1.0f, 2.0f)
assert(p.gelu().get(0) > 0.8f and p.sigmoid().get(0) > 0.7f and p.silu().get(0) > 0.7f)
```

## Reductions: sum, mean, max, min, prod, argmax with axis and keepDims

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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

```diagnostic
error[E0242]: Invalid tensor dtype: string (expected byte, short, int, long, float16, bfloat16, float, double, or bool)
  --> <input>:1:19
   |
 1 | def t: tensor of (string, 3) = (tensor of (string, 3)).zeros()
   |                   ^^^^^^

error[E0242]: Invalid tensor dtype: string (expected byte, short, int, long, float16, bfloat16, float, double, or bool)
  --> <input>:1:44
   |
 1 | def t: tensor of (string, 3) = (tensor of (string, 3)).zeros()
   |                                            ^^^^^^
```

## Error: Negative static tensor dimension

```babble
def t = (tensor of (float, 2 - 5)).zeros()
```

```diagnostic
error[E0240]: Negative tensor dimension: -3
  --> <input>:1:28
   |
 1 | def t = (tensor of (float, 2 - 5)).zeros()
   |                            ^^^^^
```

## Error: Duplicate axis label in tensor shape

```babble
def t = (tensor of (float, x: 2, x: 3)).zeros()
```

```diagnostic
error[E0102]: Duplicate axis label in tensor shape: x
  --> <input>:1:34
   |
 1 | def t = (tensor of (float, x: 2, x: 3)).zeros()
   |                                  ^^^^
```

## Error: Einsum mismatched shared dimension

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4, 5)).ones()
tensor.einsum("ij,jk->ik", a, b)
```

```diagnostic
error[E0201]: Einsum subscript 'j' dimension mismatch: 3 vs 4
  --> <input>:3:1
   |
 3 | tensor.einsum("ij,jk->ik", a, b)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Einsum wrong operand count

```babble
def a = (tensor of (float, 2, 3)).ones()
tensor.einsum("ij,jk->ik", a)
```

```diagnostic
error[E0201]: Einsum expects 2 tensor operand(s) for 'ij,jk->ik', got 1
  --> <input>:2:1
   |
 2 | tensor.einsum("ij,jk->ik", a)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Einsum invalid output subscript

```babble
def a = (tensor of (float, 2, 3)).ones()
tensor.einsum("ij->iz", a)
```

```diagnostic
error[E0201]: Einsum output subscript 'z' not present in inputs
  --> <input>:2:1
   |
 2 | tensor.einsum("ij->iz", a)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unlabeled broadcast mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 3)).ones()
a + b
```

```diagnostic
error[E0240]: Tensor shape mismatch: cannot broadcast (2, 3) and (3) (use .broadcast of (...) () explicitly)
  --> <input>:3:1
   |
 3 | a + b
   | ^^^^^
```

## Error: Labeled broadcast incompatible labels

```babble
def a = (tensor of (float, x: 2, y: 3)).ones()
def b = (tensor of (float, z: 3)).ones()
a + b
```

```diagnostic
error[E0240]: Tensor shape mismatch: labeled shapes (x: 2, y: 3) and (z: 3) are neither equal nor a label subset of the other
  --> <input>:3:1
   |
 3 | a + b
   | ^^^^^
```

## Error: Matmul inner dimension mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4, 5)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 3 vs 4
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: Matmul dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (double, 3, 2)).ones()
a.matmul(b)
```

```diagnostic
error[E0201]: Tensor dtype mismatch in matmul: float vs double
  --> <input>:3:1
   |
 3 | a.matmul(b)
   | ^^^^^^^^^^^
```

## Error: Reshape element count mismatch

```babble
def a = (tensor of (float, 2, 3)).ones()
a.reshape of (4, 2) ()
```

```diagnostic
error[E0240]: Tensor reshape element-count mismatch: cannot reshape (2, 3) to (4, 2)
  --> <input>:2:1
   |
 2 | a.reshape of (4, 2) ()
   | ^^^^^^^^^^^^^^^^^^^
```

## Error: Squeeze non-unit axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
a.squeeze(0)
```

```diagnostic
error[E0201]: Cannot squeeze axis 0 of non-unit dim 2
  --> <input>:2:1
   |
 2 | a.squeeze(0)
   | ^^^^^^^^^^^^
```

## Error: Permute duplicate axis

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
a.permute(0, 0)
```

```diagnostic
error[E0102]: Duplicate axis in permute: 0
  --> <input>:2:14
   |
 2 | a.permute(0, 0)
   |              ^
```

## Error: Where requires bool condition

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def c = (tensor of (int, 2)).ones()
def a = (tensor of (float, 2)).ones()
tensor.where(c, a, a)
```

```diagnostic
error[E0201]: tensor.where expects a bool tensor condition, got tensor of (int, 2)
  --> <input>:3:14
   |
 3 | tensor.where(c, a, a)
   |              ^
```

## Error: Topk k exceeds axis size

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 3)).ones()
a.topk(0, 5)
```

```diagnostic
error[E0201]: topk k=5 exceeds axis dimension 3
  --> <input>:2:11
   |
 2 | a.topk(0, 5)
   |           ^
```

## Error: Gather requires integer index tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 3)).ones()
def idx = (tensor of (float, 2)).ones()
a.gather(0, idx)
```

```diagnostic
error[E0201]: gather requires an int or long index tensor, got tensor of (float, 2)
  --> <input>:3:13
   |
 3 | a.gather(0, idx)
   |             ^^^
```

## Error: Concat mismatched non-concat dimension

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 2, 4)).ones()
tensor.concat(0, a, b)
```

```diagnostic
error[E0201]: tensor.concat non-concat axis 1 mismatch: 3 vs 4
  --> <input>:3:21
   |
 3 | tensor.concat(0, a, b)
   |                     ^
```

## Error: Stack mismatched tensor shapes

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
def b = (tensor of (float, 3)).ones()
tensor.stack(0, a, b)
```

```diagnostic
error[E0201]: tensor.stack shape mismatch: Dimension mismatch: expected 2, got 3
  --> <input>:3:20
   |
 3 | tensor.stack(0, a, b)
   |                    ^
```

## Error: SliceUpdate rank mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
def p = (tensor of (float, 3)).ones()
a.sliceUpdate(0, 0, p)
```

```diagnostic
error[E0201]: sliceUpdate rank mismatch
  --> <input>:3:21
   |
 3 | a.sliceUpdate(0, 0, p)
   |                     ^
```

## Error: Item requires single element tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2)).ones()
a.item()
```

```diagnostic
error[E0201]: item() requires a 0-D scalar tensor, got tensor of (float, 2)
  --> <input>:2:1
   |
 2 | a.item()
   | ^^^^^^^^
```

## Error: Tensor axis out of bounds

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, 2, 3)).ones()
a.dim(5)
```

```diagnostic
error[E0205]: Axis 5 out of bounds for rank 2
  --> <input>:2:7
   |
 2 | a.dim(5)
   |       ^
```

## Chained reshape, non-identity permute compose, and dynamic tensor narrowing

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def t = (tensor of (float, 2, 3)).ones()
def r = t.permute(0, 1).transpose(1, 0).transpose(0, 1)
print(int(r.sum().item()))
```

```stdout
6
```

## Optimizer TensorOptPass: scalar-left fusion, binary max/min/pow, and equality

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def w: tensor of (float, dyn) = (tensor of (float, 3)).of(2.0f, 3.0f, 4.0f)
def m: tensor of (float, dyn, dyn) = (tensor of (float, 3, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def v = ((m * m).mean(0, true) + 1e-5f).rsqrt()
def n = (m * v) * w.unsqueeze(1)
print("" + int(m.sum(0, false).get(1)) + "," + int(n.sum().item() * 10.0f))
```

```stdout
12,183
```

## -O2 tensor E-graph return tail, CSE, and unary/reduce lowering (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def fRet = fn (x: tensor of (float, 2, 2)) -> (
    def y = x.transpose(0, 1).transpose(0, 1)
    return (y.silu() + y.abs()) + (-y)
)
def fRed = fn (x: tensor of (float, 2, 2)) -> (return x.transpose(0, 1).transpose(0, 1).sum(0, false))
def m = (tensor of (float, 2, 2)).of(1.0f, -2.0f, 3.0f, -4.0f)
assert(fRed(m).get(0) == 4.0f and fRet(m).get(0, 0) > 0.7f)
```

## -O2 tensor E-graph 2D axis-1 RMSNorm (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def rmsAx1 = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn)) -> (
    def inv = (1.0e-5f + (x * x).mean(1, true)).rsqrt()
    (x * inv) * (1.0f + w).unsqueeze(0)
)
def x = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
assert(rmsAx1(x, tensor.of(0.5f, 1.0f, 1.5f)).get(0, 0) > 0.0f)
```

## -O2 tensor E-graph 2D LayerNorm div (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def lnDiv = fn (x: tensor of (float, dyn, dyn)) -> (
    def d = x - x.mean(1, true)
    d / ((d * d).mean(1, true) + 1.0e-5f).sqrt()
)
def x = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
assert(lnDiv(x).get(0, 2) > 1.0f)
```

## -O2 tensor E-graph long scalar-matmul and associativity (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def lmm = fn (a: tensor of (long, 2, 2), b: tensor of (long, 2, 2)): tensor of (long, 2, 2) -> (
    (2L * a).matmul(b) + a.matmul(b * 3L)
)
def la = (tensor of (long, 2, 2)).of(1L, 2L, 3L, 4L)
assert(lmm(la, la).get(0, 0) == 35L)
```

## Tensor transpose rejects more than 2 arguments

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = (tensor of (float, 2, 2)).ones()
x.transpose(0, 1, 2)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.transpose: expected 0..2, got 3
  --> <input>:2:1
   |
 2 | x.transpose(0, 1, 2)
   | ^^^^^^^^^^^^^^^^^^^^
```

## Unknown member on tensor reports type error

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = (tensor of (float, 2, 2)).ones()
x.noSuchMethod()
```

```diagnostic
error[E0201]: No such member in tensor of (float, 2, 2): noSuchMethod
  --> <input>:2:1
   |
 2 | x.noSuchMethod()
   | ^^^^^^^^^^^^^^
```

## -O1 tensor LICM inclusive, stepped, aliased, non-zero start, and record field targets (`BIP076-I4`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def Holder = record (t: tensor of (float, dyn))
def run = fn (h: Holder): float -> (
    def t = h.t; def n = t.dim(0); var acc = 0.0f
    for i in 0..t.dim(0) - 1 do (acc += t.get(i))
    for i in (1..<n).step(2) do (acc += h.t.get(i))
    for j in 0L..<2L do (acc += t.get(int(j)))
    acc
)
assert(run(Holder((tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f))) == 19.0f)
```

## -O1 tensor LICM reuse barrier and negative-start loop parity (`BIP076-I4`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def run = fn (t: tensor of (float, dyn)): float -> (
    var acc = 0.0f
    for i in -2..<0 do (acc += t.get(i))
    for i in 0..<t.dim(0) do (
        def tmp = ((tensor of (float, 2)).ones() + 1.0f) * 2.0f
        acc += t.get(i) + tmp.get(0)
    )
    acc
)
assert(run((tensor of (float, 2)).of(1.0f, 3.0f)) == 16.0f)
```

## -O2 tensor E-graph unary, binary, and reduction lowering coverage (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, 2, 2)) -> (
    def y = x.transpose(0, 1).transpose(0, 1)
    def a = (y.exp().log().sqrt().rsqrt().sigmoid().gelu() - y) / (y.abs() + 1.0f)
    return a.max(y).min(y).mean(0, false).sum().item() + y.max(0, false).sum().item()
)
assert(f((tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)) > 0.0f)
```

## -O2 tensor E-graph 2D softmax axis-0 (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def sm0 = fn (x: tensor of (float, dyn, dyn)) -> (
    def e = (x - x.max(0, true)).exp(); e / e.sum(0, true)
)
assert(sm0((tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)).sum().item() > 1.99f)
```

## -O2 tensor E-graph LayerNorm div with affine (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def lnA = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn), b: tensor of (float, dyn)) -> (
    def d = x - x.mean(1, true)
    ((d / (1.0e-5f + (d * d).mean(1, true)).sqrt()) * w.unsqueeze(0)) + b.unsqueeze(0)
)
def x = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
assert(lnA(x, tensor.of(1.0f, 1.0f), tensor.of(0.5f, 0.5f)).get(0, 0) < 0.0f)
```

## -O2 sibling matmul with complex weight and intervening defs (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def proj = fn (a: tensor of (float, 2, 2), b: tensor of (float, 2, 2), x: tensor of (float, 2)) -> (
    def q = a.transpose(0, 1).matmul(x); def tag = x.dim(0) + 1
    def k = b.transpose(0, 1).matmul(x); def d = q + k; def v = a.matmul(x)
    d.get(0) + v.get(0) + float(tag)
)
def w = (tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
assert(proj(w, w, tensor.of(1.0f, 1.0f)) == 14.0f)
```

## -O2 tensor E-graph Gemma 1+w RMSNorm on double (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def rD = fn (x: tensor of (double, 2), w: tensor of (double, 2)) -> ((x * ((x * x).mean() + 1e-5).rsqrt()) * (w + 1.0))
assert(rD(tensor.of(1.0, 3.0), tensor.of(0.5, 0.5)).get(0) > 0.0)
```

## -O2 tensor E-graph Gemma 1+w RMSNorm on float16 (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def rH = fn (x: tensor of (float16, 2), w: tensor of (float16, 2)) -> ((x * ((x * x).mean() + 1e-3f16).rsqrt()) * (w + 1.0f16))
assert(rH(tensor.of(1.0f16, 3.0f16), tensor.of(0.5f16, 0.5f16)).get(0) > 0.0f16)
```

## -O2 tensor E-graph Gemma 1+w RMSNorm on bfloat16 (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def rB = fn (x: tensor of (bfloat16, 2), w: tensor of (bfloat16, 2)) -> ((x * ((x * x).mean() + 1e-3bf16).rsqrt()) * (w + 1.0bf16))
assert(rB(tensor.of(1.0bf16, 3.0bf16), tensor.of(0.5bf16, 0.5bf16)).get(0) > 0.0bf16)
```

## -O2 tensor E-graph 2D static col weight on axis-0 RMSNorm (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def rCol = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, dyn, 1)) -> ((x * ((x * x).mean(0, true) + 1e-5f).rsqrt()) * (w + 1.0f))
assert(rCol((tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f), (tensor of (float, 2, 1)).ones()).get(0, 0) > 0.0f)
```

## -O2 tensor E-graph 2D static row weight on axis-1 RMSNorm (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def rRow = fn (x: tensor of (float, dyn, dyn), w: tensor of (float, 1, dyn)) -> ((x * ((x * x).mean(1, true) + 1e-5f).rsqrt()) * (w + 1.0f))
assert(rRow((tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f), (tensor of (float, 1, 2)).ones()).get(0, 0) > 0.0f)
```

## -O2 tensor E-graph shared DAG CSE and sum/mean/max reduction lowering (`BIP076-I3`)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, 2, 2)) -> (
    def y = x.transpose(0, 1).transpose(0, 1)
    def s = y.sum(0, false) + y.mean(0, false) + y.max(0, false)
    s.get(0) + s.get(1)
)
assert(f((tensor of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)) == 22.0f)
```

## Compound tensor assignment through indexed array `.at(i)`

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (array of shared tensor of (float, 2)).of(
    tensor.of(1.0f, 2.0f),
    tensor.of(3.0f, 4.0f)
)
a.at(0) += tensor.of(10.0f, 20.0f)
assert(a.get(0).get(0) == 11.0f and a.get(0).get(1) == 22.0f)
```
