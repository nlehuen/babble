# Bounds, fills and equality of 2-D arrays and views

References: `BIP108` (`BIP108-D6`, `BIP108-D7`).

```babble
# babble preamble
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
def opaque = fn (i: int): int -> (literally (i))
```

```skip
babblebabble: rejects a valid program
interpreter-lean: unsupported: 'array'; unsupported: float literal
```

## A 2-D array read rejects each index below and above its axis

```babble
def a = array of int (2, 3)
assert(fails(fn volatile () -> (a.at(opaque(-1), 0))) and fails(fn volatile () -> (a.at(opaque(2), 0))))
assert(fails(fn volatile () -> (a.at(0, opaque(-1)))) and fails(fn volatile () -> (a.at(0, opaque(3)))))
```

## A 2-D view read rejects each index below and above its axis

```babble
def v = (array of int (2, 3)).transpose()
assert(fails(fn volatile () -> (v.at(opaque(-1), 0))) and fails(fn volatile () -> (v.at(opaque(3), 0))))
assert(fails(fn volatile () -> (v.at(0, opaque(-1)))) and fails(fn volatile () -> (v.at(0, opaque(2)))))
```

## fill covers contiguous and empty views

```babble
def a: mut array of (int, 2, 3) = (array of (int, 2, 3))()
a.asSliceMut().fill(4)
assert(a.at(1, 2) == 4 and a.at(0, 0) == 4)
def e = array of int (0, 3)
e.asSliceMut().fill(1)
e.transposeMut().fill(1)
e.fill(1)
assert(e.size() == 0)
```

## Arrays differ from other types and other element types

```babble
def a = array of int (2, 2)
def b: any = a
def h = (array of (float16, 2, 2))()
def k: any = (array of (bfloat16, 2, 2))()
def l: any = array of long (2, 2)
assert(a == b and b != "x" and h != k and b != l)
assert(a.transpose() == a.transpose())
```

## equals compares arrays and views by shape, element type and content

```babble
def a = array of int (2, 2)
def s = a.transpose()
def h = (array of (float16, 2, 2))(init: 1.0f16)
assert(a.equals(a) and s.equals(s) and not s.equals("x") and not a.equals("x"))
assert(h.equals((array of (float16, 2, 2))(init: 1.0f16)) and h.transpose().equals(h.transpose()))
assert(not h.transpose().equals(s) and not s.equals(array of int (2, 3)))
```
