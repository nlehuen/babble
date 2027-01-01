# Compile errors in multi-dimensional array factories, element access, and rows

References: `BIP108` (`BIP108-D3`, `BIP108-D5`, `BIP108-D6`).

```skip
interpreter-lean: unsupported: 'array'; expects a compile-time diagnostic
```

## A shaped type needs a known element type and valid axes

```babble
# skip babblebabble: reports a different diagnostic
def a = array of (Missing, 2, 3)
def b = array of (int, 2, missing)
discard(a)
discard(b)
```

```diagnostic
error[E0203]: Unknown type: Missing
  --> <input>:1:19
   |
 1 | def a = array of (Missing, 2, 3)
   |                   ^^^^^^^

error[E0243]: Unknown dimension in tensor shape: missing
  --> <input>:2:27
   |
 2 | def b = array of (int, 2, missing)
   |                           ^^^^^^^
```

## A static-shape constructor accepts no size, an init value, or an index callback

```babble
# skip babblebabble: reports a different diagnostic
def ref = (array of (string, 2, 3))()
def sized = (array of (int, 2, 3))(2, 3)
def typed = (array of (int, 2, 3))(init: "x")
def fnArity = (array of (int, 2, 3))(fn (r: int): int -> (r))
discard(ref.size() + sized.size() + typed.size() + fnArity.size())
```

```diagnostic
error[E0122]: No default element: array of (string, 2, 3) has non-null elements
  --> <input>:1:11
   |
 1 | def ref = (array of (string, 2, 3))()
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Static-shaped array of (int, 2, 3) constructor accepts (), (init: v), or a 2-index callback
  --> <input>:2:13
   |
 2 | def sized = (array of (int, 2, 3))(2, 3)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected int, got string
  --> <input>:3:42
   |
 3 | def typed = (array of (int, 2, 3))(init: "x")
   |                                          ^^^

error[E0201]: Type error: expected (i0: int, i1: int): int, got (r: int): int
  --> <input>:4:38
   |
 4 | def fnArity = (array of (int, 2, 3))(fn (r: int): int -> (r))
   |                                      ^^^^^^^^^^^^^^^^^^^^^^^
```

## A dynamic-shape constructor needs one size per axis

```babble
def none = (array of (int, dyn, dyn))()
def few = (array of (int, dyn, 3))(2)
def clash = (array of (int, dyn, 3))(2, 4)
discard(none.size() + few.size() + clash.size())
```

```diagnostic
error[E0220]: Missing parameter: size
  --> <input>:1:12
   |
 1 | def none = (array of (int, dyn, dyn))()
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Array rank mismatch: expected 2 dimension argument(s) for (dyn, 3), got 1
  --> <input>:2:11
   |
 2 | def few = (array of (int, dyn, 3))(2)
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Array shape mismatch: axis 1 expected 3, got 4
  --> <input>:3:41
   |
 3 | def clash = (array of (int, dyn, 3))(2, 4)
   |                                         ^
```

## Sizes are positional and never spread

```babble
def named = array of int (2, cols: 3)
def spread = array of int (...(list of int).of(2, 3), 4)
discard(named.size() + spread.size())
```

```diagnostic
error[E0220]: No such parameter: cols
  --> <input>:1:13
   |
 1 | def named = array of int (2, cols: 3)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0222]: Spread not allowed in array dimensions
  --> <input>:2:28
   |
 2 | def spread = array of int (...(list of int).of(2, 3), 4)
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A size must be an integer and an init value must match the element

```babble
def bad = array of int (2, "x", 3)
def wrong = array of int (2, 3, init: "x")
def bounded = array of (int(1..5)) (2, 3)
discard(bad.size() + wrong.size() + bounded.size())
```

```diagnostic
error[E0201]: Type error: expected int, got string
  --> <input>:1:28
   |
 1 | def bad = array of int (2, "x", 3)
   |                            ^^^

error[E0201]: Type error: expected int, got string
  --> <input>:2:39
   |
 2 | def wrong = array of int (2, 3, init: "x")
   |                                       ^^^

error[E0122]: No default element: array of (int(1..5), 2, 3) does not include 0
  --> <input>:3:15
   |
 3 | def bounded = array of (int(1..5)) (2, 3)
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## An array without an element type cannot be sized

```babble
def bare = array(2, 3)
discard(bare.size())
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for array
  --> <input>:1:12
   |
 1 | def bare = array(2, 3)
   |            ^^^^^^^^^^^
```

## A shaped of factory needs static extents and positional elements

```babble
def dynOf = (array of (int, dyn, 2)).of(1, 2)
def named = (array of (int, 1, 2)).of(1, b: 2)
def spread = (array of (int, 1, 2)).of(...(list of int).of(1, 2))
def typed = (array of (int, 1, 2)).of(1, "x")
discard(dynOf.size() + named.size() + spread.size() + typed.size())
```

