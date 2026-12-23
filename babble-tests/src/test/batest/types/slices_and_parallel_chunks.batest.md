# BIP078: Zero-Copy Slices, SROA, BLAS-1, and `par.forEachChunkMut`

## Basic slice creation, indexing, `.at()`, and sub-slicing

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(10, 20, 30, 40, 50, 60)
def s = a.slice(1, 5)
def sub = s.sliceLen(1, 2)
def m = a.sliceMut(2, 5)
m.at(0) = 300
m.at(1) += 5
m.set(2, 500)
assert(s.size() == 4 and s.get(0) == 20 and s.at(1) == 300)
assert(sub.size() == 2 and sub.get(0) == 300 and sub.get(1) == 45)
assert(a.get(2) == 300 and a.get(3) == 45 and a.get(4) == 500)
```

## Slice `splitAt`, `splitAtMut`, and `chunksMut` with destructuring

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2, 3, 4, 5, 6, 7)
def (left, right) = a.splitAtMut(3)
left.fill(10)
right.fill(20, 1, 3)
def chunks = a.chunksMut(3)
var csum = 0
for i in 0..<chunks.size() do (
    csum += chunks.get(i).size() * (i + 1)
)
assert(a.get(0) == 10 and a.get(2) == 10 and a.get(3) == 4)
assert(a.get(4) == 20 and a.get(5) == 20 and a.get(6) == 7 and csum == 12)
```

## Slice `copyTo` (slice->slice, slice->array, array->slice, overlap) and `toArray`

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2, 3, 4, 5, 6)
def b = array of int (6)
a.slice(1, 5).copyTo(b, 1)
def c = (array of int).of(10, 20, 30)
c.copyTo(b.sliceMut(3, 6))
def s = a.sliceMut(0, 5)
s.copyTo(s, 1, 0, 4)
def cp = a.slice(0, 5).toArray()
assert(b.get(0) == 0 and b.get(1) == 2 and b.get(2) == 3 and b.get(3) == 10 and b.get(5) == 30)
assert(cp.get(0) == 1 and cp.get(1) == 1 and cp.get(4) == 4)
```

## Slice equality, `hashCode`, `toString`, and `for x in slice`

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2, 3, 4, 5)
def b = (array of int).of(9, 2, 3, 4, 8)
def sa = a.slice(1, 4)
def sb = b.slice(1, 4)
var sum = 0
for x in sa do (sum += x)
def refArr = (array of string).of("x", "y", "z")
var joined = ""
for s in refArr.slice(1, 3) do (joined += s)
assert(sa == sb and sa.hashCode() == sb.hashCode())
assert("" + sa == "[2, 3, 4]" and sum == 9 and joined == "yz")
```

## Byte slice integer LE/BE reads and writes

```babble
# skip interpreter-lean: unsupported: 'array'
def buf = array of byte (32)
def s = buf.sliceMut(4, 28)
s.setI16LE(0, -1234)
s.setI16BE(2, 0x1234)
s.setI32LE(4, 0x01020304)
s.setI32BE(8, -0x01020304)
s.setI64LE(12, 0x0102030405060708L)
assert(s.getU8(0) == 46 and s.getI16LE(0) == -1234 and s.getU16BE(2) == 4660)
assert(s.getI32LE(4) == 16909060 and s.getI32BE(8) == -16909060 and s.getI64LE(12) == 72623859790382856L)
```

## Byte slice float/double LE/BE reads and writes

```babble
# skip interpreter-lean: unsupported: float literal
def fbuf = array of byte (24)
def fs = fbuf.sliceMut(4, 20)
fs.setF32LE(0, 3.5f)
fs.setF32BE(4, -2.25f)
fs.setF64LE(8, 12.75)
assert(fs.getF32LE(0) == 3.5f and fs.getF32BE(4) == -2.25f and fs.getF64LE(8) == 12.75)
```

## Canonical 4-way BLAS-1 `dot`, `scale`, `axpy` on `slice of float`

```babble
# skip interpreter-lean: unsupported: float literal
def a = (array of float).of(0.0f, 1.5f, -2.25f, 3.125f, 4.5f, -5.75f, 6.25f, 0.0f)
def b = (array of float).of(0.0f, 0.5f, 1.25f, -2.5f, 3.75f, 4.125f, -5.5f, 0.0f)
def sa = a.sliceLen(1, 6)
def sb = b.sliceLen(1, 6)
def o = array of float (8)
def so = o.sliceLenMut(1, 6)
so.fill(2.0f); so.scale(0.5f); so.axpy(3.0f, sa)
assert(sa.dot(sb) == -51.09375f and so.at(0) == 5.5f and so.at(5) == 19.75f)
```

