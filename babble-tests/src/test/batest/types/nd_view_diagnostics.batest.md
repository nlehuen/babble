# Compile errors in views, bulk copies, and callbacks on arrays and slices

References: `BIP108` (`BIP108-D4`, `BIP108-D7`, `BIP108-D11`).

```babble
# babble preamble
def grid = fn (): mut unique array of (int, 2, 3) -> (array of int (2, 3))
```

```skip
interpreter-lean: unsupported: 'array'; expects a compile-time diagnostic
```

## slice needs one positional selector per axis

```babble
def g = grid()
discard(g.slice())
discard(g.slice(0))
discard(g.asSlice().slice(_, _, 0))
discard(g.slice(rows: 0, 0..<1))
```

```diagnostic
error[E0220]: slice() requires at least 1 selector argument
  --> <input>:3:9
   |
 3 | discard(g.slice())
   |         ^^^^^^^^^

error[E0240]: Array rank mismatch: .slice() expects 2 selector(s) for (2, 3), got 1
  --> <input>:4:9
   |
 4 | discard(g.slice(0))
   |         ^^^^^^^^^^

error[E0240]: Slice rank mismatch: .slice() expects 2 selector(s) for (2, 3), got 3
  --> <input>:5:9
   |
 5 | discard(g.asSlice().slice(_, _, 0))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Positional selector arguments required in slice
  --> <input>:6:17
   |
 6 | discard(g.slice(rows: 0, 0..<1))
   |                 ^^^^^^^
```

## A selector is a wildcard, an int, or a range of int

```babble
def g = grid()
discard(g.slice("a", _))
discard(g.slice(_, 1.5))
discard(g.slice(_, 0L..<2L))
discard(g.sliceAxis(1, 2))
```

```diagnostic
error[E0232]: Slice selector must be _, range of int, or int, got string
  --> <input>:3:17
   |
 3 | discard(g.slice("a", _))
   |                 ^^^

error[E0232]: Slice selector must be _, range of int, or int, got double
  --> <input>:4:20
   |
 4 | discard(g.slice(_, 1.5))
   |                    ^^^

error[E0201]: Type error: expected int, got long
  --> <input>:5:20
   |
 5 | discard(g.slice(_, 0L..<2L))
   |                    ^^

error[E0201]: Type error: expected int, got long
  --> <input>:5:25
   |
 5 | discard(g.slice(_, 0L..<2L))
   |                         ^^

error[E0232]: Slice range must be range of int, got int
  --> <input>:6:24
   |
 6 | discard(g.sliceAxis(1, 2))
   |                        ^
```

## Static ranges must run forward inside the axis with a positive step

```babble
def g = grid()
discard(g.slice(-1..<2, _))
discard(g.slice(_, 2..<1))
discard(g.slice(_, 0..3))
discard(g.slice(_, (0..<3).step(0)))
discard(g.slice(_, 4))
```

```diagnostic
error[E0239]: Slice range out of bounds: start -1 < 0
  --> <input>:3:17
   |
 3 | discard(g.slice(-1..<2, _))
   |                 ^^^^^^

error[E0239]: Slice range out of bounds: start 2 > end 1
  --> <input>:4:20
   |
 4 | discard(g.slice(_, 2..<1))
   |                    ^^^^^

error[E0239]: Slice range out of bounds: end 4 exceeds axis 1 extent 3
  --> <input>:5:20
   |
 5 | discard(g.slice(_, 0..3))
   |                    ^^^^

error[E0239]: Slice range step must be > 0, got 0
  --> <input>:6:33
   |
 6 | discard(g.slice(_, (0..<3).step(0)))
   |                                 ^

error[E0239]: Array index out of bounds: index 4 on axis 1 of extent 3
  --> <input>:7:20
   |
 7 | discard(g.slice(_, 4))
   |                    ^
```

## sliceAxis and select check the axis, the bounds, and the arity

```babble
def g = grid()
discard(g.sliceAxis(2, 0..<1))
discard(g.sliceAxis(1, 0..<4))
discard(g.sliceAxis(0))
discard(g.select(-3, 0))
discard(g.select(1, 3))
discard(g.select(1))
```

```diagnostic
error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:3:21
   |
 3 | discard(g.sliceAxis(2, 0..<1))
   |                     ^

error[E0239]: Slice range out of bounds: end 4 exceeds axis 1 extent 3
  --> <input>:4:24
   |
 4 | discard(g.sliceAxis(1, 0..<4))
   |                        ^^^^^

error[E0220]: Wrong number of arguments for sliceAxis: expected 2, got 1
  --> <input>:5:9
   |
 5 | discard(g.sliceAxis(0))
   |         ^^^^^^^^^^^^^^

error[E0205]: Axis -3 out of bounds for rank 2
  --> <input>:6:18
   |
 6 | discard(g.select(-3, 0))
   |                  ^^

error[E0239]: Array index out of bounds: index 3 on axis 1 of extent 3
  --> <input>:7:21
   |
 7 | discard(g.select(1, 3))
   |                     ^

error[E0220]: Wrong number of arguments for select: expected 2, got 1
  --> <input>:8:9
   |
 8 | discard(g.select(1))
   |         ^^^^^^^^^^^
```

