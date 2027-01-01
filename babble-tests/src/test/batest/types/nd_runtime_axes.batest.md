# Axis arguments known only at run time, on arrays and tensors of any rank

References: `BIP108` (`BIP108-D3`, `BIP108-D8`).

```babble
# babble preamble
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: 'def' destructuring; unsupported: type tensor; unsupported: assignment to this target
```

## dim accepts a run-time axis, counted from the end when negative

```babble
def f = fn (a: array of (int, dyn...), k: int): int -> (a.dim(k))
def a = array of int (2, 3, 4)
assert(f(a, 0) == 2 and f(a, 1) == 3 and f(a, -1) == 4)
```

## transpose accepts run-time axes

```babble
def f = fn (a: array of (int, dyn...), k: int): int -> (a.transpose(0, k).dim(0))
def a = array of int (2, 3, 4)
assert(f(a, 0) == 2 and f(a, 1) == 3 and f(a, 2) == 4)
```

## transpose accepts a negative constant axis on any rank

```babble
def f = fn (a: array of (int, dyn...)): int -> (a.transpose(-1, 0).dim(0))
def a = array of int (2, 3, 4)
assert(f(a) == 4)
```

## permute accepts run-time axes

```babble
def f = fn (a: array of (int, dyn...), k: int): int -> (a.permute(k, 0, 1).dim(0))
def a = array of int (2, 3, 4)
assert(f(a, 2) == 4 and f(a, -1) == 4)
```

## permute rejects a repeated axis or a wrong axis count at run time

```babble
def f = fn (a: array of (int, dyn...), i: int, j: int): int -> (a.permute(i, j).dim(0))
def a = array of int (2, 3)
assert(f(a, 1, 0) == 3)
assert(fails(fn volatile () -> (f(a, 1, 1))) and fails(fn volatile () -> (f(array of int (2), 0, 0))))
assert(fails(fn volatile () -> (f(array of int (2, 2, 2), 0, 1))))
```

## flattenView accepts a run-time end axis

```babble
def f = fn (a: array of (int, dyn...), k: int): int -> (a.flattenView(0, k).dim(0))
def a = array of int (2, 3, 4)
assert(f(a, 0) == 2 and f(a, 1) == 6 and f(a, 2) == 24)
```

## flattenView rejects a start axis after its end axis at run time

```babble
def f = fn (a: array of (int, dyn...), i: int, j: int): int -> (a.flattenView(i, j).dim(0))
def a = array of int (2, 3)
assert(f(a, 0, 1) == 6 and fails(fn volatile () -> (f(a, 1, 0))))
def g = fn (a: array of (int, dyn...)): int -> (a.flattenView().size())
assert(g(a) == 6 and g(array of int (4)) == 4)
```

## chunks and splitAt accept a run-time axis

```babble
def f = fn (a: array of (int, dyn...), k: int): int -> (a.chunks(k, 1).size())
def g = fn (a: array of (int, dyn...), k: int): int -> (
    def (_, r) = a.splitAt(k, 1)
    r.size()
)
def a = array of int (2, 3, 4)
assert(f(a, 0) == 2 and f(a, 2) == 4 and g(a, 1) == 16)
```

## Tensor select and sliceAxis accept a run-time axis

```babble
# skip babblebabble: has no tensor runtime
def f = fn (t: tensor of (float, dyn...), k: int): long -> (t.select(k, 0).size())
def g = fn (t: tensor of (float, dyn...), k: int): long -> (t.sliceAxis(k, 0..<1).size())
def h = fn (t: tensor of (float, dyn...)): long -> (t.select(-1, 0).size())
def t = (tensor of (float, 2, 3)).ones()
assert(f(t, 0) == 3L and f(t, 1) == 2L and h(t) == 2L)
assert(g(t, 0) == 3L and g(t, 1) == 2L)
```

## reshapeView works on any contiguous rank

```babble
def f = fn (a: array of (int, dyn...)): int -> (a.reshapeView of (2, 3) ().dim(1))
def g = fn (a: slice of (int, dyn...)): int -> (a.reshapeView of (6) ().size())
def a = array of int (3, 2)
assert(f(a) == 3 and g(a.asSlice()) == 6)
```

## A one-index write on any rank needs a 1-D value

```babble
var n = 0
def w = fn (a: mut array of (int, dyn...)): void -> (a.at(0) += 5)
def ws = fn (a: mut slice of (int, dyn...)): void -> (a.at(0) += 5)
def a: mut array of (int, 2, 2) = array of int (2, 2)
def b: mut array of (int, 2) = array of int (2)
w(b)
ws(b.asSliceMut())
assert(b.at(0) == 10)
try (w(a)) catch (n += 1)
try (ws(a.asSliceMut())) catch (n += 1)
assert(n == 2)
```

## A one-index read or plain write needs a 1-D value

```babble
var n = 0
def r = fn (a: slice of (int, dyn...)): int -> (a.at(0))
def w = fn (a: mut slice of (int, dyn...)): void -> (a.at(0) = 5)
def a: mut array of (int, 2, 2) = array of int (2, 2)
def b: mut array of (int, 2) = array of int (2)
w(b.asSliceMut())
assert(r(b.asSlice()) == 5)
try (w(a.asSliceMut())) catch (n += 1)
try (discard(r(a.asSlice()))) catch (n += 1)
assert(n == 2)
```
