# LICM Hoisting: Loops and Class Field Invariance

References: BIP014-I2, org.babblelang.opt.hir.HirLicmPass, org.babblelang.opt.HirPurity
try/finally prevents InlinePass from inlining in round 1 while HirPurity still sees pure/nothrow bodies

```babble
# babble preamble
def bigByte = fn nothrow (x: byte): byte -> (try (x) finally ())
def bigInt = fn nothrow (x: int): int -> (try (x) finally ())
def bigFloat = fn nothrow (x: float): float -> (try (x) finally ())
def bigSink = fn nothrow (x: double): double -> (try (x) finally ())
def bigImpl = fn (x: double): double -> (def s = java.lang.Math.sin(x); try (s) finally ())
def nonPureThrow = fn (x: int): double -> (def q = 10 / x; try (double(q)) finally ())
```

```babble
# babble module=licm_lib.ba
export def extVal = 42
```

```skip
babblebabble: uses Java classes
interpreter-lean: unsupported: type byte; unsupported: float literal
wasm: not portable: java.lang.Math.sin; not portable: java.lang.Math.floorDiv
```

## While loop hoisting: record fields, Math.hypot, unary negate, logic + array.size, if, and block

```babble
def Vec = record (x: double, y: double)
def run = fn (n: int, v: Vec, xs: array of int, f: bool): double -> (
  var a = 0.0; var i = 0
  while i < n do (
    def c = if f and (xs.size() > 0) then (1.5) else (2.5)
    a += java.lang.Math.hypot(v.x, v.y) + (-v.y) + c + (def t = v.x * 2.0; t); i += 1
  )
  a
)
assert(run(3, Vec(3.0, 4.0), array.of(1, 2), true) == 25.5)
```

```hir
;; hir -O0 fn=run
fn run (n:int, v:obj, xs:obj, f:bool) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def c (if (and var(f) (>:bool (array-op SIZE var(xs)) 0:int)) (block 1.5:double) (block 2.5:double)))
      (set a += (+:double (+:double (+:double (jcall Math.hypot (get-field var(v).x) (get-field var(v).y)) (neg (get-field var(v).y))) var(c)) (block
            (def t (*:double (get-field var(v).x) 2.0:double))
            var(t))))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=run
fn run (n:int, v:obj, xs:obj, f:bool) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (block
    (def $licm0 (>:bool (array-op SIZE var(xs)) 0:int))
    (def $licm1 (+:double (jcall Math.hypot (get-field var(v).x) (get-field var(v).y)) (neg (get-field var(v).y))))
    (def $licm2 (*:double (get-field var(v).x) 2.0:double))
    (while (<:bool var(i) var(n))
      (block
        (def c (if (and var(f) var($licm0)) 1.5:double 2.5:double))
        (set a += (+:double (+:double var($licm1) var(c)) (block
              (def t var($licm2))
              var(t))))
        (set i += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=run
fn run (n:int, v:obj, xs:obj, f:bool) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (block
    (def $licm0 (>:bool (array-op SIZE var(xs)) 0:int))
    (def $licm1 (get-field var(v).y))
    (def $licm2 (get-field var(v).x))
    (block
      (def $licm3 (+:double (jcall Math.hypot var($licm2) var($licm1)) (neg var($licm1))))
      (while (<:bool var(i) var(n))
        (block
          (def c (if (and var(f) var($licm0)) 1.5:double 2.5:double))
          (set a += (+:double (+:double var($licm3) var(c)) (block
                (def t (*:double var($licm2) 2.0:double))
                var(t))))
          (set i += 1:int)))))
  var(a)
```

## For loop hoisting: pure calls, record method, and invariant negation

