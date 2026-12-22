# Tensor type system, grammar, dimensional algebra, labels, and `dyn` rules

References: `BIP033-D2`, `BIP033-D3`, `BIP033-D4`, `BIP033-D5`, `BIP033-D6`, `TensorShape`, `DimAlgebra`, `TensorTypeAnnotations`, `TensorTypeAlgebra`, `TensorCallSolver`.

## Scalar, fixed-rank, labeled, dynamic, and rank-polymorphic tensor annotations

```babble
# skip interpreter-lean: unsupported: tensor types
def id0 = fn (x: tensor of float): tensor of float -> ( x )
def id2 = fn (x: tensor of (bfloat16, 3, 4)): tensor of (bfloat16, 3, 4) -> ( x )
def idLbl = fn of (B: dim, T: dim) (x: tensor of (float16, batch: B, seq: T)): tensor of (float16, batch: B, seq: T) -> ( x )
def idDyn = fn (x: tensor of (float, dyn, 768)): tensor of (float, dyn...) -> ( x )
assert(true)
```

## Algebraic dimension arithmetic and conv formula normalization

```babble
# skip interpreter-lean: unsupported: tensor types
def sameConv of (H: dim) = fn (
    x: tensor of (float, ((H + 2 * 1 - 3) / 1) + 1)
): tensor of (float, H) -> ( x )
def sliceTail of (T: dim) = fn (
    x: tensor of (float, (T - 1) + 1)
): tensor of (float, T) -> ( x )
assert(true)
```

## Explicit dim equality constraints and reshape product checks

```babble
# skip interpreter-lean: unsupported: tensor types
def splitHeads of (B: dim, T: dim, H: dim, K: dim, D: dim == H * K) = fn (
    x: tensor of (float, B, T, D)
): tensor of (float, B, T, H, K) -> (
    x.reshape of (B, T, H, K) ()
)
def regrid of (M: dim, N: dim, P: dim, Q: dim, M * N == P * Q) = fn (
    x: tensor of (float, M, N)
): tensor of (float, P, Q) -> (
    x.reshape of (P, Q) ()
)
assert(true)
```

## Spread reshape with dim equality constraint

```babble
# skip interpreter-lean: unsupported: tensor types
def spR of (B: shape, D: dim, H: dim, K: dim, D == H * K) = fn (
    x: tensor of (float, B..., D), h: tensor of (float, H), k: tensor of (float, K)
): tensor of (float, B..., H, K) -> ( x.reshape of (B..., H, K) () )
assert(true)
```

## Generic type aliases and records with dim parameters and single-int application

```babble
# skip interpreter-lean: unsupported: tensor types
def Vec of (T, N: dim) = type tensor of (T, N)
def SquareMatrix of (N: dim) = type tensor of (float, N, N)
def Linear of (In: dim, Out: dim) = record (w: tensor of (float, In, Out), b: tensor of (float, Out))
def f = fn (v: Vec of (float, 3), m: SquareMatrix of 4, l: Linear of (8, 16)): int -> ( 0 )
assert(true)
```

## Directional nominal axis labels and label-preserving generics

```babble
# skip interpreter-lean: unsupported: tensor types
def eraseLabel = fn (x: tensor of (float, 4)): tensor of (float, 4) -> ( x )
def preserve of (T, S: shape) = fn (x: tensor of (T, S...)): tensor of (T, S...) -> ( x )
def check = fn (x: tensor of (float, batch: 4)): tensor of (float, batch: 4) -> (
    def u: tensor of (float, 4) = eraseLabel(x)
    def r: tensor of (float, batch: 4) = u.relabel of (batch: 4) ()
    preserve(r)
)
assert(true)
```

## One-way dyn subtyping and single-dyn existential capture

```babble
# skip interpreter-lean: unsupported: tensor types
def widenDyn = fn (x: tensor of (float, 3, 768)): tensor of (float, dyn, 768) -> ( x )
def widenRank = fn (x: tensor of (float, 3, 768)): tensor of (float, dyn...) -> ( x )
def polyOne of (B: dim) = fn (x: tensor of (float, B, 768)): tensor of (float, B, 768) -> ( x )
def useSingleDyn = fn (raw: tensor of (float, dyn, 768)): tensor of (float, dyn, 768) -> (
    polyOne(raw)
)
assert(true)
```

## In-scope dim parameters as read-only int expressions

```babble
# skip interpreter-lean: unsupported: tensor types
def scaleOf of (K: dim) = fn (x: tensor of (float, K)): double -> (
    1.0 / double(K)
)
assert(true)
```

## Error: Cannot reassign dim parameter

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad of (K: dim) = fn (x: tensor of (float, K)): int -> (
    K = 4
    K
)
```

```diagnostic
error[E0103]: Cannot reassign dim parameter: K
  --> <input>:2:5
   |
 2 |     K = 4
   |     ^
```

## Error: Tensor rank mismatch

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, 3, 4)): tensor of (float, 3) -> ( x )
```

```diagnostic
error[E0240]: Tensor rank mismatch: expected rank 1 (3), got rank 2 (3, 4)
  --> <input>:1:70
   |
 1 | def bad = fn (x: tensor of (float, 3, 4)): tensor of (float, 3) -> ( x )
   |                                                                      ^
```

## Error: Tensor dimension mismatch

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, 3, 4)): tensor of (float, 3, 5) -> ( x )
```

```diagnostic
error[E0240]: Dimension mismatch: expected 5, got 4
  --> <input>:1:73
   |
 1 | def bad = fn (x: tensor of (float, 3, 4)): tensor of (float, 3, 5) -> ( x )
   |                                                                         ^
```

## Error: Tensor dtype mismatch

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (bfloat16, 4)): tensor of (float, 4) -> ( x )
```

