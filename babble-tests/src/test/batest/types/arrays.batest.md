# Core array types: creation, indexing, mutation, equality, stringification, covariance, nullability, casts,...

References: BIP020 (array types), BIP008 (nullable casts)

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal; unsupported: Java interfaces; expects a front-end error; unsupporte...
```

## Case 1

```babble
def bs = (array of byte)(2); bs.set(0, 3); bs.set(1, -1)
def ss = (array of short).of(10, 20)
def ints = array(from: list(1, 2, 3))
def ls = array.of(5L, 6L)
assert(string(bs) == "[3, -1]")
assert(ss.get(1) == 20)
assert(string(ints) == "[1, 2, 3]")
assert(ls.get(0) == 5L)
assert(ints.equals(array.of(1, 2, 3)))
assert(ints.hashCode() == array.of(1, 2, 3).hashCode())
```

## Case 2

```babble
def ints = array(from: list(1, 2, 3))
def fs = (array of float).of(1.5f, 2.5f)
def ds = (array of double)(from: ints)
def zs = (array of bool)(2); zs.set(1, true)
def cs = array.of('x', 'y')
assert(fs.get(0) + fs.get(1) == 4.0f)
assert(string(ds) == "[1.0, 2.0, 3.0]")
assert(zs.get(1))
assert(string(cs) == "[x, y]")
```

## Case 3

```babble
def cyc: mut shared array of mut any? = array(2)
cyc.set(0, "self")
cyc.set(1, cyc)
def nested: array of any? = array.of(null, array.of(1, 2), array.of("a", "b"))
assert(string(cyc) == "[self, [...]]")
assert(string(nested) == "[null, [1, 2], [a, b]]")
```

## Array equality follows java.util.Arrays.equals: NaN == NaN, 0.0 != -0.0

```babble
def nan = 0.0 / 0.0
def fnan = 0.0f / 0.0f
assert(array.of(nan) == array.of(nan))
assert(array.of(fnan) == array.of(fnan))
assert(array.of(0.0) != array.of(-0.0))
assert(array.of(0.0f) != array.of(-0.0f))
```

## Case 5

```babble
def b1 = (array of byte).of(1, 2); def b2 = (array of byte).of(1, 2); def b3 = (array of byte).of(1, 3)
def s1 = (array of short).of(4, 5); def s2 = (array of short).of(4, 5)
def l1 = array.of(7L, 8L); def l2 = array.of(7L, 8L)
assert(b1 == b2 and b1 != b3 and s1 == s2 and l1 == l2)
assert(b1.hashCode() == b2.hashCode() and s1.hashCode() == s2.hashCode() and l1.hashCode() == l2.hashCode())
```

## Case 6

```babble
def f1 = array.of(1.25f, 2.5f); def f2 = array.of(1.25f, 2.5f)
def d1 = array.of(1.5, 2.5); def d2 = array.of(1.5, 2.5)
assert(f1 == f2 and d1 == d2)
assert(f1.hashCode() == f2.hashCode() and d1.hashCode() == d2.hashCode())
```

## Case 7

```babble
def z1 = array.of(true, false); def z2 = array.of(true, false)
def c1 = array.of('a', 'b'); def c2 = array.of('a', 'b')
assert(z1 == z2 and c1 == c2)
assert(z1.hashCode() == z2.hashCode() and c1.hashCode() == c2.hashCode())
```

## Case 8

```babble
def o1: array of string = array.of("x", "y"); def o2 = array.of("x", "y")
def o3 = array.of("x"); def o4 = array.of("x", "z")
def optArr: array? of string = null
assert(o1 == o1)
assert(o1 == o2)
assert(o1 != o3)
assert(o1 != o4)
assert(o1 != optArr)
assert(o1.hashCode() == o2.hashCode())
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('o1')
  --> <input>:4:8
   |
 4 | assert(o1 == o1)
   |        ^^^^^^^^ both sides of '==' are identical