## Rank-1 arrays and slices have no axis to drop or swap

```babble
def a = (array of int).of(1, 2, 3)
discard(a.select(0, 1))
discard(a.asSlice().select(0, 1))
discard(a.transpose())
```

```diagnostic
error[E0240]: Array rank mismatch: .select() requires rank >= 2, got (3) (use .at(i) on 1-D)
  --> <input>:3:9
   |
 3 | discard(a.select(0, 1))
   |         ^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: .select() requires rank >= 2, got (3) (use .at(i) on 1-D)
  --> <input>:4:9
   |
 4 | discard(a.asSlice().select(0, 1))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: transpose() requires rank >= 2, got (3)
  --> <input>:5:9
   |
 5 | discard(a.transpose())
   |         ^^^^^^^^^^^^^
```

## transpose and permute need every axis exactly once

```babble
# skip babblebabble: reports a different diagnostic
def g = grid()
discard(g.transpose(0))
discard(g.transpose(0, 2))
discard(g.permute(0, 0))
discard(g.permute(0))
discard(g.permute(0, 5))
discard(g.permute())
```

```diagnostic
error[E0220]: transpose expects 0 or 2 axis arguments, got 1
  --> <input>:3:9
   |
 3 | discard(g.transpose(0))
   |         ^^^^^^^^^^^^^^

error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:4:24
   |
 4 | discard(g.transpose(0, 2))
   |                        ^

error[E0102]: Duplicate axis in permute: 0
  --> <input>:5:22
   |
 5 | discard(g.permute(0, 0))
   |                      ^

error[E0240]: Slice rank mismatch: permute expects 2 axes, got 1
  --> <input>:6:9
   |
 6 | discard(g.permute(0))
   |         ^^^^^^^^^^^^

error[E0205]: Axis 5 out of bounds for rank 2
  --> <input>:7:22
   |
 7 | discard(g.permute(0, 5))
   |                      ^

error[E0220]: Wrong number of arguments for permute: expected 1..32, got 0
  --> <input>:8:9
   |
 8 | discard(g.permute())
   |         ^^^^^^^^^^^
```

## flattenView needs an increasing run of valid axes

```babble
def g = grid()
discard(g.flattenView(1, 0))
discard(g.flattenView(2))
discard(g.flattenView(0, 2))
discard(g.flattenView(0, 1, 1))
```

```diagnostic
error[E0201]: flattenView start axis 1 > end axis 0
  --> <input>:3:9
   |
 3 | discard(g.flattenView(1, 0))
   |         ^^^^^^^^^^^^^^^^^^^

error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:4:23
   |
 4 | discard(g.flattenView(2))
   |                       ^

error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:5:26
   |
 5 | discard(g.flattenView(0, 2))
   |                          ^

error[E0220]: Wrong number of arguments for flattenView: expected 0..2, got 3
  --> <input>:6:9
   |
 6 | discard(g.flattenView(0, 1, 1))
   |         ^^^^^^^^^^^^^^^^^^^^^^
```

## reshapeView needs a positive-rank shape and no arguments

```babble
# skip babblebabble: reports a different diagnostic
def g = grid()
discard(g.reshapeView of (3, 2) (1))
discard(g.reshapeViewMut())
discard(g.reshapeView of (missing, 2) ())
```

```diagnostic
error[E0220]: Wrong number of arguments for reshapeView: expected 0, got 1
  --> <input>:3:9
   |
 3 | discard(g.reshapeView of (3, 2) (1))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0222]: reshapeViewMut requires explicit target shape: x.reshapeViewMut of (...) ()
  --> <input>:4:9
   |
 4 | discard(g.reshapeViewMut())
   |         ^^^^^^^^^^^^^^^^^^

error[E0243]: Unknown dimension in tensor shape: missing
  --> <input>:5:27
   |
 5 | discard(g.reshapeView of (missing, 2) ())
   |                           ^^^^^^^
```

## splitAt and chunks check the axis and the arity

```babble
def g = grid()
discard(g.splitAt())
discard(g.splitAt(2, 1))
discard(g.chunks(1, 2, 3))
discard(g.chunks(5, 2))
discard(g.splitAt("a"))
```

