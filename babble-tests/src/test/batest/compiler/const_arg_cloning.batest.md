# Automatic -O2 Const-Arg Cloning and Canonical 4-Way BLAS-1

References: BIP078-D4, BIP078-D5, HirConstClonePass

## Const bool arg clones medium callee and prunes dead branch at -O2

```babble
# babble large="callee must exceed InlinePass 35-node threshold to exercise HirConstClonePass"
# skip interpreter-lean: unsupported: float literal
def applyMode = fn (dst: mut array of float, n: int, interleaved: bool, scale: float) -> (
    def s = dst.sliceLenMut(0, n)
    if interleaved then (
        var i = 0
        while i + 1 < n do (
            def a = s.get(i)
            def b = s.get(i + 1)
            s.set(i, a * scale - b)
            s.set(i + 1, b * scale + a)
            i = i + 2
        )
    ) else (
        def half = n // 2
        for i in 0..<half do (
            def a = s.get(i)
            def b = s.get(i + half)
            s.set(i, a * scale - b)
            s.set(i + half, b * scale + a)
        )
    )
)
def runBoth = fn (x: mut array of float, y: mut array of float) -> (
    applyMode(x, 4, true, 2.0f)
    applyMode(y, 4, false, 2.0f)
)
def a = array of float (4, fn (i) -> (float(i + 1)))
def b = array of float (4, fn (i) -> (float(i + 1)))
runBoth(a, b)
assert(a.get(0) == 0.0f and a.get(1) == 5.0f and b.get(0) == -1.0f and b.get(2) == 7.0f)
```

```hir
;; hir -O0 fn=runBoth
fn runBoth (x:obj, y:obj) -> obj {unique}
  (call-fn applyMode var(x) 4:int true:bool 2.0:float)
  (call-fn applyMode var(y) 4:int false:bool 2.0:float)
```

```hir
;; hir -O1 fn=runBoth
fn runBoth (x:obj, y:obj) -> obj {unique}
  (call-fn applyMode var(x) 4:int true:bool 2.0:float)
  (call-fn applyMode var(y) 4:int false:bool 2.0:float)
```

```hir
;; hir -O2 fn=runBoth
fn runBoth (x:obj, y:obj) -> obj {unique}
  (call-fn applyMode$cc2_true var(x) 4:int 2.0:float)
  (call-fn applyMode$cc2_false var(y) 4:int 2.0:float)
```

## Const int match arg clones and prunes non-matching arms at -O2

```babble
# babble large="multi-arm match callee exceeding InlinePass threshold for HirConstClonePass"
# skip interpreter-lean: unsupported: float literal
def combine = fn (a: mut array of float, b: array of float, n: int, mode: int): float -> (
    def sa = a.sliceLenMut(0, n)
    def sb = b.sliceLen(0, n)
    match mode
    case 1 then (
        sa.scale(2.0f)
        sa.axpy(1.0f, sb)
        sa.dot(sb)
    )
    case 2 then (
        sa.scale(0.5f)
        sa.axpy(2.0f, sb)
        sa.dot(sb)
    )
    else (
        for i in 0..<n do (sa.set(i, sa.get(i) + sb.get(i)))
        sa.dot(sb)
    )
)
def runOne = fn (x: mut array of float, y: array of float): float -> (combine(x, y, 4, 1))
def u = array of float (4, fn (i) -> (float(i + 1)))
def v = array of float (4, fn (i) -> (1.0f))
assert(runOne(u, v) == 24.0f)
```

```hir
;; hir -O0 fn=runOne
fn runOne (x:obj, y:obj) -> float {unique}
  (call-fn combine var(x) var(y) 4:int 1:int)
```

```hir
;; hir -O1 fn=runOne
fn runOne (x:obj, y:obj) -> float {unique}
  (call-fn combine var(x) var(y) 4:int 1:int)
```

```hir
;; hir -O2 fn=runOne
fn runOne (x:obj, y:obj) -> float {unique}
  (call-fn combine$cc3_1 var(x) var(y) 4:int)
```

## Throwing closure clone preserves try/catch and callable param stays throwable

```babble
# babble large="exceeds InlinePass budget for HirConstClonePass"
def applyBig = fn calling f (n: int, f: fn (int): int): int -> (
    var s = 0
    for i in 0..<2 do (
        def t = n + i
        s += f(t) + f(t + 1) + f(t + 2) + f(t + 3) + f(t + 4) + f(t + 5) + f(t + 6)
    )
    s
)
def divBy = fn (v: int): int -> (100 // v)
def check = fn (): bool -> (
    def a = try (applyBig(0, fn (v: int): int -> (100 // v)); false) catch (true)
    def b = try (applyBig(0, divBy); false) catch (true)
    a and b and applyBig(3, fn (v: int): int -> (v * 2)) == 182
)
assert(check())
```

```hir
;; hir -O0 fn=check
fn check () -> bool {pure unique}
  (def a
    (try
      (block
        (call-fn applyBig 0:int (fn-ref <anon#0>))
        false:bool)
      (catch _
        true:bool)))
  (def b
    (try
      (block
        (call-fn applyBig 0:int name(divBy))
        false:bool)
      (catch _
        true:bool)))
  (and (and var(a) var(b)) (==:bool (call-fn applyBig 3:int (fn-ref <anon#1>)) 182:int))
```

```hir
;; hir -O1 fn=check
fn check () -> bool {pure unique}
  (def a
    (try
      (block
        (call-fn applyBig 0:int (fn-ref <anon#0>))
        false:bool)
      (catch _
        true:bool)))
  (def b
    (try
      (block
        (call-fn applyBig 0:int name(divBy))
        false:bool)
      (catch _
        true:bool)))
  (and (and var(a) var(b)) (==:bool (call-fn applyBig 3:int (fn-ref <anon#1>)) 182:int))
```

```hir
;; hir -O2 fn=check
fn check () -> bool {pure unique}
  (def a
    (try
      (block
        (call-fn applyBig$cc1_fn4 0:int)
        false:bool)
      (catch _
        true:bool)))
  (def b
    (try
      (block
        (call-fn applyBig 0:int name(divBy))
        false:bool)
      (catch _
        true:bool)))
  (and (and var(a) var(b)) (==:bool (call-fn applyBig$cc1_fn5 3:int) 182:int))
```
