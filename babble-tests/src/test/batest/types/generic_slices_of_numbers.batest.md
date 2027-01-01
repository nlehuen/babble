# Generic functions over slices of numbers

References: `BIP108` (`BIP108-D10`), `SubtypingDerivation`, `TypeProjections`.

```babble
# babble preamble
def swap of T = fn (s: mut slice of T): void -> (def x = s.at(0); s.at(0) = s.at(1); s.at(1) = x)
def setAll of T = fn (s: mut slice of T, x: shared T): void -> (s.fill(x))
def copy of T = fn (s: slice of shared T, d: mut slice of shared T): void -> (s.copyTo(d))
def toList of T = fn (s: slice of shared T): list of T -> (def l = list of T (); for x in s do (l.add(x)); l)
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic; expects a front-end error
```

## A type parameter stands for a number type

```babble
def d = (array of double).of(1.5, 2.5, 3.5)
swap(d.sliceMut(1..<3))
def i = (array of int).of(1, 2, 3, 4)
setAll(i.sliceMut((0..<4).step(2)), 9)
assert(string(d) == "[1.5, 3.5, 2.5]" and string(i) == "[9, 2, 9, 4]")
```

## Half floats, booleans, characters, and strings

```babble
def h = (array of float16).of(1.5f16, 2.5f16)
def b = (array of bool).of(true, false)
def c = (array of char).of('a', 'b')
def s = (array of string).of("x", "y")
swap(h.asSliceMut())
swap(b.asSliceMut())
swap(c.asSliceMut())
swap(s.asSliceMut())
assert(h.at(0) == 2.5f16 and not b.at(0) and c.at(0) == 'b' and s.at(0) == "y")
```

## copyTo, equality, and for loops

```babble
def same of T = fn (s: slice of T, d: slice of T): bool -> (s == d)
def i = (array of int).of(1, 2, 3, 4)
def j = array of int (4)
copy(i.slice((0..<4).step(2)), j.sliceMut(2..<4))
assert(string(j) == "[0, 0, 1, 3]" and toList(i.slice(1..<3)) == list(2, 3))
assert(same(i.asSlice(), i.slice(0..<4)) and not same(i.asSlice(), j.asSlice()))
```

## A type parameter of an array with two axes

```babble
def corner of (T, N: dim, M: dim) = fn (a: array of (T, N, M)): T -> (a.at(1, 1))
def put of (T, N: dim, M: dim) = fn (a: mut array of (T, N, M), x: shared T): void -> (a.at(1, 1) = x)
def m = array of long (2, 2)
put(m, 7L)
assert(corner(m) + 1 == 8L)
```

## select gives a view of the axes that are left

```babble
def rows of (T, N: dim, S: shape) = fn (a: array of (T, N, S...), f: fn (slice of (T, S...)): int): int -> (
    var n = 0
    for i in 0..<a.dim(0) do (n += f(a.select(0, i)))
    n
)
assert(rows(array of int (2, 3), fn (r) -> (r.size())) == 6)
assert(rows(array of bool (2, 3, 4), fn (r) -> (r.rank())) == 4)
```

## Error: the element type of a slice that changes must match

```babble
# skip babblebabble: reports a different diagnostic
def a = array of int (2)
setAll(a.asSliceMut(), "x")
setAll(a.asSliceMut(), 7L)
```

```diagnostic
error[E0201]: Type error: expected slice of (int | string), got slice of (int, 2)
  --> <input>:6:8
   |
 6 | setAll(a.asSliceMut(), "x")
   |        ^^^^^^^^^^^^^^

error[E0201]: Type error: expected slice of long, got slice of (int, 2)
  --> <input>:7:8
   |
 7 | setAll(a.asSliceMut(), 7L)
   |        ^^^^^^^^^^^^^^
```

## Error: an array parameter still takes no number type

```babble
def size of T = fn (a: array of T): int -> (a.size())
discard(size(array of int (2)))
```

```diagnostic
error[E0306]: Type error: expected array of borrowed T, got array of (int, 2)
  --> <input>:6:14
   |
 6 | discard(size(array of int (2)))
   |              ^^^^^^^^^^^^^^^^
```

## Error: toArray needs a signature that names the array

```babble
def first of T = fn (s: slice of T): int -> (def x = s.toArray(); x.size())
def all of T = fn (s: slice of T): any -> (s.toArray())
```

```diagnostic
error[E0232]: Generic array creation: array of T
  --> <input>:5:54
   |
 5 | def first of T = fn (s: slice of T): int -> (def x = s.toArray(); x.size())
   |                                                      ^^^^^^^^^^^

error[E0232]: Generic array creation: array of T
  --> <input>:6:44
   |
 6 | def all of T = fn (s: slice of T): any -> (s.toArray())
   |                                            ^^^^^^^^^^^
```

## toArray of a generic slice of objects

```babble
def all of T = fn (s: slice of shared T): array of shared T -> (s.toArray())
assert(all((array of string).of("x", "y").slice(1..<2)).at(0) == "y")
```

## mismatch of generic slices compares as the element type does

```babble
def at of T = fn (s: slice of T, t: slice of T): int -> (s.mismatch(t))
def i = (array of int).of(1, 3, 5)
def d = (array of double).of(0.0 / 0.0, 0.0)
def e = (array of double).of(0.0 / 0.0, -0.0)
def s = (array of string).of("a", "b")
assert(at(i.asSlice(), i.slice(0..<2)) == 2 and at(d.asSlice(), e.asSlice()) == 1 and at(s.asSlice(), s.asSlice()) == -1)
```
