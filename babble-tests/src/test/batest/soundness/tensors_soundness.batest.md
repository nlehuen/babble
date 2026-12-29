# Tensor soundness, dim reification, iteration, and edge cases

Verifies parameter-derivable `dim` reification, `for x in t` iteration,
`float16`/`bfloat16` precision, zero-copy view isolation, `E0611` narrowing,
and `fromMmap` with `BytesMappedRegion` (`BIP033-I3`/`I4`).

```skip
lean: unsupported: tensor
```

## Generic function reading symbolic dim variable directly

```babble
# skip babblebabble: has no tensor runtime
def countElems of (N: dim, M: dim) = fn (x: tensor of (float, N, M)): int -> (
    N * 10 + M
)
def a = (tensor of (float, 3, 4)).ones()
print(countElems(a))
```

```stdout
34
```

## Generic function deriving dim from scaled product axis

```babble
# skip babblebabble: has no tensor runtime
def headDim of (B: dim, D: dim) = fn (x: tensor of (float, B, 4 * D)): int -> (
    B * 100 + D
)
def a = (tensor of (float, 2, 12)).zeros()
print(headDim(a))
```

```stdout
203
```

## Generic function deriving dim from H * D using second parameter

```babble
# skip babblebabble: rejects a valid program
def reshapeHeads of (B: dim, H: dim, D: dim) = fn (
    x: tensor of (float, B, H * D),
    mask: tensor of (float, H)
): tensor of (float, B, H, D) -> (
    x.reshape of (B, H, D) ()
)
def x = (tensor of (float, 2, 12)).ones()
def m = (tensor of (float, 3)).ones()
def r = reshapeHeads(x, m)
print(r.dim(0) * 100 + r.dim(1) * 10 + r.dim(2))
```

```stdout
234
```

## withDims binds existential dim variables as int values

```babble
# skip babblebabble: has no tensor runtime
def d: tensor of (float, dyn, dyn) = (tensor of (float, 3, 5)).ones()
print(d.withDims(fn of (R: dim, C: dim) (x: tensor of (float, R, C)): int -> (
    def z = (tensor of (float, R, C)).ones()
    def s = (x + z).sum().item()
    R * 100 + C * 10 + int(s)
)))
```

```stdout
380
```

## Iterating over 1-D tensor elements with for-in

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (int, 4)).of(10, 20, 30, 40)
var acc = 0
for x in t do (
    acc += x
)
print(acc)
```

```stdout
100
```

## Iterating over 2-D tensor yields 1-D row views

```babble
# skip babblebabble: has no tensor runtime
def m = tensor.of(tensor.of(1.0f, 2.0f, 3.0f), tensor.of(4.0f, 5.0f, 6.0f))
var total = 0.0
for row in m do (
    total += double(row.sum().item())
)
print(total)
```

```stdout
21.0
```

## float16 and bfloat16 tensor readout, cast, and sum

```babble
# skip babblebabble: has no tensor runtime
def h = (tensor of (float16, 2)).of(1.5, 2.5)
def b = (tensor of (bfloat16, 2)).of(3.0, 4.0)
def f1 = float(h.get(0))
def f2 = float(b.get(1))
def s = (h.cast of float () + b.cast of float ()).sum().item()
print(int(f1 * 10.0f) * 100 + int(f2) * 10 + int(s))
```

```stdout
1551
```

## Dynamic narrowing mismatch throws E0611

```babble
# skip babblebabble: has no tensor runtime
def d: tensor of (float, dyn) = (tensor of (float, 2)).ones()
d as tensor of (float, 3)
```

```error
Tensor shape mismatch: expected tensor of (float, 3), got tensor of (float, 2)
```

## Zero-copy fromMmap over portable BytesMappedRegion

```babble
# skip babblebabble: imports std/io
def io = import("std/io")
def raw = (array of byte).of(
    byte(0), byte(0), byte(-128), byte(63),
    byte(0), byte(0), byte(32), byte(64)
)
def reg = io.BytesMappedRegion(freeze(raw))
def t = (tensor of (float, 2)).fromMmap(reg, 0L, "f32")
def sum = (t.get(0) + t.get(1)) * 10.0f
print(int(sum))
```

```stdout
35
```

## Move of unique tensor aliased by live view is rejected

```babble
# skip babblebabble: accepts an invalid program
def bump = fn (w: const unique tensor of (float, 3)): float -> (
    def v = w.reshape of (3) ()
    def r = move(w) + 5.0f
    v.get(0) + r.get(0)
)
```

```diagnostic
error[E0312]: Cannot move w: variable is not unique (field [*] reaches a non-unique value)
  --> <input>:3:18
   |
 3 |     def r = move(w) + 5.0f
   |                  ^
```

## Use after move of unique tensor is rejected

```babble
def dup = fn (w: const unique tensor of (float, 3)): tensor of (float, 3) -> (
    move(w) + w
)
```

```diagnostic
error[E0305]: Use of moved variable w
  --> <input>:2:15
   |
 2 |     move(w) + w
   |               ^
