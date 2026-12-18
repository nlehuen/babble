# JVM C2-Aware HIR Inlining Cost Model (`BIP063`)

References: `BIP063-D1`–`BIP063-D6`, `JvmBytecodeEstimator`, `JvmInlinePlanner`, `InlinePass`.

```babble
# babble preamble
def Pt = record (x: int, y: int, z: int) (
    def sum = fn (): int -> (this.x + this.y + this.z)
)
def stepA = fn (x: int): int -> (
    def a = if x > 10 then (x * 7 + 3) else (x * 5 + 9)
    if a > 50 then (a * 3 - 11) else (a * 11 + 19)
)
def stepB = fn (x: int): int -> (
    def a = if x > 12 then (x * 9 + 5) else (x * 3 + 7)
    if a > 60 then (a * 5 - 13) else (a * 7 + 23)
)
def makePt = fn (x: int): Pt -> (
    def a = if x > 10 then (x * 7 + 1) else (x * 3 - 1)
    def b = if a > 40 then (a + 3) else (a - 7)
    Pt(a, b, x - 1)
)
def foldMode = fn (v: int, fast: bool): int -> (
    if fast then (v + 5) else (v * 17 - 3 + (if v > 0 then (1) else (2)))
)
def apply2 = fn (x: int, f: fn (int): int): int -> (f(x) + f(x + 1))
def inc = fn (x: int): int -> (x + 1)
```

## Inner-loop ordinary call wins 300 B budget ahead of prologue calls

```babble
def loopWins = fn (n: int): int -> (
    def p = stepB(n) + stepB(n + 1) + stepB(n + 2) + stepB(n + 3) + stepB(n + 4)
    var acc = p
    var i = 0
    while i < 2 do (
        acc = acc + stepA(i + n)
        i = i + 1
    )
    acc
)
assert(loopWins(4) == 1721)
```

```hir
;; hir -O0 fn=loopWins
fn loopWins (n:int) -> int {nothrow unique}
  (def p (+:int (+:int (+:int (+:int (call-fn stepB var(n)) (call-fn stepB (+:int var(n) 1:int))) (call-fn stepB (+:int var(n) 2:int))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (def acc var(p))
  (def i 0:int)
  (while (<:bool var(i) 2:int)
    (block
      (set acc (+:int var(acc) (call-fn stepA (+:int var(i) var(n)))))
      (set i (+:int var(i) 1:int))))
  var(acc)
```

```hir
;; hir -O1,-O2 fn=loopWins
fn loopWins (n:int) -> int {nothrow unique}
  (def p (+:int (+:int (+:int (+:int (block
              (def a#1 (if (>:bool var(n) 12:int) (+:int (*:int var(n) 9:int) 5:int) (+:int (*:int var(n) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#1 (+:int var(n) 1:int))
              (def a#2 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 2:int))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (def acc var(p))
  (def i 0:int)
  (while (<:bool var(i) 2:int)
    (block
      (set acc (+:int var(acc) (block
            (def x#2 (+:int var(i) var(n)))
            (def a#3 (if (>:bool var(x#2) 10:int) (+:int (*:int var(x#2) 7:int) 3:int) (+:int (*:int var(x#2) 5:int) 9:int)))
            (if (>:bool var(a#3) 50:int) (-:int (*:int var(a#3) 3:int) 11:int) (+:int (*:int var(a#3) 11:int) 19:int)))))
      (set i (+:int var(i) 1:int))))
  var(acc)
```

## Cold throw branch keeps error formatter out of line while hot path inlines

```babble
# skip interpreter-lean: unsupported: 'string'
def errMsg = fn (c: int): string -> (
    def t = if c < 0 then ("neg") else ("bad")
    "e:" + t + ":" + string(c * 7 + 3)
)
def checkedWork = fn (x: int): int -> (
    if x < 0 then (throw exception(errMsg(inc(x))))
    inc(stepA(x))
)
assert(checkedWork(3) == 284)
def caught = try (string(checkedWork(-2))) catch e (string(e))
assert(caught.contains("e:neg:-4"))
```

```hir
;; hir -O0 fn=checkedWork
fn checkedWork (x:int) -> int {pure unique}
  (if (<:bool var(x) 0:int) (block (throw (jnew BabbleException (call-fn errMsg (call-fn inc var(x)))))))
  (call-fn inc (call-fn stepA var(x)))
```

