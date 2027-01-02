# Multi-dimensional arrays: shapes, factories, indexing, metadata, and structural semantics

References: `BIP108` (`BIP108-D1`, `BIP108-D3`, `BIP108-D5`, `BIP108-D6`, `BIP108-D9`, `BIP108-D11`).

```babble
# babble preamble
def Pt = record (x: int, y: int)

def Tag = enum (
    def A
    def B
    def C
)

def GridHolder = class (def h: dim, def w: dim) (
    def cells = (array of (int, this.h, this.w))(init: 7)
)
```

## Dimension-allocated 2-D and 3-D scalar arrays default to zero

```babble
# skip interpreter-lean: unsupported: char literal
def a = array of int (2, 3)
def b = array of double (2, 2, 2)
def c = array of bool (2, 2)
def ch = array of char (1, 2)
assert(a.rank() == 2 and a.dim(0) == 2 and a.dim(1) == 3 and a.size() == 6)
assert(a.at(1, 2) == 0 and b.at(1, 0, 1) == 0.0 and not c.at(0, 1) and ch.at(0, 1) == '\x00')
```

## Dimension-allocated N-D arrays across half-floats, flagsets, and nullable references

```babble
# skip interpreter-lean: unsupported: float literal
def hf = array of float16 (2, 2, init: 1.5f16)
def bf = array of bfloat16 (2, 2, init: 2.0bf16)
def fs = array of (flagset of Tag) (2, 2, init: flagset())
def opt = array of string? (2, 3)
assert(float(hf.at(1, 1)) == 1.5f and float(bf.at(0, 1)) == 2.0f)
assert(fs.at(1, 0).isEmpty() and opt.at(1, 2) == null)
opt.at(1, 2) = "ok"
assert(opt.at(1, 2) == "ok")
```

## Non-null reference and record arrays with init value and multi-index callback

```babble
# skip interpreter-lean: unsupported: 'array'
def s = array of string (2, 3, init: "x")
def pts = array of Pt (2, 3, fn (r: int, c: int): Pt -> (Pt(r * 10, c)))
assert(s.at(0, 2) == "x" and pts.at(1, 2) == Pt(10, 2))
pts.at(0, 1) = Pt(9, 8)
assert(pts.at(0, 1) == Pt(9, 8))
```

## Zero-argument static-shape and path-dependent constructors

```babble
# skip interpreter-lean: unsupported: 'array'
def z = (array of (long, 2, 3))()
def f = (array of (string, 2, 2))(init: "hi")
def tab = (array of (int, 2, 3))(fn (i, j) -> (i * 3 + j))
def gh = GridHolder(2, 4)
assert(z.at(1, 2) == 0L and f.at(1, 1) == "hi")
assert(tab.at(1, 2) == 5 and gh.cells.dim(0) == 2 and gh.cells.dim(1) == 4 and gh.cells.at(1, 3) == 7)
```

## Shaped .of(...) literal factory and array.rows(...) stacking

```babble
# skip interpreter-lean: unsupported: 'array'
def m1 = (array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)
def m2 = array.rows((array of int).of(1, 2, 3), (array of int).of(4, 5, 6))
def cube = (array of int).rows(m1, m2)
assert(m1 == m2 and m1.toString() == "[[1, 2, 3], [4, 5, 6]]")
assert(cube.rank() == 3 and cube.dim(0) == 2 and cube.dim(1) == 2 and cube.dim(2) == 3)
assert(cube.at(1, 0, 2) == 3 and cube.at(0, 1, 1) == 5)
```

## Metadata refinement, nominal axis labels, and shape() snapshot

```babble
# skip interpreter-lean: unsupported: 'array'
def m: mut array of (int, row: 2, col: 3) = (array of (int, row: 2, col: 3))(init: 4)
def r: int(2..2) = m.rank()
def d0: int(2..2) = m.dim("row")
def d1: int(3..3) = m.dim("col")
def sz: int(6..6) = m.size()
def sh = m.shape()
assert(r == 2 and d0 == 2 and d1 == 3 and sz == 6 and sh == (array of int).of(2, 3))
sh.at(0) = 99
assert(m.dim(0) == 2)
```