```babble
def Vec = record (x: double, y: double) (
  def len = fn nothrow (): double -> (java.lang.Math.hypot(this.x, this.y))
)
def run = fn (v: Vec, xs: array of int): double -> (
  var a = 0.0
  for e in xs do (a += java.lang.Math.sin(v.y) + double(e) + (if e < 0 then (-v.x) else (0.0)))
  a + v.len()
)
assert(java.lang.Math.round(run(Vec(3.0, 4.0), array.of(1, 2)) * 100.0) == 649L)
```

```hir
;; hir -O0 fn=run
fn run (v:obj, xs:obj) -> double {nothrow unique}
  (def a 0.0:double)
  (for e in var(xs)
    (block
      (set a += (+:double (+:double (jcall Math.sin (get-field var(v).y)) (proven-convert[double] var(e))) (if (<:bool var(e) 0:int) (block (neg (get-field var(v).x))) (block 0.0:double))))))
  (+:double var(a) (call-method var(v).len))
```

```hir
;; hir -O1 fn=run
fn run (v:obj, xs:obj) -> double {nothrow unique}
  (def a 0.0:double)
  (block
    (def $licm0 (jcall Math.sin (get-field var(v).y)))
    (def $licm1 (neg (get-field var(v).x)))
    (for e in var(xs)
      (block
        (set a += (+:double (+:double var($licm0) (proven-convert[double] var(e))) (if (<:bool var(e) 0:int) var($licm1) 0.0:double))))))
  (+:double var(a) (jcall Math.hypot (get-field var(v).x) (get-field var(v).y)))
```

```hir
;; hir -O2 fn=run
fn run (v:obj, xs:obj) -> double {nothrow unique}
  (def a 0.0:double)
  (block
    (def $licm0 (jcall Math.sin (get-field var(v).y)))
    (def $licm1 (neg (get-field var(v).x)))
    (for e in var(xs)
      (block
        (set a += (+:double (+:double var($licm0) (proven-convert[double] var(e))) (if (<:bool var(e) 0:int) var($licm1) 0.0:double))))))
  (+:double var(a) (jcall Math.hypot (get-field var(v).x) (get-field var(v).y)))
```

## Throwing and impure calls must not be hoisted out of loops

```babble
var tickCount = 0
def tick = fn io (): int -> (tickCount += 1; tickCount)
var unsafeDiv = 0; var j = 0
while j < 0 do (unsafeDiv += java.lang.Math.floorDiv(10, j); j += 1)
var ticks = 0; var k = 0
while k < 3 do (ticks += tick(); k += 1)
assert(unsafeDiv == 0 and ticks == 6 and tickCount == 3)
```

```hir
;; hir -O0,-O1 top-level
top-level:
  (def bigByte (fn-ref bigByte))
  (def bigInt (fn-ref bigInt))
  (def bigFloat (fn-ref bigFloat))
  (def bigSink (fn-ref bigSink))
  (def bigImpl (fn-ref bigImpl))
  (def nonPureThrow (fn-ref nonPureThrow))
  (def tickCount 0:int)
  (def tick (fn-ref tick))
  (def unsafeDiv 0:int)
  (def j 0:int)
  (while (<:bool name(j) 0:int)
    (block
      (set-name unsafeDiv += (jcall Math.floorDiv 10:int name(j)))
      (set-name j += 1:int)))
  (def ticks 0:int)
  (def k 0:int)
  (while (<:bool name(k) 3:int)
    (block
      (set-name ticks += (call-fn tick))
      (set-name k += 1:int)))
  (call name(assert) (and (and (==:bool name(unsafeDiv) 0:int) (==:bool name(ticks) 6:int)) (==:bool name(tickCount) 3:int)))
```

