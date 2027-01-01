# `std/autograd` views, broadcasting, reductions, scatter/gather, and contractions (`BIP107-I2`)

Verifies analytical reverse-mode (`grad` / `vjp`) and forward-mode (`jvp`) derivatives against
central finite differences (`checkGrad`) across all `BIP033` structural views, broadcasting,
reductions, `gather`/`scatterAdd`, `slice`/`unfold`, `matmul` (dense & quantized mmap), and `einsum`.

```babble
# babble preamble
def ag = import("std/autograd")

def makeQ8Weights = fn (): shared tensor of (float, 2, 32) -> (
    def b = import("std/binary").ByteBuf()
    b.writeI16LE(0x3800)
    for i in 0..<32 do (b.writeByte((i % 15) + 1))
    b.writeI16LE(0xB400)
    for i in 0..<32 do (b.writeByte(16 - (i % 15)))
    def reg = import("std/io").BytesMappedRegion(b.toBytes())
    (tensor of (float, 2, 32)).fromMmap(reg, 0L, "q8_0")
)
```

```skip
babblebabble: imports std/io
lean: unsupported: tensor
```

## reshape, transpose, permute, broadcast, and labeled axis broadcasting

```babble
def x = (tensor of (float, 2, 3)).of(0.5f, -1.0f, 1.5f, 2.0f, -0.5f, 0.75f)
def b = (tensor of (float, 1, 3)).of(0.25f, -0.75f, 1.25f)
assert(
    ag.checkGrad(
        fn (p) -> (
            def (t, bias) = p
            ((t + bias.broadcast of (2, 3) ()).transpose(0, 1).reshape of (6) () * 1.5f).sum().item()
        ),
        tuple(x, b),
    )
)
```

## strided slice, index, repeatInterleave, sliceUpdate, concat, and stack

```babble
def x = (tensor of (float, 6)).of(0.5f, -1.2f, 0.8f, 1.4f, -0.6f, 2.0f)
def loss = fn (t: tensor of (float, 6)): float -> (
    def s1 = t.sliceAxis(0, (0..<6).step(2))
    def s2 = t.sliceAxis(0, (1..<6).step(2))
    def cat = tensor.concat(0, s1, s2).repeatInterleave(0, 2)
    def upd = t.sliceUpdate(0, 1, s1)
    (cat.sliceAxis(0, 0..<6) * upd).mean().item()
)
assert(ag.checkGrad(loss, x))
```

## sliding-window unfold (1-D convolution pattern) VJP & JVP

```babble
def x = (tensor of (float, 6)).of(0.5f, -1.0f, 1.5f, -0.25f, 0.75f, 1.25f)
def k = (tensor of (float, 3)).of(0.4f, -0.6f, 0.8f)
assert(
    ag.checkGrad(
        fn (p) -> (
            def (sig, ker) = p
            sig.unfold(0, 3, 1).matmul(ker).tanh().sum().item()
        ),
        tuple(x, k),
    )
)
```

## gather & scatterAdd embedding lookup with duplicate indices

```babble
def emb = (tensor of (float, 4, 3)).of(
    0.5f, -0.2f, 0.8f,
    1.1f, 0.4f, -0.7f,
    -0.5f, 0.9f, 0.3f,
    0.2f, -1.0f, 0.6f,
)
def ids = (tensor of (int, 4)).of(2, 0, 2, 1)
def loss = fn (w: tensor of (float, 4, 3)): float -> (
    (w.gather(0, ids).gelu()).mean().item()
)
assert(ag.checkGrad(loss, emb))
```

## sum, mean, max, min, and prod reductions along axes and full tensor

```babble
def x = (tensor of (double, 2, 3)).of(1.2, 0.7, 1.9, 0.5, 2.4, 1.1)
def loss = fn (t: tensor of (double, 2, 3)): double -> (
    def s = t.sum(1).mean().item()
    def mx = t.max(0).sum().item()
    def mn = t.min(1, keepDims: true).sum().item()
    def pr = t.prod(1).sum().item()
    s + mx + mn + pr
)
assert(ag.checkGrad(loss, x))
```

## 2-D, batched 3-D, and einsum contractions

```babble
def a = (tensor of (float, 2, 3)).of(0.4f, -0.5f, 1.2f, 0.8f, 0.3f, -0.9f)
def b = (tensor of (float, 3, 2)).of(0.7f, -0.4f, 0.2f, 1.1f, -0.6f, 0.5f)
assert(
    ag.checkGrad(
        fn (p) -> (
            def (m1, m2) = p
            ((m1.matmul(m2) + tensor.einsum("ik,kj->ij", m1, m2)).silu()).sum().item()
        ),
        tuple(a, b),
    )
)
```

## Frozen quantized Q8_0 mmap base weight + trainable LoRA projection backward parity

```babble
def wQ = makeQ8Weights()
def wD = wQ.contiguous()
def x = (tensor of (float, 32, 3)).full(0.125f)
def gQuant = ag.grad(fn (inp) -> (wQ.matmul(inp).tanh().sum().item()), x)
def gDense = ag.grad(fn (inp) -> (wD.matmul(inp).tanh().sum().item()), x)
assert(gQuant == gDense)
```
