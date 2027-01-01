# BLAS kernels and tensor views on operands whose rank is known only at run time

References: `BIP108` (`BIP108-D8`, `BIP108-D10`, `BIP108-D11`).

```babble
# babble preamble
def m = array of double (2, 2, fn (r, c) -> (double(r * 2 + c + 1)))
def v = (array of double).of(1.0, 2.0)
def fails = fn volatile (f: fn volatile (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal; unsupported: 'tensor'
```

## gemv accepts operands of any rank

```babble
def run = fn (y: mut slice of (double, dyn...), a: slice of (double, dyn...), x: slice of (double, dyn...)): void -> (
    y.gemv(1.0, a, x, 0.0)
)
def y = array of double (2)
run(y.asSliceMut(), m.asSlice(), v.asSlice())
assert(y.at(0) == 5.0 and y.at(1) == 11.0)
```

## ger accepts operands of any rank

```babble
def run = fn (a: mut slice of (double, dyn...), x: slice of (double, dyn...)): void -> (a.ger(1.0, x, x))
def a = array of double (2, 2)
run(a.asSliceMut(), v.asSlice())
assert(a.at(0, 0) == 1.0 and a.at(0, 1) == 2.0 and a.at(1, 1) == 4.0)
```

## gemm accepts operands of any rank

```babble
def run = fn (c: mut slice of (double, dyn...), a: slice of (double, dyn...)): void -> (c.gemm(1.0, a, a, 0.0))
def c = array of double (2, 2)
run(c.asSliceMut(), m.asSlice())
assert(c.at(0, 0) == 7.0 and c.at(0, 1) == 10.0 and c.at(1, 1) == 22.0)
```

## scale and axpy work on every rank

```babble
def run = fn (y: mut slice of (double, dyn...), x: slice of (double, dyn...)): void -> (
    y.axpy(2.0, x)
    y.scale(0.5)
)
def a = array of double (2, 2)
def b = array of double (2)
run(a.asSliceMut(), m.asSlice())
run(b.asSliceMut(), v.asSlice())
assert(a == m and b == v)
```

## dot on operands of any rank needs one axis

```babble
# skip babblebabble: rejects a valid program
def d = fn (a: slice of (double, dyn...), b: slice of (double, dyn...)): double -> (a.dot(b))
def f = fn (a: slice of (float, dyn...)): float -> (a.dot(a))
assert(d(v.asSlice(), v.asSlice()) == 5.0 and f((array of float).of(3.0f).asSlice()) == 9.0f)
assert(fails(fn volatile () -> (d(m.asSlice(), m.asSlice()))))
```

## sliceAxis and select on a tensor of any rank

```babble
# skip babblebabble: has no tensor runtime
def f = fn (t: tensor of (float, dyn...)): long -> (t.sliceAxis(0, 0..<1).size())
def g = fn (t: tensor of (float, dyn...)): long -> (t.select(0, 1).size())
def t = (tensor of (float, 2, 3)).ones()
assert(f(t) == 3L and g(t) == 3L)
```

## Tensor slice takes ranges, indices, and wildcards per axis

```babble
# skip babblebabble: has no tensor runtime
def t: tensor of (float, 3, 4) = array of float (3, 4, fn (r, c) -> (float(r * 4 + c)))
def r = 1..<3
def n = literally (2)
assert(t.slice(r, _).get(0, 0) == 4.0f and t.slice(2, 1..<3).get(0) == 9.0f)
assert(t.slice(_, (0..<4).step(2)).get(1, 1) == 6.0f and t.slice(0..<n, n).get(1) == 6.0f)
```
