# Tensor `sign` and `scatterAdd` primitives and quantized transposed `matmul` (`BIP107-I1`)

Covers `t.sign()`, `t.scatterAdd(axis, indices, src)` (duplicate-index accumulation,
axis labels, negative axes, `long` indices, `float`/`double`/`int`/`float16`/`bfloat16`,
and `const unique` FBIP in-place reuse), and quantized `W_quant^T @ dY` backward
matmul parity across JVM and WebAssembly 3.0.

```babble
# babble preamble
def stepEmbed = fn (
    acc: unique tensor of (float, 4, 2),
    ids: tensor of (int, 3),
    g: tensor of (float, 3, 2),
): unique tensor of (float, 4, 2) -> (
    move(acc).scatterAdd(0, ids, g)
)

def makeQ8 = fn (): tensor of (float, 2, 32) -> (
    def b = import("std/binary").ByteBuf()
    b.writeI16LE(0x3800)
    for i in 0..<32 do (b.writeByte(i + 1))
    b.writeI16LE(0xB400)
    for i in 0..<32 do (b.writeByte(32 - i))
    def reg = import("std/io").BytesMappedRegion(b.toBytes())
    (tensor of (float, 2, 32)).fromMmap(reg, 0L, "q8_0")
)
```

```skip
babblebabble: imports std/io
lean: unsupported: tensor
```

## sign on float, double, and int tensors

```babble
def f = (tensor of (float, 5)).of(-3.5f, -0.0f, 0.0f, 4.25f, -1.0f).sign()
def d = (tensor of (double, 3)).of(-9.0, 0.0, 2.5).sign()
def iv = (tensor of (int, 4)).of(-100, 0, 7, -1).sign()
assert(f == (tensor of (float, 5)).of(-1.0f, 0.0f, 0.0f, 1.0f, -1.0f))
assert(d == (tensor of (double, 3)).of(-1.0, 0.0, 1.0))
assert(iv == (tensor of (int, 4)).of(-1, 0, 1, -1))
```

## sign on float16 and bfloat16 tensors

```babble
def h = (tensor of (float16, 3)).of(-2.0f16, 0.0f16, 3.0f16).sign()
def bf = (tensor of (bfloat16, 3)).of(-5.0bf16, 0.0bf16, 1.5bf16).sign()
assert(h == (tensor of (float16, 3)).of(-1.0f16, 0.0f16, 1.0f16))
assert(bf == (tensor of (bfloat16, 3)).of(-1.0bf16, 0.0bf16, 1.0bf16))
```

## scatterAdd: 2-D embedding table accumulation with duplicate indices and FBIP reuse

```babble
var tbl = (tensor of (float, 4, 2)).zeros()
def ids = (tensor of (int, 3)).of(2, 0, 2)
def g = (tensor of (float, 3, 2)).of(1.0f, 2.0f, 10.0f, 20.0f, 4.0f, 5.0f)
tbl = stepEmbed(move(tbl), ids, g)
assert(tbl == (tensor of (float, 4, 2)).of(10.0f, 20.0f, 0.0f, 0.0f, 5.0f, 7.0f, 0.0f, 0.0f))
```

## scatterAdd along labeled axis with multi-dimensional long indices and view safety

```babble
def base = (tensor of (double, r: 2, c: 3)).ones()
def view = base.transpose(0, 1)
def idx = (tensor of (long, 2, 2)).of(0L, 2L, 2L, 1L)
def src = (tensor of (double, 2, 2, 2)).of(1.0, 2.0, 3.0, 4.0, 5.0, 6.0, 7.0, 8.0)
def out = base.scatterAdd("c", idx, src)
assert(out.get(0, 0) == 2.0 and out.get(0, 2) == 6.0)
assert(out.get(1, 1) == 9.0 and view.get(2, 0) == 1.0)
```

## gather-scatterAdd linear transpose identity

```babble
def w = (tensor of (float, 3, 2)).of(0.5f, -1.0f, 1.5f, 0.75f, -2.0f, 1.25f)
def idx = (tensor of (int, 2, 2)).of(2, 0, 2, 1)
def g = (tensor of (float, 2, 2, 2)).of(1.0f, -0.5f, 0.25f, 1.5f, -1.0f, 2.0f, 0.5f, -1.0f)
def lhs = (w.gather(0, idx) * g).sum().item()
def adj = (tensor of (float, 3, 2)).zeros().scatterAdd(0, idx, g)
assert(lhs == (w * adj).sum().item())
```

## Quantized mmap transposed backward matmul parity

```babble
def wQ = makeQ8()
def wD = wQ.contiguous()
def dy = (tensor of (float, 2, 3)).of(1.5f, -0.5f, 2.0f, -1.0f, 0.25f, 0.75f)
assert(wQ.transpose(0, 1).matmul(dy) == wD.transpose(0, 1).matmul(dy))
assert(dy.transpose(0, 1).matmul(wQ) == dy.transpose(0, 1).matmul(wD))
```
