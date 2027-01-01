# Attacks on views over arrays with several axes

References: `BIP108` (`BIP108-D2`, `BIP108-D7`, `BIP108-D8`, `BIP108-D10`), `BIP032`.

```babble
# babble preamble
def par = import("std/parallel")
def id = fn (n: int): int -> (n)
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic; expects a front-end error
```

## Two destinations cannot be one array

```babble
def a = array of int (4, 2)
par.forEachSliceMut(a, a, fn (_i, x, y) -> (x.at(0) = 1; y.at(0) = 2))
par.forEachSliceMut(a.sliceMut(0..<3, _), a.sliceMut(1..<4, _), fn (_i, x, y) -> (x.at(0) = 1; y.at(0) = 2))
```

```diagnostic
error[E0306]: Exclusivity error: mut target a aliases argument a
  --> <input>:4:24
   |
 4 | par.forEachSliceMut(a, a, fn (_i, x, y) -> (x.at(0) = 1; y.at(0) = 2))
   |                        ^

error[E0306]: Exclusivity error: mut target a.sliceMut(0..<3,_) aliases argument a.sliceMut(1..<4,_)
  --> <input>:5:43
   |
 5 | par.forEachSliceMut(a.sliceMut(0..<3, _), a.sliceMut(1..<4, _), fn (_i, x, y) -> (x.at(0) = 1; y.at(0) = 2))
   |                                           ^^^^^^^^^^^^^^^^^^^^
```

## A callback cannot read the array that the rows belong to

```babble
def a = array of int (2, 2)
par.forEachSliceMut(a, fn (i, x) -> (x.at(0) = a.at(1 - i, 0)))
par.forEachTileMut(a, 1, 1, fn (_r, _c, t) -> (t.at(0, 0) = a.at(1, 1)))
```

```diagnostic
error[E0306]: Exclusivity error: mut target a aliases argument fn(i,x)->(x.at(0)=a.at(1-i,0))
  --> <input>:4:24
   |
 4 | par.forEachSliceMut(a, fn (i, x) -> (x.at(0) = a.at(1 - i, 0)))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Exclusivity error: mut target a aliases argument fn(_r,_c,t)->(t.at(0,0)=a.at(1,1))
  --> <input>:5:29
   |
 5 | par.forEachTileMut(a, 1, 1, fn (_r, _c, t) -> (t.at(0, 0) = a.at(1, 1)))
   |                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A row cannot leave the callback

```babble
# skip babblebabble: reports a different diagnostic
def a = array of int (2, 2)
def kept = list of (slice of int) ()
par.forEachSliceMut(a, fn (_i, x) -> (kept.add(x)), threads: 1)
```

```diagnostic
error[E0312]: Type error: expected mut io threadsafe (p0: int, p1: mut slice of (int, 2)): any?, got (_i: int, x: shared slice of (int, 2)): bool
  --> <input>:5:24
   |
 5 | par.forEachSliceMut(a, fn (_i, x) -> (kept.add(x)), threads: 1)
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot pass const borrowed value to non-borrow Java parameter
  --> <input>:5:48
   |
 5 | par.forEachSliceMut(a, fn (_i, x) -> (kept.add(x)), threads: 1)
   |                                                ^
```

## A callback cannot count in a local of its caller

```babble
# skip babblebabble: reports a different diagnostic
def a = array of int (2, 2)
var total = 0
par.forEachSliceMut(a, fn (i, x) -> (total += i; x.at(0) = i))
```

```diagnostic
error[E0303]: Type error: expected mut io threadsafe (p0: int, p1: mut slice of (int, 2)): any?, got (i: int, x: mut slice of (int, 2)): int
  --> <input>:5:24
   |
 5 | par.forEachSliceMut(a, fn (i, x) -> (total += i; x.at(0) = i))
   |                        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Rows of a view that cannot change cannot change

```babble
def a = array of int (2, 2)
par.forEachSliceMut(a.asSlice(), fn (i, x) -> (x.at(0) = i))
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to mut borrowed parameter
  --> <input>:4:21
   |
 4 | par.forEachSliceMut(a.asSlice(), fn (i, x) -> (x.at(0) = i))
   |                     ^^^^^^^^^^^
```

## Elements that threads cannot share are rejected

```babble
# skip babblebabble: reports a different diagnostic
def Box = class (var n: int)
def f = fn (a: mut array of (mut shared Box, dyn, dyn)): void -> (par.forEachSliceMut(a, fn (_i, x) -> (x.at(0).n = 1)))
```

