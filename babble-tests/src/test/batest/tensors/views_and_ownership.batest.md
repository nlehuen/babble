# Tensors: Factories, Views, Iteration, Ownership & Mmap (`BIP033-I3`)

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Factories: zeros, ones, full, eye, arange, of (flat & nested), expected-type inference

```babble
def a = (tensor of (float, 2, 3)).zeros()
def b: tensor of (bfloat16, 2, 2) = tensor.ones()
def c = (tensor of (int, 2, 2)).full(7)
def e = (tensor of (float, 2, 2)).eye()
def r = tensor.arange(1, 5)
def m = tensor.of(tensor.of(1, 2), tensor.of(3, 4))
print(a.rank(), "|", a.size(), "|", b.dtype(), "|", c.get(1, 1), "|", e.get(0, 0), "|", r.get(2), "|", m.get(1, 0))
```

```stdout
2|6|bfloat16|7|1.0|3|3
```

## Flat of() element count mismatch is rejected statically

```babble
def bad = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f)
```

```diagnostic
error[E0201]: Tensor .of() element count mismatch: shape (2, 3) requires 6 elements, got 3
  --> <input>:1:11
   |
 1 | def bad = (tensor of (float, 2, 3)).of(1.0f, 2.0f, 3.0f)
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Structural views: transpose, permute, reshape, flatten, unsqueeze, squeeze, slice, index

```babble
def x = (tensor of (int, 2, 3)).of(1, 2, 3, 4, 5, 6)
def t = x.transpose(0, 1)
def p = x.permute(1, 0)
def r = x.reshape of (3, 2) ()
def f = x.flatten()
def u = x.unsqueeze(0)
def sq = u.squeeze(0)
def sl = x.slice(1, 1, 3)
def ix = x.index(0, 1)
print(t.get(2, 0), "|", p.get(1, 1), "|", r.get(2, 1), "|", f.dim(0), "|", sq.rank(), "|", sl.get(0, 1), "|", ix.get(2))
```

```stdout
3|5|6|6|2|3|6
```

## Named axis labels in dim, slice, transpose, and unknown label rejection

```babble
def x = (tensor of (int, batch: 2, seq: 3)).of(1, 2, 3, 4, 5, 6)
def t = x.transpose("batch", "seq")
def sl = x.slice("seq", 0, 2)
def rl = x.relabel of (b: 2, t: 3) ()
print(x.dim("seq"), "|", t.dim("batch"), "|", sl.dim("seq"), "|", rl.dim("t"))
```

```stdout
3|2|2|3
```

## Unknown axis label is rejected statically

```babble
def x = (tensor of (int, batch: 2, seq: 3)).zeros()
x.dim("nope")
```

```diagnostic
error[E0241]: Unknown axis label: nope in (batch: 2, seq: 3)
  --> <input>:2:7
   |
 2 | x.dim("nope")
   |       ^^^^^^
```

## Unfold, repeatInterleave, concat, stack, and sliceUpdate

```babble
def v = tensor.of(1, 2, 3, 4, 5)
def w = v.unfold(0, 3, 1)
def rep = tensor.of(10, 20).repeatInterleave(0, 2)
def cat = tensor.concat(0, tensor.of(1, 2), tensor.of(3, 4))
def st = tensor.stack(0, tensor.of(1, 2), tensor.of(3, 4))
def u = cat.sliceUpdate(0, 1, tensor.of(9, 8))
print(w.dim(0), "x", w.dim(1), "|", w.get(2, 2), "|", rep.get(3), "|", st.get(1, 0), "|", u.get(1), ",", u.get(2))
```

```stdout
3x3|5|20|3|9,8
```

## Axis-0 iteration with for loop (2-D slices and 1-D scalars)

```babble
def m = tensor.of(tensor.of(1, 2), tensor.of(3, 4))
var s = 0
for row in m do (
    for v in row do (s += v)
)
print(s)
```

```stdout
10
```

## 0-D scalar tensor is rejected as non-iterable

```babble
def s = (tensor of int).full(5)
for x in s do (print(x))
```

```diagnostic
error[E0201]: Not iterable: tensor of int
  --> <input>:2:10
   |
 2 | for x in s do (print(x))
   |          ^
```

## TensorBuilder, fromArray, and fromUnique(move(arr))

```babble
def bld = (tensor of (float, 2, 2)).builder()
bld.fill(1f).set(0, 1, 5f)
def t1 = bld.build()
def arr = array of float .of(2f, 4f)
def t2 = (tensor of (float, 2)).fromUnique(move(arr))
print(t1.get(0, 1), "|", t2.get(1))
```

```stdout
5.0|4.0
```

## Zero-copy fromMmap over BytesMappedRegion

```babble
def io = import("std/io")
def r = io.BytesMappedRegion(array of byte .of(byte(0), byte(0), byte(0x50), byte(0x40)))
def t = (tensor of (float, 1)).fromMmap(r, 0L, "F32")
print(t.get(0))
```

```stdout
3.25
```

## fromUnique rejects shared array without unique ownership

```babble
def arr = array of float .of(1.0f, 2.0f)
def alias = arr
def t = (tensor of (float, 2)).fromUnique(arr)
```

```diagnostic
error[E0312]: Argument for const unique parameter arr must be unique, got mut shared
  --> <input>:3:43
   |
 3 | def t = (tensor of (float, 2)).fromUnique(arr)
   |                                           ^^^
```

## View demotes const unique tensor to const shared (blocks later move)

```babble
def consume = fn (t: const unique tensor of (float, 2, 2)): float -> (t.get(0, 0))
def x = (tensor of (float, 2, 2)).ones()
def v = x.transpose(0, 1)
print(v.get(0, 0))
consume(move(x))
```

```diagnostic
error[E0312]: Cannot move x: variable is not unique (field [*] reaches a non-unique value)
  --> <input>:5:14
   |
 5 | consume(move(x))
   |              ^
```

## Runtime is/as narrowing and E0611 TensorShapeException on mismatch

```babble
def d: tensor of (float, dyn, 2) = (tensor of (float, 2, 2)).ones()
assert(d is tensor of (float, 2, 2))
assert(not (d is tensor of (float, 3, 2)))
def ok = d as tensor of (float, 2, 2)
var caught = false
try (
    def bad = d as tensor of (float, 3, 2)
    print(bad)
) catch _: exception (
    caught = true
)
print(ok.dim(0), "|", caught)
```

```stdout
2|true
```

## Existential capture via withDims

```babble
def d: tensor of (float, dyn, 2) = (tensor of (float, 3, 2)).ones()
def out = d.withDims(fn of (B: dim) (x: tensor of (float, B, 2)): tensor of (float, B, 2) -> (
    x.contiguous()
))
print(out.dim(0), "x", out.dim(1))
```

```stdout
3x2
```

## Value equality (==) vs object identity (same)

```babble
def a = tensor.of(1, 2, 3)
def b = tensor.of(1, 2, 3)
def c = tensor.of(1, 2, 4)
print(a == b, "|", a == c, "|", same(a, a), "|", same(a, b))
```

```stdout
true|false|true|false
```
