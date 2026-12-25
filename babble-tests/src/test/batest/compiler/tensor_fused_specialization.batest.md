# Specialized `$fused$N` float codegen, `OP_CLAMP` fusion, and multi-use `def` DAG fusion (`BIP090-I2`)

Verifies compile-time `$fused$N` unboxed `float[]` specialization, `OP_CLAMP` fusion with exact
IEEE-754 `NaN` / `-0.0f` / `lo > hi` parity, single-block dead-after-consumer multi-use `def` DAG
fusion, `SpinPool` parallel threshold dispatch, strided/broadcast fallback, `double` fallback, and
`literally (...)` optimization barriers across Interpreter, JVM (`-O0`/`-O1`/`-O2`), and Wasm.

```skip
babblebabble: tensor runtime not yet implemented in self-hosted interpreter
interpreter-lean: unsupported: tensor
verifier-lean: unsupported: tensor
```

## Clamped squared activation fuses `OP_CLAMP` and multi-use `def` DAG into one kernel

```babble
def f = fn (x: tensor of (float, 6), lim: float): tensor of (float, 6) -> (
    def c = ((x * (1.0f / lim)).tanh() * lim).clamp(0.0f, lim)
    c * c
)
def t = (tensor of (float, 6)).of(-4.0f, -0.5f, 0.0f, 1.5f, 7.0f, 50.0f)
def r = f(t, 7.0f)
for i in 0..<6 do (print(int(r.get(i) * 100.0f)))
```

```stdout
00021828424899
```

```hir
;; hir -O0 fn=f
fn f (x:obj, lim:float) -> obj {pure unique}
  (def c (tensor-op OP_CLAMP (tensor-op OP_BINARY:MUL (tensor-op OP_UNARY:TANH (tensor-op OP_BINARY:MUL var(x) (/:float 1.0:float var(lim)))) var(lim)) 0.0:float var(lim)))
  (tensor-op OP_BINARY:MUL var(c) var(c))
```

```hir
;; hir -O1,-O2 fn=f
fn f (x:obj, lim:float) -> obj {pure unique}
  (tensor-fused float steps=5 var(x) (/:float 1.0:float var(lim)) var(lim) 0.0:float var(lim))
```

## Exact IEEE-754 clamp semantics on NaN, negative zero, and infinities

```babble
def f = fn (x: tensor of (float, 6)): tensor of (float, 6) -> (
    def c = x.clamp(0.0f, 4.0f)
    c * 2.0f
)
def r = f((tensor of (float, 6)).of(0.0f / 0.0f, -0.0f, -5.0f, 2.5f, 1.0f / 0.0f, -1.0f / 0.0f))
print(r.get(0) != r.get(0), 1.0f / r.get(1) < 0.0f)
print(r.get(2), r.get(3), r.get(4), r.get(5))
```

```stdout
truetrue0.05.08.00.0
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure unique}
  (def c (tensor-op OP_CLAMP var(x) 0.0:float 4.0:float))
  (tensor-op OP_BINARY:MUL var(c) 2.0:float)
```

```hir
;; hir -O1,-O2 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-fused float steps=2 var(x) 0.0:float 4.0:float 2.0:float)
```

## Exact IEEE-754 clamp semantics when lo > hi

```babble
def f = fn (x: tensor of (float, 4), lo: float, hi: float): tensor of (float, 4) -> (
    def c = x.clamp(lo, hi)
    c * 2.0f
)
def r = f((tensor of (float, 4)).of(-1.0f, 1.0f, 2.0f, 5.0f), 3.0f, 1.0f)
print(r.get(0), r.get(1), r.get(2), r.get(3))
```

```stdout
6.06.06.02.0
```

```hir
;; hir -O0 fn=f
fn f (x:obj, lo:float, hi:float) -> obj {pure unique}
  (def c (tensor-op OP_CLAMP var(x) var(lo) var(hi)))
  (tensor-op OP_BINARY:MUL var(c) 2.0:float)
```

```hir
;; hir -O1,-O2 fn=f
fn f (x:obj, lo:float, hi:float) -> obj {pure unique}
  (tensor-fused float steps=2 var(x) var(lo) var(hi) 2.0:float)
```

## All fused float unary and binary ops match interpreter