```hir
;; hir -O1,-O2 fn=checkedWork
fn checkedWork (x:int) -> int {pure unique}
  (if (<:bool var(x#1) 0:int) (throw (jnew BabbleException (call-fn errMsg (+:int var(x#1) 1:int)))))
  (block
    (def x#2
      (block
        (def a (if (>:bool var(x#1) 10:int) (+:int (*:int var(x#1) 7:int) 3:int) (+:int (*:int var(x#1) 5:int) 9:int)))
        (if (>:bool var(a) 50:int) (-:int (*:int var(a) 3:int) 11:int) (+:int (*:int var(a) 11:int) 19:int))))
    (+:int var(x#2) 1:int))
```

## Escaping record return respects cliff while non-escaping SROA scalarizes

```babble
def escapingPt = fn (n: int): Pt -> (
    def s = stepB(n) + stepB(n + 1) + stepB(n + 2) + stepB(n + 3) + stepB(n + 4)
    makePt(s + 1)
)
def sroaPt = fn (n: int): int -> (
    def s = stepB(n) + stepB(n + 1) + stepB(n + 2) + stepB(n + 3) + stepB(n + 4)
    def p = makePt(s + 1)
    p.sum()
)
assert(escapingPt(2).sum() == sroaPt(2))
```

```hir
;; hir -O0 fn=escapingPt
fn escapingPt (n:int) -> obj {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (call-fn stepB var(n)) (call-fn stepB (+:int var(n) 1:int))) (call-fn stepB (+:int var(n) 2:int))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (call-fn makePt (+:int var(s) 1:int))
```

```hir
;; hir -O1 fn=escapingPt
fn escapingPt (n:int) -> obj {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (block
              (def a#1 (if (>:bool var(n) 12:int) (+:int (*:int var(n) 9:int) 5:int) (+:int (*:int var(n) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#1 (+:int var(n) 1:int))
              (def a#2 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
            (def x#2 (+:int var(n) 2:int))
            (def a#3 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
            (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (block
          (def x#3 (+:int var(n) 3:int))
          (def a#4 (if (>:bool var(x#3) 12:int) (+:int (*:int var(x#3) 9:int) 5:int) (+:int (*:int var(x#3) 3:int) 7:int)))
          (if (>:bool var(a#4) 60:int) (-:int (*:int var(a#4) 5:int) 13:int) (+:int (*:int var(a#4) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 4:int))))
  (call-fn makePt (+:int var(s) 1:int))
```

```hir
;; hir -O2 fn=escapingPt
fn escapingPt (n:int) -> obj {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (block
              (def a#1 (if (>:bool var(n) 12:int) (+:int (*:int var(n) 9:int) 5:int) (+:int (*:int var(n) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#1 (+:int var(n) 1:int))
              (def a#2 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
            (def x#2 (+:int var(n) 2:int))
            (def a#3 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
            (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (block
          (def x#3 (+:int var(n) 3:int))
          (def a#4 (if (>:bool var(x#3) 12:int) (+:int (*:int var(x#3) 9:int) 5:int) (+:int (*:int var(x#3) 3:int) 7:int)))
          (if (>:bool var(a#4) 60:int) (-:int (*:int var(a#4) 5:int) 13:int) (+:int (*:int var(a#4) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 4:int))))
  (call-fn makePt (+:int var(s) 1:int))
```

```hir
;; hir -O0 fn=sroaPt
fn sroaPt (n:int) -> int {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (call-fn stepB var(n)) (call-fn stepB (+:int var(n) 1:int))) (call-fn stepB (+:int var(n) 2:int))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (def p (call-fn makePt (+:int var(s) 1:int)))
  (call-method var(p).sum)
```

```hir
;; hir -O1 fn=sroaPt
fn sroaPt (n:int) -> int {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (block
              (def a#1 (if (>:bool var(n) 12:int) (+:int (*:int var(n) 9:int) 5:int) (+:int (*:int var(n) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#1 (+:int var(n) 1:int))
              (def a#2 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
            (def x#2 (+:int var(n) 2:int))
            (def a#3 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
            (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (block
    (def x#3 (+:int var(s) 1:int))
    (def a#4 (if (>:bool var(x#3) 10:int) (+:int (*:int var(x#3) 7:int) 1:int) (-:int (*:int var(x#3) 3:int) 1:int)))
    (def b (if (>:bool var(a#4) 40:int) (+:int var(a#4) 3:int) (-:int var(a#4) 7:int)))
    (block
      (def $sr_p_0 var(a#4))
      (def $sr_p_1 var(b))
      (def $sr_p_2 (-:int var(x#3) 1:int))))
  (+:int (+:int var($sr_p_0) var($sr_p_1)) var($sr_p_2))
```