```hir
;; hir -O2 top-level
top-level:
  (def bigByte (fn-ref bigByte))
  (def bigInt (fn-ref bigInt))
  (def bigFloat (fn-ref bigFloat))
  (def bigSink (fn-ref bigSink))
  (def bigImpl (fn-ref bigImpl))
  (def nonPureThrow (fn-ref nonPureThrow))
  (def tickCount 0:int)
  (def tick (fn-ref tick))
  (def unsafeDiv 0:int)
  (def j 0:int)
  (while (<:bool name(j) 0:int)
    (block
      (set-name unsafeDiv += (jcall Math.floorDiv 10:int name(j)))
      (set-name j += 1:int)))
  (def ticks 0:int)
  (def k 0:int)
  (while (<:bool name(k) 3:int)
    (block
      (set-name ticks += (call-fn tick))
      (set-name k += 1:int)))
  (call name(assert) (and (and (==:bool name(unsafeDiv) 0:int) (==:bool name(ticks) 6:int)) (==:bool name(tickCount) 3:int)))
```

## Class-based LICM hoisting across widening ranks 1..4 (short, int, long, float)

```babble
def Box = class (def x: double) (
  def run = fn (n: int, b: byte): double -> (
    var a = 0.0; var i = 0
    while i < n do (
      def l1: short = b; def l2: int = short(4) + int(b)
      def l3: long = int(5) + 1; def l4: float = 1.5f + 2.5f
      a += double(l1) + double(l2) + double(l3) + double(l4); i += 1
    )
    a
  )
)
assert(Box(1.0).run(2, byte(2)) == 36.0)
```

```diagnostic
warning[W0010]: Expression of type int ('int(5)+1') is evaluated in 32-bit arithmetic before widening to long and may overflow
  --> <input>:12:22
   |
12 |       def l3: long = int(5) + 1; def l4: float = 1.5f + 2.5f
   |                      ^^^^^^^^^^ 32-bit int '+' widened to long
   |
   = help: widen an operand first (e.g. 'long(x)' or an 'L' literal suffix), or write 'long(int(5)+1)' if 32-bit wrap-around is intended
```

```hir
;; hir -O0 fn=Box.run
fn Box.run (n:int, b:byte) -> double {pure unique}
  (def a 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def l1 (widen[short] var(b)))
      (def l2 (+:int (convert[int] (convert.checked[short] 4:int)) (proven-convert[int] var(b))))
      (def l3 (widen[long] (+:int (proven-convert[int] 5:int) 1:int)))
      (def l4 (+:float 1.5:float 2.5:float))
      (set a += (+:double (+:double (+:double (proven-convert[double] var(l1)) (proven-convert[double] var(l2))) (proven-convert[double] var(l3))) (proven-convert[double] var(l4))))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=Box.run
fn Box.run (n:int, b:byte) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def l1 (widen[short] var(b)))
      (def l2 (+:int (proven-convert[int] var(b)) 4:int))
      (set a += (+:double (+:double (+:double (proven-convert[double] var(l1)) (proven-convert[double] var(l2))) 6.0:double) 4.0:double))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O2 fn=Box.run
fn Box.run (n:int, b:byte) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (def l1 (widen[short] var(b)))
      (def l2 (+:int (proven-convert[int] var(b)) 4:int))
      (set a += (+:double (+:double (+:double (proven-convert[double] var(l1)) (proven-convert[double] var(l2))) 6.0:double) 4.0:double))
      (set i += 1:int)))
  var(a)
```

## Class-based LICM hoisting: Unary/Binary/DIV, ThisRef, and fnVar

```babble
def Box = class (def x: double) (
  def run = fn (n: int): double -> (
    var a = 0.0; var i = 0; def fv = fn (z: double): double -> (java.lang.Math.sin(z))
    while i < n do (
      a += java.lang.Math.sin(this.x) / 2.0 + (-java.lang.Math.toRadians(this.x)) + fv(this.x); i += 1
    )
    a
  )
)
assert(java.lang.Math.round(Box(1.0).run(2) * 100.0) == 249L)
```

