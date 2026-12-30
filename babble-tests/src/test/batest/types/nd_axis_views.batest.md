# Axis-parameterized views: runtime axes, partial flattening, rank-1 receivers, and runtime failures

References: `BIP108` (`BIP108-D4`, `BIP108-D7`).

```babble
# babble preamble
def cube = fn (): mut unique array of (int, 2, 3, 4) -> (
    array of int (2, 3, 4, fn (b: int, r: int, c: int): int -> (b * 100 + r * 10 + c))
)
def grid = fn (): mut unique array of (int, 2, 3) -> (
    array of int (2, 3, fn (r: int, c: int): int -> (r * 10 + c))
)
def opaque = fn (i: int): int -> (literally (i))
def hide = fn (s: slice of (int, dyn, dyn)): slice of (int, dyn, dyn) -> (s)
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
babblebabble: rejects a valid program; reports a different diagnostic
interpreter-lean: unsupported: 'array'; unsupported: function with array; expects a compile-time diagnostic
```

## sliceAxis, select, splitAt, and chunks accept an axis known only at run time

```babble
def g = cube()
def axis = opaque(1)
def (left, right) = g.splitAt(axis, 1)
assert(g.sliceAxis(axis, 1..<3).at(1, 1, 3) == 123)
assert(g.select(axis, 2).at(1, 3) == 123)
assert(left.dim(1) == 1 and right.at(1, 1, 3) == 123)
assert(g.chunks(axis, 2).at(1).at(1, 0, 3) == 123)
```

## Runtime axes work the same on a strided view

```babble
def v = cube().slice(_, _, (0..<4).step(3))
def axis = opaque(2)
def (left, right) = v.splitAt(axis, 1)
assert(v.sliceAxis(axis, 1..<2).at(1, 2, 0) == 123)
assert(v.select(axis, 1).at(1, 2) == 123)
assert(left.at(1, 2, 0) == 120 and right.at(1, 2, 0) == 123)
assert(v.chunks(axis, 1).at(1).at(1, 2, 0) == 123)
```

## A negative runtime axis counts from the last one

```babble
def g = cube()
assert(g.select(opaque(-1), 3).at(1, 2) == 123)
assert(g.sliceAxis(opaque(-3), 1..<2).at(0, 2, 3) == 123)
```

## transpose without axes swaps the last two

```babble
def g = cube()
assert(g.transpose().at(1, 3, 2) == 123)
assert(g.transpose() == g.transpose(-1, -2) and g.transpose(1, 1) == g.asSlice())
assert(g.asSlice().transpose().transpose() == g.asSlice())
```

## flattenView merges the requested run of axes

```babble
def g = cube()
assert(g.flattenView(1).at(1, 11) == 123 and g.flattenView(0, 1).at(5, 3) == 123)
assert(g.flattenView(1, -1).at(1, 11) == 123 and g.asSlice().flattenView().at(23) == 123)
assert(g.slice(_, _, 1..<3).flattenView(0, 1).at(5, 1) == 122)
```

## reshapeView to one axis and back shares the elements

```babble
def g = grid()
def line = g.reshapeViewMut of (6) ()
line.at(5) = 99
assert(g.at(1, 2) == 99 and line.reshapeView of (3, 2) ().at(2, 1) == 99)
assert(g.asSlice().reshapeView of (dyn) ().at(5) == 99)
```

## slice with only wildcards keeps every element

```babble
def g = grid()
assert(g.asSlice().slice(_, _) == g.asSlice())
assert((array of int).of(4, 5).slice(_).at(1) == 5)
```

## Rank-1 arrays and slices answer the metadata questions

```babble
def a = (array of int).of(1, 2, 3)
def s = a.asSlice()
assert(a.rank() == 1 and a.dim(0) == 3 and a.isContiguous() and a.shape() == (array of int).of(3))
assert(s.rank() == 1 and s.dim(-1) == 3 and s.isContiguous() and s.shape() == a.shape())
```

