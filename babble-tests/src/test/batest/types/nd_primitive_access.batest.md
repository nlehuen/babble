# Direct two-axis reads, writes, and bulk operations for every primitive element type

References: `BIP108` (`BIP108-D3`, `BIP108-D5`, `BIP108-D6`).

```babble
# babble preamble
def opaque = fn (i: int): int -> (literally (i))
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
babblebabble: rejects a valid program
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## A function parameter reads every element type by two indices

```babble
def b = fn (a: array of (byte, 2, 2), i: int): byte -> (a.at(i, 1))
def l = fn (a: array of (long, 2, 2), i: int): long -> (a.at(i, 1))
def f = fn (a: array of (float, 2, 2), i: int): float -> (a.at(i, 1))
assert(b(array of byte (2, 2), 1) == byte(0))
assert(l(array of long (2, 2), 1) == 0L and f(array of float (2, 2), 1) == 0.0f)
```

## A function parameter reads and writes a view by two indices

```babble
def d = fn (a: mut slice of (double, 2, 2), i: int): double -> (a.at(i, 1) = 2.0; a.at(i, 1))
def c = fn (a: mut slice of (char, 2, 2), i: int): char -> (a.at(i, 1) = 'q'; a.at(i, 1))
assert(d(array of double (2, 2).asSliceMut(), 1) == 2.0)
assert(c(array of char (2, 2).asSliceMut(), 1) == 'q')
```

## A function parameter reads short and bool elements by two indices

```babble
def s = fn (a: array of (short, 2, 2), i: int): short -> (a.at(i, 1))
def z = fn (a: mut slice of (bool, 2, 2), i: int): bool -> (a.at(i, 1) = true; a.at(i, 1))
assert(s(array of short (2, 2), 1) == short(0) and z(array of bool (2, 2).asSliceMut(), 1))
```

## double arrays and transposed views read and write by two indices

```babble
def a = (array of (double, 2, 3))()
def i = opaque(1)
a.at(i, 2) = 1.5
def t = a.transposeMut()
assert(a.at(i, 2) == 1.5 and t.at(2, i) == 1.5 and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = 1.5
assert(a.at(1, 0) == 1.5)
```

## double reads outside either axis throw

```babble
def a = (array of (double, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## double one-axis slices fill, compare, and find the first difference

```babble
def a = (array of double)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill(1.5)
a.sliceMut(0..<0).fill(1.5)
def even = a.slice((0..<6).step(2))
assert(a.at(4) == 1.5 and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```

## long arrays and transposed views read and write by two indices

```babble
def a = (array of (long, 2, 3))()
def i = opaque(1)
a.at(i, 2) = 5L
def t = a.transposeMut()
assert(a.at(i, 2) == 5L and t.at(2, i) == 5L and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = 5L
assert(a.at(1, 0) == 5L)
```

## long reads outside either axis throw

```babble
def a = (array of (long, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## long one-axis slices fill, compare, and find the first difference

```babble
def a = (array of long)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill(5L)
a.sliceMut(0..<0).fill(5L)
def even = a.slice((0..<6).step(2))
assert(a.at(4) == 5L and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```

## byte arrays and transposed views read and write by two indices

```babble
def a = (array of (byte, 2, 3))()
def i = opaque(1)
a.at(i, 2) = byte(5)
def t = a.transposeMut()
assert(a.at(i, 2) == byte(5) and t.at(2, i) == byte(5) and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = byte(5)
assert(a.at(1, 0) == byte(5))
```

## byte reads outside either axis throw

```babble
def a = (array of (byte, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## byte one-axis slices fill, compare, and find the first difference

```babble
def a = (array of byte)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill(byte(5))
a.sliceMut(0..<0).fill(byte(5))
def even = a.slice((0..<6).step(2))
assert(a.at(4) == byte(5) and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```

## short arrays and transposed views read and write by two indices

```babble
def a = (array of (short, 2, 3))()
def i = opaque(1)
a.at(i, 2) = short(5)
def t = a.transposeMut()
assert(a.at(i, 2) == short(5) and t.at(2, i) == short(5) and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = short(5)
assert(a.at(1, 0) == short(5))
```

## short reads outside either axis throw

```babble
def a = (array of (short, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## short one-axis slices fill, compare, and find the first difference

```babble
def a = (array of short)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill(short(5))
a.sliceMut(0..<0).fill(short(5))
def even = a.slice((0..<6).step(2))
assert(a.at(4) == short(5) and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```

## char arrays and transposed views read and write by two indices

```babble
def a = (array of (char, 2, 3))()
def i = opaque(1)
a.at(i, 2) = 'q'
def t = a.transposeMut()
assert(a.at(i, 2) == 'q' and t.at(2, i) == 'q' and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = 'q'
assert(a.at(1, 0) == 'q')
```

## char reads outside either axis throw

```babble
def a = (array of (char, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## char one-axis slices fill, compare, and find the first difference

```babble
def a = (array of char)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill('q')
a.sliceMut(0..<0).fill('q')
def even = a.slice((0..<6).step(2))
assert(a.at(4) == 'q' and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```

## bool arrays and transposed views read and write by two indices

```babble
def a = (array of (bool, 2, 3))()
def i = opaque(1)
a.at(i, 2) = true
def t = a.transposeMut()
assert(a.at(i, 2) == true and t.at(2, i) == true and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = true
assert(a.at(1, 0) == true)
```

## bool reads outside either axis throw

```babble
def a = (array of (bool, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## bool one-axis slices fill, compare, and find the first difference

```babble
def a = (array of bool)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill(true)
a.sliceMut(0..<0).fill(true)
def even = a.slice((0..<6).step(2))
assert(a.at(4) == true and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```

## float arrays and transposed views read and write by two indices

```babble
def a = (array of (float, 2, 3))()
def i = opaque(1)
a.at(i, 2) = 2.5f
def t = a.transposeMut()
assert(a.at(i, 2) == 2.5f and t.at(2, i) == 2.5f and t.at(0, 0) == a.at(0, 0))
t.at(0, i) = 2.5f
assert(a.at(1, 0) == 2.5f)
```

## float reads outside either axis throw

```babble
def a = (array of (float, 2, 3))()
def t = a.transpose()
def n = opaque(3)
assert(fails(fn volatile () -> (a.at(n, 0))) and fails(fn volatile () -> (a.at(0, n))))
assert(fails(fn volatile () -> (t.at(n, 0))) and fails(fn volatile () -> (t.at(0, n))))
assert(fails(fn volatile () -> (a.at(-n, 0))) and fails(fn volatile () -> (t.at(0, -n))))
```

## float one-axis slices fill, compare, and find the first difference

```babble
def a = (array of float)(6)
def b = a.copyOf(6)
a.sliceMut(1..<5).fill(2.5f)
a.sliceMut(0..<0).fill(2.5f)
def even = a.slice((0..<6).step(2))
assert(a.at(4) == 2.5f and a.at(5) == b.at(5) and a.asSlice() != b.asSlice())
assert(a.asSlice().mismatch(b.asSlice()) == 1 and even.mismatch(b.slice(0..<3)) == 1)
assert(even.hashCode() == even.toArray().asSlice().hashCode())
```