```hir
;; hir -O0 fn=Box.run
fn Box.run (n:int) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (def fv (fn-ref fv))
  (while (<:bool var(i) var(n))
    (block
      (set a += (+:double (+:double (/:double (jcall Math.sin (get-this-field x)) 2.0:double) (neg (jcall Math.toRadians (get-this-field x)))) (call-fn fv (get-this-field x))))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=Box.run
fn Box.run (n:int) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (block
    (def $licm0 (+:double (+:double (/:double (jcall Math.sin (get-this-field x)) 2.0:double) (neg (jcall Math.toRadians (get-this-field x)))) (jcall Math.sin (get-this-field x))))
    (while (<:bool var(i) var(n))
      (block
        (set a += var($licm0))
        (set i += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=Box.run
fn Box.run (n:int) -> double {nothrow unique}
  (def a 0.0:double)
  (def i 0:int)
  (block
    (def $licm0 (get-this-field x))
    (block
      (def $licm1 (jcall Math.sin var($licm0)))
      (def $licm2 (neg (jcall Math.toRadians var($licm0))))
      (block
        (def $licm3 (+:double (+:double (/:double var($licm1) 2.0:double) var($licm2)) var($licm1)))
        (while (<:bool var(i) var(n))
          (block
            (set a += var($licm3))
            (set i += 1:int))))))
  var(a)
```

## Class-based LICM hoisting: Logic + array.size, String.trim/length, and As

```babble
def Box = class (def nm: string) (
  def run = fn (n: int, f: bool, xs: array of int): int -> (
    var a = 0; var i = 0; def raw: any = 1
    while i < n do (
      def l6 = if f or (not f and (xs.size() > 0)) then (1) else (2)
      a += l6 + this.nm.trim().length() + (if i == 0 then ((raw as int) + 0) else (0)); i += 1
    )
    a
  )
)
assert(Box("  hi  ").run(2, true, array.of(7)) == 7)
```

```hir
;; hir -O0 fn=Box.run
fn Box.run (n:int, f:bool, xs:obj) -> int {pure unique}
  (def a 0:int)
  (def i 0:int)
  (def raw (box 1:int))
  (while (<:bool var(i) var(n))
    (block
      (def l6 (if (or var(f) (and (not var(f)) (>:bool (array-op SIZE var(xs)) 0:int))) (block 1:int) (block 2:int)))
      (set a += (+:int (+:int var(l6) (jcall String.length (jcall String.trim (get-this-field nm)))) (if (==:bool var(i) 0:int) (block (+:int (as var(raw) int|int|) 0:int)) (block 0:int))))
      (set i += 1:int)))
  var(a)
```

```hir
;; hir -O1 fn=Box.run
fn Box.run (n:int, f:bool, xs:obj) -> int {pure unique}
  (def a 0:int)
  (def i 0:int)
  (def raw (box 1:int))
  (block
    (def $licm0 (>:bool (array-op SIZE var(xs)) 0:int))
    (def $licm1 (get-this-field nm))
    (while (<:bool var(i) var(n))
      (block
        (def l6 (if (or var(f) (and var($licm0) (not var(f)))) 1:int 2:int))
        (set a += (+:int (+:int var(l6) (jcall String.length (jcall String.trim var($licm1)))) (if (==:bool var(i) 0:int) (as var(raw) int|int|) 0:int)))
        (set i += 1:int))))
  var(a)
```

```hir
;; hir -O2 fn=Box.run
fn Box.run (n:int, f:bool, xs:obj) -> int {nothrow unique}
  (def a 0:int)
  (def i 0:int)
  (block
    (def $licm0 (>:bool (array-op SIZE var(xs)) 0:int))
    (def $licm1 (get-this-field nm))
    (while (<:bool var(i) var(n))
      (block
        (def l6 (if (or var(f) (and var($licm0) (not var(f)))) 1:int 2:int))
        (set a += (+:int (+:int var(l6) (jcall String.length (jcall String.trim var($licm1)))) (if (==:bool var(i) 0:int) 1:int 0:int)))
        (set i += 1:int))))
  var(a)
```

## FieldGet, immutable interface, block, and module export invariance in for loop

