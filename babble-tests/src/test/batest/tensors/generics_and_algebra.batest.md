# Tensor generics, shape spreads, dim constraints, and subtyping (`BIP033`)

Covers `TensorCallSolver`, `TensorTypeAlgebra`, `TensorTypeAnnotations`,
`TensorShape`, and `DimAlgebra` via rank-polymorphic `Batch...` spreads,
explicit kinded type applications, `dim` constraints, and subtyping errors.

```skip
lean: unsupported: tensor
```

## Rank-polymorphic Batch... spread with 0, 1, and 2 batch axes

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def lin of (B: shape, I: dim, O: dim) = fn (x: tensor of (float, B..., I), w: tensor of (float, I, O)): tensor of (float, B..., O) -> ( x.matmul(w) )
def w = (tensor of (float, 2, 3)).full(2.0f)
print("" + int(lin((tensor of (float, 2)).ones(), w).sum().item()) + "," + int(lin((tensor of (float, 2, 2)).ones(), w).sum().item()))
```

```stdout
12,24
```

## Explicit type, dim, and shape arguments on generic tensor function

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def scale of (T, N: dim) = fn (x: tensor of (T, N)): int -> ( x.dim(0) )
def a = (tensor of (float, 4)).ones()
def b = (tensor of (double, 5)).ones()
print("" + scale of (float, 4) (a) + "," + scale of (double, 5) (b))
```

```stdout
4,5
```

## Dim constraints: product constraint D == H * K

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def split of (B: dim, H: dim, K: dim, D: dim == H * K) = fn (
    x: tensor of (float, B, D),
    h: tensor of (float, H),
    k: tensor of (float, K)
): int -> ( B * 100 + h.dim(0) * 10 + k.dim(0) )
print(split((tensor of (float, 2, 12)).ones(), (tensor of (float, 3)).ones(), (tensor of (float, 4)).ones()))
```

```stdout
234
```

## Dim constraints: linear sum constraint M == N + 1

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def pad of (N: dim, M: dim == N + 1) = fn (x: tensor of (float, N), y: tensor of (float, M)): int -> ( N * 10 + M )
print(pad((tensor of (float, 3)).ones(), (tensor of (float, 4)).ones()))
```

```stdout
34
```

## Tensor subtyping: static to dyn, dyn..., labeled to unlabeled, and nullable tensor

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f1 = fn (x: tensor of (float, dyn, 3)): int -> ( x.dim(0) )
def f2 = fn (x: tensor of (float, dyn...)): int -> ( x.rank() )
def f3 = fn (x: tensor of (float, 2, 3)): int -> ( x.dim(1) )
def opt: tensor? of (float, 2) = null
def lab = (tensor of (float, r: 2, c: 3)).ones()
print("" + f1(lab) + "," + f2(lab) + "," + f3(lab) + "," + (opt == null))
```

```stdout
2,2,3,true
```

## Error: Dim constraint violated at call site

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def splitHeads of (B: dim, H: dim, K: dim, D: dim == H * K) = fn (
    x: tensor of (float, B, D)
): tensor of (float, B, H, K) -> (
    x.reshape of (B, H, K) ()
)
splitHeads of (2, 3, 4, 10) ((tensor of (float, 2, 10)).ones())
```

```diagnostic
error[E0243]: Dimension constraint failed: expected D == H * K, got 10 == 3 * 4
  --> <input>:6:1
   |
 6 | splitHeads of (2, 3, 4, 10) ((tensor of (float, 2, 10)).ones())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Unlabeled tensor cannot satisfy labeled tensor parameter

```babble
def takeLabeled = fn (x: tensor of (float, r: 2, c: 3)): int -> ( x.dim(0) )
takeLabeled((tensor of (float, 2, 3)).ones())
```

```diagnostic
error[E0241]: Missing axis label: expected r: 2, got unlabeled 2 — use .relabel of (...) ()
  --> <input>:2:13
   |
 2 | takeLabeled((tensor of (float, 2, 3)).ones())
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Wrong axis label rejected by subtyping