```diagnostic
error[E0303]: No applicable overload of par.forEachSliceMut for (array of (mut Box, dyn, dyn), fn (...)): candidates are (T: Sync, N, S) threadsafe calling f (dst: mut array of (T, N, S...), f: fn threadsafe (p0: int, p1: mut slice of (T, S...)): any?, threads: int = ...), (T: Sync, N, S) threadsafe calling f (dst: mut slice of (T, N, S...), f: fn threadsafe (p0: int, p1: mut slice of (T, S...)): any?, threads: int = ...), (T: Sync, U: Sync, N1, N2, S1, S2) threadsafe calling f (dst1: mut array of (T, N1, S1...), dst2: mut array of (U, N2, S2...), f: fn threadsafe (p0: int, p1: mut slice of (T, S1...), p2: mut slice of (U, S2...)): any?, threads: int = ...), (T: Sync, U: Sync, N1, N2, S1, S2) threadsafe calling f (dst1: mut slice of (T, N1, S1...), dst2: mut slice of (U, N2, S2...), f: fn threadsafe (p0: int, p1: mut slice of (T, S1...), p2: mut slice of (U, S2...)): any?, threads: int = ...), (T: Sync, U: Sync, V: Sync, N1, N2, N3, S1, S2, S3) threadsafe calling f (dst1: mut array of (T, N1, S1...), dst2: mut array of (U, N2, S2...), dst3: mut array of (V, N3, S3...), f: fn threadsafe (p0: int, p1: mut slice of (T, S1...), p2: mut slice of (U, S2...), p3: mut slice of (V, S3...)): any?, threads: int = ...), (T: Sync, U: Sync, V: Sync, N1, N2, N3, S1, S2, S3) threadsafe calling f (dst1: mut slice of (T, N1, S1...), dst2: mut slice of (U, N2, S2...), dst3: mut slice of (V, N3, S3...), f: fn threadsafe (p0: int, p1: mut slice of (T, S1...), p2: mut slice of (U, S2...), p3: mut slice of (V, S3...)): any?, threads: int = ...)
  --> <input>:4:67
   |
 4 | def f = fn (a: mut array of (mut shared Box, dyn, dyn)): void -> (par.forEachSliceMut(a, fn (_i, x) -> (x.at(0).n = 1)))
   |                                                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0202]: Missing type: _i
  --> <input>:4:94
   |
 4 | def f = fn (a: mut array of (mut shared Box, dyn, dyn)): void -> (par.forEachSliceMut(a, fn (_i, x) -> (x.at(0).n = 1)))
   |                                                                                              ^^

error[E0202]: Missing type: x
  --> <input>:4:98
   |
 4 | def f = fn (a: mut array of (mut shared Box, dyn, dyn)): void -> (par.forEachSliceMut(a, fn (_i, x) -> (x.at(0).n = 1)))
   |                                                                                                  ^
```

## An array cannot change or freeze while a view of it is in use

```babble
def a = array of float (2, 2)
def t: tensor of (float, 2, 2) = a
a.at(0, 0) = 1.0f
assert(t.sum().item() == 0.0f)
def b = array of int (2, 2)
def v = b.select(0, 0)
discard(freeze(b))
assert(v.at(0) == 0)
```

```diagnostic
error[E0306]: Cannot mutate buffer (indexed assignment .at()) while borrowed as immutable tensor 't'
  --> <input>:5:1
   |
 5 | a.at(0, 0) = 1.0f
   | ^^^^^^^^^^^^^^^^^

error[E0306]: Cannot freeze b: value is borrowed by v
  --> <input>:9:16
   |
 9 | discard(freeze(b))
   |                ^
```

## Sizes whose product does not fit are rejected

```babble
var n = 0
try (discard(array of byte (id(65536), id(65536)))) catch (n += 1)
try (discard(array of byte (id(-1), 3))) catch (n += 1)
try (discard(array of byte (id(-2), id(-2)))) catch (n += 1)
try (discard(array of byte (id(65536), id(65536), 0))) catch (n += 1)
assert(n == 4)
```

## A view with gaps is not read as one block

```babble
def a = array of byte (4, 4)
var n = 0
try (discard(a.slice(_, 0..<id(2)).reshapeView of (8) ())) catch (n += 1)
try (discard(a.slice(_, 0..<id(2)).flattenView())) catch (n += 1)
try (discard(a.slice(_, 1).getI32LE(0))) catch (n += 1)
assert(n == 3 and a.slice(1, _).getI32LE(0) == 0)
```

## BLAS results have the same bits on every engine

```babble
def a = array of float (3, 5, fn (r, c) -> (1.0f / float(r * 5 + c + 3)))
def x = array of float (5, fn (i) -> (float(i) / 7.0f))
def y = array of float (3, fn (i) -> (float(i) / 3.0f))
y.asSliceMut().gemv(0.7f, a.asSlice(), x.asSlice(), 0.3f)
def g = array of float (3, 3)
g.asSliceMut().gemm(1.1f, a.asSlice(), a.transpose(), 0.0f)
g.asSliceMut().ger(0.9f, y.asSlice(), y.asSlice())
println(y, g)
```

```stdout
[0.17214286, 0.19171718, 0.26275563][[0.31464663, 0.15785326, 0.12392504], [0.15785326, 0.09157747, 0.08361986], [0.12392504, 0.08361986, 0.08724958]]
```
