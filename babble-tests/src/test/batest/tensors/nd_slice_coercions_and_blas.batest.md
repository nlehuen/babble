# Zero-copy array/slice <-> tensor integration, borrow liveness, and deterministic 2-D slice BLAS

References: `BIP108` (`BIP108-D2`, `BIP108-D3`, `BIP108-D6`, `BIP108-D7`, `BIP108-D8`).

```babble
# babble preamble
def math = import("std/math")

def nearF = fn (a: float, b: float, eps: float = 1e-4f): bool -> (
    math.abs(a - b) <= eps
)

def nearD = fn (a: double, b: double, eps: double = 1e-10): bool -> (
    math.abs(a - b) <= eps
)
```

```skip
interpreter-lean: unsupported: float literal; expects a compile-time diagnostic
```

## Zero-copy slot coercion from 2-D array into tensor and matmul

```babble
# skip babblebabble: has no tensor runtime
def a = (array of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def t: tensor of (float, 2, 3) = a
def w = (tensor of (float, 3, 2)).of(1.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f)
def prod = t.matmul(w)
def box: any = a
assert(prod.at(0, 0) == 4.0f and prod.at(0, 1) == 5.0f and prod.at(1, 1) == 11.0f)
assert(not literally (box is tensor of (float, 2, 3)))
```

## Zero-copy slot coercion from strided 2-D slice into mixed tensor ops

```babble
# skip babblebabble: has no tensor runtime
def big = array of float (2, 6, fn (r, c) -> (float(r * 10 + c)))
def strided: slice of (float, 2, 3) = big.slice(_, (0..<6).step(2))
def ones = (tensor of (float, 2, 3)).ones()
def mixed = ones + strided
assert(mixed.at(0, 2) == 5.0f and mixed.at(1, 2) == 15.0f)
```

## Ownership-preserving freeze(arr) -> unique tensor and shared array -> shared tensor

```babble
# skip babblebabble: has no tensor runtime
def buf = (array of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def ut: unique tensor of (float, 2, 2) = freeze(buf)
def doubled: unique tensor of (float, 2, 2) = move(ut) + (tensor of (float, 2, 2)).ones()
def shArr: shared array of (int, 3) = freeze((array of int).of(7, 8, 9))
def shTen: shared tensor of (int, 3) = shArr
assert(doubled.at(1, 1) == 5.0f and shTen.at(2) == 9)
```

## Backing array mutation is allowed again once a coerced borrowed tensor binding is dead

```babble
# skip babblebabble: has no tensor runtime
def buf = (array of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def t: tensor of (float, 2, 2) = buf
def total = t.sum().item()
buf.at(0, 0) = 99.0f
assert(total == 10.0f and buf.at(0, 0) == 99.0f)
```

## t.asSlice() on float/double tensors, transposed views, and 0-stride broadcasts

```babble
# skip babblebabble: has no tensor runtime
def tf = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f).transpose()
def td = (tensor of (double, 2)).of(1.5, 2.5)
def bcast = (tensor of (float, 1, 3)).ones().broadcast of (2, 3) ()
assert(tf.asSlice()!.at(2, 1) == 6.0f and not tf.asSlice()!.isContiguous())
assert(td.asSlice()!.at(1) == 2.5 and bcast.asSlice() == null)
```

## t.asSlice() on float16 and bfloat16 tensors

```babble
# skip babblebabble: has no tensor runtime
def th = (tensor of (float16, 2)).of(1.0f16, 2.0f16)
def tb = (tensor of (bfloat16, 2)).of(3.0bf16, 4.0bf16)
assert(float(th.asSlice()!.at(1)) == 2.0f and float(tb.asSlice()!.at(0)) == 3.0f)
```

## t.asSlice() across integer and boolean tensor dtypes

```babble
# skip babblebabble: has no tensor runtime
def ti = (tensor of (int, 2)).of(10, 20)
def tl = (tensor of (long, 2)).of(30L, 40L)
def ts = (tensor of (short, 2)).of(short(5), short(6))
assert(ti.asSlice()!.at(1) == 20 and tl.asSlice()!.at(0) == 30L and ts.asSlice()!.at(1) == short(6))
```

## t.asSlice() on byte and bool tensor dtypes

