# `SpinPool`, parallel `java.base` tensor kernels, and shared `fastExpFloat` (`BIP076-P2`)

Exercises `fastExpFloat` edge cases and strict-`exp` boundaries across contiguous and strided
`float` vs `double` tensors, nested `std/parallel` (`SpinPool` + `ForkJoinPool` fallback),
and parallel `float32` tensor elementwise, broadcast, fused, and reduction kernels.

## Shared fastExpFloat two-step scaling and infinity/NaN edge cases

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def m = (tensor of (float, 2, 3)).of(-2.5f, -0.5f, 0.0f, 0.5f, 2.5f, -88.5f)
def mt = m.transpose(0, 1)
assert(m.silu() == mt.silu().transpose(0, 1))
assert(m.sigmoid() == mt.sigmoid().transpose(0, 1))
assert(m.gelu() == mt.gelu().transpose(0, 1))
assert(m.tanh() == mt.tanh().transpose(0, 1))
```

## Shared fastTanhFloat edge cases and strict double tanh

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def t = tensor.of(0.0f, -0.0f, -88.5f, 88.5f, 1.0f / 0.0f, -1.0f / 0.0f, 0.0f / 0.0f)
def th = t.tanh()
assert(th.get(0) == 0.0f and th.get(2) == -1.0f and th.get(3) == 1.0f)
assert(th.get(4) == 1.0f and th.get(5) == -1.0f and th.get(6) != th.get(6))
def dt = (tensor of (double, 2)).of(0.0, 1.0).tanh()
assert(dt.get(0) == 0.0 and dt.get(1) > 0.761594 and dt.get(1) < 0.761595)
```

## Fused float32 tanh matches unfused bit-for-bit

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def f = fn (x: tensor of (float, 4)): tensor of (float, 4) -> ((x * 0.5f).tanh() * 2.0f)
def fin = tensor.of(-3.0f, -0.5f, 0.5f, 3.0f)
assert(f(fin) == (fin * 0.5f).tanh() * 2.0f)
```

## Strict exp and double tensor boundaries

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def fe = tensor.of(0.0f, 1.0f, 88.5f).exp()
def de = (tensor of (double, 2)).of(0.0, 1.0).silu()
assert(fe.get(0) == 1.0f and fe.get(1) > 2.718f and fe.get(2) > 1.0e38f and de.get(1) > 0.731)
```

## Nested std/parallel backed by SpinPool with ForkJoinPool fallback

```babble
# skip interpreter-lean: unsupported: 'parallel'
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
# skip interpreter-lean: unsupported: 'parallel'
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
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def a: tensor of (float, dyn, dyn) = (tensor of (float, 256, 256)).full(2.0f)
def b: tensor of (float, dyn, dyn) = (tensor of (float, 256, 256)).full(3.0f)
def rv: tensor of (float, dyn, dyn) = (tensor of (float, 1, 256)).full(1.5f)
def cv: tensor of (float, dyn, dyn) = (tensor of (float, 256, 1)).full(0.5f)
def s2d = ((a + b) + rv) * cv
assert(int(s2d.get(200, 200) * 10.0f) == 32)
```

## Parallel float32 fused silu*up

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def a = (tensor of (float, 256, 256)).full(2.0f)
def b = (tensor of (float, 256, 256)).full(3.0f)
def g = a.silu() * b
assert(int(g.get(10, 10) * 10.0f) == 52)
```

## Parallel float32 axis-0 reductions

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
# skip interpreter-lean: unsupported: tensor
def a = (tensor of (float, 256, 256)).full(2.0f)
def axSum = a.sum(0, false)
def axMean = a.mean(0, true)
assert(axSum.get(0) == 512.0f and axSum.get(255) == 512.0f and axMean.get(0, 0) == 2.0f)
```

## std/parallel empty, single-element, and multi-worker failure

```babble
# skip interpreter-lean: unsupported: 'parallel'
def par = import("std/parallel")
assert(par.map(array of int(0), fn (i: int): int -> (i)).size() == 0)
assert(par.map(0..<1, fn (i: int): int -> (i + 9)).get(0) == 9)
def err = try (
    par.map(0..<32, fn (i: int): int -> (if i == 0 or i == 15 then (throw exception("fail")) else (i)))
    "ok"
) catch e: exception (e.getMessage())
assert(err == "fail")
```

## std/parallel inside structured parallel branches