## Shape covariance under mut and branch joins

```babble
# skip interpreter-lean: unsupported: 'array'
def a23 = (array of (int, 2, 3))(init: 1)
def a24 = (array of (int, 2, 4))(init: 2)
def wide: mut array of (int, 2, dyn) = a23
wide.at(1, 2) = 9
def joined = if literally (true) then (a23) else (a24)
assert(joined.dim(0) == 2 and joined.dim(1) == 3 and joined.at(1, 2) == 9)
```

## Jagged 1-arg array of (array of int) stays 1-D

```babble
# skip interpreter-lean: unsupported: 'array'
def jagged = (array of (array of int)).of((array of int).of(1), (array of int).of(2, 3))
assert(jagged.rank() == 1 and jagged.at(0).size() == 1 and jagged.at(1).size() == 2)
```

## Multi-axis .at, .get, .set, and single-evaluation compound assignment

```babble
# skip interpreter-lean: unsupported: 'array'
def run = fn (): void -> (
    def m = (array of (int, 2, 3)).of(10, 20, 30, 40, 50, 60)
    var hits = 0
    def bump = fn (v: int): int -> (hits += 1; v)
    (hits += 1; m).at(bump(1), bump(2)) += 7
    m.set(0, 1, 99)
    assert(hits == 3 and m.get(1, 2) == 67 and m.at(0, 1) == 99)
)
run()
```

## 0-arg copyOf(), fill(), structural equality, and hashCode

```babble
# skip interpreter-lean: unsupported: 'array'
def orig = (array of (int, 2, 2)).of(1, 2, 3, 4)
def clone = orig.copyOf()
assert(orig == clone and orig.hashCode() == clone.hashCode() and not same(orig, clone))
clone.fill(8)
assert(orig.at(0, 0) == 1 and clone.at(1, 1) == 8 and orig != clone)
```

## Zero-extent N-D array formatting and shape inequality

```babble
# skip interpreter-lean: unsupported: 'array'
def z03: array of (int, dyn, dyn) = array of int (0, 3)
def z30: array of (int, dyn, dyn) = array of int (3, 0)
assert(z03.size() == 0 and z03.toString() == "[]" and z30.toString() == "[[], [], []]")
assert(z03 != z30)
```

## Cross-section iteration over 2-D and 3-D arrays

```babble
# skip interpreter-lean: unsupported: 'array'
def cube = array of int (2, 2, 3, fn (b, r, c) -> (b * 100 + r * 10 + c))
var total = 0
var planes = 0
for plane in cube do (
    planes += 1
    for row in plane do (
        total += row.at(0) + row.at(1) + row.at(2)
    )
)
assert(planes == 2 and total == 672)
```

## Runtime is/as shape checks and flow narrowing

```babble
# skip interpreter-lean: unsupported: 'array'
def raw: any = (array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)
literally (assert(raw is array of (int, 2, 3) and not (raw is array of (int, 3, 2))))
literally (assert(not (raw is array of (string?, 2, 3)) and not (raw is array of (int, 6))))
def strs: array of (string?, dyn, dyn) = array of string? (2, 2)
literally (assert(strs is array of (string?, 2, 2) and not (strs is array of (string?, 1, 4))))
```

## Existential dimension unpacking via array.withDims

```babble
# skip interpreter-lean: unsupported: 'array'
def m: array of (int, 2, dyn) = (array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)
def sum = m.withDims(fn of (N: dim) (x: array of (int, 2, N)): int -> (
    x.dim(1) * 10 + x.at(1, 2)
))
assert(sum == 36)
```

## Static in-bounds nothrow indexing on N-D arrays and records

```babble
# skip interpreter-lean: unsupported: 'array'
def stepNd = fn nothrow (m: mut array of (int, 2, 3), pts: array of (Pt, 2, 2), c: int(0..2)): int -> (
    m.set(0, c, 10)
    m.at(1, c) = 20
    m.at(1, c) += m.get(0, c)
    m.at(1, c) + pts.at(1, 0).x
)
def m = (array of (int, 2, 3))(init: 1)
def p = (array of (Pt, 2, 2)).of(Pt(1, 2), Pt(3, 4), Pt(5, 6), Pt(7, 8))
assert(stepNd(m, p, 2) == 35)
```