## Canonical 4-way BLAS-1 `dot`, `scale`, `axpy` on `slice of double`

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of double).of(1.1, 2.2, 3.3, 4.4, 5.5, 6.6, 7.7)
def b = (array of double).of(7.7, 6.6, 5.5, 4.4, 3.3, 2.2, 1.1)
def o = (array of double).of(1.0, 2.0, 3.0, 4.0, 5.0)
def ds = o.sliceMut(1, 4)
ds.scale(2.0); ds.axpy(0.5, a.slice(0, 3))
assert(a.asSlice().dot(b.asSlice()) == 101.64 and o.at(0) == 1.0 and o.at(1) == 4.55 and o.at(4) == 5.0)
```

## `is slice of T` runtime checks

```babble
# skip interpreter-lean: unsupported: float literal
def check = fn (x: any): string -> (
    if x is slice of int then ("int-slice")
    else if x is slice of float then ("float-slice")
    else ("other")
)
def a = (array of int).of(1, 2, 3)
def b = (array of float).of(1.0f, 2.0f)
assert(check(a.asSlice()) == "int-slice" and check(b.asSlice()) == "float-slice" and check(a) == "other")
```

## `par.forEachChunkMut` with scoped `const borrowed` outer captures

```babble
# skip interpreter-lean: unsupported: 'import'
def p = import("std/parallel")
def q = array of float (32, fn (i: int) -> ((i + 1) * 0.25f))
def k = array of float (32, fn (i: int) -> ((i + 2) * 0.5f))
def o = array of float (32)
p.forEachChunkMut(o, 8, fn threadsafe (h: int, c: mut slice of float) -> (
  def s = q.sliceLen(h * 8, 8)
  c.fill(s.dot(k.sliceLen(h * 8, 8))); c.axpy(0.5f, s)
))
assert(o.at(0) == 30.125f and o.at(24) == 849.125f)
```

## `par.forEachChunkMut` on non-divisible int array

```babble
# skip interpreter-lean: unsupported: 'import'
def par = import("std/parallel")
def dst = array of int (10)
par.forEachChunkMut(dst, 3, fn threadsafe (c: int, ch: mut slice of int): void -> (
    for i in 0..<ch.size() do (ch.at(i) = c * 10 + i)
))
assert(dst.get(0) == 0 and dst.get(3) == 10 and dst.get(8) == 22 and dst.get(9) == 30)
```

## `par.forEachChunkMut` on shared string array

```babble
# skip interpreter-lean: unsupported: 'import'
def par = import("std/parallel")
def tags = array of shared string (5, init: "")
par.forEachChunkMut(tags, 2, fn threadsafe (c: int, ch: mut slice of shared string): void -> (
    for i in 0..<ch.size() do (ch.set(i, "c" + c + ":" + i))
))
assert(tags.get(0) == "c0:0" and tags.get(2) == "c1:0" and tags.get(4) == "c2:0")
```

## Non-escaping local slice SROA in hot loop

```babble
# skip interpreter-lean: unsupported: float literal
def sumWindow = fn (a: array of float, off: int, len: int): float -> (
    def s = a.sliceLen(off, len)
    var acc = 0.0f
    for i in 0..<s.size() do (
        acc += s.get(i)
    )
    acc
)
def arr = (array of float).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f)
assert(sumWindow(arr, 1, 3) == 9.0f)
```

## OOB slice creation and overflow-safe `sliceLen`

```babble
# skip interpreter-lean: unsupported: 'array'
def oob1 = try ((array of int).of(1, 2, 3).slice(2, 1); "ok") catch _ ("oob1")
def oob2 = try ((array of int).of(1, 2, 3).sliceLen(2147483647, 1); "ok") catch _ ("oob2")
assert(oob1 == "oob1" and oob2 == "oob2")
```

## OOB slice indexing and byte width check under SROA

```babble
# skip interpreter-lean: unsupported: type byte
def f1 = fn (a: array of int): string -> (
    def s = a.slice(1, 3)
    try (s.get(2); "ok") catch _ ("oob")
)
def f2 = fn (b: array of byte): string -> (
    def s = b.slice(0, 3)
    try (s.getI32LE(0); "ok") catch _ ("boob")
)
assert(f1((array of int).of(1, 2, 3, 4, 5)) == "oob" and f2(array of byte (8)) == "boob")
```

## BLAS-1 `dot` length mismatch under SROA

```babble
# skip interpreter-lean: unsupported: type float
def f = fn (a: array of float, b: array of float): string -> (
    def sa = a.sliceLen(0, 3)
    def sb = b.sliceLen(0, 4)
    try (sa.dot(sb); "ok") catch _ ("mismatch")
)
assert(f(array of float (4), array of float (4)) == "mismatch")
```

## Reject `unique slice` and `shared slice`

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = fn (s: unique slice of int): int -> (s.size())
```

```diagnostic
error[E0306]: slice of T is always borrowed and cannot be unique or shared: unique slice of int
  --> <input>:1:18
   |
 1 | def bad = fn (s: unique slice of int): int -> (s.size())
   |                  ^^^^^^
```

## Reject storing `slice of T` in a class field

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def Holder = class (
    def s: slice of int
)
```

```diagnostic
error[E0306]: slice of T is always borrowed and cannot be stored in a field or collection: slice of int
  --> <input>:2:12
   |
 2 |     def s: slice of int
   |            ^^^^^^^^^^^^
