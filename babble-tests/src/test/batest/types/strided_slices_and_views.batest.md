# Positive-strided 1-D and N-D slices: multi-axis slicing, structural views, and overlap-safe bulk ops

References: `BIP108` (`BIP108-D4`, `BIP108-D7`, `BIP108-D10`, `BIP108-D11`).

```babble
# babble preamble
def grid4x6 = fn (): mut unique array of (int, 4, 6) -> (
    array of int (4, 6, fn (r: int, c: int): int -> (r * 10 + c))
)
```

```skip
babblebabble: rejects a valid program; reports a different diagnostic
interpreter-lean: unsupported: 'array'; expects a compile-time diagnostic; unsupported: float literal
```

## Multi-axis .slice and .sliceMut with _ wildcards and int cross-sections

```babble
def g = grid4x6()
def row1: slice of (int, 6) = g.slice(1, _)
def col3: mut slice of (int, 4) = g.sliceMut(_, 3)
assert(row1.toArray() == (array of int).of(10, 11, 12, 13, 14, 15))
assert(not col3.isContiguous())
col3.at(2) = 99
assert(g.at(2, 3) == 99)
```

## Multi-axis stepped sub-box sliceMut and compound assignment

```babble
def g = grid4x6()
def sub: mut slice of (int, 2, 3) = g.sliceMut((0..<4).step(2), 1..3)
assert(not sub.isContiguous())
sub.at(1, 2) += 100
assert(g.at(2, 3) == 123 and sub.toString() == "[[1, 2, 3], [21, 22, 123]]")
```

## Algebraic constant range spans and empty boundary slices

```babble
def g = grid4x6()
def off = literally (1)
def span: slice of (int, 4, 3) = g.slice(_, off..<off + 3)
def emptyMid = g.slice(2..<2, _)
def emptyEnd = g.slice(4..<4, 6..<6)
assert(span.dim(1) == 3 and span.at(3, 2) == 33)
assert(emptyMid.size() == 0 and emptyMid.isContiguous() and emptyEnd.size() == 0)
```

## Chained strided sub-slicing composes offsets and strides

```babble
def g = grid4x6()
def chained = g.slice((0..<4).step(2), (1..<6).step(2)).slice(1..1, 1..<3)
assert(chained.shape() == (array of int).of(1, 2))
assert(chained.at(0, 0) == 23 and chained.at(0, 1) == 25)
```

## sliceAxis, select, transpose, and permute preserve zero-copy aliasing

```babble
def cube = array of int (2, 3, 4, fn (b, r, c) -> (b * 100 + r * 10 + c))
def s1 = cube.sliceAxis(1, 1..<3)
def sel = cube.selectMut(0, 1)
def tr = sel.transposeMut()
def pm = cube.permuteMut(2, 0, 1)
assert(s1.shape() == (array of int).of(2, 2, 4) and s1.at(1, 1, 3) == 123)
tr.at(3, 2) = 777
pm.at(1, 0, 2) = 555
assert(cube.at(1, 2, 3) == 777 and cube.at(0, 2, 1) == 555)
```

## Nominal axis labels work across sliceAxis, select, and transpose

```babble
def m: mut array of (int, row: 3, col: 4) = (array of (int, row: 3, col: 4))(fn (r, c) -> (r * 10 + c))
def sub = m.sliceAxis("col", 1..<3)
def col2 = m.selectMut("col", 2)
def mt = m.transpose("col", "row")
col2.at(1) = 88
assert(sub.dim("row") == 3 and sub.dim("col") == 2)
assert(mt.dim("col") == 4 and mt.dim("row") == 3 and mt.at(2, 1) == 88)
```

## Contiguous flattenView and partial flattenView(startAxis, endAxis) on outer-strided views

```babble
def cube = array of int (4, 2, 3, fn (b, r, c) -> (b * 10 + r * 3 + c))
def flatAll: mut slice of (int, 24) = cube.flattenViewMut()
flatAll.at(7) = 999
assert(cube.at(1, 0, 1) == 999)
def outerStrided = cube.slice((0..<4).step(2), _, _)
assert(not outerStrided.isContiguous())
def innerFlat: slice of (int, 2, 6) = outerStrided.flattenView(1, 2)
assert(innerFlat.at(1, 5) == 25)
```

## Unified RoPE reshapeViewMut + transposeMut and inferred dyn axis

```babble
def buf = (array of float).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def half: dim = 3
def neox = buf.reshapeViewMut of (2, half) ().transposeMut()
def dynView = buf.asSlice().reshapeView of (dyn, 2) ()
assert(neox.at(2, 0) == 3.0f and neox.at(2, 1) == 6.0f and dynView.dim(0) == 3)
neox.at(1, 1) = 50.0f
assert(buf.at(4) == 50.0f and dynView.at(2, 0) == 50.0f)
```

## Axis-parameterized splitAt and splitAtMut

```babble
def g = grid4x6()
def (top, bot) = g.splitAt(1)
def (left, right) = g.splitAtMut(1, 2)
assert(top.shape() == (array of int).of(1, 6) and bot.shape() == (array of int).of(3, 6))
assert(left.shape() == (array of int).of(4, 2) and right.shape() == (array of int).of(4, 4))
right.at(3, 3) = 444
assert(g.at(3, 5) == 444)
```

## Axis-parameterized chunksMut and strided fill