```hir
;; hir -O2 fn=sroaPt
fn sroaPt (n:int) -> int {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (block
              (def a#1 (if (>:bool var(n) 12:int) (+:int (*:int var(n) 9:int) 5:int) (+:int (*:int var(n) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#1 (+:int var(n) 1:int))
              (def a#2 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
            (def x#2 (+:int var(n) 2:int))
            (def a#3 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
            (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (block
    (def x#3 (+:int var(s) 1:int))
    (def a#4 (if (>:bool var(x#3) 10:int) (+:int (*:int var(x#3) 7:int) 1:int) (-:int (*:int var(x#3) 3:int) 1:int)))
    (def b (if (>:bool var(a#4) 40:int) (+:int var(a#4) 3:int) (-:int var(a#4) 7:int)))
    (block
      (def $sr_p_0 var(a#4))
      (def $sr_p_1 var(b))
      (def $sr_p_2 var(s))))
  (+:int (+:int var($sr_p_0) var($sr_p_1)) var($sr_p_2))
```

## Synergy tiers inline above 300 B while ordinary helpers stay out of line

```babble
def aboveCliff = fn (n: int): int -> (
    def d = stepB(n + 1) + stepB(n + 2) + stepB(n + 3) + stepB(n + 4) + stepB(n + 5)
    inc(d) + apply2(n, fn (v: int): int -> (v * 2)) + foldMode(n, true) + stepA(n + 6)
)
assert(aboveCliff(3) == 1164)
```

```hir
;; hir -O0 fn=aboveCliff
fn aboveCliff (n:int) -> int {nothrow unique}
  (def d (+:int (+:int (+:int (+:int (call-fn stepB (+:int var(n) 1:int)) (call-fn stepB (+:int var(n) 2:int))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))) (call-fn stepB (+:int var(n) 5:int))))
  (+:int (+:int (+:int (call-fn inc var(d)) (call-fn apply2 var(n) (fn-ref <anon#0>))) (call-fn foldMode var(n) true:bool)) (call-fn stepA (+:int var(n) 6:int)))
```

```hir
;; hir -O1 fn=aboveCliff
fn aboveCliff (n:int) -> int {nothrow unique}
  (def d (+:int (+:int (+:int (+:int (block
              (def x#1 (+:int var(n) 1:int))
              (def a#1 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#2 (+:int var(n) 2:int))
              (def a#2 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
            (def x#3 (+:int var(n) 3:int))
            (def a#3 (if (>:bool var(x#3) 12:int) (+:int (*:int var(x#3) 9:int) 5:int) (+:int (*:int var(x#3) 3:int) 7:int)))
            (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 4:int))) (call-fn stepB (+:int var(n) 5:int))))
  (+:int (+:int (+:int (+:int var(d) 1:int) (+:int (*:int var(n) 2:int) (block
            (def v (+:int var(n) 1:int))
            (*:int var(v) 2:int)))) (+:int var(n) 5:int)) (call-fn stepA (+:int var(n) 6:int)))
```

```hir
;; hir -O2 fn=aboveCliff
fn aboveCliff (n:int) -> int {nothrow unique}
  (block
    (def $cse0 (+:int var(n) 5:int))
    (def d (+:int (+:int (+:int (+:int (block
                (def x#1 (+:int var(n) 1:int))
                (def a#1 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
                (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
                (def x#2 (+:int var(n) 2:int))
                (def a#2 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
                (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
              (def x#3 (+:int var(n) 3:int))
              (def a#3 (if (>:bool var(x#3) 12:int) (+:int (*:int var(x#3) 9:int) 5:int) (+:int (*:int var(x#3) 3:int) 7:int)))
              (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 4:int))) (call-fn stepB var($cse0))))
    (+:int (+:int (+:int (+:int var(d) 1:int) (+:int (*:int var(n) 2:int) (block
              (def v (+:int var(n) 1:int))
              (*:int var(v) 2:int)))) var($cse0)) (call-fn stepA (+:int var(n) 6:int))))
```

