# Compile errors in 2-D slice BLAS calls

References: `BIP108` (`BIP108-D8`).

```babble
# babble preamble
def mat = fn (): mut unique array of (float, 2, 3) -> (array of float (2, 3))
def sq = fn (): mut unique array of (float, 2, 2) -> (array of float (2, 2))
def vec2 = fn (): mut unique array of (float, 2) -> ((array of (float, 2))())
def vec3 = fn (): mut unique array of (float, 3) -> ((array of (float, 3))())
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: float literal; expects a compile-time diagnostic
```

## BLAS methods exist on float and double slices only

```babble
# skip babblebabble: reports a different diagnostic
def v = (array of int (2, 2)).asSliceMut()
v.scale(2)
v.axpy(1, v)
v.gemm(1, v, v, 0)
```

```diagnostic
error[E0201]: No such name in slice of (int, 2, 2): scale
  --> <input>:6:1
   |
 6 | v.scale(2)
   | ^^^^^^^

error[E0201]: No such name in slice of (int, 2, 2): axpy
  --> <input>:7:1
   |
 7 | v.axpy(1, v)
   | ^^^^^^

error[E0201]: No such name in slice of (int, 2, 2): gemm
  --> <input>:8:1
   |
 8 | v.gemm(1, v, v, 0)
   | ^^^^^^
```

## scale and axpy take a fixed number of arguments

```babble
def v = mat()
v.asSliceMut().scale()
v.asSliceMut().scale("x")
v.asSliceMut().axpy(1.0f)
v.asSliceMut().axpy(alpha: 1.0f, mat())
```

```diagnostic
error[E0220]: Wrong number of arguments for scale: expected 1, got 0
  --> <input>:6:1
   |
 6 | v.asSliceMut().scale()
   | ^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected float, got string
  --> <input>:7:22
   |
 7 | v.asSliceMut().scale("x")
   |                      ^^^

error[E0220]: Wrong number of arguments for axpy: expected 2, got 1
  --> <input>:8:1
   |
 8 | v.asSliceMut().axpy(1.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Positional arguments required in axpy
  --> <input>:9:21
   |
 9 | v.asSliceMut().axpy(alpha: 1.0f, mat())
   |                     ^^^^^^^^^^^
```

## axpy operands share the shape and the element type

```babble
# skip babblebabble: reports a different diagnostic
def v = mat()
v.asSliceMut().axpy(1.0f, sq())
v.asSliceMut().axpy(1.0f, vec2())
v.asSliceMut().axpy(1.0f, array of double (2, 3))
v.asSliceMut().axpy(1.0f, 5.0f)
```

```diagnostic
error[E0240]: Slice shape mismatch: axis 1 has 3 vs 2
  --> <input>:6:1
   |
 6 | v.asSliceMut().axpy(1.0f, sq())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: expected rank 2 (2, 3), got rank 1 (2)
  --> <input>:7:1
   |
 7 | v.asSliceMut().axpy(1.0f, vec2())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Type error: expected slice of float, got array of (double, 2, 3)
  --> <input>:8:27
   |
 8 | v.asSliceMut().axpy(1.0f, array of double (2, 3))
   |                           ^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected slice of float, got float
  --> <input>:9:27
   |
 9 | v.asSliceMut().axpy(1.0f, 5.0f)
   |                           ^^^^
```

## dot needs two rank-1 slices of the same length

```babble
def v = vec2()
discard(v.asSlice().dot(vec3().asSlice()))
discard(mat().asSlice().dot(v.asSlice()))
```

```diagnostic
error[E0240]: Slice shape mismatch: axis 0 has 2 vs 3
  --> <input>:6:9
   |
 6 | discard(v.asSlice().dot(vec3().asSlice()))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0201]: No such name in slice of (float, 2, 3): dot
  --> <input>:7:9
   |
 7 | discard(mat().asSlice().dot(v.asSlice()))
   |         ^^^^^^^^^^^^^^^^^^^
```

## gemv multiplies a matrix by a vector into a vector