```babble
def takeLabeled = fn (x: tensor of (float, r: 2, c: 3)): int -> ( x.dim(0) )
takeLabeled((tensor of (float, x: 2, y: 3)).ones())
```

```diagnostic
error[E0241]: Axis label mismatch: expected r, got x
  --> <input>:2:13
   |
 2 | takeLabeled((tensor of (float, x: 2, y: 3)).ones())
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Static tensor rank mismatch

```babble
def f = fn (x: tensor of (float, 2, 3)): int -> ( x.dim(0) )
f((tensor of (float, 2, 3, 1)).ones())
```

```diagnostic
error[E0240]: Tensor rank mismatch: expected rank 2 (2, 3), got rank 3 (2, 3, 1)
  --> <input>:2:3
   |
 2 | f((tensor of (float, 2, 3, 1)).ones())
   |   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Static tensor dtype mismatch

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, 2)): int -> ( x.dim(0) )
f((tensor of (double, 2)).ones())
```

```diagnostic
error[E0242]: Tensor dtype mismatch: expected float, got double (use .cast of float ())
  --> <input>:2:3
   |
 2 | f((tensor of (double, 2)).ones())
   |   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Kind mismatch passing type for dim parameter

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (N: dim) = fn (x: tensor of (float, N)): int -> ( N )
f of float ((tensor of (float, 3)).ones())
```

```diagnostic
error[E0243]: Expected dimension argument for dim parameter N, got float
  --> <input>:2:6
   |
 2 | f of float ((tensor of (float, 3)).ones())
   |      ^^^^^
```

## Error: Kind mismatch passing dim for type parameter

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (T, N: dim) = fn (x: tensor of (T, N)): int -> ( N )
f of (3, 4) ((tensor of (float, 4)).ones())
```

```diagnostic
error[E0220]: Expected type argument for type parameter T, got 3
  --> <input>:2:7
   |
 2 | f of (3, 4) ((tensor of (float, 4)).ones())
   |       ^
```

## Error: Duplicate spread in tensor shape annotation

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f of (A: shape, B: shape) = fn (x: tensor of (float, A..., B...)): int -> ( x.rank() )
```

```diagnostic
error[E0222]: At most one shape spread (...) is allowed in a tensor shape
  --> <input>:1:64
   |
 1 | def f of (A: shape, B: shape) = fn (x: tensor of (float, A..., B...)): int -> ( x.rank() )
   |                                                                ^^^^
```

## Error: Shape spread mismatch across arguments

```babble
def sameBatch of (Batch: shape) = fn (
    a: tensor of (float, Batch..., 2),
    b: tensor of (float, Batch..., 3)
): int -> ( a.rank() )
sameBatch((tensor of (float, 4, 2)).ones(), (tensor of (float, 5, 3)).ones())
```

```diagnostic
error[E0240]: Dimension mismatch: expected 4, got 5
  --> <input>:5:45
   |
 5 | sameBatch((tensor of (float, 4, 2)).ones(), (tensor of (float, 5, 3)).ones())
   |                                             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Division by zero in static dim expression

```babble
def t = (tensor of (float, 4 / 0)).zeros()
```

```diagnostic
error[E0240]: Division by zero in tensor dimension
  --> <input>:1:28
   |
 1 | def t = (tensor of (float, 4 / 0)).zeros()
   |                            ^^^^^
```

## Error: Unbound dim variable in shape annotation

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def f = fn (x: tensor of (float, UnknownDim)): int -> ( x.dim(0) )
```

```diagnostic
error[E0243]: Unknown dimension in tensor shape: UnknownDim
  --> <input>:1:34
   |
 1 | def f = fn (x: tensor of (float, UnknownDim)): int -> ( x.dim(0) )
   |                                  ^^^^^^^^^^
```
