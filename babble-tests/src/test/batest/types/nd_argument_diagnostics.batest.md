# Diagnostics of array, slice, and tensor view arguments

References: `BIP108` (`BIP108-D3`, `BIP108-D4`, `BIP108-D8`, `BIP108-D11`).

```babble
# babble preamble
def m = array of int (2, 3, fn (r, c) -> (r * 10 + c))
def v = (array of int).of(7, 8, 9)
def t = (tensor of (float, 2, 3)).ones()
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: 'tensor'; expects a compile-time diagnostic
```

## at rejects a spread index

```babble
m.at(...list(0, 1))
```

```diagnostic
error[E0220]: Positional index arguments required in at
  --> <input>:4:6
   |
 4 | m.at(...list(0, 1))
   |      ^^^^^^^^^^^^^
```

## An element write needs one index for each axis

```babble
array of int (2, 2).at(0) = 1
```

```diagnostic
error[E0240]: Array rank mismatch: .at() expects 2 index argument(s) for (2, 2), got 1
  --> <input>:4:1
   |
 4 | array of int (2, 2).at(0) = 1
   | ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## slice rejects a range built from an undefined name

```babble
m.slice(nowhere..<2, _)
```

```diagnostic
error[E0101]: No such name: nowhere
  --> <input>:4:9
   |
 4 | m.slice(nowhere..<2, _)
   |         ^^^^^^^
```

## A selector with an undefined name reports only the name

```babble
m.slice(nowhere, _)
```

```diagnostic
error[E0101]: No such name: nowhere
  --> <input>:4:9
   |
 4 | m.slice(nowhere, _)
   |         ^^^^^^^
```

## slice rejects a run-time step known to be zero or less

```babble
def f = fn volatile (k: int(<= 0)): any -> (m.slice((0..<2).step(k), _).size())
```

```diagnostic
error[E0239]: Slice range step must be > 0, got [-2147483648..0]
  --> <input>:4:66
   |
 4 | def f = fn volatile (k: int(<= 0)): any -> (m.slice((0..<2).step(k), _).size())
   |                                                                  ^
```

## slice rejects a run-time start known to be negative

```babble
def f = fn volatile (k: int(< 0)): int -> (m.slice(k..<2, _).size())
```

```diagnostic
error[E0239]: Slice range out of bounds: start [-2147483648..-1] < 0
  --> <input>:4:52
   |
 4 | def f = fn volatile (k: int(< 0)): int -> (m.slice(k..<2, _).size())
   |                                                    ^^^^^
```

## sliceAxis rejects an axis with an undefined name

```babble
m.sliceAxis(nowhere, 0..<1)
```

```diagnostic
error[E0101]: No such name: nowhere
  --> <input>:4:13
   |
 4 | m.sliceAxis(nowhere, 0..<1)
   |             ^^^^^^^
```

## transpose takes no more than two axes

```babble
m.transpose(0, 1, 2)
```

```diagnostic
error[E0220]: Wrong number of arguments for transpose: expected 0..2, got 3
  --> <input>:4:1
   |
 4 | m.transpose(0, 1, 2)
   | ^^^^^^^^^^^^^^^^^^^^
```

## transpose needs both axes

```babble
m.transpose(0)
```

```diagnostic
error[E0220]: transpose expects 0 or 2 axis arguments, got 1
  --> <input>:4:1
   |
 4 | m.transpose(0)
   | ^^^^^^^^^^^^^^
```

## transpose rejects a one-axis array

```babble
v.transpose()
```

```diagnostic
error[E0240]: Slice rank mismatch: transpose() requires rank >= 2, got (3)
  --> <input>:4:1
   |
 4 | v.transpose()
   | ^^^^^^^^^^^^^
```

## select rejects a one-axis slice

```babble
v.asSlice().select(0, 1)
```

```diagnostic
error[E0240]: Slice rank mismatch: .select() requires rank >= 2, got (3) (use .at(i) on 1-D)
  --> <input>:4:1
   |
 4 | v.asSlice().select(0, 1)
   | ^^^^^^^^^^^^^^^^^^^^^^^^