```babble
def y = vec2()
y.asSliceMut().gemv(1.0f, vec2(), vec3(), 0.0f)
y.asSliceMut().gemv(1.0f, mat(), mat(), 0.0f)
y.asSliceMut().gemv(1.0f, mat(), vec2(), 0.0f)
y.asSliceMut().gemv(1.0f, sq().transpose(), vec3(), 0.0f)
mat().asSliceMut().gemv(1.0f, mat(), vec3(), 0.0f)
y.asSliceMut().gemv(1.0f, mat(), vec3())
```

```diagnostic
error[E0240]: Slice rank mismatch: gemv matrix a must be 2-D (M, K), got (2)
  --> <input>:6:27
   |
 6 | y.asSliceMut().gemv(1.0f, vec2(), vec3(), 0.0f)
   |                           ^^^^^^

error[E0240]: Slice rank mismatch: gemv vector x must be 1-D (K), got (2, 3)
  --> <input>:7:34
   |
 7 | y.asSliceMut().gemv(1.0f, mat(), mat(), 0.0f)
   |                                  ^^^^^

error[E0240]: Slice shape mismatch in gemv inner dimension K: 3 vs 2
  --> <input>:8:1
   |
 8 | y.asSliceMut().gemv(1.0f, mat(), vec2(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice shape mismatch in gemv inner dimension K: 2 vs 3
  --> <input>:9:1
   |
 9 | y.asSliceMut().gemv(1.0f, sq().transpose(), vec3(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: gemv receiver y must be 1-D (M), got (2, 3)
  --> <input>:10:1
   |
10 | mat().asSliceMut().gemv(1.0f, mat(), vec3(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for gemv: expected 4, got 3
  --> <input>:11:1
   |
11 | y.asSliceMut().gemv(1.0f, mat(), vec3())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## gemv operands must hold the element type of the target

```babble
def y = vec3()
y.asSliceMut().gemv(1.0f, array of double (3, 2), vec2(), 0.0f)
y.asSliceMut().gemv(1.0f, array of float (3, 2), array of double (2), 0.0f)
y.asSliceMut().gemv(1.0f, mat(), vec3(), 0.0f)
```

```diagnostic
error[E0232]: Type error: expected slice of (float, dyn, dyn), got array of (double, 3, 2)
  --> <input>:6:27
   |
 6 | y.asSliceMut().gemv(1.0f, array of double (3, 2), vec2(), 0.0f)
   |                           ^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Type error: expected slice of float, got array of (double, 2)
  --> <input>:7:50
   |
 7 | y.asSliceMut().gemv(1.0f, array of float (3, 2), array of double (2), 0.0f)
   |                                                  ^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice shape mismatch in gemv row dimension M: 3 vs 2
  --> <input>:8:1
   |
 8 | y.asSliceMut().gemv(1.0f, mat(), vec3(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## ger adds the product of two vectors to a matrix

```babble
def m = mat()
m.asSliceMut().ger(1.0f, vec3(), vec3())
m.asSliceMut().ger(1.0f, vec2(), vec2())
m.asSliceMut().ger(1.0f, mat(), vec3())
m.asSliceMut().ger(1.0f, vec2(), mat())
vec2().asSliceMut().ger(1.0f, vec2(), vec2())
m.asSliceMut().ger(1.0f, vec2())
```

```diagnostic
error[E0240]: Slice shape mismatch in ger row dimension M: 2 vs 3
  --> <input>:6:1
   |
 6 | m.asSliceMut().ger(1.0f, vec3(), vec3())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice shape mismatch in ger column dimension N: 3 vs 2
  --> <input>:7:1
   |
 7 | m.asSliceMut().ger(1.0f, vec2(), vec2())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: ger vector x must be 1-D (M), got (2, 3)
  --> <input>:8:26
   |
 8 | m.asSliceMut().ger(1.0f, mat(), vec3())
   |                          ^^^^^

error[E0240]: Slice rank mismatch: ger vector y must be 1-D (N), got (2, 3)
  --> <input>:9:34
   |
 9 | m.asSliceMut().ger(1.0f, vec2(), mat())
   |                                  ^^^^^

error[E0240]: Slice rank mismatch: ger receiver a must be 2-D (M, N), got (2)
  --> <input>:10:1
   |
10 | vec2().asSliceMut().ger(1.0f, vec2(), vec2())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for ger: expected 3, got 2
  --> <input>:11:1
   |
11 | m.asSliceMut().ger(1.0f, vec2())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## ger operands must hold the element type of the target

```babble
def m = mat()
m.asSliceMut().ger(1.0f, array of double (2), vec3())
m.asSliceMut().ger(1.0f, vec2(), array of double (3))
m.asSliceMut().ger("x", vec2(), vec3())
```

```diagnostic
error[E0232]: Type error: expected slice of float, got array of (double, 2)
  --> <input>:6:26
   |
 6 | m.asSliceMut().ger(1.0f, array of double (2), vec3())
   |                          ^^^^^^^^^^^^^^^^^^^

error[E0232]: Type error: expected slice of float, got array of (double, 3)
  --> <input>:7:34
   |
 7 | m.asSliceMut().ger(1.0f, vec2(), array of double (3))
   |                                  ^^^^^^^^^^^^^^^^^^^

error[E0201]: Type error: expected float, got string
  --> <input>:8:20
   |
 8 | m.asSliceMut().ger("x", vec2(), vec3())
   |                    ^^^
```

## gemm multiplies two matrices into a matrix

```babble
def c = sq()
c.asSliceMut().gemm(1.0f, vec2(), sq(), 0.0f)
c.asSliceMut().gemm(1.0f, sq(), vec2(), 0.0f)
c.asSliceMut().gemm(1.0f, mat().transpose(), sq(), 0.0f)
c.asSliceMut().gemm(1.0f, sq(), mat(), 0.0f)
vec2().asSliceMut().gemm(1.0f, sq(), sq(), 0.0f)
c.asSliceMut().gemm(1.0f, sq(), sq())
```

```diagnostic
error[E0240]: Slice rank mismatch: gemm matrix a must be 2-D (M, K), got (2)
  --> <input>:6:27
   |
 6 | c.asSliceMut().gemm(1.0f, vec2(), sq(), 0.0f)
   |                           ^^^^^^

error[E0240]: Slice rank mismatch: gemm matrix b must be 2-D (K, N), got (2)
  --> <input>:7:33
   |
 7 | c.asSliceMut().gemm(1.0f, sq(), vec2(), 0.0f)
   |                                 ^^^^^^

error[E0240]: Slice shape mismatch in gemm row dimension M: 2 vs 3
  --> <input>:8:1
   |
 8 | c.asSliceMut().gemm(1.0f, mat().transpose(), sq(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice shape mismatch in gemm column dimension N: 2 vs 3
  --> <input>:9:1
   |
 9 | c.asSliceMut().gemm(1.0f, sq(), mat(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0240]: Slice rank mismatch: gemm receiver c must be 2-D (M, N), got (2)
  --> <input>:10:1
   |
10 | vec2().asSliceMut().gemm(1.0f, sq(), sq(), 0.0f)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0220]: Wrong number of arguments for gemm: expected 4, got 3
  --> <input>:11:1
   |
11 | c.asSliceMut().gemm(1.0f, sq(), sq())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## gemm operands must hold the element type of the target

```babble
def c = sq()
c.asSliceMut().gemm(1.0f, array of double (2, 2), sq(), 0.0f)
c.asSliceMut().gemm(1.0f, sq(), array of int (2, 2), 0.0f)
```

```diagnostic
error[E0232]: Type error: expected slice of (float, dyn, dyn), got array of (double, 2, 2)
  --> <input>:6:27
   |
 6 | c.asSliceMut().gemm(1.0f, array of double (2, 2), sq(), 0.0f)
   |                           ^^^^^^^^^^^^^^^^^^^^^^

error[E0232]: Type error: expected slice of (float, dyn, dyn), got array of (int, 2, 2)
  --> <input>:7:33
   |
 7 | c.asSliceMut().gemm(1.0f, sq(), array of int (2, 2), 0.0f)
   |                                 ^^^^^^^^^^^^^^^^^^^
```