## One-shot top-level script inlines ordinary helpers past 300 B

```babble
var seed = 1
def total = (
    stepA(seed) + stepA(seed + 1) + stepA(seed + 2) +
    stepB(seed + 3) + stepB(seed + 4) + stepB(seed + 5)
)
assert(total == 1215)
```

```hir
;; hir -O0 top-level
top-level:
  (def Pt (class-ref Pt))
  (def stepA (fn-ref stepA))
  (def stepB (fn-ref stepB))
  (def makePt (fn-ref makePt))
  (def foldMode (fn-ref foldMode))
  (def apply2 (fn-ref apply2))
  (def inc (fn-ref inc))
  (def seed 1:int)
  (def total (+:int (+:int (+:int (+:int (+:int (call-fn stepA name(seed)) (call-fn stepA (+:int name(seed) 1:int))) (call-fn stepA (+:int name(seed) 2:int))) (call-fn stepB (+:int name(seed) 3:int))) (call-fn stepB (+:int name(seed) 4:int))) (call-fn stepB (+:int name(seed) 5:int))))
  (call name(assert) (==:bool name(total) 1215:int))
```

```hir
;; hir -O1 top-level
top-level:
  (def Pt (class-ref Pt))
  (def stepA (fn-ref stepA))
  (def stepB (fn-ref stepB))
  (def makePt (fn-ref makePt))
  (def foldMode (fn-ref foldMode))
  (def apply2 (fn-ref apply2))
  (def inc (fn-ref inc))
  (def seed 1:int)
  (def total (+:int (+:int (+:int (+:int (+:int (block
                (def x#1 name(seed))
                (def a#1 (if (>:bool var(x#1) 10:int) (+:int (*:int var(x#1) 7:int) 3:int) (+:int (*:int var(x#1) 5:int) 9:int)))
                (if (>:bool var(a#1) 50:int) (-:int (*:int var(a#1) 3:int) 11:int) (+:int (*:int var(a#1) 11:int) 19:int))) (block
                (def x#2 (+:int name(seed) 1:int))
                (def a#2 (if (>:bool var(x#2) 10:int) (+:int (*:int var(x#2) 7:int) 3:int) (+:int (*:int var(x#2) 5:int) 9:int)))
                (if (>:bool var(a#2) 50:int) (-:int (*:int var(a#2) 3:int) 11:int) (+:int (*:int var(a#2) 11:int) 19:int)))) (block
              (def x#3 (+:int name(seed) 2:int))
              (def a#3 (if (>:bool var(x#3) 10:int) (+:int (*:int var(x#3) 7:int) 3:int) (+:int (*:int var(x#3) 5:int) 9:int)))
              (if (>:bool var(a#3) 50:int) (-:int (*:int var(a#3) 3:int) 11:int) (+:int (*:int var(a#3) 11:int) 19:int)))) (block
            (def x#4 (+:int name(seed) 3:int))
            (def a#4 (if (>:bool var(x#4) 12:int) (+:int (*:int var(x#4) 9:int) 5:int) (+:int (*:int var(x#4) 3:int) 7:int)))
            (if (>:bool var(a#4) 60:int) (-:int (*:int var(a#4) 5:int) 13:int) (+:int (*:int var(a#4) 7:int) 23:int)))) (block
          (def x#5 (+:int name(seed) 4:int))
          (def a#5 (if (>:bool var(x#5) 12:int) (+:int (*:int var(x#5) 9:int) 5:int) (+:int (*:int var(x#5) 3:int) 7:int)))
          (if (>:bool var(a#5) 60:int) (-:int (*:int var(a#5) 5:int) 13:int) (+:int (*:int var(a#5) 7:int) 23:int)))) (block
        (def x#6 (+:int name(seed) 5:int))
        (def a#6 (if (>:bool var(x#6) 12:int) (+:int (*:int var(x#6) 9:int) 5:int) (+:int (*:int var(x#6) 3:int) 7:int)))
        (if (>:bool var(a#6) 60:int) (-:int (*:int var(a#6) 5:int) 13:int) (+:int (*:int var(a#6) 7:int) 23:int)))))
  (call name(assert) (==:bool name(total) 1215:int))
```