```babble
def ex = import("licm_lib.ba")
def Cfg = interface ( def k: fn (): int )
def CfgI = class (v0: int) implements Cfg ( def v = v0; def k = fn (): int -> ( this.v + 1 ) )
def runL = fn (n: int, c: Cfg, s: string): int -> (
    def b = CfgI(3); var acc = 0
    for _ in 0..<n do ( acc += b.v + c.k() + ex.extVal + s.length() + (def t = n + 1; t * 2) )
    acc
)
assert(runL(2, CfgI(4), "abc") == 118)
```

```hir
;; hir -O0 fn=runL
fn runL (n:int, c:obj, s:obj) -> int {pure unique}
  (def b (direct-new CfgI 3:int))
  (def acc 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (set acc += (+:int (+:int (+:int (+:int (get-field var(b).v) (call-iface var(c).k)) (export name(ex).extVal)) (jcall String.length var(s))) (block
            (def t (+:int var(n) 1:int))
            (*:int var(t) 2:int))))))
  var(acc)
```

```hir
;; hir -O1 fn=runL
fn runL (n:int, c:obj, s:obj) -> int {nothrow unique}
  (block
    (set $cs_b_v 3:int)
    null)
  (def acc 0:int)
  (block
    (def $licm0 (jcall String.length var(s)))
    (block
      (def $licm1 (+:int (+:int (+:int (+:int var($cs_b_v) (get-field var(c).v)) 43:int) var($licm0)) (block
            (def t (+:int var(n) 1:int))
            (*:int var(t) 2:int))))
      (for-range _ ..< 0:int var(n)
        (block
          (set acc += var($licm1))))))
  var(acc)
```

```hir
;; hir -O2 fn=runL
fn runL (n:int, c:obj, s:obj) -> int {nothrow unique}
  (def acc 0:int)
  (block
    (def $licm0 (jcall String.length var(s)))
    (block
      (def $licm1 (+:int (+:int (+:int (get-field var(c).v) 46:int) var($licm0)) (block
            (def t (+:int var(n) 1:int))
            (*:int var(t) 2:int))))
      (for-range _ ..< 0:int var(n)
        (block
          (set acc += var($licm1))))))
  var(acc)
```

## While header expression and array size hoisting

```babble
def whileLicm = fn (a: array of int, m: int): int -> (
    var i = 0; var s = 0
    while i < (a.size() + (m * 2)) and i < 4 do ( s += a.at(i); i += 1 )
    s
)
assert(whileLicm(array of int (4, fn (i: int): int -> (i + 1)), 1) == 10)
```

```hir
;; hir -O0 fn=whileLicm
fn whileLicm (a:obj, m:int) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (while (and (<:bool var(i) (+:int (array-op SIZE var(a)) (*:int var(m) 2:int))) (<:bool var(i) 4:int))
    (block
      (set s += (array-op GET var(a) var(i)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=whileLicm
fn whileLicm (a:obj, m:int) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (block
    (def $licm0 (+:int (array-op SIZE var(a)) (*:int var(m) 2:int)))
    (while (and (<:bool var(i) var($licm0)) (<:bool var(i) 4:int))
      (block
        (set s += (array-op GET var(a) var(i)))
        (set i += 1:int))))
  var(s)
```

```hir
;; hir -O2 fn=whileLicm
fn whileLicm (a:obj, m:int) -> int {pure unique}
  (def i 0:int)
  (def s 0:int)
  (block
    (def $licm0 (+:int (array-op SIZE var(a)) (*:int var(m) 2:int)))
    (while (and (<:bool var(i) var($licm0)) (<:bool var(i) 4:int))
      (block
        (set s += (array-op GET var(a) var(i)))
        (set i += 1:int))))
  var(s)
```

## Nested unary, immutable block, and slice read hoisting

