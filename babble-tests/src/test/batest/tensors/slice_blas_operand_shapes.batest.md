# BLAS kernels on empty operands and operands of the wrong rank

References: `BIP108` (`BIP108-D8`, `BIP108-D10`).

```skip
babblebabble: rejects a valid program
interpreter-lean: unsupported: float literal; unsupported: 'array'
```

## double gemv rejects a matrix operand that is not 2-D at run time

```babble
var n = 0
def run = fn (y: mut slice of (double, dyn...), a: slice of (double, dyn...), x: slice of (double, dyn...)): void -> (
    y.gemv(1.0, a, x, 0.0)
)
def y = array of double (2)
def v = array of double (2)
def c = array of double (2, 2, 2)
try (run(y.asSliceMut(), v.asSlice(), v.asSlice())) catch (n += 1)
try (run(y.asSliceMut(), c.asSlice(), v.asSlice())) catch (n += 1)
assert(n == 2)
```

## float gemv rejects a matrix operand that is not 2-D at run time

```babble
var n = 0
def run = fn (y: mut slice of (float, dyn...), a: slice of (float, dyn...), x: slice of (float, dyn...)): void -> (
    y.gemv(1.0f, a, x, 0.0f)
)
def y = array of float (2)
def v = array of float (2)
def c = array of float (2, 2, 2)
try (run(y.asSliceMut(), v.asSlice(), v.asSlice())) catch (n += 1)
try (run(y.asSliceMut(), c.asSlice(), v.asSlice())) catch (n += 1)
assert(n == 2)
```

## float ger rejects a target that is not 2-D at run time

```babble
var n = 0
def f = fn (a: mut slice of (float, dyn...), x: slice of (float, dyn...)): void -> (a.ger(1.0f, x, x))
def a = array of float (2, 2, 2)
try (f(a.asSliceMut(), (array of float (2)).asSlice())) catch (n += 1)
assert(n == 1)
```

## double ger rejects a target that is not 2-D at run time

```babble
var n = 0
def f = fn (a: mut slice of (double, dyn...), x: slice of (double, dyn...)): void -> (a.ger(1.0, x, x))
def a = array of double (2, 2, 2)
try (f(a.asSliceMut(), (array of double (2)).asSlice())) catch (n += 1)
assert(n == 1)
```

## gemm rejects a target or left operand that is not 2-D at run time

```babble
var n = 0
def f = fn (c: mut slice of (float, dyn...), a: slice of (float, dyn...), b: slice of (float, dyn...)): void -> (c.gemm(1.0f, a, b, 0.0f))
def m = array of float (2, 2)
def c = array of float (2, 2, 2)
try (f(c.asSliceMut(), m.asSlice(), m.asSlice())) catch (n += 1)
try (f((array of float (2, 2)).asSliceMut(), c.asSlice(), m.asSlice())) catch (n += 1)
assert(n == 2)
```

## gemm rejects a right operand that is not 2-D at run time

```babble
var n = 0
def f = fn (c: mut slice of (float, dyn...), a: slice of (float, dyn...), b: slice of (float, dyn...)): void -> (c.gemm(1.0f, a, b, 0.0f))
def m = array of float (2, 2)
def c = array of float (2, 2, 2)
try (f((array of float (2, 2)).asSliceMut(), m.asSlice(), c.asSlice())) catch (n += 1)
assert(n == 1)
```

## gemm rejects operands whose run-time shapes do not chain

```babble
var n = 0
def f = fn (a: slice of (float, dyn, dyn), b: slice of (float, dyn, dyn)): void -> (
    def c = array of float (2, 2)
    c.asSliceMut().gemm(1.0f, a, b, 0.0f)
)
def m = (array of float (2, 2)).asSlice()
def t = (array of float (3, 2)).asSlice()
try (f(t, m)) catch (n += 1)
try (f(m, t)) catch (n += 1)
try (f(m, t.transpose())) catch (n += 1)
assert(n == 3)
```

## gemm accepts operands with an empty axis

```babble
def e = array of float (0, 2)
def g = array of float (2, 0)
def r = array of float (0, 0)
r.asSliceMut().gemm(1.0f, e.asSlice(), g.asSlice(), 0.0f)
def m = (array of (float, 2, 2))(init: 3.0f)
m.asSliceMut().gemm(1.0f, g.asSlice(), e.asSlice(), 0.0f)
assert(r.size() == 0 and m.at(1, 1) == 0.0f)
```

## ger and gemv accept operands with an empty axis

```babble
def e = array of float (0, 2)
def g = array of float (2, 0)
def x = array of float (2)
def z = array of float (0)
e.asSliceMut().ger(1.0f, z.asSlice(), x.asSlice())
g.asSliceMut().ger(1.0f, x.asSlice(), z.asSlice())
z.asSliceMut().gemv(1.0f, e.asSlice(), x.asSlice(), 0.0f)
assert(e.size() == 0 and g.size() == 0)
```
