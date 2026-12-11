# Standard Library: std/ffi (`BIP051-I6`)

```skip
interpreter-lean: unsupported: 'array'; unsupported: 'byte'; unsupported: 'is'
```

## ByteSlice little-endian and big-endian integer codecs

```babble
def ffi = import("std/ffi")
def s = ffi.ByteSlice(array of byte(24))
s.writeI16Le(0, -1234)
s.writeI16Be(2, 1234)
s.writeI32Le(4, 305419896)
s.writeI32Be(8, -2023406815)
s.writeI64Le(12, 81985529216486895L)
print(s.readI16Le(0), "|", s.readI16Be(2), "|", s.readI32Le(4), "|", s.readI32Be(8), "|", s.readI64Le(12))
```

```stdout
-1234|1234|305419896|-2023406815|81985529216486895
```

## ByteSlice big-endian i64 and IEEE-754 f32/f64 codecs

```babble
def ffi = import("std/ffi")
def s = ffi.ByteSlice(array of byte(24))
s.writeI64Be(0, -123456789012345L)
s.writeF32Le(8, float(3.5))
s.writeF32Be(12, float(-1.25))
s.writeF64Le(16, 2.75)
print(s.readI64Be(0), "|", s.readF32Le(8), "|", s.readF32Be(12), "|", s.readF64Le(16))
```

```stdout
-123456789012345|3.5|-1.25|2.75
```

## ByteSlice sub-slicing, copyTo, copyFrom, and bounds check

```babble
def ffi = import("std/ffi")
def s = ffi.ByteSlice(array of byte(8))
s.writeI32Be(4, 42)
def sub = s.slice(4, 4)
def dst = array of byte(4)
sub.copyTo(0, dst, 0, 4)
var oob = ""
try (sub.getByte(4)) catch e then (
    if e is ffi.FfiError then (oob = e.kind.toString())
)
print(sub.readI32Be(0), "|", dst.get(3), "|", oob)
```

```stdout
42|42|OUT_OF_BOUNDS
```

## withArena, toCString, and fromCString round-trip

```babble
def ffi = import("std/ffi")
def out = ffi.withArena(fn (a: mut ffi.Arena): string -> (
    def cstr = ffi.toCString("hello-ffi", a)
    assert(cstr.size() == 10 and cstr.getByte(9) == byte(0))
    ffi.fromCString(cstr)!
))
print(out)
```

```stdout
hello-ffi
```

## Closed Arena rejects allocation and invalidates existing ByteSlices

```babble
def ffi = import("std/ffi")
def a = ffi.Arena()
def s = a.alloc(4)
assert(s.size() == 4)
a.close()
var k1 = ""
try (a.alloc(4)) catch e then (if e is ffi.FfiError then (k1 = e.kind.toString()))
var k2 = ""
try (s.getByte(0)) catch e then (if e is ffi.FfiError then (k2 = e.kind.toString()))
print(a.isClosed(), "|", k1, "|", k2)
```

```stdout
true|ARENA_CLOSED|ARENA_CLOSED
```
