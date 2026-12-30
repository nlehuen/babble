# Equality, hashing, text, and row stacking across element types and layouts

References: `BIP108` (`BIP108-D5`, `BIP108-D9`).

```babble
# babble preamble
def Pt = record (x: int, y: int)
def Shape = interface ( def area: fn (): int )
def Sq = class (side: int) implements Shape ( def area = fn (): int -> ( side * side ) )
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a front-end error
```

## Arrays of records and strings compare by element

```babble
# skip babblebabble: rejects a valid program
def a = array of Pt (2, 2, fn (r, c) -> (Pt(r, c)))
def b = array of Pt (2, 2, fn (r, c) -> (Pt(r, c)))
assert(a == b and a.hashCode() == b.hashCode() and a.asSlice() == b.asSlice())
b.at(1, 1) = Pt(9, 9)
assert(a != b and a.asSlice() != b.asSlice())
```

## Arrays of strings compare by element in either layout

```babble
# skip babblebabble: rejects a valid program
def s = array of string (2, 2, fn (r, c) -> (string(r) + string(c)))
assert(s == s.copyOf() and s.transpose() != s.asSlice() and s.transpose().at(0, 1) == "10")
assert(s.transpose().transpose() == s.asSlice())
```

## Half-float arrays compare, hash, and print by value

```babble
# skip babblebabble: rejects a valid program
def a = (array of (float16, 2, 2)).of(1.0f16, 2.0f16, 3.0f16, 4.0f16)
def b = a.copyOf()
assert(a == b and a.hashCode() == b.hashCode() and a.toString() == b.toString())
assert(a.asSlice() == b.asSlice() and a.transpose() != b.asSlice())
b.fill(0.5f16)
assert(a != b and b.at(1, 1) == 0.5f16)
```

## Slices of different layouts compare by element

```babble
# skip babblebabble: rejects a valid program
def a = (array of (long, 2, 3)).of(1L, 2L, 3L, 4L, 5L, 6L)
def wide = array of long (2, 6, fn (r, c) -> (long(r * 3 + c // 2 + 1)))
def s = wide.slice(_, (0..<6).step(2))
assert(s == a.asSlice() and s.hashCode() == a.asSlice().hashCode())
assert(s.toString() == "[[1, 2, 3], [4, 5, 6]]" and s.slice(1, _) == a.slice(1, _))
assert(s != wide.slice(_, 0..<3))
```

## Empty arrays of one shape are equal whatever their storage

```babble
# skip babblebabble: rejects a valid program
def a = array of int (2, 0)
def b = array of int (4, 3).slice(0..<2, 1..<1)
assert(a == array of int (2, 0) and a.asSlice() == b and b.toString() == "[[], []]")
```

## mismatch finds the first difference between strided slices

```babble
# skip babblebabble: rejects a valid program
def a = (array of int).of(1, 9, 2, 9, 3, 9)
def b = (array of int).of(1, 2, 4)
def even = a.slice((0..<6).step(2))
assert(even.mismatch(b.asSlice()) == 2 and even.mismatch(b.slice(0..<2)) == 2)
assert(even.mismatch(even.toArray().asSlice()) == -1 and even.slice(0..<0).mismatch(b.slice(1..<1)) == -1)
```

## array.rows stacks slices and strided views

```babble
# skip babblebabble: rejects a valid program
def m = (array of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)
def a = array.rows(m.slice(1, _), m.slice(0, _))
def b = array.rows(m.transpose().slice(0, _), (array of int).of(7, 8))
def c = array.rows(m.transpose(), m.transpose())
assert(a.toString() == "[[4, 5, 6], [1, 2, 3]]" and b.toString() == "[[1, 4], [7, 8]]")
assert(c.shape() == (array of int).of(2, 3, 2) and c.at(1, 2, 1) == 6)
```

## array.rows copies record and string rows

```babble
# skip babblebabble: rejects a valid program
def p = array.rows((array of Pt).of(Pt(1, 2)), (array of Pt).of(Pt(3, 4)))
def s = array.rows((array of string).of("a", "b"), (array of string).of("c", "d"))
assert(p.at(1, 0) == Pt(3, 4) and s.at(1, 0) == "c")
```

## array.rows copies half-float rows

```babble
# skip babblebabble: rejects a valid program
def h = array.rows((array of float16).of(1.0f16), (array of float16).of(2.0f16))
def g = array.rows((array of bfloat16).of(1.0bf16), (array of bfloat16).of(2.0bf16))
assert(h.at(1, 0) == 2.0f16 and g.at(1, 0) == 2.0bf16)
```

## Arrays of an interface hold any implementation

```babble
# skip babblebabble: rejects a valid program
def a = array of Shape (2, 2, fn (r, c) -> (Sq(r + c)))
def b = (array of (Shape, 1, 2)).of(Sq(3), Sq(4))
a.at(0, 0) = Sq(5)
assert(a.at(0, 0).area() == 25 and a.at(1, 1).area() == 4 and b.at(0, 1).area() == 16)
```

## Nullable elements start as null and take values

```babble
# skip babblebabble: rejects a valid program
def a = array of string? (2, 2)
def b = (array of (string?, 1, 2)).of("x", null)
a.at(1, 0) = "y"
assert(a.at(0, 0) == null and a.at(1, 0) == "y" and b.at(0, 1) == null and b.at(0, 0) == "x")
assert(a.toString() == "[[null, null], [y, null]]")
```

## Dynamic sizes of one axis build ordinary arrays

```babble
def n = literally (3)
def f = array of float16 (n, init: 1.5f16)
def g = array of bfloat16 (n)
def p = array of Pt? (n)
def i = array of int (n, fn (k) -> (k * k))
assert(f.at(2) == 1.5f16 and g.at(0) == 0.0bf16 and p.at(1) == null and i.at(2) == 4)
```

## A negative size throws

```babble
# skip babblebabble: behaves differently at run time
def n = literally (-1)
discard(array of int (2, n))
```

```error
java.lang.NegativeArraySizeException: -1
```

## Iterating an array and a slice of records visits every row

```babble
# skip babblebabble: rejects a valid program
def a = array of Pt (2, 2, fn (r, c) -> (Pt(r, c)))
var sum = 0
for row in a do (for p in row do (sum += p.x * 10 + p.y))
for row in a.transpose() do (sum += row.at(1).x)
assert(sum == 24)
```