```hir
;; hir -O2 top-level
top-level:
  (def Pt (class-ref Pt))
  (def stepA (fn-ref stepA))
  (def stepB (fn-ref stepB))
  (def makePt (fn-ref makePt))
  (def foldMode (fn-ref foldMode))
  (def apply2 (fn-ref apply2))
  (def inc (fn-ref inc))
  (def seed 1:int)
  (block
    (def $cse0 name(seed))
    (def total (+:int (+:int (+:int (+:int (+:int (block
                  (def a#1 (if (>:bool var($cse0) 10:int) (+:int (*:int var($cse0) 7:int) 3:int) (+:int (*:int var($cse0) 5:int) 9:int)))
                  (if (>:bool var(a#1) 50:int) (-:int (*:int var(a#1) 3:int) 11:int) (+:int (*:int var(a#1) 11:int) 19:int))) (block
                  (def x#1 (+:int var($cse0) 1:int))
                  (def a#2 (if (>:bool var(x#1) 10:int) (+:int (*:int var(x#1) 7:int) 3:int) (+:int (*:int var(x#1) 5:int) 9:int)))
                  (if (>:bool var(a#2) 50:int) (-:int (*:int var(a#2) 3:int) 11:int) (+:int (*:int var(a#2) 11:int) 19:int)))) (block
                (def x#2 (+:int var($cse0) 2:int))
                (def a#3 (if (>:bool var(x#2) 10:int) (+:int (*:int var(x#2) 7:int) 3:int) (+:int (*:int var(x#2) 5:int) 9:int)))
                (if (>:bool var(a#3) 50:int) (-:int (*:int var(a#3) 3:int) 11:int) (+:int (*:int var(a#3) 11:int) 19:int)))) (block
              (def x#3 (+:int var($cse0) 3:int))
              (def a#4 (if (>:bool var(x#3) 12:int) (+:int (*:int var(x#3) 9:int) 5:int) (+:int (*:int var(x#3) 3:int) 7:int)))
              (if (>:bool var(a#4) 60:int) (-:int (*:int var(a#4) 5:int) 13:int) (+:int (*:int var(a#4) 7:int) 23:int)))) (block
            (def x#4 (+:int var($cse0) 4:int))
            (def a#5 (if (>:bool var(x#4) 12:int) (+:int (*:int var(x#4) 9:int) 5:int) (+:int (*:int var(x#4) 3:int) 7:int)))
            (if (>:bool var(a#5) 60:int) (-:int (*:int var(a#5) 5:int) 13:int) (+:int (*:int var(a#5) 7:int) 23:int)))) (block
          (def x#5 (+:int var($cse0) 5:int))
          (def a#6 (if (>:bool var(x#5) 12:int) (+:int (*:int var(x#5) 9:int) 5:int) (+:int (*:int var(x#5) 3:int) 7:int)))
          (if (>:bool var(a#6) 60:int) (-:int (*:int var(a#6) 5:int) 13:int) (+:int (*:int var(a#6) 7:int) 23:int))))))
  (call name(assert) (==:bool name(total) 1215:int))
```

## WebAssembly target ignores JVM 300 B cliff and inlines all helpers

```babble
def wasmInlines = fn (n: int): int -> (
    def a = stepA(n) + stepA(n + 1) + stepA(n + 2)
    a + stepA(n + 3) + stepA(n + 4) + stepA(n + 5)
)
assert(wasmInlines(2) == 2193)
```

```hir
;; hir -O0 fn=wasmInlines
fn wasmInlines (n:int) -> int {nothrow unique}
  (def a (+:int (+:int (call-fn stepA var(n)) (call-fn stepA (+:int var(n) 1:int))) (call-fn stepA (+:int var(n) 2:int))))
  (+:int (+:int (+:int var(a) (call-fn stepA (+:int var(n) 3:int))) (call-fn stepA (+:int var(n) 4:int))) (call-fn stepA (+:int var(n) 5:int)))
```

