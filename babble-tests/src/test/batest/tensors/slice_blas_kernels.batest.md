# 2-D slice BLAS kernels on double and float, over contiguous and strided operands

References: `BIP108` (`BIP108-D8`).

Matrices hold small integers, so every expected value is exact in both element types.

```skip
babblebabble: rejects a valid program; reports a different diagnostic
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## Double gemm over five rows covers the four-row tile and its remainder

```babble
def a = array of double (5, 2, fn (r, c) -> (double(r + 1) * double(c + 1)))
def b = (array of (double, 2, 2)).of(1.0, 2.0, 3.0, 4.0)
def c = array of double (5, 2, init: 1.0)
c.asSliceMut().gemm(1.0, a, b, 1.0)
assert(c == (array of (double, 5, 2)).of(8.0, 11.0, 15.0, 21.0, 22.0, 31.0, 29.0, 41.0, 36.0, 51.0))
```

## Double gemm scales the target by beta and overwrites it when beta is zero

```babble
def id = (array of (double, 2, 2)).of(1.0, 0.0, 0.0, 1.0)
def b = (array of (double, 2, 2)).of(1.0, 2.0, 3.0, 4.0)
def c = array of double (2, 2, init: 10.0)
c.asSliceMut().gemm(2.0, id, b, 0.5)
assert(c == (array of (double, 2, 2)).of(7.0, 9.0, 11.0, 13.0))
c.asSliceMut().gemm(1.0, id, b, 0.0)
assert(c == b)
```

## Double gemm writes every other column of a strided target

```babble
def id = (array of (double, 2, 2)).of(1.0, 0.0, 0.0, 1.0)
def b = (array of (double, 2, 2)).of(1.0, 2.0, 3.0, 4.0)
def big = array of double (2, 4, init: 8.0)
def c = big.sliceMut(_, (0..<4).step(2))
c.gemm(1.0, id, b.transpose(), 0.25)
assert(big == (array of (double, 2, 4)).of(3.0, 8.0, 5.0, 8.0, 4.0, 8.0, 6.0, 8.0))
```

## Double gemm with zero beta overwrites every other column of a strided target

```babble
def id = (array of (double, 2, 2)).of(1.0, 0.0, 0.0, 1.0)
def b = (array of (double, 2, 2)).of(1.0, 2.0, 3.0, 4.0)
def big = array of double (2, 4, init: 8.0)
big.sliceMut(_, (0..<4).step(2)).gemm(1.0, id, b, 0.0)
assert(big == (array of (double, 2, 4)).of(1.0, 8.0, 2.0, 8.0, 3.0, 8.0, 4.0, 8.0))
```

## Float gemm over five rows covers the four-row tile and its remainder

```babble
def a = array of float (5, 2, fn (r, c) -> (float(r + 1) * float(c + 1)))
def b = (array of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def c = array of float (5, 2, init: 2.0f)
c.asSliceMut().gemm(1.0f, a, b, 0.5f)
assert(c == (array of (float, 5, 2)).of(8.0f, 11.0f, 15.0f, 21.0f, 22.0f, 31.0f, 29.0f, 41.0f, 36.0f, 51.0f))
```

## Float gemm writes every other column of a strided target

```babble
def id = (array of (float, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f)
def b = (array of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def big = array of float (2, 4, init: 8.0f)
def c = big.sliceMut(_, (0..<4).step(2))
c.gemm(1.0f, id, b, 0.25f)
assert(big == (array of (float, 2, 4)).of(3.0f, 8.0f, 4.0f, 8.0f, 5.0f, 8.0f, 6.0f, 8.0f))
```

## Float gemm with zero beta overwrites every other column of a strided target

```babble
def id = (array of (float, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f)
def b = (array of (float, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def big = array of float (2, 4, init: 8.0f)
big.sliceMut(_, (0..<4).step(2)).gemm(1.0f, id, b, 0.0f)
assert(big == (array of (float, 2, 4)).of(1.0f, 8.0f, 2.0f, 8.0f, 3.0f, 8.0f, 4.0f, 8.0f))
```

## Float gemm against a transposed operand handles odd row and column counts

```babble
def a = array of float (3, 2, fn (r, c) -> (float(r * 2 + c)))
def b = array of float (3, 2, fn (r, c) -> (float(r + c)))
def c = array of float (3, 3, init: 2.0f)
c.asSliceMut().gemm(1.0f, a, b.transpose(), 0.5f)
assert(c == (array of (float, 3, 3)).of(2.0f, 3.0f, 4.0f, 4.0f, 9.0f, 14.0f, 6.0f, 15.0f, 24.0f))
```

## gemm with an empty target or an empty inner axis changes nothing but beta

```babble
def none = array of double (0, 2)
none.asSliceMut().gemm(1.0, array of double (0, 3), array of double (3, 2), 0.0)
def c = array of double (2, 2, init: 3.0)
c.asSliceMut().gemm(1.0, array of double (2, 0), array of double (0, 2), 2.0)
assert(none.size() == 0 and c.at(0, 0) == 6.0 and c.at(1, 1) == 6.0)
```

## Double ger adds a scaled outer product row by row

```babble
def m = array of double (2, 3, init: 1.0)
def x = (array of double).of(1.0, -2.0)
def y = (array of double).of(3.0, 4.0, 5.0)
m.asSliceMut().ger(2.0, x, y)
assert(m == (array of (double, 2, 3)).of(7.0, 9.0, 11.0, -11.0, -15.0, -19.0))
```

## ger on a transposed target with strided vectors updates the same cells

```babble
def m = array of double (2, 2)
def v = (array of double).of(1.0, 9.0, 2.0, 9.0)
def w = (array of double).of(3.0, 5.0)
m.transposeMut().ger(1.0, v.slice((0..<4).step(2)), w)
assert(m == (array of (double, 2, 2)).of(3.0, 6.0, 5.0, 10.0))
```

## Float ger on a transposed target with strided vectors updates the same cells

```babble
def m = array of float (2, 2)
def v = (array of float).of(1.0f, 9.0f, 2.0f, 9.0f)
def w = (array of float).of(3.0f, 9.0f, 5.0f)
m.transposeMut().ger(1.0f, v.slice((0..<4).step(2)), w.slice((0..<3).step(2)))
assert(m == (array of (float, 2, 2)).of(3.0f, 6.0f, 5.0f, 10.0f))
```

## ger on an empty target is a no-op

```babble
def d = array of double (0, 2)
d.asSliceMut().ger(1.0, array of double (0), array of double (2, init: 1.0))
def f = array of float (2, 0)
f.asSliceMut().ger(1.0f, array of float (2, init: 1.0f), array of float (0))
assert(d.size() == 0 and f.size() == 0)
```

## Float gemv over five rows and five columns covers both tile remainders

```babble
def a = array of float (5, 5, fn (r, c) -> (float(r + c)))
def x = array of float (5, init: 1.0f)
def y = array of float (5, init: 4.0f)
y.asSliceMut().gemv(1.0f, a, x, 0.5f)
assert(y == (array of float).of(12.0f, 17.0f, 22.0f, 27.0f, 32.0f))
```

## Float gemv reads a transposed matrix and a strided vector

```babble
def a = (array of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def x = (array of float).of(1.0f, 9.0f, 10.0f, 9.0f)
def y = array of float (3)
y.asSliceMut().gemv(1.0f, a.transpose(), x.slice((0..<4).step(2)), 0.0f)
assert(y == (array of float).of(41.0f, 52.0f, 63.0f))
```

## gemv into an empty vector is a no-op

```babble
def y = array of double (0)
y.asSliceMut().gemv(1.0, array of double (0, 2), array of double (2), 0.0)
def z = array of float (0)
z.asSliceMut().gemv(1.0f, array of float (0, 2), array of float (2), 0.0f)
assert(y.size() == 0 and z.size() == 0)
```

## Double dot matches between contiguous and strided operands

```babble
def a = array of double (10, fn (i) -> (double(i + 1)))
def even = a.slice((0..<10).step(2))
def odd = a.slice((1..<10).step(2))
assert(a.asSlice().dot(a.asSlice()) == 385.0)
assert(even.dot(odd) == 190.0 and even.dot(even) == 165.0)
assert(a.slice(0..<0).dot(a.slice(3..<3)) == 0.0)
```

## Double scale and axpy on strided 1-D slices

```babble
def a = (array of double).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)
def b = (array of double).of(1.0, 0.0, 2.0, 0.0, 3.0)
def even = a.sliceMut((0..<6).step(2))
even.scale(10.0)
even.axpy(2.0, b.slice((0..<5).step(2)))
assert(a == (array of double).of(12.0, 2.0, 34.0, 4.0, 56.0, 6.0))
```

## Double scale and axpy on contiguous and strided 2-D slices

```babble
def a = array of double (2, 4, fn (r, c) -> (double(r * 4 + c)))
def ones = array of double (2, 4, init: 1.0)
a.asSliceMut().scale(2.0)
a.asSliceMut().axpy(3.0, ones)
def cols = a.sliceMut(_, (0..<4).step(2))
cols.scale(0.0)
cols.axpy(1.0, ones.slice(_, 0..<2))
assert(a == (array of (double, 2, 4)).of(1.0, 5.0, 1.0, 9.0, 1.0, 13.0, 1.0, 17.0))
```

## Float scale and axpy on whole 2-D slices

```babble
def a = array of float (2, 2, fn (r, c) -> (float(r * 2 + c)))
a.asSliceMut().scale(2.0f)
a.asSliceMut().axpy(0.5f, array of float (2, 2, init: 4.0f))
assert(a == (array of (float, 2, 2)).of(2.0f, 4.0f, 6.0f, 8.0f))
```

## BLAS on zero-size slices leaves nothing to compute

```babble
def e = array of double (0, 3).asSliceMut()
e.scale(2.0)
e.axpy(1.0, array of double (0, 3))
def f = array of float (0, 3).asSliceMut()
f.scale(2.0f)
f.axpy(1.0f, array of float (0, 3))
array of double (0).asSliceMut().scale(3.0)
array of double (0).asSliceMut().axpy(3.0, array of double (0).asSlice())
assert(e.size() + f.size() == 0)
```

## Runtime double ger length mismatch throws before writing to the target

```babble
def m: mut slice of (double, dyn, dyn) = array of double (2, 3, init: 1.0).asSliceMut()
def v: array of double = array of double (3, init: 1.0)
var threw = false
try (m.ger(1.0, v, v)) catch (threw = true)
assert(threw and m.at(0, 0) == 1.0 and m.at(1, 2) == 1.0)
```

## Runtime double gemv length mismatch throws before writing to the target

```babble
def a: slice of (double, dyn, dyn) = array of double (2, 3).asSlice()
def v: mut array of double = array of double (2, init: 1.0)
def x: array of double = array of double (2, init: 1.0)
var threw = false
try (v.asSliceMut().gemv(1.0, a, x, 0.0)) catch (threw = true)
assert(threw and v.at(0) == 1.0 and v.at(1) == 1.0)
```

## Runtime double axpy length mismatch throws before writing to the target

```babble
def m: mut slice of (double, dyn, dyn) = array of double (2, 3, init: 1.0).asSliceMut()
def x: slice of (double, dyn, dyn) = array of double (3, 2, init: 1.0).asSlice()
var threw = false
try (m.axpy(1.0, x)) catch (threw = true)
assert(threw and m.at(0, 0) == 1.0 and m.at(1, 2) == 1.0)
```

## Runtime float ger length mismatch throws before writing to the target

```babble
def m: mut slice of (float, dyn, dyn) = array of float (2, 3, init: 1.0f).asSliceMut()
def v: array of float = array of float (3, init: 1.0f)
var threw = false
try (m.ger(1.0f, v, v)) catch (threw = true)
assert(threw and m.at(0, 0) == 1.0f and m.at(1, 2) == 1.0f)
```

## Runtime float gemv length mismatch throws before writing to the target

```babble
def a: slice of (float, dyn, dyn) = array of float (2, 3).asSlice()
def v: mut array of float = array of float (2, init: 1.0f)
def x: array of float = array of float (2, init: 1.0f)
var threw = false
try (v.asSliceMut().gemv(1.0f, a, x, 0.0f)) catch (threw = true)
assert(threw and v.at(0) == 1.0f and v.at(1) == 1.0f)
```

## Runtime float axpy length mismatch throws before writing to the target

```babble
def m: mut slice of (float, dyn, dyn) = array of float (2, 3, init: 1.0f).asSliceMut()
def x: slice of (float, dyn, dyn) = array of float (3, 2, init: 1.0f).asSlice()
var threw = false
try (m.axpy(1.0f, x)) catch (threw = true)
assert(threw and m.at(0, 0) == 1.0f and m.at(1, 2) == 1.0f)
```