```

## Reject `mut list of slice of int`

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = fn (xs: mut list of slice of int): int -> (xs.size())
```

```diagnostic
error[E0306]: slice of T is always borrowed and cannot be stored in a collection or array: slice of int
  --> <input>:1:31
   |
 1 | def bad = fn (xs: mut list of slice of int): int -> (xs.size())
   |                               ^^^^^^^^^^^^
```

## Reject mutating a `const slice of float`

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def bad = fn (s: slice of float): void -> (
    s.set(0, 1.0f)
)
```

```diagnostic
error[E0306]: Cannot call mut method set on const borrowed value
  --> <input>:2:5
   |
 2 |     s.set(0, 1.0f)
   |     ^^^^^^^^^^^^^^
```

## Reject `par.forEachChunkMut` aliasing `dst` via captured outer alias

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def par = import("std/parallel")
def race = fn (dst: mut array of float): void -> (
    def alias = dst
    par.forEachChunkMut(dst, 2, fn threadsafe (c: int, chunk: mut slice of float): void -> (
        chunk.set(0, alias.get(0))
    ))
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target dst aliases argument fnthreadsafe(c:int,chunk:mutsliceoffloat):void->(
chunk.set(0,alias.get(0))
)
  --> <input>:4:33
   |
 4 | |     par.forEachChunkMut(dst, 2, fn threadsafe (c: int, chunk: mut slice of float): void -> (
 5 | |         chunk.set(0, alias.get(0))
 6 | |     ))
   | |^
```

## Canonical 4-way IEEE-754 `dot` cancellation on `float`

```babble
# skip interpreter-lean: unsupported: float literal
# 1-way sequential sum gives 4.0f; canonical 4-way ((s0+s1)+(s2+s3)) gives 2.0f
def xs = array of float (8, fn (i) -> (if i == 0 then (33554432.0f) else if i == 1 then (-33554432.0f) else if i < 6 then (1.0f) else (0.0f)))
def ones = array of float (8, fn (i) -> (1.0f))
assert(xs.asSlice().dot(ones.asSlice()) == 2.0f)
```

## Canonical 4-way `dot` across all lengths 0..8

```babble
# skip interpreter-lean: unsupported: float literal
for len in 0..8 do (
    def p = array of float (len, fn (i) -> (float(i + 1)))
    def q = array of float (len, fn (i) -> (2.0f))
    assert(p.asSlice().dot(q.asSlice()) == float(len * (len + 1)))
)
```

## Canonical 4-way `dot` on `double`, `NaN`, and `axpy` mismatch atomicity

```babble
# skip interpreter-lean: unsupported: float literal
def a = array of double (8, fn (i) -> (if i == 0 then (1e16) else if i == 1 then (-1e16) else if i < 6 then (1.0) else (0.0)))
def ones = array of double (8, fn (i) -> (1.0))
assert(a.asSlice().dot(ones.asSlice()) == 2.0)
def nf = array of float (5, fn (i) -> (if i == 4 then (0.0f / 0.0f) else (1.0f)))
assert(nf.asSlice().dot(nf.asSlice()) != nf.asSlice().dot(nf.asSlice()))
```

## `axpy` length mismatch throws without mutating destination

```babble
# skip interpreter-lean: unsupported: float literal
def dst = array of float (3, fn (i) -> (5.0f))
def src = array of float (2, fn (i) -> (1.0f))
var threw = false
try (dst.sliceMut(0, 3).axpy(2.0f, src.asSlice())) catch _ (threw = true)
assert(threw and dst.get(0) == 5.0f and dst.get(2) == 5.0f)
```

## `slice of float` `dot` returns exact `float` (not widened to `double`)

```babble
# skip interpreter-lean: unsupported: float literal
def math = import("std/math")
def a = array of float (4, fn (i) -> (float(i + 1) * 0.13f))
def b = array of float (4, fn (i) -> (float(i + 3) * 0.07f - 0.5f))
def sc: float = a.asSlice().dot(b.asSlice()) * 0.35355338f
assert(math.floatToRawBits(sc) == -1114820112)
```

