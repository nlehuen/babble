# N-D arrays of flag sets, records, tensors and nested arrays

References: `BIP108` (element types of N-D arrays), `BIP082` (flag sets).

```babble
# babble module=pieces.ba
export def Piece = class (def id: int) ()
export def Cost = interface ( def cost: fn (): int )
export def Kind = enum ( def PAWN; def KING )
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal
```

## A flag set element of a 2-D array is updated in place

```babble
def Perm = enum ( def READ; def WRITE; def EXEC )
def grid: mut array of (flagset of Perm, 2, 2) = (array of (flagset of Perm, 2, 2))(init: flagset(Perm.READ))
grid.at(0, 1) |= flagset(Perm.WRITE)
grid.at(1, 0) = flagset(Perm.EXEC)
assert(grid.at(0, 1) == flagset(Perm.READ, Perm.WRITE))
assert(grid.at(1, 0) == flagset(Perm.EXEC) and grid.at(1, 1) == flagset(Perm.READ))
```

## A flag set compound write yields the stored flag set

```babble
def Perm = enum ( def READ; def WRITE; def EXEC )
def grid: mut array of (flagset of Perm, 2, 2) = (array of (flagset of Perm, 2, 2))(init: flagset(Perm.READ))
def r = (grid.at(0, 0) |= Perm.EXEC)
assert(r == flagset(Perm.READ, Perm.EXEC) and grid.at(0, 0) == r)
```

## A 2-D array holds 1-D arrays of different sizes

```babble
def a: mut array of (array of int, 2, 2) = (array of (array of int, 2, 2))(fn (i, j) -> (array.of(i, j)))
a.at(1, 0) = array.of(7, 8, 9)
assert(a.at(1, 0).size() == 3 and a.at(1, 1).at(1) == 1)
```

## A copied 2-D array of records is independent of its source

```babble
def P = class (def x: int, def y: int) ()
def a: mut array of (P, 2, 2) = (array of (P, 2, 2))(fn (i, j) -> (P(i, j)))
a.at(0, 1) = P(5, 6)
assert(a.at(0, 1).x == 5 and a.at(1, 1).y == 1)
def b = a.copyOf()
b.at(0, 1) = P(9, 9)
assert(a.at(0, 1).x == 5 and b.select(0, 0).at(1).x == 9)
```

## A row view reaches records inside nested arrays

```babble
def P = class (def x: int, def y: int) ()
def a = (array of (array of P, 2, 2))(fn (i, j) -> (array.of(P(i, j))))
assert(a.at(1, 1).at(0).x == 1)
def s = a.slice(0, _)
assert(s.at(1).at(0).y == 1)
```

## A string element is appended in place

```babble
def a: mut array of (string, 2, 2) = (array of (string, 2, 2))(init: "z")
a.at(1, 1) += "y"
assert(a.at(1, 1) == "zy")
```

## A 2-D array of an interface type dispatches to its elements

```babble
def Shape = interface ( def area: fn (): int )
def Sq = class (side: int) implements Shape ( def area = fn (): int -> ( side * side ) )
def a = (array of (Shape, 2, 2))(fn (i, j) -> (Sq(i + j)))
assert(a.at(1, 1).area() == 4)
```

## A tensor element accepts a compound add

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float, 2)).of(1.0f, 1.0f)
def a: mut array of (tensor of (float, 2), 2, 2) = (array of (tensor of (float, 2), 2, 2))(init: t)
a.at(0, 1) += t
assert(a.at(0, 1).sum().item() == 4.0f and a.at(0, 0).sum().item() == 2.0f)
```

## Half-float elements accept plain and compound writes

```babble
def a: mut array of (float16, 2, 2) = (array of (float16, 2, 2))(init: 1.5f16)
a.at(0, 1) = 2.5f16
a.at(1, 1) += 1.0f16
assert(a.at(0, 1) == 2.5f16 and a.at(1, 1) == 2.5f16)
```

## An element write yields the stored value

```babble
def a: mut array of (int, 2, 2) = (array of (int, 2, 2))()
def x = (a.at(0, 1) = 4)
def y = (a.at(0, 1) += 4)
assert(x == 4 and y == 8)
```

## Selectors and leading axis arguments work on 1-D arrays and slices

```babble
def a = array.of(1, 2, 3, 4)
assert(a.slice(_).size() == 4 and a.asSliceMut().slice(_).size() == 4)
assert(a.slice(1..2).size() == 2 and a.asSlice().slice(1..2).at(1) == 3)
assert(a.splitAt(0, 1).size() == 2 and a.asSlice().chunks(0, 2).size() == 2)
```

## A 2-D array holds nullable Java objects and lists

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: array/slice of java.lang.StringBuilder?
def a: mut array of (java.lang.StringBuilder?, 2, 2) = (array of (java.lang.StringBuilder?, 2, 2))()
def f = (array of (java.util.List of int, 1, 2))(init: list(1, 2))
assert(a.at(0, 1) == null and f.at(0, 1).size() == 2)
```

## Rows of records build a 2-D array with or without an element type

```babble
def P = class (def x: int) ()
def a = array.rows(array.of(P(1), P(2)), array.of(P(3), P(4)))
def b = (array of P).rows(array.of(P(1)), array.of(P(2)))
assert(a.at(1, 1).x == 4 and b.dim(0) == 2)
```

## Records fill a static shape and nullable records start as null

```babble
def P = class (def x: int) ()
def a = (array of (P, 1, 2)).of(P(1), P(2))
def b = array of P? (2, 3)
assert(a.at(0, 1).x == 2 and b.at(1, 2) == null)
```

## A reshaped view of enum constants keeps their order

```babble
def C = enum ( def RED; def BLUE )
def a = (array of (C, 1, 2)).of(C.RED, C.BLUE)
assert(a.at(0, 1) == C.BLUE)
def w = a.reshapeView of (2) ()
assert(w.at(0) == C.RED)
```

## A 2-D array holds classes, interfaces and enums of another module

```babble
def m = import("pieces.ba")
def a = (array of (m.Piece, 2, 2))(fn (i, j) -> (m.Piece(i * 2 + j)))
def c = array of m.Cost? (2, 2)
def k = (array of (m.Kind, 1, 2)).of(m.Kind.PAWN, m.Kind.KING)
def n = (array of (array of m.Piece, 1, 2))(fn (i, j) -> (array.of(m.Piece(j))))
assert(a.at(1, 1).id == 3 and c.at(0, 0) == null)
assert(k.at(0, 1) == m.Kind.KING and n.at(0, 1).at(0).id == 1)
```
