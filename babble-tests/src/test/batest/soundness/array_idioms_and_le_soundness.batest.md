# Bulk Array Copy/Fill & Little-Endian Multi-Byte Fusion Soundness (`BIP064-I4`)

```babble
# babble preamble
def u8 = fn (v: int): byte -> (byte((v << 24) >> 24))
def b64 = fn (v: long, s: int): byte -> (byte((int((v >>> s) & 255L) << 24) >> 24))
def r32 = fn (b: array of byte, o: int): int -> (
    (int(b.get(o)) & 255) | ((int(b.get(o + 1)) & 255) << 8) | ((int(b.get(o + 2)) & 255) << 16) | (int(b.get(o + 3)) << 24)
)
```

```skip
interpreter-lean: unsupported: type byte; unsupported: char literal
```

## LZ77 RLE forward self-overlapping copy vs backward sliding-window compaction

```babble
def cp = fn (b: mut array of byte, s: int, d: int, n: int) -> (
    var i = 0
    while i < n do (b.set(d + i, b.get(s + i)); i += 1)
)
def rle = (array of byte).of(byte(7), byte(0), byte(0), byte(0), byte(0))
cp(rle, 0, 1, 4)
def win = (array of byte).of(byte(1), byte(2), byte(3), byte(4))
cp(win, 2, 0, 2)
assert(rle.get(4) == 7 and win.get(0) == 3 and win.get(1) == 4)
```

## Zero or negative length is a 0-iteration no-op even with OOB offsets

```babble
def noopSlices = fn (a: mut array of int) -> (
    var i = 0
    while i < 0 do (a.set(-99 + i, 1); i += 1)
    var j = 0
    while j < -5 do (a.set(999 + j, a.get(-50 + j)); j = 1 + j)
)
def xs = (array of int).of(42)
noopSlices(xs)
assert(xs.get(0) == 42)
```

## Partial OOB write caught by try/catch preserves prefix mutations on FILL and COPY

```babble
def partialOps = fn (): int -> (
    def a = (array of int).of(0, 0)
    def e1 = try (for i in 0..<5 do (a.set(i, 9)); 0) catch _ (1)
    def b = (array of int).of(1, 2, 3)
    def c = (array of int).of(0, 0)
    def e2 = try (for i in 0..<3 do (c.set(i, b.get(i))); 0) catch _ (1)
    e1 + e2 + a.get(0) + a.get(1) + c.get(0) + c.get(1)
)
assert(partialOps() == 23)
```

## Nullable reference and char array COPY and FILL

```babble
def fillAndCopyRefs = fn (): string -> (
    def a = (array of string).of("", "", "")
    for i in 0..<3 do (a.set(i, "ok"))
    def b = (array of string).of("", "", "")
    for i in 0..<3 do (b.set(i, a.get(i)))
    def cs = array of char (2)
    for i in 0..<2 do (cs.set(i, 'Z'))
    b.get(2) + cs.get(1)
)
assert(fillAndCopyRefs() == "okZ")
```

## Primitive double and bool array COPY and FILL

```babble
def fillAndCopyPrims = fn (): double -> (
    def ds = array of double (2)
    for i in 0..<2 do (ds.set(i, 2.5))
    def ds2 = array of double (2)
    for i in 0..<2 do (ds2.set(i, ds.get(i)))
    def bs = array of bool (2)
    for i in 0..<2 do (bs.set(i, true))
    if bs.get(1) then (ds2.get(1)) else (0.0)
)
assert(fillAndCopyPrims() == 2.5)
```

## Direct 64-bit little-endian round-trip with negative high bit

```babble
def x = array of byte (9)
def v = -81985529216486896L
x.set(1, b64(v, 0)); x.set(2, b64(v, 8)); x.set(3, b64(v, 16)); x.set(4, b64(v, 24))
x.set(5, b64(v, 32)); x.set(6, b64(v, 40)); x.set(7, b64(v, 48)); x.set(8, b64(v, 56))
assert(((long(r32(x, 1)) & 4294967295L) | (long(r32(x, 5)) << 32)) == v)
```

## Partial OOB little-endian store caught by try/catch writes in-bounds prefix bytes