## Sub-slicing, splitAt, chunksMut, equals, toString, and named copyTo on slices

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(10, 20, 30, 40, 50)
def s = a.sliceMut(0, 5).slice(1, 5)
def (l, r) = s.splitAt(2)
def ch = a.sliceMut(0, 5).chunksMut(2)
def dst = array of int (4)
s.copyTo(dst, dstOff: 1, srcOff: 1, len: 2)
assert(l.equals(a.slice(1, 3)) and r.toString() == "[40, 50]" and ch.size() == 3)
assert(dst.at(0) == 0 and dst.at(1) == 30 and dst.at(2) == 40)
```

## Slices across byte, short, char, long, double, bool, half-float, and ref arrays

```babble
# skip interpreter-lean: unsupported: char literal
def bs = (array of byte).of(byte(1), byte(2)).sliceMut(0, 2); bs.set(1, byte(9))
def ss = (array of short).of(short(1), short(2)).sliceMut(0, 2); ss.set(1, short(8))
def cs = (array of char).of('a', 'b').sliceMut(0, 2); cs.set(1, 'z')
def ls = (array of long).of(1L, 2L).sliceMut(0, 2); ls.set(1, 7L)
assert(bs.get(1) == byte(9) and ss.get(1) == short(8) and cs.get(1) == 'z' and ls.get(1) == 7L)
```

## Slices across double and bool arrays

```babble
# skip interpreter-lean: unsupported: 'array'
def ds = (array of double).of(1.0, 2.0).sliceMut(0, 2); ds.set(1, 3.5); ds.fill(4.0, 0, 1)
def zs = (array of bool).of(false, false).sliceMut(0, 2); zs.set(1, true)
assert(ds.get(0) == 4.0 and ds.get(1) == 3.5 and zs.get(1))
```

## Slices across float16 and bfloat16 arrays

```babble
# skip interpreter-lean: unsupported: 'array'
def hs = (array of float16).of(float16(1.0), float16(2.0)).sliceMut(0, 2); hs.set(0, float16(3.0))
def bfs = (array of bfloat16).of(bfloat16(1.0), bfloat16(2.0)).sliceMut(0, 2); bfs.set(1, bfloat16(4.0))
assert(hs.get(0) == float16(3.0) and bfs.get(1) == bfloat16(4.0))
```

## Byte slice big-endian and little-endian integer and float64 round-trips

```babble
# skip interpreter-lean: unsupported: 'array'
def b = array of byte (16)
def s = b.sliceMut(0, 16)
s.setI16BE(0, -1234)
s.setI16LE(2, 50000)
s.setI64BE(4, 0x0102_0304_0506_0708L)
assert(s.getI16BE(0) == -1234 and s.getU16LE(2) == 50000 and s.getI64BE(4) == 0x0102_0304_0506_0708L)
s.setF64BE(0, -12.5)
assert(s.getF64BE(0) == -12.5)
```

## Bound method references on int slices

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2, 3, 4)
def s = a.sliceMut(0, 4)
(s.set)(1, 20)
def s1 = (s.slice)(1, 3); def s2 = (s.sliceLen)(0, 2)
def (_p, _q) = (s.splitAt)(2); def ch = (s.chunksMut)(2)
def dst = array of int (4); (s.copyTo)(dst); (s.fill)(7, 2, 4)
assert((s.size)() == 4 and (s1.get)(0) == 20 and (s2.toArray)().size() == 2 and ch.size() == 2 and dst.at(1) == 20 and a.at(3) == 7)
```

## Bound method references on float/double BLAS-1 and array slice creation

```babble
# skip interpreter-lean: unsupported: float literal
def fa = (array of float).of(1.0f, 2.0f); def fb = (array of float).of(3.0f, 4.0f)
def s1 = (fa.asSlice)(); def s2 = (fb.sliceMut)(0, 2)
def dotV = (s1.dot)(s2); (s2.scale)(2.0f); (s2.axpy)(1.0f, s1)
def da = (array of double).of(2.0, 3.0); def ds = (da.sliceLenMut)(0, 2)
(ds.scale)(2.0)
assert(dotV == 11.0f and fb.at(0) == 7.0f and da.at(0) == 4.0)
```

## Bound method references on byte slice LE and BE binary ops

```babble
# skip interpreter-lean: unsupported: 'array'
def b = array of byte (16); def s = b.sliceMut(0, 16)
(s.setI16LE)(0, -10); (s.setI16BE)(2, 20); (s.setI32LE)(4, 300); (s.setI32BE)(8, 400)
assert((s.getU8)(0) == 246 and (s.getI16LE)(0) == -10 and (s.getI16BE)(2) == 20)
assert((s.getU16LE)(0) == 65526 and (s.getU16BE)(2) == 20 and (s.getI32LE)(4) == 300 and (s.getI32BE)(8) == 400)
```

## Bound method references on byte slice 64-bit and float binary ops

```babble
# skip interpreter-lean: unsupported: float literal
def b = array of byte (16); def s = b.sliceMut(0, 16)
(s.setI64LE)(0, 123456L); (s.setI64BE)(8, -98765L)
assert((s.getI64LE)(0) == 123456L and (s.getI64BE)(8) == -98765L)
(s.setF32LE)(0, 1.5f); (s.setF32BE)(4, -2.5f); (s.setF64LE)(8, 3.25)
assert((s.getF32LE)(0) == 1.5f and (s.getF32BE)(4) == -2.5f and (s.getF64LE)(8) == 3.25)
(s.setF64BE)(0, -4.5); assert((s.getF64BE)(0) == -4.5)
```

## Bound method references on array bulk and byte-binary ops