```diagnostic
error[E0240]: Array shape mismatch: shaped .of(...) requires static axis extents, got (dyn, 2)
  --> <input>:1:13
   |
 1 | def dynOf = (array of (int, dyn, 2)).of(1, 2)
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: No such parameter: b
  --> <input>:2:42
   |
 2 | def named = (array of (int, 1, 2)).of(1, b: 2)
   |                                          ^^^^

error[E0222]: Spread not allowed in shaped array.of
  --> <input>:3:40
   |
 3 | def spread = (array of (int, 1, 2)).of(...(list of int).of(1, 2))
   |                                        ^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected int, got string
  --> <input>:4:42
   |
 4 | def typed = (array of (int, 1, 2)).of(1, "x")
   |                                          ^^^
```

## Generic element types cannot be allocated

```babble
def make = fn of T (x: T): int -> ((array of (T, 2, 2))(init: x).size())
def rows = fn of T (r: array of T): int -> (array.rows(r, r).size())
def sized = fn of T (n: T): int -> ((array of T? (2, 3)).size())
discard(make(1) + sized(2))
```

```diagnostic
error[E0232]: Generic array creation: array of (T, 2, 2)
  --> <input>:1:36
   |
 1 | def make = fn of T (x: T): int -> ((array of (T, 2, 2))(init: x).size())
   |                                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Generic array creation: array of T
  --> <input>:2:45
   |
 2 | def rows = fn of T (r: array of T): int -> (array.rows(r, r).size())
   |                                             ^^^^^^^^^^^^^^^^

error[E0232]: Generic array creation: array of (T?, 2, 3)
  --> <input>:3:38
   |
 3 | def sized = fn of T (n: T): int -> ((array of T? (2, 3)).size())
   |                                      ^^^^^^^^^^^^^^^^^^
```

## array.rows needs positional array or slice rows

```babble
def none = array.rows()
def scalar = array.rows((array of int).of(1), 2)
def named = array.rows(first: (array of int).of(1))
def typed = (array of int).rows((array of string).of("a"))
discard(none.size() + scalar.size() + named.size() + typed.size())
```

```diagnostic
error[E0220]: array.rows requires at least one row argument
  --> <input>:1:12
   |
 1 | def none = array.rows()
   |            ^^^^^^^^^^^^

error[E0220]: array.rows arguments must be array or slice rows, got int
  --> <input>:2:47
   |
 2 | def scalar = array.rows((array of int).of(1), 2)
   |                                               ^

error[E0220]: Positional row arguments required in array.rows
  --> <input>:3:24
   |
 3 | def named = array.rows(first: (array of int).of(1))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected int, got string
  --> <input>:4:33
   |
 4 | def typed = (array of int).rows((array of string).of("a"))
   |                                 ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Element reads need one positional int index per axis

```babble
def m = array of int (2, 3)
discard(m.at() + m.get(0, 1, 2))
discard(m.at(row: 0, col: 1))
discard(m.at("a", 0))
discard(m.asSlice().at(...(list of int).of(0, 1)))
```

```diagnostic
error[E0220]: at() requires at least 1 index argument
  --> <input>:2:9
   |
 2 | discard(m.at() + m.get(0, 1, 2))
   |         ^^^^^^

error[E0240]: Array rank mismatch: .get() expects 2 index argument(s) for (2, 3), got 3
  --> <input>:2:18
   |
 2 | discard(m.at() + m.get(0, 1, 2))
   |                  ^^^^^^^^^^^^^^

error[E0220]: Positional index arguments required in at
  --> <input>:3:14
   |
 3 | discard(m.at(row: 0, col: 1))
   |              ^^^^^^

error[E0201]: Type error: expected int, got string
  --> <input>:4:14
   |
 4 | discard(m.at("a", 0))
   |              ^^^

error[E0220]: Positional index arguments required in at
  --> <input>:5:24
   |
 5 | discard(m.asSlice().at(...(list of int).of(0, 1)))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Element writes need one positional int index per axis and a matching value

```babble
def m = array of int (2, 3)
m.set(1)
m.set(1, 5)
m.set(row: 0, 1, 5)
m.set(0, 1, value: 5)
m.set(0, 1, "x")
```

```diagnostic
error[E0220]: set() requires at least 1 index and 1 value argument
  --> <input>:2:1
   |
 2 | m.set(1)
   | ^^^^^^^^

error[E0240]: Array rank mismatch: .set() expects 2 index argument(s) for (2, 3), got 1
  --> <input>:3:1
   |
 3 | m.set(1, 5)
   | ^^^^^^^^^^^

error[E0220]: Positional arguments required in set()
  --> <input>:4:7
   |
 4 | m.set(row: 0, 1, 5)
   |       ^^^^^^

error[E0220]: Positional arguments required in set()
  --> <input>:5:13
   |
 5 | m.set(0, 1, value: 5)
   |             ^^^^^^^^

error[E0201]: Type error: expected int, got string
  --> <input>:6:13
   |
 6 | m.set(0, 1, "x")
   |             ^^^
```

