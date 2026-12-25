# First-class `tensor.matmulIndexed` typing and runtime parity (`BIP090-I3`)

Verifies static dimensional typing, rank polymorphism, dtype/accumulator support, and exact
numerical parity of `W.matmulIndexed(ids, x)` across Interpreter, JVM (`-O0`/`-O1`/`-O2`), and Wasm.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## 1-D ids with broadcast x (K) produces (M, P)

```babble
def w = (tensor of (float, 3, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f, 2.0f, 0.0f, 0.0f, 2.0f, 0.0f, 1.0f, 1.0f, 0.0f)
def ids = (tensor of (int, 2)).of(2, 1)
def x = (tensor of (float, 2)).of(3.0f, 5.0f)
def y: tensor of (float, 2, 2) = w.matmulIndexed(ids, x)
print(y.get(0, 0), y.get(1, 0), y.get(0, 1), y.get(1, 1))
```

```stdout
5.03.06.010.0
```

## 1-D ids with per-slot x (K, P) produces (M, P)

```babble
def w = (tensor of (float, 2, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 2.0f, 0.0f, 0.0f, 3.0f)
def ids = (tensor of (int, 3)).of(0, 1, 0)
def x = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def y: tensor of (float, 2, 3) = w.matmulIndexed(ids, x)
print(y.get(0, 0), y.get(1, 0), y.get(0, 1), y.get(1, 1), y.get(0, 2), y.get(1, 2))
```

```stdout
9.019.04.015.015.033.0
```

## 2-D ids (T, B) with broadcast x (K, B) produces (M, T, B)

```babble
def w = (tensor of (float, 3, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f, 2.0f, 0.0f, 0.0f, 2.0f, 0.0f, 1.0f, 1.0f, 0.0f)
def ids = (tensor of (int, 2, 2)).of(0, 2, 1, 0)
def x = (tensor of (float, 2, 2)).of(1.0f, 3.0f, 2.0f, 4.0f)
def y: tensor of (float, 2, 2, 2) = w.matmulIndexed(ids, x)
print(y.get(0, 0, 0), y.get(1, 0, 1), y.get(0, 1, 0), y.get(1, 1, 1))
```

```stdout
1.03.02.04.0
```

## 2-D ids (T, B) with per-slot x (K, T, B) produces (M, T, B)

```babble
def w = (tensor of (float, 2, 2, 2)).of(1.0f, 1.0f, 1.0f, -1.0f, 3.0f, 0.0f, 0.0f, 2.0f)
def ids = (tensor of (long, 2, 2)).of(0L, 1L, 1L, 0L)
def x = (tensor of (float, 2, 2, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f, 7.0f, 8.0f)
def y: tensor of (float, 2, 2, 2) = w.matmulIndexed(ids, x)
print(y.get(0, 0, 0), y.get(1, 0, 0), y.get(0, 0, 1), y.get(1, 1, 1))
```

```stdout
6.0-4.06.0-4.0
```

## Integral dtype and explicit double accumulator support

```babble
def wi = (tensor of (int, 2, 2, 2)).of(1, 2, 3, 4, 5, 6, 7, 8)
def ids = (tensor of (int, 2)).of(1, 0)
def yi = wi.matmulIndexed(ids, (tensor of (int, 2)).of(2, 3))
print(yi.get(0, 0), yi.get(1, 1))
def wf = (tensor of (float, 2, 1, 2)).of(1.0f, 2.0f, 3.0f, 4.0f)
def yf = wf.matmulIndexed of double (ids, (tensor of (float, 2)).of(0.5f, 1.5f))
print(yf.get(0, 0), yf.get(0, 1))
```

```stdout
28187.53.5
```

## Empty P or M produces zero-element tensor of exact shape

```babble
def w = (tensor of (float, 2, 3, 2)).full(1.0f)
def ids = (tensor of (int, 0)).zeros()
def x = (tensor of (float, 2)).full(1.0f)
def y = w.matmulIndexed(ids, x)
print(y.dim(0), y.dim(1), y.size())
```

```stdout
300
```

## Static error on non-rank-3 weights

```babble
def w = (tensor of (float, 2, 2)).zeros()
def ids = (tensor of (int, 1)).of(0)
def x = (tensor of (float, 2)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed requires rank-3 weights tensor (E, M, K), got rank 2
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on non-integer ids dtype

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def ids = (tensor of (float, 1)).of(0.0f)
def x = (tensor of (float, 2)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed ids tensor must have dtype int or long, got float
  --> <input>:4:17
   |
 4 | w.matmulIndexed(ids, x)
   |                 ^^^
```