```babble
# skip interpreter-lean: unsupported: 'array'
def a = array of int (4)
(a.fill)(5); (a.fill)(9, 1, 3)
def cp = (a.copyOf)(2); def dst = array of int (4); (a.copyTo)(dst, 1, 0, 2)
def (_x, _y) = (a.splitAt)(2); def ch = (a.chunksMut)(2)
def bb = array of byte (8); (bb.setI16LE)(0, 7); (bb.setI32BE)(2, 99)
assert(cp.size() == 2 and dst.at(2) == 9 and ch.size() == 2 and (bb.getU8)(0) == 7 and (bb.getI32BE)(2) == 99)
```

## Slice equality across primitive and reference types

```babble
# skip interpreter-lean: unsupported: float literal
assert((array of byte).of(byte(1), byte(2)).asSlice() == (array of byte).of(byte(1), byte(2)).asSlice())
assert((array of short).of(short(1)).asSlice() == (array of short).of(short(1)).asSlice())
assert((array of long).of(1L).asSlice() == (array of long).of(1L).asSlice())
assert((array of float).of(1.0f).asSlice() == (array of float).of(1.0f).asSlice())
```

## Slice equality across double, char, bool, string and named copyTo

```babble
# skip interpreter-lean: unsupported: char literal
assert((array of double).of(1.0).asSlice() == (array of double).of(1.0).asSlice())
assert((array of char).of('a').asSlice() == (array of char).of('a').asSlice())
assert((array of bool).of(true).asSlice() == (array of bool).of(true).asSlice())
def s = (array of int).of(1, 2, 3).asSlice(); def d = array of int (3); s.copyTo(d, len: 2)
assert(d.at(0) == 1 and d.at(1) == 2 and d.at(2) == 0)
```

## Slices of mutable reference elements and named fill

```babble
# skip interpreter-lean: unsupported: 'array'
def Box = class (var v: int) ()
def a = (array of mut shared Box).of(Box(1), Box(2))
def s = a.sliceMut(0, 2)
def b = Box(9)
s.set(0, b)
s.fill(value: b, start: 1, end: 2)
def dst = (array of mut shared Box).of(Box(0), Box(0))
s.copyTo(dst)
assert(dst.at(0).v == 9 and dst.at(1).v == 9)
```

## Local slice SROA across byte binary ops, reference arrays, and sub-slices

```babble
# skip interpreter-lean: unsupported: 'array'
def run = fn (n: int): int -> (
    def b = array of byte (16)
    def sb = b.sliceMut(0, 16)
    sb.setI16LE(0, 10); sb.setI16BE(2, 20); sb.setI32BE(4, 30); sb.setI64BE(8, 40L)
    def sub = sb.sliceLen(0, 8)
    def ss = (array of string).of("a", "b").slice(0, 2)
    sub.getU8(0) + sb.getI16BE(2) + sb.getI32BE(4) + int(sb.getI64BE(8)) + ss.size() + n
)
assert(run(1) == 103)
```

## Slice diagnostics for length, unknown member, and BLAS-1 on int slice

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def s = (array of int).of(1, 2).asSlice()
def _a = s.length
```

```diagnostic
error[E0201]: No such name in slice of int: length (use size())
  --> <input>:2:10
   |
 2 | def _a = s.length
   |          ^^^^^^^^
```

## Slice rejects BLAS-1 dot, scale, and axpy on non-float slice

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def s = (array of int).of(1, 2).sliceMut(0, 2)
def _d = s.dot(s)
s.scale(2)
s.axpy(2, s)
```

```diagnostic
error[E0201]: No such name in slice of int: dot
  --> <input>:2:10
   |
 2 | def _d = s.dot(s)
   |          ^^^^^

error[E0201]: No such name in slice of int: scale
  --> <input>:3:1
   |
 3 | s.scale(2)
   | ^^^^^^^

error[E0201]: No such name in slice of int: axpy
  --> <input>:4:1
   |
 4 | s.axpy(2, s)
   | ^^^^^^
```

## Collection copy on list, set, and map

```babble
# skip interpreter-lean: unsupported: 'list'
def l = list(1, 2); def lc = l.copy(); lc.add(3)
def st = set(1, 2); def sc = st.copy(); sc.add(3)
def mp = map(entry("a", 1)); def mc = mp.copy(); mc.put("b", 2)
assert(l.size() == 2 and lc.size() == 3 and st.size() == 2 and sc.size() == 3 and mp.size() == 1 and mc.size() == 2)
```

## Array bulk named fill and copyTo with mutable elements

```babble
# skip interpreter-lean: unsupported: 'array'
def Box = class (var v: int) ()
def a = (array of mut shared Box).of(Box(1), Box(2))
def b = Box(7)
a.fill(value: b, start: 0, end: 2)
def dst = (array of mut shared Box).of(Box(0), Box(0))
a.copyTo(dst: dst, dstOff: 0, srcOff: 0, len: 2)
assert(dst.at(0).v == 7 and dst.at(1).v == 7)
```

## Safe navigation on slice and strict `copyOf` with 0 and 1 args

