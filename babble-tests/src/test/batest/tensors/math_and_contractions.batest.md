# Tensors: Arithmetic, Broadcasting, Ufuncs, Reductions, Matmul & Einsum (`BIP033-I4`)

```skip
lean: unsupported: tensor
```

## Elementwise +, -, *, /, unary -, scalar broadcast, and compound +=

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
var a = tensor.of(1.0f, 2.0f, 3.0f)
def b = tensor.of(4.0f, 5.0f, 6.0f)
def c = (a + b) * 2.0 - 1.0
def d = 10.0 - (-a)
a += b
print(c.get(0), "|", c.get(2), "|", d.get(1), "|", a.get(2))
```

```stdout
9.0|17.0|12.0|9.0
```

## Strict identical dtype rule rejects float + bfloat16 (use .cast of float ())

```babble
def a = (tensor of (bfloat16, 2)).ones()
def b = (tensor of (float, 2)).ones()
def bad = a + b
```

```diagnostic
error[E0242]: Tensor dtype mismatch: bfloat16 vs float (use .cast of bfloat16 ())
  --> <input>:3:11
   |
 3 | def bad = a + b
   |           ^^^^^
```

## Explicit cast enables cross-dtype arithmetic

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (bfloat16, 2)).full(2.0)
def b = (tensor of (float, 2)).full(3.5f)
def c = a.cast of float () + b
print(c.get(0), "|", c.get(1))
```

```stdout
5.5|5.5
```

## Implicit labeled-subset & static-1 broadcasting (and unlabeled mismatch rejection)

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = (tensor of (float, batch: 2, seq: 3)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f)
def bias = (tensor of (float, seq: 3)).of(10.0f, 20.0f, 30.0f)
def y = x + bias
def m = x.max("seq", keepDims: true)
def centered = x - m
print(y.get(1, 2), "|", centered.get(0, 2), "|", centered.get(1, 0))
```

```stdout
36.0|0.0|-2.0
```

## Unlabeled shape mismatch is rejected statically (no silent outer product)

```babble
def a = (tensor of (float, 3, 1)).ones()
def b = (tensor of (float, 3)).ones()
def bad = a + b
```

```diagnostic
error[E0240]: Tensor shape mismatch: cannot broadcast (3, 1) and (3) (use .broadcast of (...) () explicitly)
  --> <input>:3:11
   |
 3 | def bad = a + b
   |           ^^^^^
```

## Elementwise comparisons, math ufuncs, clamp, where, and gather

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = tensor.of(-2.0f, 0.0f, 4.0f)
def mask = x.gt(0.0f)
def pos = tensor.where(mask, x.sqrt(), tensor.of(0.0f, 0.0f, 0.0f))
def cl = x.clamp(-1.0f, 1.0f)
def tbl = tensor.of(tensor.of(10, 20), tensor.of(30, 40), tensor.of(50, 60))
def picked = tbl.gather(0, tensor.of(2, 0))
print(pos.get(2), "|", cl.get(0), "|", picked.get(0, 1), "|", picked.get(1, 0))
```

```stdout
2.0|-1.0|60|10
```

## Reductions (sum, mean, max, min, prod, argmax) and topk

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def x = (tensor of (float, batch: 2, seq: 3)).of(1.0f, 5.0f, 3.0f, 9.0f, 2.0f, 6.0f)
def sAll = x.sum().item()
def sSeq = x.sum("seq")
def am = x.argmax("seq")
def tk = x.topk("seq", 2)
print(sAll, "|", sSeq.get(0), "|", am.get(0), ",", am.get(1), "|", tk.get(0).get(1, 0), ",", tk.get(1).get(1, 1))
```

```stdout
26.0|9.0|1,0|9.0,2
```

## Matmul, matmulAccum, dot, dotScalar, einsum, and named contract

```babble
# skip babblebabble: tensor runtime not yet implemented in self-hosted interpreter
def a = (tensor of (float, m: 2, k: 3)).of(1f, 2f, 3f, 4f, 5f, 6f)
def b = (tensor of (float, k: 3, n: 2)).of(7f, 8f, 9f, 10f, 11f, 12f)
def c = a.matmul(b)
def e = tensor.einsum("mk,kn->mn", a, b)
def nc = tensor.contract(a, b, "k")
def ds = tensor.of(1f, 2f, 3f).dotScalar(tensor.of(4f, 5f, 6f))
print(c == e, "|", c == nc, "|", c.get(0, 0), "|", c.get(1, 1), "|", ds)
```

```stdout
true|true|58.0|154.0|32.0
```

## Einsum compile-time dimension mismatch is rejected

```babble
def a = (tensor of (float, 2, 3)).ones()
def b = (tensor of (float, 4, 2)).ones()
def bad = tensor.einsum("mk,kn->mn", a, b)
```

```diagnostic
error[E0201]: Einsum subscript 'k' dimension mismatch: 3 vs 4
  --> <input>:3:11
   |
 3 | def bad = tensor.einsum("mk,kn->mn", a, b)
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Matmul conflicting inner axis label is rejected

```babble
def x = (tensor of (float, b: 2, d: 4)).ones()
def w = (tensor of (float, proj: 4, out: 3)).ones()
def bad = x.matmul(w)
```

```diagnostic
error[E0201]: matmul inner axis label mismatch: 'd' vs 'proj'
  --> <input>:3:11
   |
 3 | def bad = x.matmul(w)
   |           ^^^^^^^^^^^
```