```babble
def licmMore = fn (n: int, s: slice of byte): int -> (
    var acc = 0
    for _ in 0..<n do (
        acc += -(n + 1) + (def t = s.size() * 2; t + 1) + (if s.size() > 0 then (int(s.get(0))) else (0))
    )
    acc
)
def ab = array of byte (2); ab.set(0, byte(3))
assert(licmMore(2, ab.slice(0..<2)) == 10)
```

```hir
;; hir -O0 fn=licmMore
fn licmMore (n:int, s:obj) -> int {nothrow unique}
  (def acc 0:int)
  (for-range _ ..< 0:int var(n)
    (block
      (set acc += (+:int (+:int (neg (+:int var(n) 1:int)) (block
              (def t (*:int (slice-op SIZE var(s)) 2:int))
              (+:int var(t) 1:int))) (if (>:bool (slice-op SIZE var(s)) 0:int) (block (proven-convert[int] (slice-op GET var(s) 0:int))) (block 0:int))))))
  var(acc)
```

```hir
;; hir -O1 fn=licmMore
fn licmMore (n:int, s:obj) -> int {nothrow unique}
  (def acc 0:int)
  (block
    (def $licm0 (-:int (block
          (def t (*:int (slice-op SIZE var(s)) 2:int))
          (+:int var(t) 1:int)) (+:int var(n) 1:int)))
    (def $licm1 (>:bool (slice-op SIZE var(s)) 0:int))
    (for-range _ ..< 0:int var(n)
      (block
        (set acc += (+:int var($licm0) (if var($licm1) (proven-convert[int] (slice-op GET var(s) 0:int)) 0:int))))))
  var(acc)
```

```hir
;; hir -O2 fn=licmMore
fn licmMore (n:int, s:obj) -> int {nothrow unique}
  (def acc 0:int)
  (block
    (def $cse0 (slice-op SIZE var(s)))
    (def $licm0 (*:int var($cse0) 2:int))
    (def $licm1 (>:bool var($cse0) 0:int))
    (for-range _ ..< 0:int var(n)
      (block
        (set acc += (+:int (-:int var($licm0) var(n)) (if var($licm1) (proven-convert[int] (slice-op GET var(s) 0:int)) 0:int))))))
  var(acc)
```

## Non-hoistable block last statement and namespace block in loop

```babble
def licmNoBlock = fn (n: int): int -> (
    var s = 0
    for i in 0..<n do (
        def blk = (def TR = record (v: int); TR(i + 1).v)
        s += (def z = 1; z) + blk
    )
    s
)
assert(licmNoBlock(3) == 9)
```

```hir
;; hir -O0 fn=licmNoBlock
fn licmNoBlock (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (def blk
        (block
          (def TR (class-ref TR))
          (get-field (record-new TR (+:int var(i) 1:int)).v)))
      (set s += (+:int (block
            (def z 1:int)
            var(z)) var(blk)))))
  var(s)
```

```hir
;; hir -O1 fn=licmNoBlock
fn licmNoBlock (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (def blk
        (block
          (class-ref TR)
          (+:int var(i) 1:int)))
      (set s += (+:int var(blk) 1:int))))
  var(s)
```

```hir
;; hir -O2 fn=licmNoBlock
fn licmNoBlock (n:int) -> int {nothrow unique}
  (def s 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (def blk
        (block
          (class-ref TR)
          (+:int var(i) 1:int)))
      (set s += (+:int var(blk) 1:int))))
  var(s)
```

## While condition guard RHS, widen, and tested array allocation

```babble
def licmEx = fn (s: string?, x: int, n: int): int -> (
    var i = 0; var acc = 0
    while s != null and i < s.length() do (
        def w: long = x
        def tmp = if n >= 0 then (array of int (n)) else (array of int (0))
        acc += int(w) + tmp.size()
        i += 1
    )
    acc
)
assert(licmEx("ab", 3, 2) == 10)
```