```babble
# skip interpreter-lean: unsupported: 'array'
def Box = class (def x: int) ()
def a: (array of int)? = (array of int).of(1, 2, 3)
def s = a?.slice(0, 2)
def bs = (array of Box).of(Box(1), Box(2))
def c0 = bs.copyOf(); def c1 = bs.copyOf(1)
assert(s != null and s.size() == 2 and c0.size() == 2 and c1.size() == 1)
```

## Slice inequality, empty chunks, and bounds errors across ops

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2); def b = (array of int).of(1, 3); def s = a.asSlice(); def t = s
assert(s == t and s != b.asSlice() and s != a.slice(0, 1) and a.sliceMut(0, 0).chunksMut(2).size() == 0)
var e = 0
try (a.slice(-1, 1)) catch _ (e += 1); try (a.slice(2, 1)) catch _ (e += 1)
try (a.sliceLen(-1, 1)) catch _ (e += 1); try (a.sliceLen(0, -1)) catch _ (e += 1)
assert(e == 4)
```

## Slice `splitAt`, `chunksMut`, `get`, and `copyTo` runtime bounds errors

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2); def s = a.sliceMut(0, 2); def d = array of int (2); var errs = 0
try (s.splitAt(-1)) catch _ (errs += 1); try (s.splitAt(9)) catch _ (errs += 1)
try (s.chunksMut(0)) catch _ (errs += 1); try (s.get(-1)) catch _ (errs += 1)
try (s.copyTo(d, 0, 0, -1)) catch _ (errs += 1)
assert(errs == 5)
```

## Double slice `dot` and `axpy` length mismatch runtime errors

```babble
# skip interpreter-lean: unsupported: 'array'
def da = (array of double).of(1.0, 2.0).sliceMut(0, 2); def db = (array of double).of(1.0).asSlice()
var errs = 0
try (da.dot(db)) catch _ (errs += 1)
try (da.axpy(1.0, db)) catch _ (errs += 1)
assert(errs == 2)
```

## Bound slice method references covering remaining arities and Object methods

```babble
# skip interpreter-lean: unsupported: 'array'
def a = (array of int).of(1, 2, 3, 4); def s = a.sliceMut(0, 4); def d = array of int (4)
def s0 = (a.asSlice)(); def s1 = (s.slice)(0, 4); def s2 = (a.sliceLen)(1, 2)
(s.fill)(5); (s.fill)(8, 2); (s.copyTo)(d, 0); (s.copyTo)(d, 0, 0); (s.copyTo)(d, 0, 0, 4)
assert((s0.equals)(s1) and (s.hashCode)() != 0 and (s.toString)() == "[5, 5, 8, 8]" and s2.size() == 2)
```

## Bound double slice `dot` and `axpy` method references

```babble
# skip interpreter-lean: unsupported: 'array'
def da = (array of double).of(1.0, 2.0).sliceMut(0, 2)
def db = (array of double).of(1.0, 2.0).asSlice()
assert((da.dot)(db) == 5.0)
(da.axpy)(2.0, db)
assert(da.get(0) == 3.0)
```

## Byte array out-of-bounds LE/BE reads throw across all widths

```babble
# skip interpreter-lean: unsupported: 'array'
def b = array of byte (1); var n = 0
try (b.getI16LE(0)) catch _ (n += 1); try (b.getI16BE(0)) catch _ (n += 1)
try (b.getU16LE(0)) catch _ (n += 1); try (b.getU16BE(0)) catch _ (n += 1)
try (b.getI32LE(0)) catch _ (n += 1); try (b.getI32BE(0)) catch _ (n += 1)
try (b.getI64LE(0)) catch _ (n += 1); try (b.getI64BE(0)) catch _ (n += 1)
assert(n == 8)
```

## Byte array out-of-bounds LE/BE writes and negative offsets throw

```babble
# skip interpreter-lean: unsupported: 'array'
def b = array of byte (1); var n = 0
try (b.setI16LE(0, 1)) catch _ (n += 1); try (b.setI16BE(0, 1)) catch _ (n += 1)
try (b.setI32LE(0, 1)) catch _ (n += 1); try (b.setI32BE(0, 1)) catch _ (n += 1)
try (b.setI64LE(0, 1L)) catch _ (n += 1); try (b.setI64BE(0, 1L)) catch _ (n += 1)
try (b.getI16LE(-1)) catch _ (n += 1); try (b.getI64BE(-1)) catch _ (n += 1)
assert(n == 8)
```

## Array bulk `copyOf`, `copyTo`, and `fill` across byte, short, and char

```babble
# skip interpreter-lean: unsupported: char literal
def b = array of byte (3); b.fill(byte(1), 0, 2); def bc = b.copyOf(2); b.copyTo(bc, 0, 0, 2)
def sh = array of short (3); sh.fill(short(2), 0, 2); def sc = sh.copyOf(2); sh.copyTo(sc, 0, 0, 2)
def ch = array of char (3); ch.fill('x', 0, 2); def cc = ch.copyOf(2); ch.copyTo(cc, 0, 0, 2)
assert(bc.at(0) == byte(1) and sc.at(0) == short(2) and cc.at(0) == 'x')
```