```babble
# skip interpreter-lean: unsupported: 'parallel'
def par = import("std/parallel")
def add = fn associative (x: int, y: int): int -> (x + y)
def p = parallel (
    def a = par.reduce(0..<16, 0, fn (i: int): int -> (i), add)
    def b = par.reduce(0..<8, 0, fn (i: int): int -> (i), add)
) then (a + b)
assert(p == 148)
```

## Interpreter bfloat16 array allocation parity

```babble
# skip interpreter-lean: unsupported: float16 and bfloat16 scalars
def bf = (array of bfloat16)(3)
bf.set(0, 1.5bf16)
assert(bf.size() == 3 and bf.get(0) == 1.5bf16)
```

## CoreCollections sortedset and sortedmap with Babble Comparable class

```babble
# skip interpreter-lean: unsupported: 'class'
def K = class (def n: int) implements Comparable of K (def compareTo = fn (o: K): int -> (this.n - o.n))
def s1 = sortedset(K(3), K(1))
def s2 = sortedset(from: list(K(4), K(2)))
def s3 = sortedset(from: s1)
def m1 = sortedmap(entry(K(2), "b"), entry(K(1), "a"))
def m2 = sortedmap(from: map(entry(K(3), "c")))
assert(s1.size() + s2.size() + s3.size() + m1.size() + m2.size() == 9)
```

## Float16 and BFloat16 subnormal, infinity, and NaN conversions

```babble
# skip interpreter-lean: unsupported: float16 and bfloat16 scalars
def pInf = 1.0 / 0.0; def nanV = 0.0 / 0.0
def h1 = float16(pInf); def h2 = float16(nanV); def h3 = float16(1.0e-320); def h4 = float16(6.0e-8)
def b1 = bfloat16(pInf); def b2 = bfloat16(nanV); def b3 = bfloat16(1.0e-320)
assert(h1 == float16(pInf) and not (h2 == 0.0f16) and h3 == 0.0f16 and h4 >= 0.0f16)
assert(b1 == bfloat16(pInf) and not (b2 == 0.0bf16) and b3 == 0.0bf16)
```

## Float16 and BFloat16 array membership

```babble
# skip interpreter-lean: unsupported: float16 and bfloat16 scalars
def ha = (array of float16)(3); for i in 0..<3 do (ha.set(i, 1.5f16))
def ba = (array of bfloat16)(3); for i in 0..<3 do (ba.set(i, 2.5bf16))
assert(1.5f16 in ha and not (0.0f16 in ha) and 2.5bf16 in ba and not (0.0bf16 in ba))
```

## Little-endian 64-bit write and OOB fallback parity

```babble
# babble large="8-byte little-endian write fusion requires 8 byte-store statements"
# skip interpreter-lean: unsupported: 'array'
def set64 = fn (a: mut array of byte, o: int, v: long) -> (
    a.set(o, byte(v & 0xFFL)); a.set(o + 1, byte((v >>> 8) & 0xFFL)); a.set(o + 2, byte((v >>> 16) & 0xFFL)); a.set(o + 3, byte((v >>> 24) & 0xFFL))
    a.set(o + 4, byte((v >>> 32) & 0xFFL)); a.set(o + 5, byte((v >>> 40) & 0xFFL)); a.set(o + 6, byte((v >>> 48) & 0xFFL)); a.set(o + 7, byte((v >>> 56) & 0xFFL))
)
def b = array of byte(16); set64(b, 0, 0x0102030405060708L)
assert(b.get(0) == byte(8) and b.get(7) == byte(1) and try (set64(b, 12, 1L); false) catch _ (true))
```

## Little-endian 64-bit read and OOB fallback parity

```babble
# babble large="8-byte little-endian read fusion requires 8 byte-load terms"
# skip interpreter-lean: unsupported: 'array'
def get64 = fn (a: array of byte, o: int): long -> (
    def lo = (long(a.get(o)) & 0xFFL) | ((long(a.get(o + 1)) & 0xFFL) << 8) | ((long(a.get(o + 2)) & 0xFFL) << 16) | ((long(a.get(o + 3)) & 0xFFL) << 24)
    def hi = (long(a.get(o + 4)) & 0xFFL) | ((long(a.get(o + 5)) & 0xFFL) << 8) | ((long(a.get(o + 6)) & 0xFFL) << 16) | ((long(a.get(o + 7)) & 0xFFL) << 24)
    lo | (hi << 32)
)
def b = array of byte(8); b.set(0, byte(7)); b.set(7, byte(1))
assert(get64(b, 0) == 0x0100000000000007L and try (get64(b, 4); false) catch _ (true))
```

