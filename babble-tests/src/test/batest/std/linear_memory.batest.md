# WebAssembly Hybrid Linear Memory, SIMD & Arena Acceleration (`BIP089`)

```skip
interpreter-lean: unsupported: module std/sys and tensors
```

```babble
# babble preamble
def sys = import("std/sys")
```

## LinearMemoryBuffer LE reads and writes (`BIP089-D6`)

```babble
def a = sys.LinearAllocator()
def b = a.allocLinear(64)
assert(b.size() == 64 and b.isAlive() and b.getByte(0) == byte(0) and b.getI64LE(56) == 0L)
b.setI16LE(1, 0xBEEF); assert(b.getI16LE(1) == 0xBEEF)
b.setI32LE(3, 0x12345678); assert(b.getI32LE(3) == 0x12345678)
b.setI64LE(9, 0x0102030405060708L); assert(b.getI64LE(9) == 0x0102030405060708L)
a.freeLinear(move(b))
```

## LinearMemoryBuffer fill and overlapping copyWithin (`BIP089-D6`)

```babble
def alloc = sys.LinearAllocator()
def buf = alloc.allocLinear(64)
buf.fill(20, 8, byte(42))
assert(buf.getByte(20) == byte(42) and buf.getByte(27) == byte(42))
buf.copyWithin(24, 20, 8)
assert(buf.getByte(24) == byte(42) and buf.getByte(31) == byte(42))
assert(buf.getByte(32) == byte(0))
alloc.freeLinear(move(buf))
```

## LinearMemoryBuffer realloc preserves prefix and zeros tail (`BIP089-D6`)

```babble
def a = sys.LinearAllocator()
def b = a.allocLinear(32); b.setI32LE(3, 0x12345678)
def g = a.reallocLinear(move(b), 200)
assert(g.size() == 200 and g.getI32LE(3) == 0x12345678 and g.getByte(199) == byte(0))
a.freeLinear(move(g))
```

## LinearMemoryBuffer copyFrom and copyTo GC byte arrays (`BIP089-D6`)

```babble
def a = sys.LinearAllocator()
def g = a.allocLinear(128)
def s = array of byte (32); def d = array of byte (32)
for i in 0..<32 do (s.at(i) = byte.wrap(i * 3 + 7))
g.copyFrom(80, s, 0, 32); g.copyTo(80, d, 0, 32)
for i in 0..<32 do (assert(d.get(i) == s.get(i)))
a.freeLinear(move(g))
```

## LinearMemoryBuffer LE off-by-one boundary traps (`BIP089-D7`)

```babble
def alloc = sys.LinearAllocator()
def buf = alloc.allocLinear(16)
buf.setI32LE(12, 77)
assert(buf.getI32LE(12) == 77)
var oob32 = false
try (buf.getI32LE(13)) catch _ (oob32 = true)
assert(oob32)
var oob64 = false
try (buf.getI64LE(9)) catch _ (oob64 = true)
assert(oob64)
alloc.freeLinear(move(buf))
```

## LinearMemoryBuffer use-after-free and double-free traps (`BIP089-D7`)

```babble
def alloc = sys.LinearAllocator()
def buf = alloc.allocLinear(16)
buf.release()
assert(not buf.isAlive())
var uaf = false
try (buf.getByte(0)) catch _ (uaf = true)
assert(uaf)
var dbl = false
try (buf.release()) catch _ (dbl = true)
assert(dbl)
```

## LinearBumpArena aligned allocation, reset, and release (`BIP089-D6`)

```babble
def a = sys.LinearAllocator()
def ar = sys.LinearBumpArena(a.allocLinear(256))
def o1 = ar.allocOffset(5, 16); def o2 = ar.allocOffset(12, 16)
assert(ar.capacity() == 256 and o1 == 0 and o2 == 16 and ar.used() == 28 and ar.remaining() == 228)
ar.setI64LE(o2, 9876543210123L); assert(ar.getI64LE(o2) == 9876543210123L)
ar.reset(); assert(ar.used() == 0); ar.release()
```

## LinearBumpArena byte/LE/fill/copyWithin and exhaustion traps (`BIP089-D6`)

```babble
def ar = sys.LinearBumpArena(sys.LinearAllocator().allocLinear(64))
ar.setByte(0, byte(9)); assert(ar.getByte(0) == byte(9))
ar.setI16LE(2, 0x1234); assert(ar.getI16LE(2) == 0x1234)
ar.setI32LE(4, 0x56789ABC); assert(ar.getI32LE(4) == 0x56789ABC)
ar.fill(16, 4, byte(5)); ar.copyWithin(20, 16, 4); assert(ar.getByte(23) == byte(5))
ar.release()
```