```

## Case 9

```babble
def Circle = record (r: int)
def optCircles = (array of Circle?)(2)
optCircles.set(1, Circle(9))
def fromList = (array of Circle)(from: list(Circle(1), Circle(2)))
def fromArr = (array of Circle)(from: fromList)
assert(string(optCircles) == "[null, Circle(r: 9)]")
assert(fromList == fromArr)
```

## Case 10

```babble
# skip babblebabble: uses Java classes
def CountIter = class (var max: int) implements java.lang.Iterable of int (
    def iterator = fn (): mut java.util.Iterator of int -> (list(10, 20).iterator())
)
assert(string((array of int)(from: CountIter(2))) == "[10, 20]")
```

## Case 11

```babble
def bList = list(byte(1), byte(2))
def wShort = (array of short?)(from: bList)
def wInt = (array of int?)(from: bList)
def wLong = (array of long?)(from: list(3, 4))
def wFloat = (array of float?)(from: list(5, 6))
def wDouble = (array of double?)(from: list(7, 8))
assert(wShort.get(0) == short(1) and wInt.get(1) == 2 and wLong.get(0) == 3L)
assert(wFloat.get(1) == 6.0f and wDouble.get(0) == 7.0)
```

## Non-null array element checks are erased to String[] at runtime and emit Unchecked cast warnings

```babble
# skip babblebabble: reports a different diagnostic
def raw1: any = array.of("hi", "there")
def raw2: any = (array of string?)(2)
raw2 as array of string?
def c1 = raw1 as array of string
def c2 = raw2 as array of string?
assert(raw1 is array of string)
assert(raw2 is array of string)
assert(raw2 is array of string?)
assert(c1.get(0) == "hi")
assert(c2.size() == 2)
```

```diagnostic
warning[W0003]: Unchecked cast: array of string
  --> <input>:4:10
   |
 4 | def c1 = raw1 as array of string
   |          ^^^^^^^^^^^^^^^^^^^^^^^

warning[W0003]: Unchecked cast: array of string
  --> <input>:6:8
   |
 6 | assert(raw1 is array of string)
   |        ^^^^^^^^^^^^^^^^^^^^^^^

warning[W0003]: Unchecked cast: array of string
  --> <input>:7:8
   |
 7 | assert(raw2 is array of string)
   |        ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: java.lang.ArrayStoreException: Square

```babble
# skip babblebabble: behaves differently at run time: arrays have no static element type to check stores against
def Shape = interface (def area: fn (): int)
def Circle = class (def r: int) implements Shape (def area = fn (): int -> (this.r))
def Square = class (def s: int) implements Shape (def area = fn (): int -> (this.s))
def cs = array.of(Circle(3))
def shapes: mut array of Shape = cs
shapes.set(0, Square(4))
```

```error
java.lang.ArrayStoreException: Square
```

## Error: java.lang.ArrayStoreException: array of Square

```babble
# skip babblebabble: behaves differently at run time: arrays have no static element type to check stores against
def Circle = class (def r: int)
def Square = class (def s: int)
def mat = array.of((array of Circle?).of(Circle(1)))
def anyRows: mut array of (array of any?) = mat
anyRows.set(0, (array of Square?).of(Square(2)))
```

```error
java.lang.ArrayStoreException: array of Square
```

## Case 15

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: array of java.lang.Comparable
def Circle = record (r: int) implements java.lang.Comparable of Circle (
    def compareTo = fn (o: Circle): int -> (this.r - o.r)
)
def cmpArr: array of (java.lang.Comparable of Circle) = array.of(Circle(5))
def cloneRef: java.lang.Cloneable = array.of(1, 2)
assert(cmpArr.size() == 1)
assert(cloneRef is array of int)
```

## Error: No such name in array of int: length (use size())

```babble
# skip babblebabble: reports a different diagnostic
array.of(1, 2).length
```

```diagnostic
error[E0232]: No such name in array of (int, 2): length (use size())
  --> <input>:1:1
   |
 1 | array.of(1, 2).length
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: No default element: array of string has non-null elements

```babble
(array of string)(2)
```

```diagnostic
error[E0122]: No default element: array of string has non-null elements
  --> <input>:1:1
   |
 1 | (array of string)(2)
   | ^^^^^^^^^^^^^^^^^^^^
```

## Error: java.lang.NegativeArraySizeException: -1

```babble
(array of int)(-1)
```

```error
java.lang.NegativeArraySizeException: -1
```

## Error: java.lang.ArrayIndexOutOfBoundsException: Index 5 out of bounds for l...

```babble
def a: array of int = array.of(1, 2)
a.get(5)
```

```error
java.lang.ArrayIndexOutOfBoundsException: Index 5 out of bounds for length 2
```

## Named index and value arguments on array get and set

```babble
def bytes = (array of byte)(2)
bytes.set(0, 7)
bytes.set(index: 1, value: -3)
assert(bytes.size() == 2 and bytes.get(0) == 7 and bytes.get(index: 1) == -3)
def ints = (array of int)(3)
def setRes: void = ints.set(1, 42)
assert(setRes == null and ints == array.of(0, 42, 0))
```