```babble
# skip babblebabble: has no tensor runtime
def ty = (tensor of (byte, 2)).of(byte(7), byte(8))
def tbool = (tensor of (bool, 2)).of(true, false)
assert(ty.asSlice()!.at(0) == byte(7) and tbool.asSlice()!.at(0) and not tbool.asSlice()!.at(1))
```

## t.copyTo(mutSlice) from strided row and 0-stride broadcasted tensor into strided columns

```babble
# skip babblebabble: has no tensor runtime
def embd = tensor.arange(12).cast of float ().reshape of (3, 4) ()
def dst = array of float (4, 2, init: -1.0f)
embd.slice(2, _).copyTo(dst.sliceMut(_, 0))
(tensor of (float, 1)).of(9.0f).broadcast of (4) ().copyTo(dst.sliceMut(_, 1))
assert(dst.at(0, 0) == 8.0f and dst.at(3, 0) == 11.0f and dst.at(2, 1) == 9.0f)
```

## Shaped t.toArray() and unified tensor .at, .slice, .sliceAxis, and .select

```babble
# skip babblebabble: has no tensor runtime
def embd = tensor.arange(12).cast of float ().reshape of (3, 4) ()
def matArr: mut array of (float, 2, 2) = embd.slice(0..<2, 1..<3).toArray()
matArr.at(0, 1) = 42.0f
assert(matArr.at(1, 0) == 5.0f and embd.select(0, 1).sliceAxis(0, 1..<3).at(1) == 6.0f)
```

## Deterministic strided BLAS-1: 1-D dot

```babble
def m = array of float (3, 18, fn (r, c) -> (float(r + 1) * float(c + 1)))
def sA = m.slice(0, (0..<18).step(2))
def sB = m.slice(1, (1..<18).step(2))
assert(m.slice(0, _).dot(m.slice(2, _)) == 6327.0f and sA.dot(sB) == 2100.0f)
```

## Deterministic strided BLAS-1: N-D scale and axpy

```babble
def m = array of float (3, 18, fn (r, c) -> (float(r + 1) * float(c + 1)))
def src = m.copyOf()
def sub = m.sliceMut(0..<2, (0..<18).step(3))
sub.scale(0.5f)
sub.axpy(2.0f, src.slice(1..<3, (0..<18).step(3)))
assert(nearF(m.at(0, 3), 18.0f) and nearF(m.at(1, 6), 49.0f))
```

## Deterministic BLAS-2 gemv across contiguous, strided, and beta == 0 NaN buffers

```babble
def a = array of double (5, 9, fn (r, c) -> (double(r * 2 + 1) * double(c + 1)))
def x = array of double (9, fn (k) -> (double(k - 3)))
def y = array of double (5, init: 0.0 / 0.0)
y.asSliceMut().gemv(2.0, a, x, 0.0)
assert(nearD(y.at(0), 210.0) and nearD(y.at(4), 1890.0))
y.asSliceMut().gemv(0.5, a.transpose().transpose(), x, -0.5)
assert(nearD(y.at(0), -52.5) and nearD(y.at(4), -472.5))
```

## Deterministic BLAS-2 ger outer-product update

```babble
def outer = array of float (3, 4, init: 1.0f)
def u = (array of float).of(2.0f, -1.0f, 3.0f)
def v = (array of float).of(10.0f, 20.0f, 30.0f, 40.0f)
outer.sliceMut(0..<3, 0..<4).ger(0.5f, u, v)
assert(outer.at(0, 3) == 41.0f and outer.at(1, 1) == -9.0f and outer.at(2, 2) == 46.0f)
```

## Deterministic BLAS-3 gemm with transposed K^T tile and beta == 0 NaN overwrite

```babble
def q = array of float (5, 7, fn (i, k) -> (float(i + 1) * 0.5f + float(k) * 0.25f))
def kM = array of float (6, 7, fn (j, k) -> (float(j + 1) * 0.2f - float(k) * 0.1f))
def s = array of float (5, 6, init: 0.0f / 0.0f)
s.asSliceMut().gemm(2.0f, q, kM.transpose(), 0.0f)
s.asSliceMut().gemm(1.0f, q, kM.transpose(), 0.5f)
assert(nearF(s.at(0, 0), -3.15f) and nearF(s.at(4, 5), 39.55f))
```

## Runtime dynamic gemm dimension mismatch throws atomically without mutating dst