```babble
def g = grid4x6()
def colTiles = g.chunksMut(1, 4)
assert(colTiles.size() == 2 and colTiles.at(0).dim(1) == 4 and colTiles.at(1).dim(1) == 2)
colTiles.at(1).fill(-1)
assert(g.at(0, 4) == -1 and g.at(2, 5) == -1 and g.at(2, 3) == 23)
```

## Forward and backward overlap-safe 1-D slice copyTo

```babble
def a = (array of int).of(0, 1, 2, 3, 4, 5, 6, 7)
a.slice(0..<6).copyTo(a.sliceMut(2..<8))
assert(a == (array of int).of(0, 1, 0, 1, 2, 3, 4, 5))
a.slice(2..<8).copyTo(a.sliceMut(0..<6))
assert(a == (array of int).of(0, 1, 2, 3, 4, 5, 4, 5))
```

## 2-D transpose self-overlapping copyTo and shaped strided toArray

```babble
def sq = (array of (int, 3, 3)).of(1, 2, 3, 4, 5, 6, 7, 8, 9)
sq.transpose().copyTo(sq.asSliceMut())
assert(sq == (array of (int, 3, 3)).of(1, 4, 7, 2, 5, 8, 3, 6, 9))
assert(sq.slice(_, (0..<3).step(2)).toArray() == (array of (int, 3, 2)).of(1, 7, 2, 8, 3, 9))
```

## Structural equality, hashing, and cross-section iteration on strided slices

```babble
def s1 = (array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6).transpose()
def s2 = (array of (int, 3, 2)).of(1, 4, 2, 5, 3, 6).asSlice()
assert(s1 == s2 and s1.hashCode() == s2.hashCode())
var acc = 0
for row in s1 do (acc = acc * 10 + row.at(1))
assert(acc == 456)
```

## Existential dimension unpacking via slice.withDims

```babble
def s: slice of (int, dyn, dyn) = grid4x6().transpose()
def wd = s.withDims(fn of (R: dim, C: dim) (v: slice of (int, R, C)): int -> (
    v.dim(0) * 10 + v.dim(1)
))
assert(wd == 64)
```

## Strided 1-D byte slice supports getU8 while multi-byte LE/BE requires stride == 1

```babble
def raw = (array of byte).of(byte(10), byte(20), byte(30), byte(40), byte(50), byte(60))
def even = raw.slice((0..<6).step(2))
assert(not even.isContiguous() and even.getU8(0) == 10 and even.getU8(2) == 50)
discard(even.getI16LE(0))
```

```error
java.lang.IllegalArgumentException: requires a contiguous unit-stride byte slice
```

## Runtime reshapeView on non-contiguous strided slice throws IllegalStateException

```babble
def g = grid4x6()
def strided = g.slice(_, (0..<6).step(2))
discard(strided.reshapeView of (6, 2) ())
```

```error
java.lang.IllegalStateException: reshapeView requires a contiguous slice
```

## Runtime flattenView across non-contiguous inner axes throws IllegalStateException

```babble
def g = grid4x6()
discard(g.transpose().flattenView())
```

```error
java.lang.IllegalStateException: flattenView requires a contiguous slice
```

## Runtime dynamic reversed range rejected in slice

```babble
def a: array of int = (array of int).of(1, 2, 3, 4)
def rev = literally ((0..<4).reversed())
discard(a.slice(rev))
```

```error
java.lang.IllegalArgumentException: Reversed range is not allowed in slice
```

## Compile-time rejection of reversed range, static OOB range, and all-int .slice(...)

```babble
def g = grid4x6()
def r1 = g.slice((0..<4).reversed(), _)
def r2 = g.slice(0..<5, _)
def r3 = g.slice(1, 2)
discard(r1.size() + r2.size() + r3.size())
```

```diagnostic
error[E0239]: Reversed range is not allowed in slice (strides must be >= 1)
  --> <input>:5:18
   |
 5 | def r1 = g.slice((0..<4).reversed(), _)
   |                  ^^^^^^^^^^^^^^^^^^

error[E0239]: Slice range out of bounds: end 5 exceeds axis 0 extent 4
  --> <input>:6:18
   |
 6 | def r2 = g.slice(0..<5, _)
   |                  ^^^^^

error[E0240]: Slice rank mismatch: all-index .slice() reduces all axes to a scalar; use .at(...) instead
  --> <input>:7:10
   |
 7 | def r3 = g.slice(1, 2)
   |          ^^^^^^^^^^^^^
```

## Compile-time rejection of mutating const slice, missing reshapeView shape, and count mismatch

```babble
def g = grid4x6()
def ro = g.slice(_, 0..<2)
ro.at(0, 0) = 1
def b1 = g.reshapeView()
def b2 = g.reshapeView of (5, 5) ()
discard(b1.size() + b2.size())
```

```diagnostic
error[E0306]: Cannot assign to .at() through const borrowed reference
  --> <input>:6:1
   |
 6 | ro.at(0, 0) = 1
   | ^^^^^^^^^^^^^^^

error[E0222]: reshapeView requires explicit target shape: x.reshapeView of (...) ()
  --> <input>:7:10
   |
 7 | def b1 = g.reshapeView()
   |          ^^^^^^^^^^^^^^^

error[E0240]: reshapeView element-count mismatch: cannot reshape (4, 6) to (5, 5)
  --> <input>:8:10
   |
 8 | def b2 = g.reshapeView of (5, 5) ()
   |          ^^^^^^^^^^^^^^^^^^^^^^^
```
