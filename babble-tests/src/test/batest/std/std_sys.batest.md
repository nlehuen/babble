# Standard Library: std/sys (`BIP051-I5`)

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'byte'; unsupported: 'is'
```

## Deterministic Xoshiro256** Rng reproduces identical sequence

```babble
def sys = import("std/sys")
def a = sys.Rng(12345L)
def b = sys.Rng(12345L)
assert(a.nextLong() == b.nextLong())
assert(a.nextInt() == b.nextInt())
assert(a.nextDouble() == b.nextDouble())
def d = a.nextRange(10.0, 20.0)
assert(d >= 10.0 and d < 20.0)
def bs = a.nextBytes(12)
assert(bs.size() == 12)
print("ok")
```

```stdout
ok
```

## Deterministic Lcg32 matches raytracer generator

```babble
def sys = import("std/sys")
def a = sys.Lcg32.forRow(1337, 4)
def b = sys.Lcg32.forRow(1337, 4)
assert(a.nextInt() == b.nextInt())
def x = a.nextDouble()
def y = b.nextDouble()
assert(x == y and x >= 0.0 and x < 1.0)
print(a.nextInt() == b.nextInt())
```

```stdout
true
```

## SystemAllocator and BumpArena memory buffers

```babble
def s = import("std/sys")
def run = fn (): string -> (
    def a = s.SystemAllocator()
    def b = a.alloc(32)
    b.setByte(0, byte(42))
    def g = a.realloc(move(b), 64)
    assert(g.size() == 64 and g.getByte(0) == byte(42))
    def ar = s.BumpArena(move(g))
    def o1 = ar.allocOffset(5, 8)
    def o2 = ar.allocOffset(4, 8)
    "" + o1 + "," + o2 + "," + ar.remaining()
)
print(run())
```

```stdout
0,8,52
```

## SysError structured error kind

```babble
def sys = import("std/sys")
def rng = sys.Rng(1L)
var caught = ""
try (
    rng.nextIntBound(0)
) catch e (
    if e is sys.SysError then (caught = e.kind.toString())
)
print(caught)
```

```stdout
INVALID_ARGUMENT
```

## runtimeInfo and collectCycles

```babble
def sys = import("std/sys")
sys.collectCycles()
def info = sys.runtimeInfo()
assert(info.cpuCount >= 1 and info.target.length() > 0)
print("ok")
```

```stdout
ok
```

## SysErrorKind enum lookup, default RNGs, and MemoryBuffer bounds

```babble
def s = import("std/sys")
for k in list("PERMISSION_DENIED", "NOT_FOUND", "EXEC_FAILED", "INVALID_ARGUMENT", "UNSUPPORTED", "OTHER") do (
    assert(s.SysErrorKind.valueOf(k)!.name == k)
)
def l = s.Lcg32()
def r = s.Rng()
var ok = true
for _ in 0..<16 do (def v = l.nextDouble(); if v < 0.0 or v >= 1.0 then (ok = false))
assert(ok and l.nextRange(1.0, 5.0) >= 1.0 and r.nextDouble() >= 0.0)
```

## SystemAllocator explicit align, free, BumpArena reset, and negative index OOB

```babble
def s = import("std/sys")
def a = s.SystemAllocator()
def b = a.alloc(8, 16)
def badGet = try (b.getByte(-1); false) catch _ (true)
def badSet = try (b.setByte(-1, byte(0)); false) catch _ (true)
def g = a.realloc(move(b), 16, 16)
def ar = s.BumpArena(move(g))
ar.allocOffset(4, 4); assert(ar.used() == 4); ar.reset(); assert(ar.used() == 0)
assert(badGet and badSet)
```