```hir
;; hir -O1,-O2 fn=wasmInlines
fn wasmInlines (n:int) -> int {nothrow unique}
  (def a#1 (+:int (+:int (block
          (def a#2 (if (>:bool var(n) 10:int) (+:int (*:int var(n) 7:int) 3:int) (+:int (*:int var(n) 5:int) 9:int)))
          (if (>:bool var(a#2) 50:int) (-:int (*:int var(a#2) 3:int) 11:int) (+:int (*:int var(a#2) 11:int) 19:int))) (block
          (def x#1 (+:int var(n) 1:int))
          (def a#3 (if (>:bool var(x#1) 10:int) (+:int (*:int var(x#1) 7:int) 3:int) (+:int (*:int var(x#1) 5:int) 9:int)))
          (if (>:bool var(a#3) 50:int) (-:int (*:int var(a#3) 3:int) 11:int) (+:int (*:int var(a#3) 11:int) 19:int)))) (block
        (def x#2 (+:int var(n) 2:int))
        (def a#4 (if (>:bool var(x#2) 10:int) (+:int (*:int var(x#2) 7:int) 3:int) (+:int (*:int var(x#2) 5:int) 9:int)))
        (if (>:bool var(a#4) 50:int) (-:int (*:int var(a#4) 3:int) 11:int) (+:int (*:int var(a#4) 11:int) 19:int)))))
  (+:int (+:int (+:int var(a#1) (block
          (def x#3 (+:int var(n) 3:int))
          (def a#5 (if (>:bool var(x#3) 10:int) (+:int (*:int var(x#3) 7:int) 3:int) (+:int (*:int var(x#3) 5:int) 9:int)))
          (if (>:bool var(a#5) 50:int) (-:int (*:int var(a#5) 3:int) 11:int) (+:int (*:int var(a#5) 11:int) 19:int)))) (call-fn stepA (+:int var(n) 4:int))) (call-fn stepA (+:int var(n) 5:int)))
```

```wat
;; wat -O1,-O2 fn=wasmInlines
(func $M0_fn9_wasmInlines (type $t1) (param $n i32) (result i32)
    (local $v_a i32)
    (local $v_$recurse (ref null $Any))
    (local $v_a i32)
    (local $$stTmp i32)
    (local $v_x i32)
    (local $v_a i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $v_x i32)
    (local $v_a i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $v_x i32)
    (local $v_a i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $v_x i32)
    (local $v_a i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    (local $v_x i32)
    (local $v_a i32)
    (local $$stTmp i32)
    (local $$stTmp i32)
    local.get 0
    i32.const 10
    i32.gt_s
    if (result i32)
      local.get 0
      i32.const 7
      i32.mul
      i32.const 3
      i32.add
    else
      local.get 0
      i32.const 5
      i32.mul
      i32.const 9
      i32.add
    end
    local.tee 3
    drop
    local.get 3
    i32.const 50
    i32.gt_s
    if (result i32)
      local.get 3
      i32.const 3
      i32.mul
      i32.const 11
      i32.sub
    else
      local.get 3
      i32.const 11
      i32.mul
      i32.const 19
      i32.add
    end
    local.get 0
    i32.const 1
    i32.add
    local.tee 5
    drop
    local.get 5
    i32.const 10
    i32.gt_s
    if (result i32)
      local.get 5
      i32.const 7
      i32.mul
      i32.const 3
      i32.add
    else
      local.get 5
      i32.const 5
      i32.mul
      i32.const 9
      i32.add
    end
    local.tee 6
    drop
    local.get 6
    i32.const 50
    i32.gt_s
    if (result i32)
      local.get 6
      i32.const 3
      i32.mul
      i32.const 11
      i32.sub
    else
      local.get 6
      i32.const 11
      i32.mul
      i32.const 19
      i32.add
    end
    i32.add
    local.get 0
    i32.const 2
    i32.add
    local.tee 9
    drop
    local.get 9
    i32.const 10
    i32.gt_s
    if (result i32)
      local.get 9
      i32.const 7
      i32.mul
      i32.const 3
      i32.add
    else
      local.get 9
      i32.const 5
      i32.mul
      i32.const 9
      i32.add
    end
    local.tee 10
    drop
    local.get 10
    i32.const 50
    i32.gt_s
    if (result i32)
      local.get 10
      i32.const 3
      i32.mul
      i32.const 11
      i32.sub
    else
      local.get 10
      i32.const 11
      i32.mul
      i32.const 19
      i32.add
    end
    i32.add
    local.tee 1
    drop
    local.get 1
    local.get 0
    i32.const 3
    i32.add
    local.tee 14
    drop
    local.get 14
    i32.const 10
    i32.gt_s
    if (result i32)
      local.get 14
      i32.const 7
      i32.mul
      i32.const 3
      i32.add
    else
      local.get 14
      i32.const 5
      i32.mul
      i32.const 9
      i32.add
    end
    local.tee 15
    drop
    local.get 15
    i32.const 50
    i32.gt_s
    if (result i32)
      local.get 15
      i32.const 3
      i32.mul
      i32.const 11
      i32.sub
    else
      local.get 15
      i32.const 11
      i32.mul
      i32.const 19
      i32.add
    end
    i32.add
    local.get 0
    i32.const 4
    i32.add
    local.tee 18
    drop
    local.get 18
    i32.const 10
    i32.gt_s
    if (result i32)
      local.get 18
      i32.const 7
      i32.mul
      i32.const 3
      i32.add
    else
      local.get 18
      i32.const 5
      i32.mul
      i32.const 9
      i32.add
    end
    local.tee 19
    drop
    local.get 19
    i32.const 50
    i32.gt_s
    if (result i32)
      local.get 19
      i32.const 3
      i32.mul
      i32.const 11
      i32.sub
    else
      local.get 19
      i32.const 11
      i32.mul
      i32.const 19
      i32.add
    end
    i32.add
    local.get 0
    i32.const 5
    i32.add
    local.tee 22
    drop
    local.get 22
    i32.const 10
    i32.gt_s
    if (result i32)
      local.get 22
      i32.const 7
      i32.mul
      i32.const 3
      i32.add
    else
      local.get 22
      i32.const 5
      i32.mul
      i32.const 9
      i32.add
    end
    local.tee 23
    drop
    local.get 23
    i32.const 50
    i32.gt_s
    if (result i32)
      local.get 23
      i32.const 3
      i32.mul
      i32.const 11
      i32.sub
    else
      local.get 23
      i32.const 11
      i32.mul
      i32.const 19
      i32.add
    end
    i32.add
  )
```