## Static in-bounds nothrow indexing on 1-D shaped arrays and slices

```babble
# skip interpreter-lean: unsupported: 'array'
def step1d = fn nothrow (a: mut array of (int, 4), s: mut slice of (int, 4), c: int(0..2)): int -> (
    a.set(0, 5)
    s.set(1, 4)
    s.at(c) = a.get(0) + s.get(1)
    s.at(c)
)
def v = (array of (int, 4))(init: 0)
def w = (array of (int, 4))(init: 0)
assert(step1d(v, w.asSliceMut(), 2) == 9)
```

## Inline nested array.rows across primitives and records

```babble
# skip interpreter-lean: unsupported: 'array'
def cube = array.rows(
    array.rows(((array of int).of(1, 2)), (array of (int, 2)).of(3, 4)),
    (array of (int, 2, 2)).of(5, 6, 7, 8)
)
def ps = array.rows((array of Pt).of(Pt(1, 2)), (array of Pt).of(Pt(3, 4)))
assert(cube.at(1, 1, 0) == 7 and ps.at(1, 0) == Pt(3, 4))
```

## Inline array.rows and shaped .of across half-floats and mixed scalars

```babble
# skip interpreter-lean: unsupported: float literal
def hf = array.rows((array of float16).of(1.5f16, 2.5f16), (array of float16).of(3.5f16, 4.5f16))
def bf = (array of (bfloat16, 2, 1)).of(1.0bf16, 2.0bf16)
def mix = array.rows((array of int).of(1, 2), (array of double).of(3.5, 4.5))
assert(float(hf.at(1, 0)) == 3.5f and float(bf.at(1, 0)) == 2.0f and mix.at(0, 1) == 2.0 and mix.at(1, 0) == 3.5)
```

## Runtime failed as cast reports N-D shape mismatch

```babble
# skip interpreter-lean: expects a front-end error
def raw: any = (array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)
discard(literally (raw as array of (int, 3, 2)))
```

```error
Type error: expected array of (int, 3, 2), got array of (int, 2, 3)
```

## Runtime out-of-bounds index on dynamic axis throws IndexOutOfBoundsException

```babble
# skip interpreter-lean: unsupported: 'array'
def m: array of (int, dyn, 3) = (array of (int, 2, 3))(init: 1)
def bad = literally (2)
discard(m.at(bad, 0))
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2
```

## Runtime ragged dynamic rows in array.rows throws IllegalArgumentException

```babble
# skip interpreter-lean: unsupported: 'array'
def r0: array of int = (array of int).of(1, 2, 3)
def r1: array of int = (array of int).of(4, 5)
discard(array.rows(r0, r1))
```

```error
java.lang.IllegalArgumentException: array.rows shape mismatch
```

## Runtime dimension product overflow throws IllegalArgumentException

```babble
# skip interpreter-lean: unsupported: 'array'
def big = literally (50000)
discard(array of byte (big, big))
```

```error
java.lang.IllegalArgumentException: Array element count exceeds Integer.MAX_VALUE
```

## Compile-time E0239 on negative or >= extent index on static axis

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def m = (array of (int, 2, 3))(init: 0)
def hi: int(3..5) = 4
discard(m.at(-1, 0) + m.at(0, 3) + m.at(0, hi))
```

```diagnostic
error[E0239]: Array index out of bounds: negative index -1 on axis 0
  --> <input>:14:14
   |
14 | discard(m.at(-1, 0) + m.at(0, 3) + m.at(0, hi))
   |              ^^

error[E0239]: Array index out of bounds: index 3 on axis 1 of extent 3
  --> <input>:14:31
   |
14 | discard(m.at(-1, 0) + m.at(0, 3) + m.at(0, hi))
   |                               ^

error[E0239]: Array index out of bounds: index [3..5] on axis 1 of extent 3
  --> <input>:14:44
   |
14 | discard(m.at(-1, 0) + m.at(0, 3) + m.at(0, hi))
   |                                            ^^