## LinearBumpArena exhaustion and negative size traps (`BIP089-D6`)

```babble
def ar = sys.LinearBumpArena(sys.LinearAllocator().allocLinear(16))
var e = 0
try (ar.allocOffset(-1, 1)) catch _ (e += 1)
try (ar.allocOffset(32, 1)) catch _ (e += 1)
assert(e == 2); ar.release()
```

## LinearAllocator Allocator interface and shrink realloc (`BIP089-D6`)

```babble
def a = sys.LinearAllocator()
def mb = a.alloc(16); mb.setByte(0, byte(7)); assert(mb.getByte(0) == byte(7))
def mb2 = a.realloc(move(mb), 8); assert(mb2.size() == 8 and mb2.getByte(0) == byte(7))
a.free(move(mb2))
```

## LinearAllocator cross-buffer realloc and negative size guard (`BIP089-D6`)

```babble
def a = sys.LinearAllocator()
def hb = sys.SystemAllocator().alloc(8); hb.setByte(0, byte(5))
def r2 = a.realloc(move(hb), 16); assert(r2.getByte(0) == byte(5)); a.free(move(r2))
var errs = 0; try (a.allocLinear(-1)) catch _ (errs += 1); assert(errs == 1)
```

## Bit-exact SIMD slice.dot with cancellation and odd length (`BIP089-D5`)

```babble
# skip babblebabble: uses Java classes
def n = 131
def af = array of float (n)
def bf = array of float (n)
for i in 0..<n do (
    af.at(i) = float(i % 7) * 0.25f - 0.5f
    bf.at(i) = float((i * 3) % 11) * 0.125f
)
af.at(0) = 1.0e20f; bf.at(0) = 1.0f; af.at(4) = -1.0e20f; bf.at(4) = 1.0f
af.at(1) = 1.0f; bf.at(1) = 1.0f
println(java.lang.Float.floatToRawIntBits(af.slice(0, n).dot(bf.slice(0, n))))
```

```stdout
1100595200
```

## Bit-exact SIMD slice.dot IEEE-754 special values (`BIP089-D5`)

```babble
# skip babblebabble: uses Java classes
def spA = array of float (128)
def spB = array of float (128)
for i in 0..<128 do (spA.at(i) = -0.0f; spB.at(i) = 0.0f)
assert(java.lang.Float.floatToRawIntBits(spA.slice(0, 128).dot(spB.slice(0, 128))) == 0)
spA.at(127) = 0.0f / 0.0f
def nanVal = spA.slice(0, 128).dot(spB.slice(0, 128))
assert(java.lang.Float.isNaN(nanVal))
```

## Bit-exact SIMD float tensor matmul parity (`BIP089-D5`)

```babble
# skip babblebabble: uses Java classes
def a = array of float (72); def b = array of float (99)
for i in 0..<72 do (a.at(i) = float(i))
for i in 0..<99 do (b.at(i) = float(i))
def c = (tensor of (float, 8, 9)).fromArray(a).matmul((tensor of (float, 9, 11)).fromArray(b))
println(java.lang.Float.floatToRawIntBits(c.get(7, 10)))
```

```stdout
1191298560
```

## Bit-exact SIMD float tensor matmulNT parity (`BIP089-D5`)

```babble
# skip babblebabble: uses Java classes
def a = array of float (72); def b = array of float (99)
for i in 0..<72 do (a.at(i) = float(i))
for i in 0..<99 do (b.at(i) = float(i))
def c = (tensor of (float, 8, 9)).fromArray(a).matmul((tensor of (float, 11, 9)).fromArray(b).transpose(0, 1))
println(java.lang.Float.floatToRawIntBits(c.get(7, 10)))
```

```stdout
1197319680
```

## Bit-exact SIMD double tensor matmul parity (`BIP089-D5`)

```babble
# skip babblebabble: uses Java classes
def fa = array of double (20); def fb = array of double (35)
for i in 0..<20 do (fa.at(i) = double(i))
for i in 0..<35 do (fb.at(i) = double(i))
def dc = (tensor of (double, 4, 5)).fromArray(fa).matmul((tensor of (double, 5, 7)).fromArray(fb))
println(java.lang.Double.doubleToRawLongBits(dc.get(3, 6)))
```

```stdout
4655499357771005952
```