```babble
def f = fn (a: tensor of (float, 4), b: tensor of (float, 4)): tensor of (float, 4) -> (
    def u = (-(a.abs())).exp().log() + (b.sqrt() + b.rsqrt()) * (a.sin() + a.cos())
    (u - (a.tanh() + a.sigmoid() + a.silu() + a.gelu())) / 2.0f
)
def x = (tensor of (float, 4)).of(0.5f, 1.0f, 1.5f, 2.0f)
def y = (tensor of (float, 4)).of(1.0f, 4.0f, 9.0f, 16.0f)
print(int(f(x, y).sum().item() * 100.0f))
```

```stdout
-394
```

```hir
;; hir -O0 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (def u (tensor-op OP_BINARY:ADD (tensor-op OP_UNARY:LOG (tensor-op OP_UNARY:EXP (tensor-op OP_UNARY:NEG (tensor-op OP_UNARY:ABS var(a))))) (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:ADD (tensor-op OP_UNARY:SQRT var(b)) (tensor-op OP_UNARY:RSQRT var(b))) (tensor-op OP_BINARY:ADD (tensor-op OP_UNARY:SIN var(a)) (tensor-op OP_UNARY:COS var(a))))))
  (tensor-op OP_BINARY:DIV (tensor-op OP_BINARY:SUB var(u) (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:ADD (tensor-op OP_UNARY:TANH var(a)) (tensor-op OP_UNARY:SIGMOID var(a))) (tensor-op OP_UNARY:SILU var(a))) (tensor-op OP_UNARY:GELU var(a)))) 2.0:float)
```

```hir
;; hir -O1,-O2 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (def u (tensor-fused float steps=12 var(a) var(b) var(b) var(a) var(a)))
  (tensor-fused float :reuse steps=9 var(u) var(a) var(a) var(a) var(a) 2.0:float)
```

## Specialized parallel threshold dispatch for arithmetic and transcendental kernels

```babble
def bigA = fn (a: tensor of (float, 70000), b: tensor of (float, 70000)): tensor of (float, 70000) -> (
    def c = (a + b).clamp(-10.0f, 10.0f)
    c * c
)
def ra = bigA((tensor of (float, 70000)).full(1.5f), (tensor of (float, 70000)).full(2.0f))
print(ra.get(0), ra.get(69999))
```

```stdout
12.2512.25
```

```hir
;; hir -O0 fn=bigA
fn bigA (a:obj, b:obj) -> obj {pure unique}
  (def c (tensor-op OP_CLAMP (tensor-op OP_BINARY:ADD var(a) var(b)) -10.0:float 10.0:float))
  (tensor-op OP_BINARY:MUL var(c) var(c))
```

```hir
;; hir -O1,-O2 fn=bigA
fn bigA (a:obj, b:obj) -> obj {pure unique}
  (tensor-fused float steps=3 var(a) var(b) -10.0:float 10.0:float)
```

## Specialized parallel threshold dispatch for transcendental kernels

```babble
def bigT = fn (a: tensor of (float, 36000)): tensor of (float, 36000) -> (
    def s = a.silu()
    s * s + a.sigmoid()
)
def rt = bigT((tensor of (float, 36000)).full(1.0f))
print(int(rt.get(0) * 1000.0f), int(rt.get(35999) * 1000.0f))
```

```stdout
12651265
```

```hir
;; hir -O0 fn=bigT
fn bigT (a:obj) -> obj {pure unique}
  (def s (tensor-op OP_UNARY:SILU var(a)))
  (tensor-op OP_BINARY:ADD (tensor-op OP_BINARY:MUL var(s) var(s)) (tensor-op OP_UNARY:SIGMOID var(a)))
```

```hir
;; hir -O1,-O2 fn=bigT
fn bigT (a:obj) -> obj {pure unique}
  (tensor-fused float steps=4 var(a) var(a))
```

## Non-contiguous transposed input falls back cleanly from specialized entry

```babble
def f = fn (a: tensor of (float, 2, 3), b: tensor of (float, 2, 3)): tensor of (float, 2, 3) -> (
    def c = (a + b).clamp(0.0f, 10.0f)
    c * c
)
def tr = (tensor of (float, 3, 2)).of(1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f).transpose(0, 1)
def r = f(tr, (tensor of (float, 2, 3)).full(1.0f))
print(r.get(0, 0), r.get(0, 2), r.get(1, 2))
```