```

## Compile-time rank mismatch on .at(...) and shaped .of(...) element count

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def m = (array of (int, 2, 3))(init: 0)
def bad = (array of (int, 2, 2)).of(1, 2, 3)
discard(m.at(0) + bad.at(0, 0))
```

```diagnostic
error[E0240]: Array shape mismatch: shape (2, 2) requires 4 elements, got 3
  --> <input>:13:11
   |
13 | def bad = (array of (int, 2, 2)).of(1, 2, 3)
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Array rank mismatch: .at() expects 2 index argument(s) for (2, 3), got 1
  --> <input>:14:9
   |
14 | discard(m.at(0) + bad.at(0, 0))
   |         ^^^^^^^
```

## Compile-time rejection of zero-init non-null reference N-D array and ragged static array.rows

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def badRef = array of string (2, 3)
def badRows = array.rows((array of int).of(1, 2), (array of int).of(3, 4, 5))
discard(badRef.size() + badRows.size())
```

```diagnostic
error[E0122]: No default element: array of (string, 2, 3) has non-null elements
  --> <input>:12:14
   |
12 | def badRef = array of string (2, 3)
   |              ^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Array shape mismatch: ragged row shapes (2) and (3) in array.rows
  --> <input>:13:51
   |
13 | def badRows = array.rows((array of int).of(1, 2), (array of int).of(3, 4, 5))
   |                                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time rejection of 1-D sequence match pattern and 1-arg copyOf on 2-D array

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def m = (array of (int, 2, 2)).of(1, 2, 3, 4)
def c = m.copyOf(8)
def r = match m
    case is array(def x, ...def rest) then (x)
    else (0)
discard(c.size() + r)
```

```diagnostic
error[E0230]: 1-arg copyOf(newLength) is only supported on 1-D arrays; use 0-arg copyOf() on N-D arrays
  --> <input>:13:9
   |
13 | def c = m.copyOf(8)
   |         ^^^^^^^^^^^

error[E0412]: Sequence pattern destructuring requires a 1-D array, got array of (int, 2, 2)
  --> <input>:15:10
   |
15 |     case is array(def x, ...def rest) then (x)
   |          ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time E0307 on non-primitive N-D array write or dynamic index in fn nothrow

```babble
# skip interpreter-lean: expects a compile-time diagnostic
def badRefSet = fn nothrow (p: mut array of (Pt, 2, 2)): void -> (p.set(0, 1, Pt(1, 2)))
def badRefAt = fn nothrow (p: mut array of (Pt, 2, 2)): void -> (p.at(0, 1) = Pt(1, 2))
def badDynAt = fn nothrow (m: array of (int, 2, 3), j: int): int -> (m.at(0, j))
```

```diagnostic
error[E0307]: Function badRefSet declared nothrow violates nothrow guarantee
  --> <input>:12:17
   |
12 | def badRefSet = fn nothrow (p: mut array of (Pt, 2, 2)): void -> (p.set(0, 1, Pt(1, 2)))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                                   --------------------- cast 'as' may throw
   |
   = help: guard with 'is' before casting or wrap in 'try ... catch'
   = note: runtime cast 'as' throws if value does not match target type

error[E0307]: Function badRefAt declared nothrow violates nothrow guarantee
  --> <input>:13:16
   |
13 | def badRefAt = fn nothrow (p: mut array of (Pt, 2, 2)): void -> (p.at(0, 1) = Pt(1, 2))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                                  --------------------- cast 'as' may throw
   |
   = help: guard with 'is' before casting or wrap in 'try ... catch'
   = note: runtime cast 'as' throws if value does not match target type

error[E0307]: Function badDynAt declared nothrow violates nothrow guarantee
  --> <input>:14:16
   |
14 | def badDynAt = fn nothrow (m: array of (int, 2, 3), j: int): int -> (m.at(0, j))
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                                      ---------- index may be out of bounds
   |
   = help: iterate with 'for i in 0..<xs.size()' or guard with 'if i >= 0 and i < xs.size()'
   = note: 'm.at' may throw IndexOutOfBoundsException (index not proven in bounds)
```
