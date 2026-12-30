# Slice selectors built from run-time ranges, offsets, and steps

References: `BIP108` (`BIP108-D4`, `BIP108-D6`).

```babble
# babble preamble
def m = array of int (4, 6, fn (r, c) -> (r * 10 + c))
def opaque = fn (i: int): int -> (literally (i))
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
babblebabble: rejects a valid program
interpreter-lean: unsupported: 'array'; expects a compile-time diagnostic
```

## A range held in a variable selects an axis

```babble
def r = 1..<3
def closed = 2..4
def s = m.slice(r, closed)
assert(s.dim(0) == 2 and s.dim(1) == 3 and s.at(1, 2) == 24)
```

## An offset plus a constant width has a static extent

```babble
def i = opaque(1)
def a: slice of (int, 4, 2) = m.slice(_, i..<i + 2)
def b: slice of (int, 4, 3) = m.slice(_, i..<3 + i)
def c: slice of (int, 4, 3) = m.slice(_, i..i + 2)
assert(a.at(3, 1) == 32 and b.at(0, 2) == 3 and c.at(1, 2) == 13)
```

## A constant step counts the selected elements

```babble
def a: slice of (int, 4, 3) = m.slice(_, (0..<6).step(2))
def b: slice of (int, 4, 2) = m.slice(_, (1..5).step(3))
def c: slice of (int, 4, 1) = m.slice(_, (0..<2).step(5))
assert(a.at(1, 2) == 14 and b.at(1, 1) == 14 and c.at(2, 0) == 20)
```

## A run-time step leaves the extent dynamic

```babble
def k = opaque(2)
def s = m.slice((0..<4).step(k), (0..<6).step(k))
assert(s.dim(0) == 2 and s.dim(1) == 3 and s.at(1, 2) == 24)
assert(fails(fn volatile () -> (m.slice((0..<4).step(opaque(0)), _).size())))
```

## Run-time bounds are checked on every axis

```babble
def n = opaque(7)
assert(fails(fn volatile () -> (m.slice(_, 0..<n).size())))
assert(fails(fn volatile () -> (m.slice(0..<n, _).size())))
assert(fails(fn volatile () -> (m.slice(opaque(4), _).size())))
assert(fails(fn volatile () -> (m.slice(opaque(-1)..<2, _).size())))
assert(m.slice(opaque(4)..<4, _).size() == 0)
```

## Slicing a slice composes offsets and strides

```babble
def s = m.slice(1..<4, (1..<6).step(2))
def t = s.slice((0..<3).step(2), 1..<3)
assert(t.at(0, 0) == 13 and t.at(1, 1) == 35 and s.slice(2, _).at(2) == 35)
assert(t.slice(_, 0).at(1) == 33)
```