```

## gemv needs a matrix operand

```babble
# skip babblebabble: reports a different diagnostic
def d = array of double (2)
d.asSliceMut().gemv(1.0, d.asSlice(), d.asSlice(), 0.0)
```

```diagnostic
error[E0240]: Slice rank mismatch: gemv matrix a must be 2-D (M, K), got (2)
  --> <input>:5:26
   |
 5 | d.asSliceMut().gemv(1.0, d.asSlice(), d.asSlice(), 0.0)
   |                          ^^^^^^^^^^^
```

## dot needs elements of type float or double

```babble
v.dot(v)
```

```diagnostic
error[E0232]: No such name in array of (int, 3): dot
  --> <input>:4:1
   |
 4 | v.dot(v)
   | ^^^^^
```

## array.rows rejects a value that is no row

```babble
array.rows(1, 2)
```

```diagnostic
error[E0220]: array.rows arguments must be array or slice rows, got int
  --> <input>:4:12
   |
 4 | array.rows(1, 2)
   |            ^
```

## array.rows needs a row

```babble
array.rows()
```

```diagnostic
error[E0220]: array.rows requires at least one row argument
  --> <input>:4:1
   |
 4 | array.rows()
   | ^^^^^^^^^^^^
```

## A size must be an integer

```babble
array of int (2.0, 3)
```

```diagnostic
error[E0201]: Type error: expected int, got double
  --> <input>:4:15
   |
 4 | array of int (2.0, 3)
   |               ^^^
```

## A factory rejects a callback with the wrong parameter count

```babble
# skip babblebabble: reports a different diagnostic
array of int (2, 2, fn (r) -> (r))
```

```diagnostic
error[E0201]: Type error: expected (i0: int, i1: int): int, got (r)
  --> <input>:4:21
   |
 4 | array of int (2, 2, fn (r) -> (r))
   |                     ^^^^^^^^^^^^^

error[E0202]: Missing type: r
  --> <input>:4:25
   |
 4 | array of int (2, 2, fn (r) -> (r))
   |                         ^
```

## A factory without an element type needs an initial value

```babble
array(2, 3)
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for array
  --> <input>:4:1
   |
 4 | array(2, 3)
   | ^^^^^^^^^^^
```

## Tensor slice rejects an unsupported selector

```babble
t.slice("a", _)
```

```diagnostic
error[E0232]: Slice selector must be _, range of int, or int, got string
  --> <input>:4:9
   |
 4 | t.slice("a", _)
   |         ^^^
```

## Tensor slice keeps at least one axis

```babble
t.slice(0, 0)
```

```diagnostic
error[E0240]: Tensor rank mismatch: all-index .slice() reduces all axes to a scalar; use .at(...) instead
  --> <input>:4:1
   |
 4 | t.slice(0, 0)
   | ^^^^^^^^^^^^^
```

## Tensor slice needs a selector for each axis

```babble
t.slice(_)
```

```diagnostic
error[E0240]: Tensor rank mismatch: .slice() expects 2 selector(s) for (2, 3), got 1
  --> <input>:4:1
   |
 4 | t.slice(_)
   | ^^^^^^^^^^
```

## Tensor slice rejects a reversed range

```babble
t.slice((0..<2).reversed(), _)
```

```diagnostic
error[E0239]: Reversed range is not allowed in slice (strides must be >= 1)
  --> <input>:4:9
   |
 4 | t.slice((0..<2).reversed(), _)
   |         ^^^^^^^^^^^^^^^^^^
```

## Tensor sliceAxis rejects a reversed range

```babble
t.sliceAxis(0, (0..<2).reversed())
```

```diagnostic
error[E0239]: Reversed range is not allowed in slice (strides must be >= 1)
  --> <input>:4:16
   |
 4 | t.sliceAxis(0, (0..<2).reversed())
   |                ^^^^^^^^^^^^^^^^^^