```

## Fused FBIP kernel on unique tensor parameter preserves exact values

```babble
# skip babblebabble: has no tensor runtime
def step = fn (
    w: const unique tensor of (float, 4),
    g: tensor of (float, 4)
): const unique tensor of (float, 4) -> (
    (move(w) - 0.5f * g) + 1.0f
)
def w0: const unique tensor of (float, 4) = tensor.of(2.0f, 4.0f, 6.0f, 8.0f)
def g0 = tensor.of(2.0f, 2.0f, 2.0f, 2.0f)
def w1 = step(move(w0), g0)
print("" + w1.get(0) + "," + w1.get(3))
```

```stdout
2.0,8.0
```

## sliceUpdate on transposed view preserves immutability of original

```babble
# skip babblebabble: has no tensor runtime
def m = (tensor of (float, 2, 2)).fromArray(array.of(1.0f, 2.0f, 3.0f, 4.0f))
def mt = m.transpose(0, 1)
def patch = (tensor of (float, 1, 2)).fromArray(array.of(9.0f, 8.0f))
def upd = mt.sliceUpdate(0, 1, patch)
print("" + m.get(0, 1) + "," + mt.get(1, 0) + "," + upd.get(1, 0) + "," + upd.get(1, 1))
```

```stdout
2.0,2.0,9.0,8.0
```

## einsum trace, diagonal, and outer product parity

```babble
# skip babblebabble: has no tensor runtime
def m = (tensor of (float, 2, 2)).fromArray(array.of(1.0f, 2.0f, 3.0f, 4.0f))
def tr = tensor.einsum("ii->", m)
def dg = tensor.einsum("ii->i", m)
def u = (tensor of (float, 2)).fromArray(array.of(2.0f, 3.0f))
def v = (tensor of (float, 2)).fromArray(array.of(5.0f, 7.0f))
def out = tensor.einsum("i,j->ij", u, v)
print("" + tr.item() + "," + dg.get(0) + "," + dg.get(1) + "," + out.get(1, 1))
```

```stdout
5.0,1.0,4.0,21.0
```

## topk tie breaking and index ordering parity

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float, 5)).fromArray(array.of(3.0f, 5.0f, 5.0f, 1.0f, 4.0f))
def r = t.topk(0, 3)
print("" + r.get(0).get(0) + "," + r.get(0).get(1) + "," + r.get(0).get(2) + "|" + r.get(1).get(0) + "," + r.get(1).get(1) + "," + r.get(1).get(2))
```

```stdout
5.0,5.0,4.0|1,2,4
```

## Out-of-bounds tensor get throws IndexOutOfBoundsException identically across backends

```babble
# skip babblebabble: has no tensor runtime
def t = (tensor of (float, 3)).fromArray(array.of(1.0f, 2.0f, 3.0f))
t.get(5)
```

```error
java.lang.IndexOutOfBoundsException: Index 5 out of bounds for axis 0 of size 3
```

## Dynamic broadcast with static 1 preserves runtime extent under -O1/-O2 LICM hoisting

```babble
# skip babblebabble: has no tensor runtime
def f = fn (a: tensor of (float, dyn, dyn), b: tensor of (float, dyn)): float -> (
    def m = a + b.unsqueeze(1)
    var s = 0.0f
    for c in 0..<m.dim(1) do (
        for r in 0..<m.dim(0) do (s = s + m.get(r, c) * float(r * 10 + c + 1))
    )
    s
)
print(int(f((tensor of (float, 2, 3)).of(1f, 2f, 3f, 4f, 5f, 6f), tensor.of(10f, 20f))))
```

```stdout
976
```

## Parallel const shared reads and disjoint unique tensor moves

```babble
# skip babblebabble: has no tensor runtime
def s = tensor.of(1.0f, 2.0f, 3.0f, 4.0f)
def u1: const unique tensor of (float, 2) = tensor.of(10.0f, 20.0f)
def u2: const unique tensor of (float, 2) = tensor.of(30.0f, 40.0f)
parallel (
    def a = s.sum().item() + (move(u1) + 1.0f).sum().item()
    def b = s.max().item() + (move(u2) + 2.0f).sum().item()
) then (
    print("" + a + "," + b)
)
```

```stdout
42.0,78.0
```

## Loop snapshot isolation under repeated tensor updates

```babble
# skip babblebabble: has no tensor runtime
var acc = (tensor of (float, 2)).fromArray(array.of(1.0f, 2.0f))
def snap = acc
var i = 0
while i < 3 do (
    acc = acc + 1.0f
    i += 1
)
print("" + snap.get(0) + "," + acc.get(0) + "," + acc.get(1))
```

```stdout
1.0,4.0,5.0
```

## Adversarial FBIP reuse soundness: loop-outer def and try/catch read

```babble
# skip babblebabble: has no tensor runtime
def base = tensor.of(1f, 2f, 3f)
var tot = 0f
for i in 0..<3 do (tot = tot + (base + float(i)).get(0))
def fresh = tensor.of(10f, 20f)
def caught = try ((fresh * 2f).get(5)) catch _ (fresh.get(0) + fresh.get(1))
assert(tot + base.get(0) == 7f and caught == 30f)
```

## Adversarial FBIP reuse soundness: same-var add+rmsNorm and contiguous alias

```babble
# skip babblebabble: has no tensor runtime
def x = tensor.of(1.0f, 3.0f)
def s = x + x
def n = (s * ((s * s).mean() + 1.0e-5f).rsqrt()) * tensor.of(1.0f, 2.0f)
def orig = tensor.of(5.0f, 6.0f)
def c = orig.contiguous()
def d = c * 2.0f
assert(x.get(0) == 1.0f and s.get(0) == 2.0f and n.get(0) > 0.44f and orig.get(0) + d.get(0) == 15.0f)
```

## FBIP local tensor reuse across while and iterable for loops

```babble
# skip babblebabble: has no tensor runtime
def run = fn (xs: list of float): float -> (
    def t = tensor.of(1f, 2f)
    var i = 0
    var acc = 0f
    while i < 2 do (acc = acc + (t + float(i)).get(0); i += 1)
    for v in xs do (acc = acc + (t * v).get(1))
    acc + t.get(0)
)
assert(run(list.of(2f, 3f)) == 14f)
```