```diagnostic
error[E0242]: Tensor dtype mismatch: expected float, got bfloat16 (use .cast of float ())
  --> <input>:1:70
   |
 1 | def bad = fn (x: tensor of (bfloat16, 4)): tensor of (float, 4) -> ( x )
   |                                                                      ^
```

## Error: Axis label mismatch on equal numeric sizes

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, h: 224)): tensor of (float, w: 224) -> ( x )
```

```diagnostic
error[E0241]: Axis label mismatch: expected w, got h
  --> <input>:1:77
   |
 1 | def bad = fn (x: tensor of (float, h: 224)): tensor of (float, w: 224) -> ( x )
   |                                                                             ^
```

## Error: Missing axis label when passing unlabeled to labeled

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, 4)): tensor of (float, batch: 4) -> ( x )
```

```diagnostic
error[E0241]: Missing axis label: expected batch: 4, got unlabeled 4 — use .relabel of (...) ()
  --> <input>:1:74
   |
 1 | def bad = fn (x: tensor of (float, 4)): tensor of (float, batch: 4) -> ( x )
   |                                                                          ^
```

## Error: Duplicate axis label in tensor shape

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, seq: 4, seq: 8)): int -> ( 0 )
```

```diagnostic
error[E0102]: Duplicate axis label in tensor shape: seq
  --> <input>:1:44
   |
 1 | def bad = fn (x: tensor of (float, seq: 4, seq: 8)): int -> ( 0 )
   |                                            ^^^^^^
```

## Error: Cannot narrow dyn to static dimension without is or as

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, dyn, 768)): tensor of (float, 32, 768) -> ( x )
```

```diagnostic
error[E0240]: Dimension mismatch: expected 32, got dyn — narrow with 'is' or 'as'
  --> <input>:1:80
   |
 1 | def bad = fn (x: tensor of (float, dyn, 768)): tensor of (float, 32, 768) -> ( x )
   |                                                                                ^
```

## Error: Cannot unify two distinct dyn axes for shared dim parameter

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def pair of (B: dim) = fn (a: tensor of (float, B), b: tensor of (float, B)): tensor of (float, B) -> ( a )
def bad = fn (x: tensor of (float, dyn), y: tensor of (float, dyn)): tensor of (float, dyn) -> (
    pair(x, y)
)
```

```diagnostic
error[E0209]: Cannot unify distinct dyn dimensions for dim B: unpack with .withDims(...) and narrow with 'as'
  --> <input>:3:5
   |
 3 |     pair(x, y)
   |     ^^^^^^^^^^
```

## Error: Dimension constraint failed on explicit application

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def f of (H: dim, K: dim, D: dim == H * K) = fn (x: tensor of (float, D)): tensor of (float, D) -> ( x )
def bad = f of (4, 8, 16)
```

```diagnostic
error[E0243]: Dimension constraint failed: expected D == H * K, got 16 == 4 * 8
  --> <input>:2:11
   |
 2 | def bad = f of (4, 8, 16)
   |           ^^^^^^^^^^^^^^^
```

## Error: Tensor is immutable and cannot be mut

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: mut tensor of (float, 4)): int -> ( 0 )
```

```diagnostic
error[E0303]: Tensor is immutable and cannot be mut: tensor of (float, 4)
  --> <input>:1:18
   |
 1 | def bad = fn (x: mut tensor of (float, 4)): int -> ( 0 )
   |                  ^^^
```

## Error: Invalid tensor dtype

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (string, 4)): int -> ( 0 )
```

```diagnostic
error[E0242]: Invalid tensor dtype: string (expected byte, short, int, long, float16, bfloat16, float, double, or bool)
  --> <input>:1:29
   |
 1 | def bad = fn (x: tensor of (string, 4)): int -> ( 0 )
   |                             ^^^^^^
```

## Error: Negative constant tensor dimension

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, 2 - 5)): int -> ( 0 )
```

```diagnostic
error[E0240]: Negative tensor dimension: -3
  --> <input>:1:36
   |
 1 | def bad = fn (x: tensor of (float, 2 - 5)): int -> ( 0 )
   |                                    ^^^^^
```

## Error: Division by zero in tensor dimension

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad of (N: dim) = fn (x: tensor of (float, N / 0)): int -> ( 0 )
```

```diagnostic
error[E0240]: Division by zero in tensor dimension
  --> <input>:1:48
   |
 1 | def bad of (N: dim) = fn (x: tensor of (float, N / 0)): int -> ( 0 )
   |                                                ^^^^^
```

## Error: Reshape element-count mismatch

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def bad = fn (x: tensor of (float, 3, 4)): tensor of (float, 5, 2) -> (
    x.reshape of (5, 2) ()
)
```

```diagnostic
error[E0240]: Tensor reshape element-count mismatch: cannot reshape (3, 4) to (5, 2)
  --> <input>:2:5
   |
 2 |     x.reshape of (5, 2) ()
   |     ^^^^^^^^^^^^^^^^^^^
```

## Error: Tensor cannot participate in intersection type

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def I = interface ( def m: fn (): int )
def bad = fn (x: tensor of (float, 4) & I): int -> ( 0 )
```

```diagnostic
error[E0201]: Only interfaces intersect: tensorof(float,4) & I
  --> <input>:2:18
   |
 2 | def bad = fn (x: tensor of (float, 4) & I): int -> ( 0 )
   |                  ^^^^^^^^^^^^^^^^^^^^
```

## Contextual identifiers dyn, dim, and shape remain valid ordinary names

```babble
def dyn = fn (v: any): any -> ( v )
def dim = 42
def shape = "ok"
assert(dyn(dim) == 42 and shape == "ok")
```