## Rank-1 arrays accept the axis form of every view

```babble
def a = (array of int).of(1, 2, 3)
def (x, y) = a.splitAt(opaque(0), 1)
assert(x.at(0) == 1 and y.at(1) == 3 and a.chunks(opaque(0), 2).at(1).at(0) == 3)
assert(a.sliceAxis(opaque(0), 1..<3).at(0) == 2 and a.permute(0).at(1) == 2)
assert(a.transpose(0, 0).at(2) == 3 and a.flattenView().at(2) == 3)
```

## Rank-1 strided slices accept the axis form of every view

```babble
def s = (array of int).of(1, 0, 2, 0, 3).slice((0..<5).step(2))
def (x, y) = s.splitAt(opaque(0), 1)
assert(x.at(0) == 1 and y.at(1) == 3 and s.chunks(opaque(0), 2).at(1).at(0) == 3)
assert(s.sliceAxis(opaque(0), 1..<3).at(0) == 2 and s.permute(0).at(1) == 2)
assert(s.transpose(0, 0).at(2) == 3)
```

## Views of an array with an empty axis stay empty

```babble
def e = array of int (3, 0, 2)
assert(e.transpose(0, 2).shape() == (array of int).of(2, 0, 3))
assert(e.select(0, 2).size() == 0 and e.select(2, 1).size() == 0)
assert(e.flattenView().size() == 0 and e.flattenView(1, 2).dim(1) == 0)
assert(e.chunks(1, 4).size() == 0 and e.sliceAxis(0, 1..<3).dim(0) == 2)
```

## copyTo between contiguous and strided 2-D views

```babble
def src = grid()
def dst = array of int (2, 3)
src.copyTo(dst)
assert(dst == src)
def wide = array of int (2, 6)
src.copyTo(wide.sliceMut(_, (0..<6).step(2)))
assert(wide.at(1, 4) == 12 and wide.at(1, 5) == 0)
wide.slice(_, (0..<6).step(2)).copyTo(dst.sliceMut(_, _))
assert(dst == src)
```

## Runtime reshapeView rejects a wrong or indivisible element count

```babble
def v = hide(grid().asSlice())
assert(fails(fn () -> (v.reshapeView of (4, 2) ())))
assert(fails(fn () -> (v.reshapeView of (dyn, 4) ())))
assert(not fails(fn () -> (v.reshapeView of (dyn, 2) ())))
```

## Runtime indices and ranges outside a dynamic axis throw

```babble
def v = hide(grid().asSlice())
assert(fails(fn () -> (v.slice(_, opaque(3)))) and fails(fn () -> (v.slice(opaque(-1), _))))
assert(fails(fn () -> (v.slice(_, 1..<4))) and fails(fn () -> (v.sliceAxis(0, 0..<3))))
assert(fails(fn () -> (v.select(1, 3))) and not fails(fn () -> (v.select(1, 2))))
```

## Runtime splits, chunks, and axes outside the shape throw

```babble
def v = hide(grid().asSlice())
assert(fails(fn () -> (v.splitAt(1, 4))) and fails(fn () -> (v.splitAt(0, opaque(-1)))))
assert(fails(fn () -> (v.chunks(opaque(0)))) and fails(fn () -> (v.select(opaque(2), 0))))
assert(not fails(fn () -> (v.splitAt(1, 3))))
```

## Runtime copyTo between different shapes throws before writing

```babble
def dst = array of int (3, 2, init: 7)
var threw = false
try (hide(grid().asSlice()).copyTo(dst)) catch (threw = true)
assert(threw and dst == array of int (3, 2, init: 7))
```

## Runtime select index out of bounds

```babble
discard(hide(grid().asSlice()).select(0, 2))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2
```

## Runtime partial flattenView across a gap between rows

```babble
discard(cube().slice(_, _, 0..<2).flattenView(1, 2))
```

```error
java.lang.IllegalStateException: flattenView requires contiguous axes
```