## Intersection element type on array construction

```babble
def Shape = interface ( def area: fn (): int )
def Named = interface ( def name: fn (): string )
def Dot = class (def r: int) implements Shape, Named (
    def area = fn (): int -> ( this.r * 3 )
    def name = fn (): string -> ( "c" + this.r )
)
def xs: array of (Shape & Named) = (array of (Shape & Named)).of(Dot(3))
assert(xs.get(0).name() == "c3" and xs.get(0).area() == 9)
```

## Array construction through generic and plain type aliases

```babble
def Ints = type array of int
def Matrix of T = type array of (array of T)
def viaAlias: mut Ints = array(3)
viaAlias.set(2, 9)
assert(viaAlias == (array of int).of(0, 0, 9))
def mat: Matrix of double = array.of(array.of(1.0, 2.0), array.of(3.0, 4.0))
assert(mat.get(1).get(0) == 3.0 and "" + mat == "[[1.0, 2.0], [3.0, 4.0]]")
```

## Java Arrays.sort and List.toArray round trips

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Arrays.sort
def unsorted = array.of(9, 3, 7, 1)
java.util.Arrays.sort(unsorted)
assert(unsorted == array.of(1, 3, 7, 9))
def fromList: array of string? = list("p", "q").toArray((array of string?).of())
assert(fromList == array.of("p", "q"))
```

## Java Arrays.asList and String.format with typed and any arrays

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Arrays.asList
def single = java.util.Arrays.asList(array.of("only"))
assert(single.size() == 1 and single.get(0) == "only")
assert(java.lang.String.format("%s=%d", (array of any).of("x", 7)) == "x=7")
```

## Bulk FILL and COPY on bool and short arrays (`BIP075-I10`)

```babble
def z = array of bool (3); for i in 0..<3 do (z.set(i, true))
def z2 = array of bool (3); for i in 0..<2 do (z2.set(i + 1, z.get(i)))
def s = array of short (3); for i in 0..<3 do (s.set(i, short(7)))
def s2 = array of short (3); for i in 0..<2 do (s2.set(i + 1, s.get(i)))
assert(not z2.get(0) and z2.get(2) and s2.get(2) == 7)
```

## Bulk FILL and COPY on char and long arrays (`BIP075-I10`)

```babble
def c = array of char (3); for i in 0..<3 do (c.set(i, 'Z'))
def c2 = array of char (3); for i in 0..<2 do (c2.set(i + 1, c.get(i)))
def b = array of long (3); for i in 0..<3 do (b.set(i, 22L))
def b2 = array of long (3); for i in 0..<2 do (b2.set(i + 1, b.get(i)))
assert(c2.get(2) == 'Z' and b2.get(2) == 22L)
```

## Bulk FILL and COPY on float and double arrays (`BIP075-I10`)

```babble
def f = array of float (3); for i in 0..<3 do (f.set(i, 1.5f))
def f2 = array of float (3); for i in 0..<2 do (f2.set(i + 1, f.get(i)))
def d = array of double (3); for i in 0..<3 do (d.set(i, 2.5))
def d2 = array of double (3); for i in 0..<2 do (d2.set(i + 1, d.get(i)))
assert(f2.get(2) == 1.5f and d2.get(2) == 2.5)
```

## Overlapping forward bulk COPY on primitive float array (`BIP075-I10`)

```babble
def ov = (array of float).of(1.0f, 2.0f, 3.0f, 4.0f)
for i in 0..<3 do (ov.set(i + 1, ov.get(i)))
assert(ov.get(0) == 1.0f and ov.get(3) == 1.0f)
```

## Zero-length bulk FILL fallback on bool/short/char arrays (`BIP075-I10`)

```babble
def f0 = fn (n: int): bool -> (
    def z = array of bool (1); for i in 0..<n do (z.set(i, true))
    def s = array of short (1); for i in 0..<n do (s.set(i, short(1)))
    def c = array of char (1); for i in 0..<n do (c.set(i, 'a'))
    not z.get(0) and s.get(0) == 0 and c.get(0) == char(0)
)
assert(f0(0))
```

## Zero-length bulk FILL fallback on long/float/double arrays (`BIP075-I10`)