## Enum constant initializers, match throw arms, and negated boolean const-fold

```babble
# skip interpreter-lean: unsupported: 'string'
def Tag = enum of int (def A = inc(10); def B = inc(20))
def et = fn (c: int): string -> ("b:" + string(c * 3 + 1))
def nf = fn (v: int, s: bool): int -> (if not s then (v + 7) else (stepA(v)))
def ct = fn (x: int): int -> (
    if x <= 0 then (match x case 0 then (throw exception(et(0))) else (throw exception(et(x))))
    nf(x, false) + Tag.A.value
)
assert(ct(5) == 23 and Tag.B.value == 21)
```

```hir
;; hir -O0 fn=ct
fn ct (x:int) -> int {pure unique}
  (if (<=:bool var(x) 0:int)
    (block
      (match var(x)
        (case 0:int (block (throw (jnew BabbleException (call-fn et 0:int)))))
        (else (block (throw (jnew BabbleException (call-fn et var(x)))))))))
  (+:int (call-fn nf var(x) false:bool) (enum-op.value (enum-const Tag.A#0)))
```

```hir
;; hir -O1,-O2 fn=ct
fn ct (x:int) -> int {pure unique}
  (if (<=:bool var(x) 0:int)
    (match var(x)
      (case 0:int (throw (jnew BabbleException (call-fn et 0:int))))
      (else (throw (jnew BabbleException (call-fn et var(x)))))))
  (+:int (+:int var(x) 7:int) (enum-op.value (enum-const Tag.A#0)))
```

## Escaping local record alias skips SROA discount above cliff

```babble
def HoldPt = record (p: Pt)
def wrapPt = fn (p: Pt): HoldPt -> (HoldPt(p))
def escAlias = fn (n: int): HoldPt -> (
    def s = stepB(n) + stepB(n + 1) + stepB(n + 2) + stepB(n + 3) + stepB(n + 4)
    def p = makePt(s + 1)
    def q = if n > 0 then (p) else (Pt(0, 0, 0))
    wrapPt(q)
)
assert(escAlias(2).p.sum() == 11719)
```

```hir
;; hir -O0 fn=escAlias
fn escAlias (n:int) -> obj {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (call-fn stepB var(n)) (call-fn stepB (+:int var(n) 1:int))) (call-fn stepB (+:int var(n) 2:int))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (def p (call-fn makePt (+:int var(s) 1:int)))
  (def q (if (>:bool var(n) 0:int) (block var(p)) (block (record-new Pt 0:int 0:int 0:int))))
  (call-fn wrapPt var(q))
```