```stdout
4.036.049.0
```

```hir
;; hir -O0 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (def c (tensor-op OP_CLAMP (tensor-op OP_BINARY:ADD var(a) var(b)) 0.0:float 10.0:float))
  (tensor-op OP_BINARY:MUL var(c) var(c))
```

```hir
;; hir -O1,-O2 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-fused float steps=3 var(a) var(b) 0.0:float 10.0:float)
```

## Double fused clamp and multi-use def uses general fallback cleanly

```babble
def f = fn (x: tensor of (double, 4)): tensor of (double, 4) -> (
    def c = (x * 2.0).clamp(0.0, 5.0)
    c * c
)
def r = f((tensor of (double, 4)).of(-1.0, 1.0, 2.0, 4.0))
print(r.get(0), r.get(1), r.get(2), r.get(3))
```

```stdout
0.04.016.025.0
```

```hir
;; hir -O0 fn=f
fn f (x:obj) -> obj {pure unique}
  (def c (tensor-op OP_CLAMP (tensor-op OP_BINARY:MUL var(x) 2.0:double) 0.0:double 5.0:double))
  (tensor-op OP_BINARY:MUL var(c) var(c))
```

```hir
;; hir -O1,-O2 fn=f
fn f (x:obj) -> obj {pure unique}
  (tensor-fused double steps=3 var(x) 2.0:double 0.0:double 5.0:double)
```

## Live-after-consumer def is preserved and literally barrier blocks fusion

```babble
def keepDef = fn (x: tensor of (float, 4)): float -> (
    def c = x.clamp(0.0f, 3.0f)
    def sq = c * c
    c.get(3) + sq.get(3)
)
def barrier = fn (x: tensor of (float, 4)): tensor of (float, 4) -> (
    def c = literally (x.clamp(0.0f, 3.0f))
    c * c
)
def t = (tensor of (float, 4)).of(-1.0f, 1.0f, 2.0f, 5.0f)
print(keepDef(t), barrier(t).get(3))
```

```stdout
12.09.0
```

```hir
;; hir -O0 fn=keepDef
fn keepDef (x:obj) -> float {pure unique}
  (def c (tensor-op OP_CLAMP var(x) 0.0:float 3.0:float))
  (def sq (tensor-op OP_BINARY:MUL var(c) var(c)))
  (+:float (tensor-op OP_GET var(c) 3:int) (tensor-op OP_GET var(sq) 3:int))
```

```hir
;; hir -O1,-O2 fn=keepDef
fn keepDef (x:obj) -> float {pure unique}
  (def c (tensor-op OP_CLAMP var(x) 0.0:float 3.0:float))
  (def sq (tensor-op OP_BINARY:MUL var(c) var(c)))
  (+:float (tensor-op OP_GET var(c) 3:int) (tensor-op OP_GET var(sq) 3:int))
```

```hir
;; hir -O1,-O2 fn=barrier
fn barrier (x:obj) -> obj {pure unique}
  (def c (literally (block (tensor-op OP_CLAMP var(x) 0.0:float 3.0:float))))
  (tensor-op OP_BINARY:MUL var(c) var(c))
```

## Scalar-on-left and mixed double scalar fuse into specialized float kernel

```babble
def f = fn (a: tensor of (float, 4), b: tensor of (float, 4)): tensor of (float, 4) -> (
    def m = (a + b) * 2.0
    1.0f + m
)
def x = (tensor of (float, 4)).of(1.0f, 2.0f, 3.0f, 4.0f)
def y = (tensor of (float, 4)).of(0.5f, 1.5f, 2.5f, 3.5f)
def r = f(x, y)
print(r.get(0), r.get(1), r.get(2), r.get(3))
```

```stdout
4.08.012.016.0
```

```hir
;; hir -O0 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (def m (tensor-op OP_BINARY:MUL (tensor-op OP_BINARY:ADD var(a) var(b)) 2.0:double))
  (tensor-op OP_BINARY:ADD 1.0:float var(m))
```

```hir
;; hir -O1,-O2 fn=f
fn f (a:obj, b:obj) -> obj {pure unique}
  (tensor-fused float steps=3 var(a) var(b) 2.0:double 1.0:float)
```
