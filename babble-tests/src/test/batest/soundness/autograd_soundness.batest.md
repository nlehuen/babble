# `BIP032` adversarial soundness trials for `std/autograd` (`BIP107`)

Probes shared/aliased inputs, zero-trip loops, `NaN`/`Infinity`/`-0.0` parameter-tree zeroing,
dynamic-rank `mapLeaves` shape-mutation guards, optional `T?` tree mismatch checks, and
function-local `record` vtable preservation across Interpreter, JVM (`-O0`/`-O1`/`-O2`), and WasmGC.

```babble
# babble preamble
def ag = import("std/autograd")
def math = import("std/math")

def Pair = record (
    a: tensor of (float, 2),
    b: tensor of (float, 2),
)

def OptNode = record (
    tag: int,
    sub: (tensor of (float, 2))?,
)
```

```skip
babblebabble: has no tensor runtime; behaves differently at run time
lean: unsupported: tensor
```

## Aliased tensor passed into both record slots accumulates gradients from both paths

```babble
def sharedX = (tensor of (float, 2)).of(3.0f, -2.0f)
def loss = fn (t: shared tensor of (float, 2)): float -> (
    def p = Pair(t, t)
    (p.a * 2.0f + p.b * p.b).sum().item()
)
def gx = ag.grad(loss, sharedX)
assert(gx == (tensor of (float, 2)).of(8.0f, -2.0f))
assert(sharedX == (tensor of (float, 2)).of(3.0f, -2.0f))
```

## Zero-trip counted for-loop and while-loop differentiation preserves outer gradient

```babble
def zeroTrip = fn (x: tensor of (float, 2)): float -> (
    var h = x * 3.0f
    var n = 0
    for _ in 0..<n do (
        h = h * h
    )
    while n < 0 do (
        h = h + x
        n += 1
    )
    h.sum().item()
)
def x0 = (tensor of (float, 2)).of(1.5f, -4.0f)
assert(ag.grad(zeroTrip, x0) == (tensor of (float, 2)).of(3.0f, 3.0f))
```

## zerosLike and onesLike on NaN, Infinity, and -0.0 produce clean finite 0.0 and 1.0

```babble
def nanF = 0.0f / 0.0f
def infF = 1.0f / 0.0f
def weird: tensor of (float, dyn) = (tensor of (float, 3)).of(nanF, infF, -0.0f)
def z = ag.zerosLike(weird)
def o = ag.onesLike(weird)
assert(not math.isNaN(z.get(0)) and z.get(0) == 0.0f and z.get(1) == 0.0f and z.get(2) == 0.0f)
assert(o.get(0) == 1.0f and o.get(1) == 1.0f and o.get(2) == 1.0f)
```

## Dynamic-rank mapLeaves rejects callback that alters runtime dimension length

```babble
def dynT: tensor of (float, dyn) = (tensor of (float, 2)).of(1.0f, 2.0f)
def _ = ag.mapLeaves(
    dynT,
    fn (_: tensor of (float, dyn)): shared tensor of (float, dyn) -> (
        (tensor of (float, 3)).zeros()
    ),
)
```

```error
Tensor shape mismatch in parameter tree: dimension changed
```

## Binary tree combinator rejects mismatched null vs non-null optional T? branch

```babble
def a = OptNode(7, (tensor of (float, 2)).ones())
def b = OptNode(7, null)
def _ = ag.add(a, b)
```

```error
Parameter tree nullability mismatch across tree arguments
```

## Function-local record definition differentiates and maps leaves cleanly

```babble
def runLocalRecord = fn (v: float): float -> (
    def LocalBox = record (tag: int, w: float)
    def g = ag.grad(fn (b: LocalBox): float -> (b.w * b.w * float(b.tag)), LocalBox(3, v))
    def m = ag.mapLeaves(g, fn (x: float): float -> (x + 1.0f))
    assert(m.tag == 3)
    m.w
)
assert(runLocalRecord(2.0f) == 13.0f)
```
