# Copies between overlapping slices, and equality of strided slices

References: `BIP108-D2`, `BIP108-D4`.

```babble
# babble preamble
def opaque = fn (i: int): int -> (literally (i))
def fails = fn io (f: fn io (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: function with array
```

## A strided copy inside one array reads every element before it writes

```babble
def a = array of int (6, fn (i: int): int -> (i))
a.slice((0..<6).step(2)).copyTo(a, 1, 0, 3)
assert(string(a) == "[0, 0, 2, 4, 4, 5]")
```

## copyTo checks each bound

```babble
def bad = fn io (dstOff: int, srcOff: int, len: int): bool -> (
    def s = (array of int (4)).slice(0..<4)
    def d = array of int (4)
    fails(fn io () -> (s.copyTo(d, dstOff, srcOff, len); null))
)
assert(bad(-1, 0, 1) and bad(0, -1, 1) and bad(0, 0, -1))
assert(bad(0, 3, 2) and bad(3, 0, 2))
assert(not bad(4, 4, 0) and not bad(2, 1, 2))
```

## copyTo needs the same length at run time

```babble
def s = (array of int (4, fn (i: int): int -> (i))).slice(0..<opaque(3))
def d = array of int (opaque(3))
s.copyTo(d)
assert(string(d) == "[0, 1, 2]")
assert(fails(fn io () -> (s.copyTo(array of int (opaque(2))); null)))
```

## Strided and contiguous slices with the same elements are equal

```babble
def a = array of int (4, fn (i: int): int -> (i * 2))
def b = array of int (7, fn (i: int): int -> (i))
def even = b.slice((0..<7).step(2))
assert(even == a.asSlice() and a.asSlice() == even)
assert(even.mismatch(a.asSlice()) == -1 and a.slice(0..<3).mismatch(even) == 3)
assert(even.mismatch(b.slice(0..<4)) == 1 and even != b.slice(0..<4))
```

## Empty slices are equal wherever they start

```babble
def a = array of int (4)
def e = a.slice(4..<4)
assert(e == a.slice(opaque(0)..<0) and e.mismatch(a.slice(0..<0)) == -1)
assert(e.mismatch(a.asSlice()) == 0)
```
