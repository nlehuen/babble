# Standard Library: `std/sys`, `std/ffi`, and `std/time` Portable Core Edge Cases (`BIP051`)

Covers `HeapMemoryBuffer`, `SystemAllocator`, `BumpArena`, `Rng`, `Lcg32`, `ByteSlice`, `Arena`, `withArena`, `Duration`, `Instant`, and `FakeClock`.

```babble
;; babble preamble
def sys = import("std/sys")
def ffi = import("std/ffi")
def time = import("std/time")
def text = import("std/text")
def throws = fn io (g: fn io (): any?): bool -> (
    var ok = false
    try (g()) catch _ then (ok = true)
    ok
)
```

```skip
babblebabble: imports std/time
interpreter-lean: stuck: No such name: import; unsupported: 'array'; unsupported: 'match'; unsupported: 'byte'
```

## `HeapMemoryBuffer` copy and bounds errors

```babble
def mb = sys.SystemAllocator().alloc(4)
def src = text.encodeUtf8("abcd"); def dst = array of byte (4)
mb.copyFrom(0, src, 0, 4); mb.copyTo(0, dst, 0, 4)
assert(mb.size() == 4 and mb.getByte(0) == byte(97))
mb.setByte(0, byte(98)); assert(mb.getByte(0) == byte(98))
assert(throws(fn io (): any? -> (mb.getByte(-1))) and throws(fn io (): any? -> (mb.setByte(4, byte(0)))))
```

## `HeapMemoryBuffer` `copyTo` and `copyFrom` bounds errors

```babble
def mb = sys.SystemAllocator().alloc(4)
def buf = array of byte (4)
assert(throws(fn io (): any? -> (mb.copyTo(-1, buf, 0, 1))) and throws(fn io (): any? -> (mb.copyTo(0, buf, 0, 9))))
assert(throws(fn io (): any? -> (mb.copyFrom(-1, buf, 0, 1))) and throws(fn io (): any? -> (mb.copyFrom(0, buf, 0, 9))))
```

## `SystemAllocator` `alloc`, `realloc`, `free`, and `SysErrorKind`

```babble
def alloc = sys.SystemAllocator()
assert(throws(fn io (): any? -> (alloc.alloc(-1))))
assert(throws(fn io (): any? -> (alloc.realloc(alloc.alloc(1), -1))))
alloc.free(alloc.realloc(alloc.realloc(alloc.alloc(2), 4), 0))
assert(sys.SysErrorKind.OTHER.toString() == "OTHER")
```

## `SysErrorKind` enum `values`, `valueOf`, and exhaustive `match`

```babble
def K = sys.SysErrorKind
def f = fn (k: sys.SysErrorKind): int -> (
    match k
    case K.PERMISSION_DENIED | K.NOT_FOUND | K.EXEC_FAILED then (1)
    case K.INVALID_ARGUMENT | K.UNSUPPORTED | K.OTHER then (2)
)
assert(K.values().size() == 6 and K.valueOf("NOPE") == null)
for k in K.values() then (assert(K.valueOf(k.name) == k))
assert(f(K.NOT_FOUND) == 1 and f(K.OTHER) == 2)
```

## `BumpArena` alignment, byte access, reset, and bounds errors

```babble
def a = sys.BumpArena(sys.SystemAllocator().alloc(16))
assert(a.capacity() == 16 and a.allocOffset(3, 1) == 0 and a.allocOffset(4, 4) == 4)
assert(a.used() == 8 and a.remaining() == 8)
a.setByte(0, byte(5)); assert(a.getByte(0) == byte(5))
assert(throws(fn io (): any? -> (a.allocOffset(-1))) and throws(fn io (): any? -> (a.allocOffset(32))))
a.reset(); assert(a.used() == 0)
```

## `Rng` and `Lcg32` methods and error guards

```babble
def rng = sys.Rng(42L)
assert(rng.nextBytes(10).size() == 10 and rng.nextIntBound(10) >= 0)
assert(rng.nextRange(1.0, 2.0) >= 1.0 and (rng.nextBool() or true))
assert(throws(fn io (): any? -> (rng.nextIntBound(0))) and throws(fn io (): any? -> (rng.nextBytes(-1))))
def lcg = sys.Lcg32.forRow(7, 3)
var i = 0; var s = 0.0
while i < 12 then (s += lcg.nextRange(0.0, 1.0); i += 1)
assert(s > 0.0)
```

## `ByteSlice` LE/BE integer and float codecs

```babble
def raw = array of byte (16)
assert(throws(fn io (): any? -> (ffi.ByteSlice(raw, -1, 4))) and throws(fn io (): any? -> (ffi.ByteSlice(raw, 10, 10))))
def s = ffi.ByteSlice(raw, 0, 16)
s.writeI16Le(0, -2); s.writeI16Be(2, -3); s.writeI32Be(4, 123456); s.writeI64Be(8, 9876543210L)
assert(s.readI16Le(0) == -2 and s.readI16Be(2) == -3 and s.readI32Be(4) == 123456 and s.readI64Be(8) == 9876543210L)
```