```babble
def f1 = fn (n: int): bool -> (
    def l = array of long (1); for i in 0..<n do (l.set(i, 1L))
    def f = array of float (1); for i in 0..<n do (f.set(i, 1.0f))
    def d = array of double (1); for i in 0..<n do (d.set(i, 1.0))
    l.get(0) == 0L and f.get(0) == 0.0f and d.get(0) == 0.0
)
assert(f1(0))
```

## Inline JVM instanceof fast checks for primitive arrays (`BIP075-I10`)

```babble
def lf = list of (array of float) (); lf.add(array.of(9.0f))
def ld = list of (array of double) (); ld.add(array.of(10.0))
def lz = list of (array of bool) (); lz.add(array.of(true))
def ls = list of (array of short) (); ls.add(array.of(short(6)))
assert(lf.get(0).get(0) == 9.0f and ld.get(0).get(0) == 10.0 and lz.get(0).get(0) and ls.get(0).get(0) == 6)
```

## Inline JVM instanceof fast checks for char/long arrays and collections (`BIP075-I10`)

```babble
def lc = list of (array of char) (); lc.add(array.of('A'))
def ll = list of (array of long) (); ll.add(array.of(8L))
def nl = list of (list of int) (); nl.add(list(42))
def bad = fn (x: any): bool -> (try (def _ = x as array of float; false) catch _ (true))
assert(lc.get(0).get(0) == 'A' and ll.get(0).get(0) == 8L and nl.get(0).get(0) == 42 and bad(123))
```

## Zero-argument 1-D array copyOf preserves contents independently (`BIP108-D6`)

```babble
def src = (array of int).of(10, 20, 30)
def dup = src.copyOf()
dup.at(1) = 99
assert(src == (array of int).of(10, 20, 30) and dup == (array of int).of(10, 99, 30))
```

## Forward overlap-safe 1-D slice copyTo on same backing array (`BIP108-D7`)

```babble
def buf = (array of int).of(1, 2, 3, 4, 5)
buf.slice(0, 4).copyTo(buf.sliceMut(1, 5))
assert(buf == (array of int).of(1, 1, 2, 3, 4))
```

## Backward overlap-safe 1-D slice copyTo on same backing array (`BIP108-D7`)

```babble
def buf = (array of int).of(10, 20, 30, 40, 50)
buf.slice(1, 5).copyTo(buf.sliceMut(0, 4))
assert(buf == (array of int).of(20, 30, 40, 50, 50))
```

## Boundary 1-D splitAt and splitAtMut at 0 and full extent (`BIP108-D7`)

```babble
def buf = (array of int).of(4, 5, 6)
def (emptyL, fullR) = buf.asSlice().splitAt(0)
assert(emptyL.size() == 0 and fullR.size() == 3)
def (fullL, emptyR) = buf.splitAtMut(3)
fullL.at(2) = 60
assert(emptyR.size() == 0 and buf.at(2) == 60)
```

## Non-divisible 1-D chunksMut partitions remainder into tail chunk (`BIP108-D7`)

```babble
def buf = (array of int).of(1, 2, 3, 4, 5)
def cs = buf.chunksMut(2)
assert(cs.size() == 3 and cs.get(0).size() == 2 and cs.get(2).size() == 1 and cs.get(2).at(0) == 5)
```

## Structural equality and hashCode across 1-D slices from distinct arrays (`BIP108-D10`)

```babble
def a = (array of int).of(9, 1, 2, 3, 8)
def b = (array of int).of(1, 2, 3)
def sa = a.slice(1, 4)
def sb = b.asSlice()
assert(sa == sb and sa.hashCode() == sb.hashCode() and sa.toString() == "[1, 2, 3]")
```

## 1-D double slice dot, scale, and axpy parity (`BIP108-D8`)

```babble
def x = (array of double).of(1.0, 2.0, 3.0)
def y = (array of double).of(4.0, 5.0, 6.0)
def ys = y.sliceMut(0, 3)
def xs = x.asSlice()
assert(xs.dot(ys) == 32.0)
ys.scale(0.5)
ys.axpy(2.0, xs)
assert(y == (array of double).of(4.0, 6.5, 9.0))
```

## 1-D byte sub-slice getU8 and getI16LE respect sub-slice offset (`BIP108-D4`)

```babble
def raw = (array of byte).of(byte(0x7F), byte(-1), byte(0x34), byte(0x12))
def sub = raw.slice(1, 4)
assert(sub.getU8(0) == 255 and sub.getI16LE(1) == 0x1234)
```