```babble
def c: mut slice of (float, dyn, dyn) = array of float (2, 2, init: 7.0f).asSliceMut()
def a: slice of (float, dyn, dyn) = array of float (2, 3).asSlice()
def b: slice of (float, dyn, dyn) = array of float (4, 2).asSlice()
var threw = false
try (c.gemm(1.0f, a, b, 1.0f)) catch (threw = true)
assert(threw and c.at(0, 0) == 7.0f and c.at(1, 1) == 7.0f)
```

## Zero-extent 2-D BLAS gemv and gemm overwrite NaN cleanly when K == 0 and beta == 0

```babble
def a30 = array of float (3, 0).asSlice()
def y3 = array of float (3, init: 0.0f / 0.0f)
y3.asSliceMut().gemv(2.0f, a30, array of float (0).asSlice(), 0.0f)
def c32 = array of float (3, 2, init: 0.0f / 0.0f)
c32.asSliceMut().gemm(2.0f, a30, array of float (0, 2).asSlice(), 0.0f)
assert(y3.at(0) == 0.0f and c32.at(0, 0) == 0.0f and c32.at(2, 1) == 0.0f)
```

## Half-float 2-D array -> tensor -> transpose -> asSlice -> strided copyTo roundtrip

```babble
# skip babblebabble: has no tensor runtime
def hArr = (array of (float16, 2, 3)).of(1.0f16, 2.0f16, 3.0f16, 4.0f16, 5.0f16, 6.0f16)
def hTen: tensor of (float16, 2, 3) = hArr
def dstH = array of float16 (3, 4, init: 0.0f16)
hTen.transpose().asSlice()!.copyTo(dstH.sliceMut(_, (1..<4).step(2)))
assert(float(dstH.at(2, 1)) == 3.0f and float(dstH.at(2, 3)) == 6.0f and float(dstH.at(0, 0)) == 0.0f)
```

## BorrowLiveness rejects mutating, moving, or freezing an array while borrowed as tensor

```babble
def buf = (array of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
def t: tensor of (float, 4) = buf
def tv = t.slice(0..<2)
buf.at(0) = 9.0f
def fr = freeze(buf)
discard(tv.at(0) + fr.at(0))
```

```diagnostic
error[E0306]: Cannot mutate buffer (indexed assignment .at()) while borrowed as immutable tensor 'tv'
  --> <input>:13:1
   |
13 | buf.at(0) = 9.0f
   | ^^^^^^^^^^^^^^^^

error[E0306]: Cannot freeze buf: value is borrowed by tv
  --> <input>:14:17
   |
14 | def fr = freeze(buf)
   |                 ^^^
```

## BorrowLiveness rejects mutating an array during an in-flight coerced tensor argument

```babble
def take = fn (t: tensor of (float, 2), side: int): float -> (t.at(0) + float(side))
def buf = (array of (float, 2)).of(1.0f, 2.0f)
discard(take(buf, (buf.at(0) = 5.0f; 1)))
```

```diagnostic
error[E0306]: Cannot mutate buffer (indexed assignment .at()) while borrowed by an in-flight tensor operand
  --> <input>:12:20
   |
12 | discard(take(buf, (buf.at(0) = 5.0f; 1)))
   |                    ^^^^^^^^^^^^^^^^
```

## Compile-time rejection of mutating t.asSlice(), writing t.at(...) = v, and BLAS shape mismatch

```babble
def t = (tensor of (float, 2, 2)).ones()
t.asSlice()!.at(0, 0) = 3.0f
t.at(0, 0) = 4.0f
def c = (array of (float, 2, 2))(init: 0.0f).asSliceMut()
def a = (array of (float, 2, 3))(init: 1.0f).asSlice()
def b = (array of (float, 4, 2))(init: 1.0f).asSlice()
c.gemm(1.0f, a, b, 0.0f)
```

```diagnostic
error[E0306]: Cannot assign to .at() through const borrowed reference
  --> <input>:11:1
   |
11 | t.asSlice()!.at(0, 0) = 3.0f
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: Cannot assign to .at() on immutable tensor of (float, 2, 2) (use mut array or mut slice)
  --> <input>:12:1
   |
12 | t.at(0, 0) = 4.0f
   | ^^^^^^^^^^

error[E0240]: Slice shape mismatch in gemm inner dimension K: 3 vs 4
  --> <input>:16:1
   |
16 | c.gemm(1.0f, a, b, 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^
```