## `ByteSlice` F32/F64 codecs and `toBytes`/`copyTo`/`copyFrom`/`slice`

```babble
def sl = ffi.ByteSlice(array of byte (16), 0, 16)
sl.writeF32Le(0, float(1.5)); sl.writeF32Be(4, float(-2.5)); sl.writeF64Be(8, 3.25)
assert(sl.readF32Le(0) == float(1.5) and sl.readF32Be(4) == float(-2.5) and sl.readF64Be(8) == 3.25)
def dst = array of byte (4); sl.copyTo(0, dst, 0, 4); sl.copyFrom(0, dst, 0, 4)
assert(sl.toBytes().size() == 16 and sl.slice(0, 4).size() == 4)
```

## `Arena`, `withArena`, and `toCString`/`fromCString` edge cases

```babble
def out = ffi.withArena(fn (a: mut ffi.Arena): int -> (
    def s = ffi.toCString("abc", a); def e = ffi.toCString("", a)
    assert(not a.isClosed() and ffi.fromCString(e) == "" and ffi.fromCString(s) == "abc")
    a.totalAllocated()
))
assert(out == 5 and ffi.fromCString(ffi.ByteSlice(text.encodeUtf8("xyz"))) == "xyz")
assert(ffi.FfiErrorKind.OTHER.toString() == "OTHER")
```

## `FfiErrorKind` enum `values` and `valueOf`

```babble
def K = ffi.FfiErrorKind
assert(K.values().size() == 7 and K.valueOf("NOPE") == null)
for k in K.values() then (assert(K.valueOf(k.name) == k))
```

## `FfiErrorKind` exhaustive `match`

```babble
def K = ffi.FfiErrorKind
def f = fn (k: ffi.FfiErrorKind): int -> (
    match k
    case K.LIBRARY_NOT_FOUND | K.SYMBOL_NOT_FOUND | K.INVALID_SIGNATURE then (1)
    case K.OUT_OF_BOUNDS | K.ARENA_CLOSED | K.UNSUPPORTED | K.OTHER then (2)
)
assert(f(K.LIBRARY_NOT_FOUND) == 1 and f(K.ARENA_CLOSED) == 2 and f(K.OTHER) == 2)
```

## `ByteSlice` and `Arena` error paths

```babble
def a = ffi.Arena()
def s = a.alloc(4); def b = array of byte (2)
assert(throws(fn io (): any? -> (s.copyTo(0, b, -1, 1))) and throws(fn io (): any? -> (s.copyFrom(0, b, 0, 3))))
assert(throws(fn io (): any? -> (a.alloc(-1))))
a.close()
assert(a.isClosed() and throws(fn io (): any? -> (a.alloc(1))) and throws(fn io (): any? -> (s.getByte(0))))
```

## `Duration` accessors and predicates

```babble
def d1 = time.Duration.micros(2000L); def d2 = time.Duration.seconds(1L)
assert(d1.inNanos() == 2000000L and d1.inMicros() == 2000L and d1.inMillis() == 2L and d2.inSeconds() == 1L)
assert(time.Duration.ZERO.isZero() and not d1.isZero() and time.Duration.fromNanos(-1L).isNegative() and not d1.isNegative())
```

## `Duration` arithmetic and `Comparable` dispatch

```babble
def cmp = fn (a: Comparable of time.Duration, b: time.Duration): int -> (a.compareTo(b))
def d1 = time.Duration.millis(2L); def d2 = time.Duration.seconds(1L)
assert(d1.plus(d1).inMillis() == 4L and d2.minus(d1).inMillis() == 998L and d1.times(2L).floorDiv(2L) == d1)
assert(cmp(d1, d2) < 0 and cmp(d2, d1) > 0 and cmp(d1, d1) == 0)
```

## `Instant` arithmetic and `Comparable` dispatch

```babble
def cmp = fn (a: Comparable of time.Instant, b: time.Instant): int -> (a.compareTo(b))
def d = time.Duration.millis(5L)
def t0 = time.Instant(100L); def t1 = t0.plus(d)
assert(t1.since(t0) == d and t1.minus(d) == t0)
assert(cmp(t0, t1) < 0 and cmp(t1, t0) > 0 and cmp(t0, t0) == 0)
```

## `FakeClock` sleep and epoch updates

```babble
def c = time.FakeClock(100L, 500L); c.setEpochMillis(1000L)
def t0 = c.now(); c.sleep(time.Duration.ZERO); c.sleep(time.Duration.millis(5L))
assert(c.epochMillis() == 1005L and c.now().since(t0).inMillis() == 5L)
```