```

## Tensor sliceAxis takes two arguments

```babble
t.sliceAxis(0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.sliceAxis: expected 2, got 1
  --> <input>:4:1
   |
 4 | t.sliceAxis(0)
   | ^^^^^^^^^^^^^^
```

## Tensor sliceAxis rejects an axis out of range

```babble
t.sliceAxis(3, 0..<1)
```

```diagnostic
error[E0205]: Axis 3 out of bounds for rank 2
  --> <input>:4:13
   |
 4 | t.sliceAxis(3, 0..<1)
   |             ^
```

## Tensor select takes two arguments

```babble
t.select(0)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.select: expected 2, got 1
  --> <input>:4:1
   |
 4 | t.select(0)
   | ^^^^^^^^^^^
```

## copyTo rejects a target that is no array

```babble
m.copyTo(3)
```

```diagnostic
error[E0303]: copyTo expects a mut array or mut slice destination, got int
  --> <input>:4:10
   |
 4 | m.copyTo(3)
   |          ^
```

## copyTo rejects a target of another shape

```babble
m.copyTo(array of int (3, 2))
```

```diagnostic
error[E0240]: Slice shape mismatch: axis 0 has 2 vs 3
  --> <input>:4:1
   |
 4 | m.copyTo(array of int (3, 2))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## copyTo with offsets needs a one-axis target

```babble
m.copyTo(array of int (2, 3), 0, 0, 2)
```

```diagnostic
error[E0220]: Offset/length arguments on copyTo are only supported on 1-D arrays/slices; slice N-D views first
  --> <input>:4:1
   |
 4 | m.copyTo(array of int (2, 3), 0, 0, 2)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## fill rejects a value of another type

```babble
m.fill("a")
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:4:8
   |
 4 | m.fill("a")
   |        ^^^
```

## reshapeView needs a target shape

```babble
m.reshapeView()
```

```diagnostic
error[E0222]: reshapeView requires explicit target shape: x.reshapeView of (...) ()
  --> <input>:4:1
   |
 4 | m.reshapeView()
   | ^^^^^^^^^^^^^^^
```

## reshapeView rejects another element count

```babble
m.reshapeView of (4) ()
```

```diagnostic
error[E0240]: reshapeView element-count mismatch: cannot reshape (2, 3) to (4)
  --> <input>:4:1
   |
 4 | m.reshapeView of (4) ()
   | ^^^^^^^^^^^^^^^^^^^^
```

## permute rejects a repeated axis

```babble
m.permute(0, 0)
```

```diagnostic
error[E0102]: Duplicate axis in permute: 0
  --> <input>:4:14
   |
 4 | m.permute(0, 0)
   |              ^
```

## splitAt takes one or two arguments

```babble
m.splitAt(0, 1, 2)
```

```diagnostic
error[E0220]: Wrong number of arguments for splitAt: expected 1..2, got 3
  --> <input>:4:1
   |
 4 | m.splitAt(0, 1, 2)
   | ^^^^^^^^^^^^^^^^^^
```

## A slice has no copyOf

```babble
m.asSlice().copyOf()
```

```diagnostic
error[E0201]: No such name in slice of (int, 2, 3): copyOf
  --> <input>:4:1
   |
 4 | m.asSlice().copyOf()
   | ^^^^^^^^^^^^^^^^^^
```

## A member that does not exist names the receiver type

```babble
m.nowhere(1)
```

```diagnostic
error[E0232]: No such name in array of (int, 2, 3): nowhere
  --> <input>:4:1
   |
 4 | m.nowhere(1)
   | ^^^^^^^^^
```

## dim rejects an axis out of range

```babble
m.dim(2)
```

```diagnostic
error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:4:7
   |
 4 | m.dim(2)
   |       ^
```

## size takes no argument

```babble
m.size(1)
```

```diagnostic
error[E0220]: Wrong number of arguments for size: expected 0, got 1
  --> <input>:4:1
   |
 4 | m.size(1)
   | ^^^^^^^^^
```

## Range slices are not values

```babble
def s = (v.slice)(0..<2)
def u = (t.sliceAxis)(0, 0..<1)
def w = t.sum
```

```diagnostic
error[E0232]: Method 'slice' on array of (int, 3) must be called directly
  --> <input>:4:10
   |
 4 | def s = (v.slice)(0..<2)
   |          ^^^^^^^

error[E0201]: Method 'sliceAxis' on tensor of (float, 2, 3) must be called directly
  --> <input>:5:10
   |
 5 | def u = (t.sliceAxis)(0, 0..<1)
   |          ^^^^^^^^^^^

error[E0201]: Method 'sum' on tensor of (float, 2, 3) must be called directly
  --> <input>:6:9
   |
 6 | def w = t.sum
   |         ^^^^^
```