```diagnostic
error[E0220]: Wrong number of arguments for splitAt: expected 1..2, got 0
  --> <input>:3:9
   |
 3 | discard(g.splitAt())
   |         ^^^^^^^^^^^

error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:4:19
   |
 4 | discard(g.splitAt(2, 1))
   |                   ^

error[E0220]: Wrong number of arguments for chunks: expected 1..2, got 3
  --> <input>:5:9
   |
 5 | discard(g.chunks(1, 2, 3))
   |         ^^^^^^^^^^^^^^^^^

error[E0205]: Axis 5 out of bounds for rank 2
  --> <input>:6:18
   |
 6 | discard(g.chunks(5, 2))
   |                  ^

error[E0201]: Type error: expected int, got string
  --> <input>:7:19
   |
 7 | discard(g.splitAt("a"))
   |                   ^^^
```

## copyTo needs a sequence of the same shape

```babble
def g = grid()
g.copyTo(array of int (3, 2))
g.copyTo((array of int).of(1, 2))
g.copyTo(5)
g.copyTo(grid(), 0, 0)
g.copyTo()
```

```diagnostic
error[E0240]: Slice shape mismatch: axis 0 has 2 vs 3
  --> <input>:3:1
   |
 3 | g.copyTo(array of int (3, 2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: expected rank 2 (2, 3), got rank 1 (2)
  --> <input>:4:1
   |
 4 | g.copyTo((array of int).of(1, 2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: copyTo expects a mut array or mut slice destination, got int
  --> <input>:5:10
   |
 5 | g.copyTo(5)
   |          ^

error[E0220]: Offset/length arguments on copyTo are only supported on 1-D arrays/slices; slice N-D views first
  --> <input>:6:1
   |
 6 | g.copyTo(grid(), 0, 0)
   | ^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for copyTo: expected 1..4, got 0
  --> <input>:7:1
   |
 7 | g.copyTo()
   | ^^^^^^^^^^
```

## withDims needs a callback whose parameter fits the receiver

```babble
# skip babblebabble: reports a different diagnostic
def v: slice of (int, dyn, dyn) = grid().asSlice()
discard(v.withDims(5))
discard(v.withDims(fn (a: slice of (int, dyn, dyn), b: int): int -> (b)))
discard(v.withDims(fn (a: slice of (string, dyn, dyn)): int -> (1)))
discard(v.withDims())
```

```diagnostic
error[E0201]: withDims expects a callback function, got int
  --> <input>:3:20
   |
 3 | discard(v.withDims(5))
   |                    ^

error[E0220]: withDims callback must accept exactly 1 parameter
  --> <input>:4:20
   |
 4 | discard(v.withDims(fn (a: slice of (int, dyn, dyn), b: int): int -> (b)))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected slice of (string, dyn, dyn), got slice of (int, $D0, $D1)
  --> <input>:5:20
   |
 5 | discard(v.withDims(fn (a: slice of (string, dyn, dyn)): int -> (1)))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for withDims: expected 1, got 0
  --> <input>:6:9
   |
 6 | discard(v.withDims())
   |         ^^^^^^^^^^^^
```

## Tensor views check rank, axis, and bounds like slices

```babble
def t = (tensor of (float, 2, 3)).ones()
discard(t.at())
discard(t.at(0))
discard(t.slice(0, 1, 2, 3, 4))
discard(t.select(2, 0))
discard(t.sliceAxis(0, 0..<3))
discard(t.slice((0..<2).reversed(), _))
```

```diagnostic
error[E0220]: Tensor.at() requires at least 1 index argument
  --> <input>:3:9
   |
 3 | discard(t.at())
   |         ^^^^^^

error[E0240]: Tensor rank mismatch: Tensor.at() expects 2 index argument(s) for (2, 3), got 1
  --> <input>:4:9
   |
 4 | discard(t.at(0))
   |         ^^^^^^^

error[E0240]: Tensor rank mismatch: .slice() expects 2 selector(s) for (2, 3), got 5
  --> <input>:5:9
   |
 5 | discard(t.slice(0, 1, 2, 3, 4))
   |         ^^^^^^^^^^^^^^^^^^^^^^

error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:6:18
   |
 6 | discard(t.select(2, 0))
   |                  ^

error[E0239]: Slice range out of bounds: end 3 exceeds axis 0 extent 2
  --> <input>:7:24
   |
 7 | discard(t.sliceAxis(0, 0..<3))
   |                        ^^^^^

error[E0239]: Reversed range is not allowed in slice (strides must be >= 1)
  --> <input>:8:17
   |
 8 | discard(t.slice((0..<2).reversed(), _))
   |                 ^^^^^^^^^^^^^^^^^^
```