## Indexed assignment checks the rank, the bounds, and the value

```babble
def m = array of int (2, 3)
m.at(1) = 5
m.at(1, 3) = 5
m.at(-1, 0) = 5
m.at(0, 0) = "x"
m.asSliceMut().at(0) = 1
```

```diagnostic
error[E0240]: Array rank mismatch: .at() expects 2 index argument(s) for (2, 3), got 1
  --> <input>:2:1
   |
 2 | m.at(1) = 5
   | ^^^^^^^

error[E0239]: Array index out of bounds: index 3 on axis 1 of extent 3
  --> <input>:3:9
   |
 3 | m.at(1, 3) = 5
   |         ^

error[E0239]: Array index out of bounds: negative index -1 on axis 0
  --> <input>:4:6
   |
 4 | m.at(-1, 0) = 5
   |      ^^

error[E0201]: Type error: expected int, got string
  --> <input>:5:14
   |
 5 | m.at(0, 0) = "x"
   |              ^^^

error[E0240]: Slice rank mismatch: .at() expects 2 index argument(s) for (2, 3), got 1
  --> <input>:6:1
   |
 6 | m.asSliceMut().at(0) = 1
   | ^^^^^^^^^^^^^^^^^^^^
```

## Metadata methods take no arguments and dim takes one valid axis

```babble
def m = (array of (int, row: 2, col: 3))()
discard(m.rank(1))
discard(m.shape(0))
discard(m.size(0))
discard(m.isContiguous(1))
discard(m.dim())
discard(m.dim(2))
discard(m.dim("depth"))
```

```diagnostic
error[E0220]: Wrong number of arguments for rank: expected 0, got 1
  --> <input>:2:9
   |
 2 | discard(m.rank(1))
   |         ^^^^^^^^^

error[E0220]: Wrong number of arguments for shape: expected 0, got 1
  --> <input>:3:9
   |
 3 | discard(m.shape(0))
   |         ^^^^^^^^^^

error[E0220]: Wrong number of arguments for size: expected 0, got 1
  --> <input>:4:9
   |
 4 | discard(m.size(0))
   |         ^^^^^^^^^

error[E0220]: Wrong number of arguments for isContiguous: expected 0, got 1
  --> <input>:5:9
   |
 5 | discard(m.isContiguous(1))
   |         ^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for dim: expected 1, got 0
  --> <input>:6:9
   |
 6 | discard(m.dim())
   |         ^^^^^^^

error[E0205]: Axis 2 out of bounds for rank 2
  --> <input>:7:15
   |
 7 | discard(m.dim(2))
   |               ^

error[E0241]: Unknown axis label: depth in (row: 2, col: 3)
  --> <input>:8:15
   |
 8 | discard(m.dim("depth"))
   |               ^^^^^^^
```

## Whole-array methods check their arguments

```babble
def m = array of int (2, 3)
m.fill()
m.fill("x")
discard(m.copyOf(1, 2))
discard(m.asSlice().toArray(1))
discard(m.asSlice(1))
discard(m.missing())
```

```diagnostic
error[E0220]: Wrong number of arguments for fill: expected 1, got 0
  --> <input>:2:1
   |
 2 | m.fill()
   | ^^^^^^^^

error[E0201]: Type error: expected int, got string
  --> <input>:3:8
   |
 3 | m.fill("x")
   |        ^^^

error[E0220]: Wrong number of arguments for copyOf: expected 0..1, got 2
  --> <input>:4:9
   |
 4 | discard(m.copyOf(1, 2))
   |         ^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for toArray: expected 0, got 1
  --> <input>:5:9
   |
 5 | discard(m.asSlice().toArray(1))
   |         ^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for asSlice: expected 0, got 1
  --> <input>:6:9
   |
 6 | discard(m.asSlice(1))
   |         ^^^^^^^^^^^^

error[E0232]: No such name in array of (int, 2, 3): missing
  --> <input>:7:9
   |
 7 | discard(m.missing())
   |         ^^^^^^^^^
```

## Arrays have no toArray or BLAS methods of their own

```babble
def m = array of float (2, 3)
discard(m.toArray())
m.scale(2.0f)
```

```diagnostic
error[E0232]: No such name in array of (float, 2, 3): toArray
  --> <input>:2:9
   |
 2 | discard(m.toArray())
   |         ^^^^^^^^^

error[E0232]: No such name in array of (float, 2, 3): scale
  --> <input>:3:1
   |
 3 | m.scale(2.0f)
   | ^^^^^^^
```