## Array bulk `copyOf`, `copyTo`, and `fill` across long, float, and double

```babble
# skip interpreter-lean: unsupported: float literal
def l = array of long (3); l.fill(4L, 0, 2); def lc = l.copyOf(2); l.copyTo(lc, 0, 0, 2)
def f = array of float (3); f.fill(1.5f, 0, 2); def fc = f.copyOf(2); f.copyTo(fc, 0, 0, 2)
def d = array of double (3); d.fill(2.5, 0, 2); def dc = d.copyOf(2); d.copyTo(dc, 0, 0, 2)
assert(lc.at(0) == 4L and fc.at(0) == 1.5f and dc.at(0) == 2.5)
```

## Array bulk `copyOf`, `copyTo`, and `fill` across bool and half-floats

```babble
# skip interpreter-lean: unsupported: 'array'
def z = array of bool (3); z.fill(true, 0, 2); def zc = z.copyOf(2); z.copyTo(zc, 0, 0, 2)
def h = (array of float16).of(float16(1.0)).copyOf(2)
def bf = (array of bfloat16).of(bfloat16(1.0)).copyOf(2)
assert(zc.at(0) and h.at(1) == float16(0.0) and bf.at(1) == bfloat16(0.0))
```

## Array creation diagnostics for named size, invalid init fn, and unique element

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (var v: int) ()
def _a = array of int (size: 4)
def _b = array of int (4, fn (): int -> (1))
def _c = array of int (4, fn (s: string): int -> (s.length()))
def _d = array of int (4, fn (i: int, j: int): int -> (i + j))
def _e = array of mut unique Box (2, Box(1))
```

```diagnostic
error[E0220]: No such parameter: size
  --> <input>:2:10
   |
 2 | def _a = array of int (size: 4)
   |          ^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Type error: expected fn (int): T for array initializer, got (): int
  --> <input>:3:27
   |
 3 | def _b = array of int (4, fn (): int -> (1))
   |                           ^^^^^^^^^^^^^^^^^

error[E0220]: Type error: array initializer parameter must accept int, got string
  --> <input>:4:27
   |
 4 | def _c = array of int (4, fn (s: string): int -> (s.length()))
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Type error: expected fn (int): T for array initializer, got (i: int, j: int): int
  --> <input>:5:27
   |
 5 | def _d = array of int (4, fn (i: int, j: int): int -> (i + j))
   |                           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0312]: Stored position cannot be unique: Box
  --> <input>:6:30
   |
 6 | def _e = array of mut unique Box (2, Box(1))
   |                              ^^^

error[E0232]: Type error: expected fn (int): T for array initializer, got Box
  --> <input>:6:38
   |
 6 | def _e = array of mut unique Box (2, Box(1))
   |                                      ^^^^^^
```

## Scalar, slice, and byte array unknown member diagnostics

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def _a = float.wrap(1)
def _b = int.bogus(1)
def _c = short(1).bogus()
def _d = (array of int).of(1).asSlice().bogus()
def _e = (array of byte).of(byte(1)).bogus()
```

```diagnostic
error[E0212]: Not a scope: float
  --> <input>:1:10
   |
 1 | def _a = float.wrap(1)
   |          ^^^^^^^^^^

error[E0212]: Not a scope: int
  --> <input>:2:10
   |
 2 | def _b = int.bogus(1)
   |          ^^^^^^^^^

error[E0212]: Not a scope: short(1)
  --> <input>:3:10
   |
 3 | def _c = short(1).bogus()
   |          ^^^^^^^^^^^^^^

error[E0201]: No such name in slice of int: bogus
  --> <input>:4:10
   |
 4 | def _d = (array of int).of(1).asSlice().bogus()
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: No such name in array of byte: bogus
  --> <input>:5:10
   |
 5 | def _e = (array of byte).of(byte(1)).bogus()
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Parallel branch diagnostics for reassigned capture and conflicting mutations

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (var v: int) ()
var n = 0
n = 1
def b = Box(0)
parallel (def _r1 = n + b.v; b.v = 2)
```

```diagnostic
error[E0303]: Parallel branch must be threadsafe: captures mutable variable 'n'
  --> <input>:5:21
   |
 5 | parallel (def _r1 = n + b.v; b.v = 2)
   |                     ^^^^^^^

error[E0303]: Parallel branch must be threadsafe: mutates outer variable 'b' without move
  --> <input>:5:30
   |
 5 | parallel (def _r1 = n + b.v; b.v = 2)
   |                              ^^^^^^^
```

## Parallel branch inside mut method with scoped const borrowed `this`

```babble
# skip interpreter-lean: unsupported: 'parallel'
def Counter = class (def a: int, var b: int) (
    def readBoth = fn mut volatile (): int -> (
        parallel (
            def x = this.a + 1
            def y = this.b + 2
        ) then (x + y)
    )
)
def c = Counter(3, 4)
assert(c.readBoth() == 10)
```