## Static error on contracted K mismatch

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2)).of(0, 1)
def x = (tensor of (float, 5)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 4 vs 5
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on 2-D ids batch mismatch

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2, 3)).zeros()
def x = (tensor of (float, 4, 5)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 3 vs 5
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on wrong argument count

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def ids = (tensor of (int, 1)).zeros()
w.matmulIndexed(ids)
```

```diagnostic
error[E0220]: Wrong number of arguments for tensor.matmulIndexed: expected 2, got 1
  --> <input>:3:1
   |
 3 | w.matmulIndexed(ids)
   | ^^^^^^^^^^^^^^^^^^^^
```

## Static error on bool weights

```babble
def w = (tensor of (bool, 2, 2, 2)).full(false)
def ids = (tensor of (int, 1)).zeros()
def x = (tensor of (bool, 2)).full(false)
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed requires a numeric tensor, got bool
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on non-tensor ids

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def x = (tensor of (float, 2)).zeros()
w.matmulIndexed(1, x)
```

```diagnostic
error[E0201]: matmulIndexed requires an integer ids tensor, got int
  --> <input>:3:17
   |
 3 | w.matmulIndexed(1, x)
   |                 ^
```

## Static error on non-tensor input x

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def ids = (tensor of (int, 1)).zeros()
w.matmulIndexed(ids, 1.0f)
```

```diagnostic
error[E0201]: matmulIndexed requires a tensor input, got float
  --> <input>:3:22
   |
 3 | w.matmulIndexed(ids, 1.0f)
   |                      ^^^^
```

## Static error on weights vs input dtype mismatch

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def ids = (tensor of (int, 1)).zeros()
def x = (tensor of (double, 2)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: Tensor dtype mismatch in matmulIndexed: float vs double
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on invalid ids rank

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def ids = (tensor of (int, 1, 1, 1)).zeros()
def x = (tensor of (float, 2)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed requires 1-D (P) or 2-D (T, B) ids tensor, got rank 3
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on rank-0 input x

```babble
def w = (tensor of (float, 2, 2, 2)).zeros()
def ids = (tensor of (int, 1)).zeros()
def x = (tensor of (float)).full(1.0f)
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed requires input tensor of rank >= 1, got rank 0
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on 1-D ids with mismatched rank-2 x P dimension

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2)).zeros()
def x = (tensor of (float, 4, 5)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 2 vs 5
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on 1-D ids with rank-3 input x

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2)).zeros()
def x = (tensor of (float, 4, 2, 1)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed with 1-D ids (P) requires input of rank 1 (K) or 2 (K, P), got rank 3
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on 2-D ids with rank-3 input x mismatched T or B

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2, 3)).zeros()
def x = (tensor of (float, 4, 5, 3)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 2 vs 5
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on 2-D ids with rank-3 input x mismatched B

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2, 3)).zeros()
def x = (tensor of (float, 4, 2, 5)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmul inner dimension mismatch: 3 vs 5
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Static error on 2-D ids with rank-1 input x

```babble
def w = (tensor of (float, 2, 3, 4)).zeros()
def ids = (tensor of (int, 2, 3)).zeros()
def x = (tensor of (float, 4)).zeros()
w.matmulIndexed(ids, x)
```

```diagnostic
error[E0201]: matmulIndexed with 2-D ids (T, B) requires input of rank 2 (K, B) or 3 (K, T, B), got rank 1
  --> <input>:4:1
   |
 4 | w.matmulIndexed(ids, x)
   | ^^^^^^^^^^^^^^^^^^^^^^^
```

## Dynamic-rank weights returns dynamic-rank tensor

```babble
def f = fn (w: tensor of (float, dyn...)): tensor of (float, dyn...) -> (
    w.matmulIndexed((tensor of (int, 2)).of(0, 1), (tensor of (float, 2)).of(3.0f, 4.0f))
)
def y = f((tensor of (float, 2, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f, 2.0f, 0.0f, 0.0f, 2.0f))
print(y.get(0, 0), y.get(1, 1))
```

```stdout
3.08.0
```

## Dynamic-rank ids returns dynamic-rank tensor

```babble
def f = fn (ids: tensor of (int, dyn...)): tensor of (float, dyn...) -> (
    (tensor of (float, 2, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f, 2.0f, 0.0f, 0.0f, 2.0f).matmulIndexed(ids, (tensor of (float, 2)).of(3.0f, 4.0f))
)
def y = f((tensor of (int, 2)).of(0, 1))
print(y.get(0, 0), y.get(1, 1))
```

```stdout
3.08.0
```

## Dynamic-rank input x returns dynamic-rank tensor

```babble
def f = fn (x: tensor of (float, dyn...)): tensor of (float, dyn...) -> (
    (tensor of (float, 2, 2, 2)).of(1.0f, 0.0f, 0.0f, 1.0f, 2.0f, 0.0f, 0.0f, 2.0f).matmulIndexed((tensor of (int, 2)).of(0, 1), x)
)
def y = f((tensor of (float, 2)).of(3.0f, 4.0f))
print(y.get(0, 0), y.get(1, 1))
```

```stdout
3.08.0
```
