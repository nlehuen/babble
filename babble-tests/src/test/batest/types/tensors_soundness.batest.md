# Tensor soundness, dim reification, iteration, and edge cases

Verifies parameter-derivable `dim` reification, `for x in t` iteration,
`float16`/`bfloat16` precision, zero-copy view isolation, `E0611` narrowing,
and `fromMmap` with `BytesMappedRegion` (`BIP033-P3`/`P4`).

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Generic function reading symbolic dim variable directly

```babble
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
def d: tensor of (float, dyn) = (tensor of (float, 2)).ones()
d as tensor of (float, 3)
```

```error
Tensor shape mismatch: expected tensor of (float, 3), got tensor of (float, 2)
```

## Zero-copy fromMmap over portable BytesMappedRegion

```babble
def io = import("std/io")
def raw = (array of byte).of(
    byte(0), byte(0), byte(-128), byte(63),
    byte(0), byte(0), byte(32), byte(64)
)
def reg = io.BytesMappedRegion(freeze(move(raw)))
def t = (tensor of (float, 2)).fromMmap(reg, 0L, "f32")
def sum = (t.get(0) + t.get(1)) * 10.0f
print(int(sum))
```

```stdout
35
```