```hir
;; hir -O0 fn=licmEx
fn licmEx (s:obj, x:int, n:int) -> int {pure unique}
  (def i 0:int)
  (def acc 0:int)
  (while (and (!=:bool var(s) null) (<:bool var(i) (jcall String.length (narrow.nonnull var(s)))))
    (block
      (def w (widen[long] var(x)))
      (def tmp (if (>=:bool var(n) 0:int) (block (array-new SIZE var(n))) (block (array-new SIZE 0:int))))
      (set acc += (+:int (convert.checked[int] var(w)) (array-op SIZE var(tmp))))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=licmEx
fn licmEx (s:obj, x:int, n:int) -> int {pure unique}
  (def i 0:int)
  (def acc 0:int)
  (while (and (!=:bool var(s) null) (<:bool var(i) (jcall String.length (narrow.nonnull var(s)))))
    (block
      (def w (widen[long] var(x)))
      (def tmp (if (>=:bool var(n) 0:int) (array-new SIZE var(n)) (array-new SIZE 0:int)))
      (set acc += (+:int (convert.checked[int] var(w)) (array-op SIZE var(tmp))))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O2 fn=licmEx
fn licmEx (s:obj, x:int, n:int) -> int {nothrow unique}
  (def i 0:int)
  (def acc 0:int)
  (while (and (!=:bool var(s) null) (<:bool var(i) (jcall String.length (narrow.nonnull var(s)))))
    (block
      (def w (widen[long] var(x)))
      (def tmp (if (>=:bool var(n) 0:int) (array-new SIZE var(n)) (array-new SIZE 0:int)))
      (set acc += (+:int (proven-convert[int] var(w)) (array-op SIZE var(tmp))))
      (set i += 1:int)))
  var(acc)
```

## Guarded bounds dependency bailout in loop

```babble
def licmGuard = fn (a: array of int, d0: int, idx0: int): int -> (
    var d = d0; var idx = idx0; var s = 0
    for i in 0..<2 do (
        if d != 0 then ( s += 10 // d )
        if idx >= 0 and idx < a.size() then ( s += a.at(idx) )
        if i == 0 then ( d = 2; idx = 0 )
    )
    s
)
assert(licmGuard((array of int).of(3, 4), 5, 1) == 14)
```

```hir
;; hir -O0 fn=licmGuard
fn licmGuard (a:obj, d0:int, idx0:int) -> int {nothrow unique}
  (def d var(d0))
  (def idx var(idx0))
  (def s 0:int)
  (for-range i ..< 0:int 2:int
    (block
      (if (!=:bool var(d) 0:int) (box (block (set s += (//:int 10:int var(d))))))
      (if (and (>=:bool var(idx) 0:int) (<:bool var(idx) (array-op SIZE var(a)))) (box (block (set s += (array-op GET var(a) var(idx))))))
      (if (==:bool var(i) 0:int) (box (block
            (set d 2:int)
            (set idx 0:int))))))
  var(s)
```

```hir
;; hir -O1 fn=licmGuard
fn licmGuard (a:obj, d0:int, idx0:int) -> int {nothrow unique}
  (def d var(d0))
  (def idx var(idx0))
  (def s 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (for-range i ..< 0:int 2:int
      (block
        (if (!=:bool var(d) 0:int) (box (set s += (//:int 10:int var(d)))))
        (if (and (>=:bool var(idx) 0:int) (<:bool var(idx) var($licm0))) (box (set s += (array-op GET var(a) var(idx)))))
        (if (==:bool var(i) 0:int) (box (block
              (set d 2:int)
              (set idx 0:int)))))))
  var(s)
```

```hir
;; hir -O2 fn=licmGuard
fn licmGuard (a:obj, d0:int, idx0:int) -> int {nothrow unique}
  (def d var(d0))
  (def idx var(idx0))
  (def s 0:int)
  (block
    (def $licm0 (array-op SIZE var(a)))
    (for-range i ..< 0:int 2:int
      (block
        (if (!=:bool var(d) 0:int) (box (set s += (//:int 10:int var(d)))))
        (if (and (>=:bool var(idx) 0:int) (<:bool var(idx) var($licm0))) (box (set s += (array-op GET var(a) var(idx)))))
        (if (==:bool var(i) 0:int) (box (block
              (set d 2:int)
              (set idx 0:int)))))))
  var(s)
```