```hir
;; hir -O1,-O2 fn=escAlias
fn escAlias (n:int) -> obj {nothrow unique}
  (def s (+:int (+:int (+:int (+:int (block
              (def a#1 (if (>:bool var(n) 12:int) (+:int (*:int var(n) 9:int) 5:int) (+:int (*:int var(n) 3:int) 7:int)))
              (if (>:bool var(a#1) 60:int) (-:int (*:int var(a#1) 5:int) 13:int) (+:int (*:int var(a#1) 7:int) 23:int))) (block
              (def x#1 (+:int var(n) 1:int))
              (def a#2 (if (>:bool var(x#1) 12:int) (+:int (*:int var(x#1) 9:int) 5:int) (+:int (*:int var(x#1) 3:int) 7:int)))
              (if (>:bool var(a#2) 60:int) (-:int (*:int var(a#2) 5:int) 13:int) (+:int (*:int var(a#2) 7:int) 23:int)))) (block
            (def x#2 (+:int var(n) 2:int))
            (def a#3 (if (>:bool var(x#2) 12:int) (+:int (*:int var(x#2) 9:int) 5:int) (+:int (*:int var(x#2) 3:int) 7:int)))
            (if (>:bool var(a#3) 60:int) (-:int (*:int var(a#3) 5:int) 13:int) (+:int (*:int var(a#3) 7:int) 23:int)))) (call-fn stepB (+:int var(n) 3:int))) (call-fn stepB (+:int var(n) 4:int))))
  (def p (call-fn makePt (+:int var(s) 1:int)))
  (def q (if (>:bool var(n) 0:int) var(p) (record-new Pt 0:int 0:int 0:int)))
  (record-new HoldPt var(q))
```

## Chained record methods and null/type guards scalarize completely

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def P2 = record (x: int, y: int) (
    def sc = fn (k: int): P2 -> (P2(this.x * k, this.y * k))
    def sub = fn (o: P2): P2 -> (P2(this.x - o.x, this.y - o.y))
)
def chainSroa = fn (a: P2, b: P2): int -> (
    def pa: P2? = if a.x > -9 then (a.sub(b)) else (null)
    def dy = pa!.sc(3).sub(b).y
    if pa != null then (pa.x + dy) else (0)
)
assert(chainSroa(P2(5, 8), P2(2, 3)) == 15)
```

```hir
;; hir -O0 fn=chainSroa
fn chainSroa (a:obj, b:obj) -> int {pure unique}
  (def pa (if (>:bool (get-field var(a).x) -9:int) (block (call-method var(a).sub var(b))) (block null)))
  (def dy (get-field (call-method (call-method (nonnull var(pa)).sc 3:int).sub var(b)).y))
  (if (!=:bool var(pa) null) (block (+:int (get-field (narrow.nonnull var(pa)).x) var(dy))) (block 0:int))
```

```hir
;; hir -O1 fn=chainSroa
fn chainSroa (a:obj, b:obj) -> int {pure unique}
  (def pa (if (>:bool (get-field var(a).x) -9:int) (record-new P2 (-:int (get-field var(a).x) (get-field var(b).x)) (-:int (get-field var(a).y) (get-field var(b).y))) null))
  (def dy
    (block
      (block
        (def $this (nonnull var(pa)))
        (block (def $sr_$this_1 (*:int (get-field var($this).y) 3:int))))
      (-:int var($sr_$this_1) (get-field var(b).y))))
  (if (!=:bool var(pa) null) (+:int (get-field (narrow.nonnull var(pa)).x) var(dy)) 0:int)
```

```hir
;; hir -O2 fn=chainSroa
fn chainSroa (a:obj, b:obj) -> int {pure unique}
  (block
    (def $cse0 (get-field var(a).x))
    (def pa (if (>:bool var($cse0) -9:int) (record-new P2 (-:int var($cse0) (get-field var(b).x)) (-:int (get-field var(a).y) (get-field var(b).y))) null)))
  (def dy
    (block
      (block
        (def $this (nonnull var(pa)))
        (def $sr_$this_1 (*:int (get-field var($this).y) 3:int)))
      (-:int var($sr_$this_1) (get-field var(b).y))))
  (if (!=:bool var(pa) null) (+:int (get-field (narrow.nonnull var(pa)).x) var(dy)) 0:int)
```
