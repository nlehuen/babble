# WebAssembly Hybrid Linear Memory & Shadow-Stack Soundness (`BIP089`, `BIP032`)

```skip
interpreter-lean: unsupported: array LE ops, slices, or large loops
```

## Shadow-stack exception unwind does not leak `$g_sp` (`BIP089-D7`, `BIP089-D8`)

```babble
def blow = fn (i: int): int -> (
    def buf = array of byte (4096)
    buf.setI32LE(0, i)
    if i >= 0 then (throw exception("boom"))
    buf.getI32LE(0)
)
var caught = 0
for i in 0..<2000 do (
    try (blow(i)) catch _ (caught += 1)
)
assert(caught == 2000)
```

## Shadow-stack overflow >1 MiB uses heap fallback and frees on exit (`BIP089-D8`)

```babble
def big = fn (k: int): long -> (
    def buf = array of byte (1200000)
    buf.setI64LE(1199992, long(k) * 17L + 3L)
    buf.getI64LE(1199992)
)
var acc = 0L
for i in 0..<6 do (acc += big(i))
assert(acc == 273L)
```

## Shadow-stack negative array size throws parity exception (`BIP089-D8`)

```babble
def neg = fn (n: int): int -> (
    def a = array of int (n)
    a.size()
)
var failed = false
try (neg(-5)) catch _ (failed = true)
assert(failed)
```

## Shadow-stack early return and finally return restore `$g_sp` (`BIP089-D7`)

```babble
def early = fn (flag: bool): int -> (
    def a = array of byte (2048)
    a.setI32LE(8, 99)
    try (
        if flag then (return a.getI32LE(8))
    ) finally (
        a.setI32LE(0, 1)
    )
    a.getI32LE(0)
)
var sum = 0
for i in 0..<2000 do (sum += early(i % 2 == 0))
assert(sum == 100000)
```

## Shadow-stack self tail-recursion cleans up `$g_sp` in O(1) space (`BIP089-D8`)

```babble
def tailSum = fn (n: int, acc: int): int -> (
    def a = array of byte (1024)
    a.setI32LE(0, n)
    if n <= 0 then (acc) else (recurse(n - 1, acc + a.getI32LE(0)))
)
assert(tailSum(2000, 0) == 2001000)
```

## Shadow-stack LE/BE off-by-one boundary traps (`BIP089-D8`)

```babble
def probe = fn (off: int, wide: bool): int -> (
    def a = array of byte (16); a.setI64LE(8, 0x0102030405060708L)
    if wide then (int(a.getI64LE(off))) else (a.getI32LE(off))
)
assert(probe(12, false) == 0x01020304)
var c = 0
try (probe(13, false)) catch _ (c += 1)
try (probe(9, true)) catch _ (c += 1)
try (probe(-1, false)) catch _ (c += 1)
assert(c == 3)
```

## Shadow-stack mixed linear and GC copyTo and overlapping self-copy (`BIP089-D8`)

```babble
def copyTest = fn (ext: mut array of byte): int -> (
    def a = array of byte (32)
    def b = array of byte (32)
    ext.copyTo(a, 0, 0, 16)
    a.copyTo(a, 4, 0, 12)
    a.copyTo(b, 0, 0, 16)
    b.copyTo(ext, 0, 0, 16)
    b.getI32LE(4)
)
def g = array of byte (16)
for i in 0..<16 do (g.at(i) = byte(i + 1))
assert(copyTest(g) == 0x04030201)
assert(g.getI32LE(4) == 0x04030201)
```

## Shadow-stack mixed linear and GC scalarized slice dot, scale, and axpy (`BIP089-D8`)

```babble
def f = fn (e: array of float): float -> (
    def a = array of float (8); def b = array of float (8)
    for i in 0..<8 do (a.at(i) = float(i + 1); b.at(i) = 2.0f)
    a.sliceMut(0, 8).scale(0.5f); b.sliceMut(0, 8).axpy(1.0f, e.slice(0, 8))
    a.slice(0, 8).dot(b.slice(0, 8)) + a.slice(0, 8).dot(e.slice(0, 8))
)
def w = array of float (8); w.fill(1.0f)
assert(f(w) == 72.0f)
```

## Escape rejection: returned, captured, boxed, and loop-scoped arrays remain GC (`BIP089-D8`)

```babble
def retArr = fn (): array of byte -> (def a = array of byte (8); a.setI32LE(0, 42); a)
def capArr = fn volatile (): int -> (
    def a = array of int (4); a.at(0) = 7
    def f = fn volatile (): int -> (a.get(0))
    f()
)
def eqArr = fn (): bool -> (def a = array of int (2); def b = array of int (2); a == b)
assert(retArr().getI32LE(0) == 42 and capArr() == 7 and eqArr())
```
