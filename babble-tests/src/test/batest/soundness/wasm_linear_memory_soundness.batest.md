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
    a.sliceMut(0..<8).scale(0.5f); b.sliceMut(0..<8).axpy(1.0f, e.slice(0..<8))
    a.slice(0..<8).dot(b.slice(0..<8)) + a.slice(0..<8).dot(e.slice(0..<8))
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

## Interprocedural borrowed linear specialization and mixed linear/GC calls (`BIP089-D11`)

```babble
def add = fn (d: mut array of byte, s: array of byte): int -> (
    var t = 0
    for i in 0..<16 do (d.at(i) = byte.wrap(int(s.get(i)) + 1); t += int(d.get(i)))
    t
)
def run = fn (g: array of byte): int -> (
    def a = array of byte (16); def b = array of byte (16)
    g.copyTo(a, 0, 0, 16); add(b, a) + add(b, g)
)
def g = array of byte (16); g.fill(byte(2))
assert(run(g) == 96)
```

## SIMD byte mismatch and equals across every lane and tail length (`BIP089-D11`)

```babble
def chk = fn (n: int, d: int): int -> (
    def a = array of byte (n); def b = array of byte (n)
    for i in 0..<n do (def v = byte.wrap(i * 7 + 3); a.at(i) = v; b.at(i) = v)
    if d >= 0 then (b.at(d) = byte.wrap(int(b.get(d)) ^ 1))
    assert(a.equals(b) == (d < 0))
    a.slice(0..<n).mismatch(b.slice(0..<n))
)
assert(chk(0, -1) == -1 and chk(16, 15) == 15 and chk(33, 32) == 32)
```

## Scalarized local linear slice views and copyTo (`BIP089-D11`)

```babble
def f = fn (e: mut array of byte): int -> (
  def a = array of byte (32); def b = array of byte (32)
  for i in 0..<32 do (a.at(i) = byte(i + 1))
  def s1 = a.slice(4..<20); def s2 = b.slice(2..<18)
  s1.copyTo(b, 2); assert(s1.equals(s2) and s1.mismatch(s2) == -1)
  s2.copyTo(e, 0); s1.getI32LE(0)
)
def o = array of byte (16)
assert(f(o) == 0x08070605 and o.getI32LE(0) == 0x08070605)
```

## Local owner object linear fields with copyOf realloc (`BIP089-D12`)

```babble
def B = class () (
  private var d: mut array of byte = array of byte (4)
  private var n = 0
  def put = fn mut (b: byte) -> (
    if this.n == this.d.size() then (this.d = this.d.copyOf(this.n * 2))
    this.d.at(this.n) = b; this.n += 1
  )
  def snap = fn () -> (this.d.copyOf(this.n))
)
def r = (def s = B(); for i in 0..<25 do (s.put(byte(i))); s.snap())
assert(r.get(24) == byte(24))
```

## Local owner with nested owned sub-object lowers transitively (`BIP089-D12`)

```babble
def A = class () (
  private var d: mut array of int = array of int (2)
  def put = fn mut (i: int, v: int): void -> (if i >= this.d.size() then (this.d = this.d.copyOf(8)); this.d.at(i) = v)
  def get = fn (i: int): int -> (this.d.get(i))
)
def B = class () (
  private def s: mut A = A()
  def go = fn mut (): int -> (this.s.put(5, 42); this.s.get(5))
)
assert((def o = B(); o.go()) == 42)
```

## Local owner exception unwind mid-constructor and mid-method leaks zero memory (`BIP089-D12`)

```babble
def B = class (fi: bool) (
  private var a: mut array of byte = array of byte (4096)
  init (if fi then (throw exception("c")))
  def go = fn mut (fw: bool): int -> (
    this.a = this.a.copyOf(8192); this.a.setI32LE(0, 7)
    if fw then (throw exception("w"))
    this.a.getI32LE(0)
  )
)
var c = 0
for i in 0..<200 do (try (def x = B(i % 2 == 0); x.go(true)) catch _ (c += 1))
assert(c == 200)
```

## Escaping owner stays GC and stale alias across copyOf preserves old-array semantics (`BIP089-D12`)

```babble
def Buf = class () (
    private var arr: mut array of int = array of int (4)
    def staleRead = fn mut (): int -> (
        this.arr.at(0) = 11
        def old = this.arr
        this.arr = this.arr.copyOf(8)
        this.arr.at(0) = 99
        old.get(0) + this.arr.get(0)
    )
)
def run = fn (): int -> (def b = Buf(); b.staleRead())
assert(run() == 110)
```

## 64-bit unrolled linear copyTo/copyFrom across unaligned lengths and offsets (`BIP089-D13`)

```babble
def rt = fn (n: int, o: int): bool -> (
    def a = array of byte (n + o); def b = array of byte (n + o)
    for i in 0..<n do (a.at(o + i) = byte.wrap(i * 13 + 5))
    def lin = array of byte (n); a.copyTo(lin, 0, o, n); lin.copyTo(b, o, 0, n)
    a.slice(o..<o + n).equals(b.slice(o..<o + n))
)
for n in 0..20 do (assert(rt(n, 0) and rt(n, 3)))
assert(rt(31, 1) and rt(32, 0) and rt(33, 5))
```