## ArraySupport copyForward byte overlap and zero-length parity

```babble
# skip interpreter-lean: unsupported: 'array'
def cp = fn (a: mut array of byte, d0: int, s0: int, n: int) -> (for i in 0..<n do (a.set(d0 + i, a.get(s0 + i))))
def b = array of byte(5); b.set(0, byte(7)); cp(b, 1, 0, 3); cp(b, 0, 0, 0)
assert(b.get(3) == byte(7))
```

## ArraySupport copyForward int overlap and zero-length parity

```babble
# skip interpreter-lean: unsupported: 'array'
def cp = fn (a: mut array of int, d0: int, s0: int, n: int) -> (for i in 0..<n do (a.set(d0 + i, a.get(s0 + i))))
def a = array of int(5); a.set(0, 9); cp(a, 1, 0, 3); cp(a, 0, 0, 0)
assert(a.get(3) == 9)
```

## ArraySupport copyForwardAny long overlap and zero-length parity

```babble
# skip interpreter-lean: unsupported: 'array'
def cp = fn (a: mut array of long, d0: int, s0: int, n: int) -> (for i in 0..<n do (a.set(d0 + i, a.get(s0 + i))))
def lg = array of long(5); lg.set(0, 4L); cp(lg, 1, 0, 3); cp(lg, 0, 0, 0)
assert(lg.get(3) == 4L)
```

## ArraySupport fillAny non-null, null, and zero-length parity

```babble
# skip interpreter-lean: unsupported: 'array'
def fl = fn (a: mut array of string?, off: int, n: int, v: string?) -> (for i in 0..<n do (a.set(off + i, v)))
def sa = array of string?(4); fl(sa, 0, 2, "x"); fl(sa, 2, 2, null); fl(sa, 0, 0, "y")
assert(sa.get(1) == "x" and sa.get(3) == null)
```

## ArraySupport bulk byte and int fill zero-length and OOB parity

```babble
# skip interpreter-lean: unsupported: 'array'
def fb = fn (a: mut array of byte, o: int, n: int) -> (for i in 0..<n do (a.set(o + i, byte(1))))
def fi = fn (a: mut array of int, o: int, n: int) -> (for i in 0..<n do (a.set(o + i, 1)))
def b = array of byte(3); def ia = array of int(3); fb(b, 0, 0); fi(ia, 0, 0)
assert(try (fb(b, -1, 2); false) catch _ (true) and try (fi(ia, 2, 2); false) catch _ (true))
```

## ArraySupport bulk long fill zero-length and OOB parity

```babble
# skip interpreter-lean: unsupported: 'array'
def fl = fn (a: mut array of long, o: int, n: int) -> (for i in 0..<n do (a.set(o + i, 1L)))
def la = array of long(3); fl(la, 0, 0); fl(la, 0, 2)
assert(la.get(1) == 1L and try (fl(la, -1, 2); false) catch _ (true) and try (fl(la, 2, 2); false) catch _ (true))
```

## ArraySupport bulk byte copyForward OOB parity

```babble
# skip interpreter-lean: unsupported: 'array'
def cb = fn (a: mut array of byte, d: int, s: int, n: int) -> (for i in 0..<n do (a.set(d + i, a.get(s + i))))
def b = array of byte(3)
assert(try (cb(b, -1, 0, 2); false) catch _ (true) and try (cb(b, 2, 0, 2); false) catch _ (true) and try (cb(b, 0, 2, 2); false) catch _ (true))
```

## ArraySupport bulk int and long copyForward OOB parity

```babble
# skip interpreter-lean: unsupported: 'array'
def ci = fn (a: mut array of int, d: int, s: int, n: int) -> (for i in 0..<n do (a.set(d + i, a.get(s + i))))
def cl = fn (a: mut array of long, d: int, s: int, n: int) -> (for i in 0..<n do (a.set(d + i, a.get(s + i))))
def ia = array of int(3); def la = array of long(3)
assert(try (ci(ia, 0, -1, 2); false) catch _ (true) and try (cl(la, 0, 2, 2); false) catch _ (true))
```