## Slice reference equality, cross-type inequality, and null element hashCode

```babble
# skip interpreter-lean: unsupported: 'array'
def sa = (array of string).of("a", "b").asSlice()
def sb = (array of string).of("a", "b").asSlice()
def sc = (array of string).of("a", "c").asSlice()
def sn = (array of string?).of(null, "a").asSlice()
assert(sa == sb and sa != sc and not sa.equals("x") and not sa.equals((array of int).of(1, 2).asSlice()) and sn.hashCode() != 0)
```

## Slice `end > bound` and negative byte-offset runtime errors

```babble
# skip interpreter-lean: unsupported: 'array'
var e = 0
try ((array of int).of(1).slice(0, 5)) catch _ (e += 1)
try ((array of byte).of(byte(1)).asSlice().getU16LE(-1)) catch _ (e += 1)
assert(e == 2)
```

## Untyped array factory with `init:` widening and fn initializer

```babble
# skip interpreter-lean: unsupported: 'array'
def ad: array of double = array(2, init: 1)
def af = array(2, fn (i: int): int -> (i + 1))
def adf: array of double = array(2, fn (i: int): int -> (i))
assert(ad.at(1) == 1.0 and af.at(1) == 2 and adf.at(1) == 1.0)
```

## Untyped array factory with optional/rest and overloaded initializer functions

```babble
# skip interpreter-lean: unsupported: 'array'
def opt = array(2, fn (i: int = 0, _r: int...): int -> (i))
def ov = overload (fn (s: string): int -> (s.length()), fn (i: int): int -> (i * 2))
def aov = array(2, ov)
assert(opt.at(1) == 1 and aov.at(1) == 2)
```

## Array factory diagnostics for named size, unknown param, unique init, generic, and bad fn

```babble
# skip babblebabble: expects a front-end error
# skip interpreter-lean: expects a compile-time diagnostic
def Box = class (var v: int) ()
def _a = array(size: 2, init: 0)
def _b = array(2, bogus: 0)
def _c = array of mut unique Box (2, init: Box(1))
def _d = array(2, 42)
def g1 = fn of (T) (x: T): any -> (array(2, init: x))
def g2 = fn of (T) (x: T): any -> (array(2, fn (_i: int): T -> (x)))
```

```diagnostic
error[E0220]: No such parameter: size
  --> <input>:2:10
   |
 2 | def _a = array(size: 2, init: 0)
   |          ^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: No such parameter: bogus
  --> <input>:3:10
   |
 3 | def _b = array(2, bogus: 0)
   |          ^^^^^^^^^^^^^^^^^^

error[E0312]: Stored position cannot be unique: Box
  --> <input>:4:30
   |
 4 | def _c = array of mut unique Box (2, init: Box(1))
   |                              ^^^

error[E0232]: Type error: expected fn (int): T for array initializer, got int
  --> <input>:5:19
   |
 5 | def _d = array(2, 42)
   |                   ^^

error[E0232]: Generic array creation: array of T
  --> <input>:6:36
   |
 6 | def g1 = fn of (T) (x: T): any -> (array(2, init: x))
   |                                    ^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter x escapes via call to array: mark parameter as shared x
  --> <input>:6:51
   |
 6 | def g1 = fn of (T) (x: T): any -> (array(2, init: x))
   |                                                   ^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:51
   |
 6 | def g1 = fn of (T) (x: T): any -> (array(2, init: x))
   |                                                   ^

error[E0302]: Function g2 violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:7:10
   |
 7 | def g2 = fn of (T) (x: T): any -> (array(2, fn (_i: int): T -> (x)))
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Generic array creation: array of T
  --> <input>:7:36
   |
 7 | def g2 = fn of (T) (x: T): any -> (array(2, fn (_i: int): T -> (x)))
   |                                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:7:45
   |
 7 | def g2 = fn of (T) (x: T): any -> (array(2, fn (_i: int): T -> (x)))
   |                                             ^^^^^^^^^^^^^^^^^^^^^^
```

## Array `init:` with mutable element, string `.copy()` error, and `Closer` prelude check

```babble
# skip interpreter-lean: unsupported: 'array'
def Box = class (var v: int) ()
def arr = array of mut shared Box (2, init: Box(5))
def C = class () implements Closer (def close = fn (): void -> ())
def x: any = C()
assert(arr.at(0).v == 5 and arr.at(1).v == 5 and (x is Closer))
```

## Parallel nested capture, escaped local, and const class `this`

```babble
# skip interpreter-lean: unsupported: 'parallel'
def Imm = class (def a: int, def b: int) (
    def sum = fn (): int -> (parallel (def x = this.a; def y = this.b) then (x + y))
)
def v = 10
def res = parallel (
    def r1 = parallel (def p = v + 1; def q = v + 2) then (p + q)
    def r2 = Imm(3, 4).sum()
) then (r1 + r2)
assert(res == 30)
```