## Mutable receiver call bailout in loop

```babble
def MutC = class (var v: int) ( def bump = fn mut (): int -> (this.v += 1; this.v) )
def licmMutRecv = fn (m: mut MutC): int -> (
    var s = 0; for _ in 0..<2 do ( s += m.bump() ); s
)
assert(licmMutRecv(MutC(0)) == 3)
```

```hir
;; hir -O0 fn=licmMutRecv
fn licmMutRecv (m:obj) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int 2:int
    (block
      (set s += (call-method var(m).bump))))
  var(s)
```

```hir
;; hir -O1 fn=licmMutRecv
fn licmMutRecv (m:obj) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int 2:int
    (block
      (set s +=
        (block
          (set-this-field var(m).v += 1:int)
          (get-field var(m).v)))))
  var(s)
```

```hir
;; hir -O2 fn=licmMutRecv
fn licmMutRecv (m:obj) -> int {nothrow unique}
  (def s 0:int)
  (for-range _ ..< 0:int 2:int
    (block
      (set s +=
        (block
          (set-this-field var(m).v += 1:int)
          (get-field var(m).v)))))
  var(s)
```

## LICM Tensor Receiver Disjoint Barrier and Memory Overlap

```babble
def TBox = class (var t: tensor of (float, 2), var y: int) (
    def run = fn mut (other: mut TBox): float -> (
        var s = 0.0f
        for i in 0..<2 do ( other.y = 5; s += this.t.get(i) )
        for i in 0..<2 do ( other.t = (tensor of (float, 2)).full(2.0f); s += this.t.get(i) )
        s
    )
)
def t0 = (tensor of (float, 2)).full(1.5f)
assert(TBox(t0, 1).run(TBox(t0, 2)) == 6.0f)
```

```hir
;; hir -O0 fn=TBox.run
fn TBox.run (other:obj) -> float {mut unique}
  (def s 0.0:float)
  (for-range i#1 ..< 0:int 2:int
    (block
      (set-this-field var(other).y 5:int)
      (set s += (tensor-op OP_GET (get-this-field t) var(i#1)))))
  (for-range i#2 ..< 0:int 2:int
    (block
      (set-this-field var(other).t (tensor-op FACTORY_FULL 2:int 2.0:float))
      (set s += (tensor-op OP_GET (get-this-field t) var(i#2)))))
  var(s)
```

```hir
;; hir -O1 fn=TBox.run
fn TBox.run (other:obj) -> float {mut unique}
  (def s 0.0:float)
  (for-range i#1 ..< 0:int 2:int
    (block
      (set-this-field var(other).y 5:int)
      (set s += (tensor-op OP_GET (get-this-field t) var(i#1)))))
  (for-range i#2 ..< 0:int 2:int
    (block
      (set-this-field var(other).t (tensor-op FACTORY_FULL 2:int 2.0:float))
      (set s += (tensor-op OP_GET (get-this-field t) var(i#2)))))
  var(s)
```

```hir
;; hir -O2 fn=TBox.run
fn TBox.run (other:obj) -> float {mut unique}
  (def s 0.0:float)
  (for-range i#1 ..< 0:int 2:int
    (block
      (set-this-field var(other).y 5:int)
      (set s += (tensor-op OP_GET (get-this-field t) var(i#1)))))
  (for-range i#2 ..< 0:int 2:int
    (block
      (set-this-field var(other).t (tensor-op FACTORY_FULL 2:int 2.0:float))
      (set s += (tensor-op OP_GET (get-this-field t) var(i#2)))))
  var(s)
```
