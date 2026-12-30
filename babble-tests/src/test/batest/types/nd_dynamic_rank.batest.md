# Arrays and slices whose rank is known only at run time

References: `BIP108` (`BIP108-D1`, `BIP108-D3`, `BIP108-D4`, `BIP108-D8`).

```babble
# babble preamble
def m = array of int (2, 3, fn (r, c) -> (r * 10 + c))
def v = (array of int).of(7, 8, 9)
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
babblebabble: rejects a valid program
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## Metadata of an array of any rank

```babble
def info = fn io (a: array of (int, dyn...)): void -> (
    println(a.rank(), " ", a.dim(0), " ", a.dim(-1), " ", a.size(), " ", a.isContiguous(), " ", a.shape().size())
)
info(m)
info(v)
```

```stdout
2 2 3 6 true 2
1 3 3 3 true 1
```

## Metadata of a slice of any rank

```babble
def info = fn io (a: slice of (int, dyn...)): void -> (
    println(a.rank(), " ", a.dim(0), " ", a.dim(-1), " ", a.size(), " ", a.isContiguous(), " ", a.shape().size())
)
info(m.transpose())
info(v.slice((0..<3).step(2)))
```

```stdout
2 3 2 6 false 2
1 2 2 2 false 1
```

## at reads and writes with the index count of the actual rank

```babble
def two = fn (a: mut array of (int, dyn...)): int -> (a.at(1, 2) = 5; a.at(1, 2) + a.at(0, 1))
def one = fn (a: mut array of (int, dyn...)): int -> (a.at(1) = 6; a.at(1) + a.at(0))
def sl = fn (a: mut slice of (int, dyn...)): int -> (a.at(1) = 4; a.at(1) + a.at(2))
assert(two(array of int (2, 3)) == 5 and one((array of int).of(1, 2)) == 7)
assert(sl((array of int).of(1, 2, 3).asSliceMut()) == 7)
```

## at with a wrong index count throws

```babble
def two = fn (a: array of (int, dyn...)): int -> (a.at(0, 0))
def one = fn (a: slice of (int, dyn...)): int -> (a.at(0))
assert(two(m) == 0 and fails(fn volatile () -> (two(v))))
assert(one(v.asSlice()) == 7 and fails(fn volatile () -> (one(m.asSlice()))))
```

## asSlice, copyOf, and flattenView keep every element

```babble
def f = fn (a: array of (int, dyn...)): int -> (a.asSlice().size() + a.copyOf().size() + a.flattenView().size())
def g = fn (a: slice of (int, dyn...)): int -> (a.toArray().size() + a.flattenView().size())
assert(f(m) == 18 and f(v) == 9 and g(m.asSlice()) == 12 and g(v.asSlice()) == 6)
```

## sliceAxis keeps the rank and select removes one axis

```babble
def cut = fn (a: array of (int, dyn...)): int -> (a.sliceAxis(0, 1..<2).size())
def row = fn (a: array of (int, dyn...)): int -> (a.select(0, 1).size())
assert(cut(m) == 3 and cut(v) == 1 and row(m) == 3)
assert(fails(fn volatile () -> (row(v))))
```

## transpose and permute need enough axes

```babble
def t = fn (a: array of (int, dyn...)): int -> (a.transpose(0, 1).dim(0))
def p = fn (a: slice of (int, dyn...)): int -> (a.permute(1, 0).dim(0))
assert(t(m) == 3 and p(m.asSlice()) == 3)
assert(fails(fn volatile () -> (t(v))) and fails(fn volatile () -> (p(v.asSlice()))))
```

## slice takes one selector for each axis

```babble
def two = fn (a: array of (int, dyn...)): int -> (a.slice(1, 0..<2).size())
def one = fn (a: slice of (int, dyn...)): int -> (a.slice(1..<3).size())
assert(two(m) == 2 and one(v.asSlice()) == 2)
assert(fails(fn volatile () -> (two(v))) and fails(fn volatile () -> (one(m.asSlice()))))
```

## splitAt and chunks divide the first axis

```babble
def l = fn (a: array of (int, dyn...)): int -> (def (x, y) = a.splitAt(1); x.size() * 10 + y.size())
def c = fn (a: slice of (int, dyn...)): int -> (var n = 0; for s in a.chunks(2) do (n = n * 10 + s.size()); n)
assert(l(m) == 33 and l(v) == 12 and c(m.asSlice()) == 6 and c(v.asSlice()) == 21)
```

## fill and copyTo accept any rank

```babble
def f = fn (a: mut array of (int, dyn...)): void -> (a.fill(4))
def c = fn (a: array of (int, dyn...), d: mut array of (int, dyn...)): void -> (a.copyTo(d))
def x = array of int (2, 3)
def y = array of int (3)
f(y)
assert(y.at(2) == 4)
c(m, x)
c(v, y)
assert(x == m and y == v)
```

## copyTo an array of another rank throws

```babble
def c = fn (a: array of (int, dyn...), d: mut array of (int, dyn...)): void -> (a.copyTo(d))
try (c(m, array of int (6)); println("copied")) catch (println("rejected"))
```

```stdout
rejected
```

## reshapeView gives a value of any rank a fixed shape

```babble
def r = fn (a: array of (int, dyn...)): int -> (a.reshapeView of (3, 1) ().at(2, 0))
assert(r(v) == 9 and fails(fn volatile () -> (r(m))))
```

## A type test recovers the rank

```babble
def kind = fn (a: array of (int, dyn...)): string -> (
    if a is array of (int, dyn, dyn) then ("matrix") else if a is array of int then ("vector") else ("other")
)
assert(kind(m) == "matrix" and kind(v) == "vector" and kind(array of int (1, 1, 1)) == "other")
```

## A cast to a fixed rank checks the rank

```babble
def f = fn (a: array of (int, dyn...)): int -> ((a as array of (int, dyn, dyn)).at(1, 1))
assert(f(m) == 11 and fails(fn volatile () -> (f(v))))
```

## Iterating a value of any rank visits its first axis

```babble
def n = fn (a: slice of (int, dyn...)): int -> (var k = 0; for _ in a do (k += 1); k)
assert(n(m.asSlice()) == 2 and n(v.asSlice()) == 3)
```

## transpose without axes swaps the last two

```babble
def t = fn (a: array of (int, dyn...)): int -> (a.transpose().dim(0))
def cube = array of int (2, 3, 4)
assert(t(m) == 3 and t(cube) == 2 and fails(fn volatile () -> (t(v))))
```

## flattenView joins the axes that are named

```babble
def f = fn (a: array of (int, dyn...)): int -> (a.flattenView(1).dim(1))
def g = fn (a: slice of (int, dyn...)): int -> (a.flattenView(0, 1).dim(0))
def cube = array of int (2, 3, 4)
assert(f(cube) == 12 and g(cube.asSlice()) == 6)
```