```babble
def partialLeWrite = fn (): int -> (
    def b: mut array of byte = (array of byte).of(byte(0), byte(0), byte(0))
    def c = try (
        b.set(1, byte(11)); b.set(2, byte(22)); b.set(3, byte(33)); b.set(4, byte(44))
        0
    ) catch _ (1)
    c * 100 + int(b.get(1)) + int(b.get(2))
)
assert(partialLeWrite() == 133)
```

## Out-of-order byte lanes, live loop counter, and literally barrier

```babble
def empty: array of byte = array of byte (0)
def badIdx = try (
    ((int(empty.get(1)) & 255) << 8) | (int(empty.get(0)) & 255)
) catch e (
    if string(e).contains("Index 1") then (1) else (0)
)
def liveCounter = fn (a: mut array of int): int -> (
    var i = 0
    literally (while i < a.size() do (a.set(i, 3); i += 1))
    i
)
assert(badIdx == 1 and liveCounter((array of int).of(0, 0)) == 2)
```

## Runtime OOB fallbacks across 16-, 32-, and 64-bit LE reads

```babble
def oobReads = fn (): int -> (
    def b: array of byte = array of byte (5)
    def a = try ((int(b.get(4)) & 255) | ((int(b.get(5)) & 255) << 8)) catch _ (1)
    def c = try (r32(b, 3)) catch _ (1)
    def d = try ((long(r32(b, 0)) & 4294967295L) | (long(r32(b, 4)) << 32); 0) catch _ (1)
    a + c + d
)
assert(oobReads() == 3)
```

## Runtime OOB fallbacks across 16- and 32-bit LE writes

```babble
def oobWrites = fn (): int -> (
    def b: mut array of byte = array of byte (5)
    def f = try (b.set(4, u8(7)); b.set(5, u8(8)); 0) catch _ (1)
    def g = try (b.set(3, u8(1)); b.set(4, u8(2)); b.set(5, u8(3)); b.set(6, u8(4)); 0) catch _ (1)
    f + g + int(b.get(3)) + int(b.get(4))
)
assert(oobWrites() == 5)
```

## Runtime OOB 64-bit store prefix write and fusion inside catch handler

```babble
def w64Catch = fn (v: long): int -> (
    def b: mut array of byte = array of byte (6)
    try (
        b.set(0, b64(v, 0)); b.set(1, b64(v, 8)); b.set(2, b64(v, 16)); b.set(3, b64(v, 24))
        b.set(4, b64(v, 32)); b.set(5, b64(v, 40)); b.set(6, b64(v, 48)); b.set(7, b64(v, 56))
        0
    ) catch _ ((int(b.get(0)) & 255) | ((int(b.get(1)) & 255) << 8))
)
assert(w64Catch(4660L) == 4660)
```

## Bailouts on mismatched receivers, non-contiguous offsets, and duplicate lanes

```babble
def bailReads = fn (a: array of byte, b: array of byte): int -> (
    def r1 = (int(a.get(0)) & 255) | ((int(b.get(1)) & 255) << 8)
    def r2 = (int(a.get(0)) & 255) | ((int(a.get(2)) & 255) << 8)
    def r3 = (int(a.get(0)) & 255) | ((int(a.get(0)) & 255) << 8)
    r1 + r2 + r3
)
def xs = (array of byte).of(byte(1), byte(2), byte(3))
assert(bailReads(xs, xs) == 513 + 769 + 257)
```

## Bailouts on mismatched store receivers, offsets, and source values

```babble
def bailStores = fn (a: mut array of byte, b: mut array of byte, x: int, y: int) -> (
    a.set(0, u8(x)); b.set(1, u8(x >>> 8))
    a.set(1, u8(x)); a.set(2, u8(y >>> 8))
    b.set(0, u8(x)); b.set(2, u8(x >>> 8))
)
def p = array of byte (3)
def q = array of byte (3)
bailStores(p, q, 513, 772)
assert(p.get(0) == 1 and q.get(1) == 2 and p.get(2) == 3 and q.get(2) == 2)
```

## Tail-position while fill preserves its return value at -O2 (BIP032 round 27)

```babble
def fillAndRet = fn (arr: mut array of int, n: int): int? -> (
    var i = 0
    while i < n do (
        arr.set(i, 7)
        i += 1
    )
)
def a = array of int (3)
assert(fillAndRet(a, 3) == 3)
```
