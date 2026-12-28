# Unified HIR -O2 GVN/CSE and Alias-Aware RLE (BIP039)

Tests `HirAeGraphPass` (dominator-scoped CSE, commutative operand canonicalization,
idempotent call collapsing, `ArrayOp.SIZE` CSE, exception-handler dominance safety,
store-to-load forwarding, and disjoint `unique`/`frozen` alias preservation).

## GVN/CSE eliminates redundant commutative arithmetic and dominator-scoped subexpressions

```babble
def cseComm = fn (a: int, b: int, flag: bool): int -> (
    def x = a + b
    def y = b + a
    if flag then (x + y + (a * b) + (b * a)) else (x + (b + a))
)
assert(cseComm(3, 4, true) == 38 and cseComm(3, 4, false) == 14)
```

```hir
;; hir -O0 fn=cseComm
fn cseComm (a:int, b:int, flag:bool) -> int {nothrow unique}
  (def x (+:int var(a) var(b)))
  (def y (+:int var(b) var(a)))
  (if var(flag) (block (+:int (+:int (+:int var(x) var(y)) (*:int var(a) var(b))) (*:int var(b) var(a)))) (block (+:int var(x) (+:int var(b) var(a)))))
```

```hir
;; hir -O1 fn=cseComm
fn cseComm (a:int, b:int, flag:bool) -> int {nothrow unique}
  (def x (+:int var(a) var(b)))
  (def y (+:int var(b) var(a)))
  (if var(flag) (+:int (+:int (+:int var(x) var(y)) (*:int var(a) var(b))) (*:int var(b) var(a))) (+:int var(x) (+:int var(b) var(a))))
```

```hir
;; hir -O2 fn=cseComm
fn cseComm (a:int, b:int, flag:bool) -> int {nothrow unique}
  (def x (+:int var(a) var(b)))
  (if var(flag)
    (block
      (def $cse0 (*:int var(a) var(b)))
      (+:int var($cse0) (+:int (+:int var(x) var(x)) var($cse0))))
    (+:int var(x) var(x)))
```

## GVN collapses idempotent pure calls and ArrayLen

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
def absTwice = fn (x: double, xs: array of int): double -> (
    def a = java.lang.Math.abs(x)
    def b = java.lang.Math.abs(a)
    b + xs.size() + xs.size()
)
assert(absTwice(-3.5, (array of int).of(1, 2, 3)) == 9.5)
```

```hir
;; hir -O0 fn=absTwice
fn absTwice (x:double, xs:obj) -> double {nothrow unique}
  (def a (jcall Math.abs var(x)))
  (def b (jcall Math.abs var(a)))
  (+:double (+:double var(b) (convert[double] (array-op SIZE var(xs)))) (convert[double] (array-op SIZE var(xs))))
```

```hir
;; hir -O1 fn=absTwice
fn absTwice (x:double, xs:obj) -> double {nothrow unique}
  (def a (jcall Math.abs var(x)))
  (def b (jcall Math.abs var(a)))
  (+:double (+:double var(b) (convert[double] (array-op SIZE var(xs)))) (convert[double] (array-op SIZE var(xs))))
```

```hir
;; hir -O2 fn=absTwice
fn absTwice (x:double, xs:obj) -> double {nothrow unique}
  (def a (jcall Math.abs var(x)))
  (block
    (def $cse0 (convert[double] (array-op SIZE var(xs))))
    (+:double var($cse0) (+:double var(a) var($cse0))))
```

## AliasRLE forwards StoreField to LoadField and preserves frozen reads across writes

```babble
def Box = class (v0: int) (
    var v = v0
    def setAndRead = fn mut (nv: int): int -> (
        this.v = nv
        this.v + this.v
    )
)
def Pt = record (x: int)
def frozenAcrossWrite = fn (p: Pt, b: mut Box, k: int): int -> (
    def a = p.x
    b.setAndRead(k)
    a + p.x
)
def bx = Box(1)
assert(bx.setAndRead(7) == 14 and frozenAcrossWrite(Pt(5), bx, 9) == 10)
```

```hir
;; hir -O0 fn=Box.setAndRead
fn Box.setAndRead (nv:int) -> int {mut nothrow unique}
  (set-this-field v var(nv))
  (+:int (get-this-field v) (get-this-field v))
```

```hir
;; hir -O1 fn=Box.setAndRead
fn Box.setAndRead (nv:int) -> int {mut nothrow unique}
  (set-this-field v var(nv))
  (+:int (get-this-field v) (get-this-field v))
```

```hir
;; hir -O2 fn=Box.setAndRead
fn Box.setAndRead (nv:int) -> int {mut nothrow unique}
  (set-this-field v var(nv))
  (+:int var(nv) var(nv))
```

```hir
;; hir -O2 fn=frozenAcrossWrite
fn frozenAcrossWrite (p:obj, b:obj, k:int) -> int {nothrow unique}
  (def a (get-field var(p).x))
  (block
    (set-this-field var(b).v var(k))
    (+:int var(k) var(k)))
  (+:int var(a) var(a))
```

## AliasRLE preserves reads of one unique parameter across writes to another unique parameter

```babble
def Cell = class (v0: int) (var v = v0)
def disjointUnique = fn (a: mut unique Cell, b: mut unique Cell): int -> (
    def x = a.v
    b.v = 99
    x + a.v + b.v
)
assert(disjointUnique(Cell(4), Cell(1)) == 107)
```

```hir
;; hir -O0 fn=disjointUnique
fn disjointUnique (a:obj, b:obj) -> int {nothrow unique}
  (def x (get-field var(a).v))
  (set-this-field var(b).v 99:int)
  (+:int (+:int var(x) (get-field var(a).v)) (get-field var(b).v))
```

```hir
;; hir -O1 fn=disjointUnique
fn disjointUnique (a:obj, b:obj) -> int {nothrow unique}
  (def x (get-field var(a).v))
  (set-this-field var(b).v 99:int)
  (+:int (+:int var(x) (get-field var(a).v)) (get-field var(b).v))
```

```hir
;; hir -O2 fn=disjointUnique
fn disjointUnique (a:obj, b:obj) -> int {nothrow unique}
  (def x (get-field var(a).v))
  (set-this-field var(b).v 99:int)
  (+:int (+:int var(x) var(x)) 99:int)
```

## GVN collapses commutative Math.max and idempotent non-inlined Babble calls

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
def clamp0 = fn (x: int): int -> (
    var r = x
    if r < 0 then (r = 0)
    if r > 10 then (r = 10)
    def a = r + 1 - 1
    def b = a * 1 + 0
    if b < 0 then (0) else (b)
)
def gvnCalls = fn (a: int, b: int): int -> (
    def m = java.lang.Math.max(a, b) + java.lang.Math.max(b, a)
    def c = clamp0(clamp0(a))
    m + c
)
assert(gvnCalls(3, 7) == 17 and gvnCalls(-2, 5) == 10)
```

```hir
;; hir -O0 fn=gvnCalls
fn gvnCalls (a:int, b:int) -> int {nothrow unique}
  (def m (+:int (jcall Math.max var(a) var(b)) (jcall Math.max var(b) var(a))))
  (def c (call-fn clamp0 (call-fn clamp0 var(a))))
  (+:int var(m) var(c))
```

```hir
;; hir -O1 fn=gvnCalls
fn gvnCalls (a:int, b:int) -> int {nothrow unique}
  (def m (+:int (jcall Math.max var(a#1) var(b#1)) (jcall Math.max var(b#1) var(a#1))))
  (def c
    (block
      (def x
        (block
          (def r#2 var(a#1))
          (if (<:bool var(r#2) 0:int) (box (set r#2 0:int)))
          (if (>:bool var(r#2) 10:int) (box (set r#2 10:int)))
          (def a#3 var(r#2))
          (def b#3 var(a#3))
          (if (<:bool var(b#3) 0:int) 0:int var(b#3))))
      (def r#1 var(x))
      (if (<:bool var(r#1) 0:int) (box (set r#1 0:int)))
      (if (>:bool var(r#1) 10:int) (box (set r#1 10:int)))
      (def a#2 var(r#1))
      (def b#2 var(a#2))
      (if (<:bool var(b#2) 0:int) 0:int var(b#2))))
  (+:int var(m) var(c))
```

```hir
;; hir -O2 fn=gvnCalls
fn gvnCalls (a:int, b:int) -> int {nothrow unique}
  (block
    (def $cse0 (jcall Math.max var(a) var(b)))
    (def m (+:int var($cse0) var($cse0))))
  (def c
    (block
      (def x
        (block
          (def r#2 var(a))
          (if (<:bool var(a) 0:int) (box (set r#2 0:int)))
          (if (>:bool var(r#2) 10:int) (box (set r#2 10:int)))
          var(r#2)))
      (def r#1 var(x))
      (if (<:bool var(x) 0:int) (box (set r#1 0:int)))
      (if (>:bool var(r#1) 10:int) (box (set r#1 10:int)))
      var(r#1)))
  (+:int var(m) var(c))
```

## GVN invalidates unique epochs across control-flow merge after conditional write

```babble
def Box = class (v0: int) (var v = v0)
def condWrite = fn (flag: bool, b: mut unique Box): int -> (
    def before = b.v
    if flag then (b.v = 10)
    before + b.v
)
assert(condWrite(true, Box(3)) == 13 and condWrite(false, Box(3)) == 6)
```

```hir
;; hir -O0 fn=condWrite
fn condWrite (flag:bool, b:obj) -> int {nothrow unique}
  (def before (get-field var(b).v))
  (if var(flag) (box (block (set-this-field var(b).v 10:int))))
  (+:int var(before) (get-field var(b).v))
```

```hir
;; hir -O1 fn=condWrite
fn condWrite (flag:bool, b:obj) -> int {nothrow unique}
  (def before (get-field var(b).v))
  (if var(flag) (box (set-this-field var(b).v 10:int)))
  (+:int var(before) (get-field var(b).v))
```

```hir
;; hir -O2 fn=condWrite
fn condWrite (flag:bool, b:obj) -> int {nothrow unique}
  (def before (get-field var(b).v))
  (if var(flag) (box (set-this-field var(b).v 10:int)))
  (+:int var(before) (get-field var(b).v))
```

## Convert simplification: unbox(box(a)) -> a through CheckCast and Narrow (with IEEE-754 -0.0)

```babble
# skip interpreter-lean: unsupported: 'as'
def roundTrip = fn (x: int, d: double): double -> (
    def a: any = x; def b: int? = x; def c: any = d
    def r1: int = a as int
    def r2: int = if b != null then (b + 1) else (0)
    def r3: double = if c is double then (c) else (0.0)
    r3 + (r1 + r2)
)
assert(roundTrip(5, 2.5) == 13.5 and 1.0 / ((fn (d: double): double -> (def a: any = d; a as double))(-0.0)) < 0.0)
```

```hir
;; hir -O0 fn=roundTrip
fn roundTrip (x:int, d:double) -> double {pure unique}
  (def a (box var(x)))
  (def b (box var(x)))
  (def c (box var(d)))
  (def r1 (as var(a) int|int|))
  (def r2 (if (!=:bool var(b) null) (block (+:int (narrow.nonnull var(b)) 1:int)) (block 0:int)))
  (def r3 (if (is var(c) double) (block (narrow.is[double] var(c))) (block 0.0:double)))
  (+:double var(r3) (convert[double] (+:int var(r1) var(r2))))
```

```hir
;; hir -O1 fn=roundTrip
fn roundTrip (x:int, d:double) -> double {pure unique}
  (def a (box var(x)))
  (def b (box var(x)))
  (def c (box var(d)))
  (def r1 (as var(a) int|int|))
  (def r2 (if (!=:bool var(b) null) (+:int (narrow.nonnull var(b)) 1:int) 0:int))
  (def r3 (if (is var(c) double) (narrow.is[double] var(c)) 0.0:double))
  (+:double var(r3) (convert[double] (+:int var(r1) var(r2))))
```

```hir
;; hir -O2 fn=roundTrip
fn roundTrip (x:int, d:double) -> double {pure unique}
  (def a (box var(x)))
  (def c (box var(d)))
  (def r2 (if (!=:bool var(a) null) (+:int var(x) 1:int) 0:int))
  (def r3 (if (is var(c) double) var(d) 0.0:double))
  (+:double var(r3) (convert[double] (+:int var(x) var(r2))))
```

## Convert simplification: sound box(unbox(a)) -> a on CheckCast, Narrow, and NonNull

```babble
# skip interpreter-lean: unsupported: 'is'
def rbCheck = fn (xs: list of int): any -> (def y: int = xs.get(0); y)
def rbNarrow = fn (x: int?, z: any?): any? -> (
    if x != null then (def y: int = x; y) else if z is double then (def d: double = z; d) else (null)
)
def rbNN = fn (x: int?): any -> (def y: int = x!; y)
assert(rbCheck(list(42)) == 42 and rbNarrow(7, null) == 7 and rbNarrow(null, 3.5) == 3.5 and rbNN(9) == 9)
```

```hir
;; hir -O0 fn=rbCheck
fn rbCheck (xs:obj) -> obj {pure unique}
  (def y (jcall List.get var(xs) 0:int))
  (box var(y))
```

```hir
;; hir -O1 fn=rbCheck
fn rbCheck (xs:obj) -> obj {pure unique}
  (def y (jcall List.get var(xs) 0:int))
  (box var(y))
```

```hir
;; hir -O2 fn=rbCheck
fn rbCheck (xs:obj) -> obj {pure unique}
  (def y (jcall List.get var(xs) 0:int))
  (box var(y))
```

```hir
;; hir -O2 fn=rbNarrow
fn rbNarrow (x:obj, z:obj) -> obj {nothrow unique}
  (if (!=:bool var(x) null) (narrow.nonnull var(x)) (if (is var(z) double) (narrow.is[double] var(z)) null))
```

```hir
;; hir -O2 fn=rbNN
fn rbNN (x:obj) -> obj {pure unique}
  (nonnull var(x))
  var(x)
```

## Convert simplification: box(nonnull(null)) still throws expected int error

```babble
# skip babblebabble: behaves differently at run time: words a null error from the static type
# skip interpreter-lean: expects a front-end error
def rbNN = fn (x: int?): any -> (def y: int = x!; y)
rbNN(null)
```

```error
Type error: expected int, got null
```

## Convert simplification: cross-pass AliasRLE + GVN unbox(narrow(box(x))) -> x

```babble
# skip interpreter-lean: unsupported: 'is'
def Holder = class (var v: any) (
    def setAndRead = fn mut (x: int): int -> (
        this.v = x
        def cur = this.v
        if cur is int then (cur + 10) else (0)
    )
)
assert(Holder("init").setAndRead(5) == 15)
```

```hir
;; hir -O0 fn=Holder.setAndRead
fn Holder.setAndRead (x:int) -> int {mut nothrow unique}
  (set-this-field v var(x))
  (def cur (get-this-field v))
  (if (is var(cur) int) (block (+:int (narrow.is[int] var(cur)) 10:int)) (block 0:int))
```

```hir
;; hir -O1 fn=Holder.setAndRead
fn Holder.setAndRead (x:int) -> int {mut nothrow unique}
  (set-this-field v var(x))
  (def cur (get-this-field v))
  (if (is var(cur) int) (+:int (narrow.is[int] var(cur)) 10:int) 0:int)
```

```hir
;; hir -O2 fn=Holder.setAndRead
fn Holder.setAndRead (x:int) -> int {mut nothrow unique}
  (set-this-field v var(x))
  (def cur (box var(x)))
  (if (is var(cur) int) (+:int var(x) 10:int) 0:int)
```

## Convert simplification: soundness guards (lossy int->float->double, NonNull Narrow + CheckCast, int as double)

```babble
# skip interpreter-lean: unsupported: type float
def lossy = fn (x: int): double -> (def f: float = x; def d: double = f; d)
def widenAs = fn (x: int): any -> (x as double)
def nc = fn (x: any?): int -> (if x != null then (x as int) else (-1))
assert(lossy(16777217) == 16777216.0 and widenAs(3) is double and nc(4) == 4 and nc(null) == -1)
var bad = false; try (nc("oops")) catch _: exception (bad = true); assert(bad)
```

```hir
;; hir -O0 fn=lossy
fn lossy (x:int) -> double {nothrow monotone unique}
  (def f (widen[float] var(x)))
  (def d (widen[double] var(f)))
  var(d)
```

```hir
;; hir -O1 fn=lossy
fn lossy (x:int) -> double {nothrow monotone unique}
  (def f (widen[float] var(x)))
  (def d (widen[double] var(f)))
  var(d)
```

```hir
;; hir -O2 fn=lossy
fn lossy (x:int) -> double {nothrow monotone unique}
  (def f (widen[float] var(x)))
  (def d (widen[double] var(f)))
  var(d)
```

```hir
;; hir -O2 fn=widenAs
fn widenAs (x:int) -> obj {injective unique}
  (box (as var(x) double|double|))
```

```hir
;; hir -O2 fn=nc
fn nc (x:obj) -> int {pure unique}
  (if (!=:bool var(x) null) (as (narrow.nonnull var(x)) int|int|) -1:int)
```

## InterfaceCall GVN: pure primitive and string calls on frozen receiver CSE across writes

```babble
# skip interpreter-lean: stuck: No such name: freeze
def B = class (var v: int)
def M = interface (def f: fn (x: int): int; def s: fn (): string)
def L = record (k: int) implements M (def f = fn (x: int): int -> (this.k * x); def s = fn (): string -> ("ok"))
def run = fn (m: shared M, x: int, b: mut B): int -> (
    def a = m.f(x + 1); b.v = 9; a + m.f(x + 1) + (m.s() + m.s()).length() + b.v
)
assert(run(freeze(L(3)), 4, B(0)) == 43)
```

```hir
;; hir -O0 fn=run
fn run (m:obj, x:int, b:obj) -> int {unique}
  (def a (call-iface var(m).f (+:int var(x) 1:int)))
  (set-this-field var(b).v 9:int)
  (+:int (+:int (+:int var(a) (call-iface var(m).f (+:int var(x) 1:int))) (jcall String.length (+:obj (call-iface var(m).s) (call-iface var(m).s)))) (get-field var(b).v))
```

```hir
;; hir -O1 fn=run
fn run (m:obj, x:int, b:obj) -> int {unique}
  (def a
    (block
      (def x#2 (+:int var(x#1) 1:int))
      (*:int (get-field var(m).k) var(x#2))))
  (set-this-field var(b).v 9:int)
  (+:int (+:int (+:int var(a) (block
          (def x#3 (+:int var(x#1) 1:int))
          (*:int (get-field var(m).k) var(x#3)))) 4:int) (get-field var(b).v))
```

```hir
;; hir -O2 fn=run
fn run (m:obj, x:int, b:obj) -> int {unique}
  (def a
    (block
      (def x#2 (+:int var(x#1) 1:int))
      (*:int (get-field var(m).k) var(x#2))))
  (set-this-field var(b).v 9:int)
  (+:int (+:int var(a) var(a)) 13:int)
```

## InterfaceCall GVN: exception order preserved when two throwing calls share a statement

```babble
# skip interpreter-lean: stuck: No such name: freeze
def E = record (t: int)
def Bomb = interface (def f: fn (t: int): int)
def Impl = record () implements Bomb (def f = fn (t: int): int -> (throw E(t)))
def run = fn (b: shared Bomb): int -> (
    try (def x = b.f(1) + b.f(2); x + b.f(2)) catch e: E (e.t)
)
assert(run(freeze(Impl())) == 1)
```

```hir
;; hir -O0 fn=run
fn run (b:obj) -> int {pure unique}
  (try
    (block
      (def x (+:int (call-iface var(b).f 1:int) (call-iface var(b).f 2:int)))
      (+:int var(x) (call-iface var(b).f 2:int)))
    (catch e:babble|E
      (get-field var(e).t)))
```

```hir
;; hir -O1 fn=run
fn run (b:obj) -> int {pure unique}
  (try
    (block
      (def x (+:int (call-method var(b).f 1:int) (call-method var(b).f 2:int)))
      (+:int var(x) (call-method var(b).f 2:int)))
    (catch e:babble|E
      (get-field var(e).t)))
```

```hir
;; hir -O2 fn=run
fn run (b:obj) -> int {pure unique}
  (try
    (block
      (def x (+:int (call-method var(b).f 1:int) (call-method var(b).f 2:int)))
      (+:int var(x) (call-method var(b).f 2:int)))
    (catch e:babble|E
      (get-field var(e).t)))
```

## InterfaceCall GVN: mutable receiver and mutable argument calls are not CSE'd across writes

```babble
def C = class (var v: int)
def G = interface (def get: fn (): int; def peek: fn (c: C): int)
def B = class (var x: int) implements G (def get = fn (): int -> (this.x); def peek = fn (c: C): int -> (c.v))
def run = fn (b: mut B, c: mut C): int -> (
    def g: G = b; def a = g.get(); b.x = 20; def p = g.peek(c); c.v = 40; a + g.get() + p + g.peek(c)
)
assert(run(B(1), C(2)) == 63)
```

```hir
;; hir -O0 fn=run
fn run (b:obj, c:obj) -> int {unique}
  (def g var(b))
  (def a (call-iface var(g).get))
  (set-this-field var(b).x 20:int)
  (def p (call-iface var(g).peek var(c)))
  (set-this-field var(c).v 40:int)
  (+:int (+:int (+:int var(a) (call-iface var(g).get)) var(p)) (call-iface var(g).peek var(c)))
```

```hir
;; hir -O1 fn=run
fn run (b:obj, c:obj) -> int {unique}
  (def g var(b))
  (def a (get-field var(g).x))
  (set-this-field var(b).x 20:int)
  (def p (get-field var(c).v))
  (set-this-field var(c).v 40:int)
  (+:int (+:int (+:int var(a) (get-field var(g).x)) var(p)) (get-field var(c).v))
```

```hir
;; hir -O2 fn=run
fn run (b:obj, c:obj) -> int {unique}
  (def a (get-field var(b).x))
  (set-this-field var(b).x 20:int)
  (def p (get-field var(c).v))
  (set-this-field var(c).v 40:int)
  (+:int (+:int (+:int var(a) (get-field var(b).x)) var(p)) 40:int)
```

## InterfaceCall GVN: reference-identity class-returning and mut interface calls are not CSE'd

```babble
# skip interpreter-lean: stuck: No such name: freeze
def P = class (def x: int)
def M = interface (def mk: fn (): P; def inc: fn mut (): int)
def I = class (var n: int) implements M (def mk = fn (): P -> (P(1)); def inc = fn mut (): int -> (this.n += 1; this.n))
def run = fn (m: shared M, c: mut M): int -> (
    (if not same(m.mk(), m.mk()) then (10) else (0)) + c.inc() + c.inc()
)
assert(run(freeze(I(0)), I(0)) == 13)
```

```hir
;; hir -O0 fn=run
fn run (m:obj, c:obj) -> int {unique}
  (+:int (+:int (if (not (call name(same) (call-iface var(m).mk) (call-iface var(m).mk))) (block 10:int) (block 0:int)) (call-iface var(c).inc)) (call-iface var(c).inc))
```

```hir
;; hir -O1 fn=run
fn run (m:obj, c:obj) -> int {unique}
  (+:int (+:int (if (not (call name(same) (direct-new P 1:int) (direct-new P 1:int))) 10:int 0:int) (block
        (set-this-field var(c).n += 1:int)
        (get-field var(c).n))) (block
      (set-this-field var(c).n += 1:int)
      (get-field var(c).n)))
```

```hir
;; hir -O2 fn=run
fn run (m:obj, c:obj) -> int {unique}
  (+:int (+:int (if (not (call name(same) (direct-new P 1:int) (direct-new P 1:int))) 10:int 0:int) (block
        (set-this-field var(c).n += 1:int)
        (get-field var(c).n))) (block
      (set-this-field var(c).n += 1:int)
      (get-field var(c).n)))
```

## InterfaceCall GVN: deeply immutable record-returning interface call on frozen receiver is CSE'd at -O2

```babble
# skip interpreter-lean: stuck: No such name: freeze
def P = record (x: int, y: int)
def M = interface (def mk: fn (a: int): P)
def I = class (def k: int) implements M (def mk = fn (a: int): P -> (P(a + this.k, a - this.k)))
def run = fn (m: shared M, a: int): int -> (
    m.mk(a).x + m.mk(a).y
)
assert(run(freeze(I(5)), 10) == 20)
```

```hir
;; hir -O0 fn=run
fn run (m:obj, a:int) -> int {pure unique}
  (+:int (get-field (call-iface var(m).mk var(a)).x) (get-field (call-iface var(m).mk var(a)).y))
```

```hir
;; hir -O1 fn=run
fn run (m:obj, a:int) -> int {nothrow unique}
  (+:int (+:int var(a) (get-field var(m).k)) (-:int var(a) (get-field var(m).k)))
```

```hir
;; hir -O2 fn=run
fn run (m:obj, a:int) -> int {nothrow unique}
  (block
    (block
      (def $cse0 (get-field var(m).k))
      (block
        (def $sr_$cse0_0 (+:int var(a) var($cse0)))
        (def $sr_$cse0_1 (-:int var(a) var($cse0)))))
    (+:int var($sr_$cse0_0) var($sr_$cse0_1)))
```

## Value-identity record and range calls are CSE'd at -O2 and hoisted by LICM

```babble
def Vec = record (x: double, y: double)
def scale = fn nothrow (v: Vec, k: double): Vec -> (
    if k == -9.0 then ( return Vec(0.0, 0.0) ); Vec(v.x * k, v.y * k)
)
def run = fn (v: Vec, k: double, n: int): double -> (
    var acc = 0.0; var i = 0
    while i < n do (
        acc += scale(v, k).x + scale(v, k).y
        i += 1
    )
    acc
)
assert(run(Vec(2.0, 3.0), 4.0, 3) == 60.0)
```

```hir
;; hir -O0 fn=run
fn run (v:obj, k:double, n:int) -> double {nothrow unique}
  (def acc 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set acc += (+:double (get-field (call-fn scale var(v) var(k)).x) (get-field (call-fn scale var(v) var(k)).y)))
      (set i += 1:int)))
  var(acc)
```

```hir
;; hir -O1 fn=run
fn run (v:obj, k:double, n:int) -> double {nothrow unique}
  (def acc 0.0:double)
  (def i 0:int)
  (block
    (def $licm0 (call-fn scale$unboxed (get-field var(v).x) (get-field var(v).y) var(k)))
    (def $licm1 (call-fn scale$unboxed (get-field var(v).x) (get-field var(v).y) var(k)))
    (block
      (def $licm2 (+:double (get-field var($licm0).x) (get-field var($licm1).y)))
      (while (<:bool var(i) var(n))
        (block
          (set acc += var($licm2))
          (set i += 1:int)))))
  var(acc)
```

```hir
;; hir -O2 fn=run
fn run (v:obj, k:double, n:int) -> double {nothrow unique}
  (def acc 0.0:double)
  (def i 0:int)
  (block
    (def $licm0 (call-fn scale$unboxed (get-field var(v).x) (get-field var(v).y) var(k)))
    (block
      (def $licm1 (+:double (get-field var($licm0).x) (get-field var($licm0).y)))
      (while (<:bool var(i) var(n))
        (block
          (set acc += var($licm1))
          (set i += 1:int)))))
  var(acc)
```

## InterfaceCall GVN: unannotated interface default body must not leak commutativity at -O2

```babble
# skip interpreter-lean: stuck: No such name: freeze
def DefOp = interface (def combine = fn (a: int, b: int): int -> (a + b))
def Sub = record () implements DefOp (def combine = fn (a: int, b: int): int -> (a - b))
def noCse = fn (o: shared DefOp): int -> (o.combine(3, 10) * 100 + o.combine(10, 3))
assert(noCse(freeze(Sub())) == -693)
```

```hir
;; hir -O0 fn=noCse
fn noCse (o:obj) -> int {pure unique}
  (+:int (*:int (call-iface var(o).combine 3:int 10:int) 100:int) (call-iface var(o).combine 10:int 3:int))
```

```hir
;; hir -O1,-O2 fn=noCse
fn noCse (o:obj) -> int {nothrow unique}
  -693:int
```

## InterfaceCall GVN: abstract interface declared commutative CSEs swapped args at -O2

```babble
# skip interpreter-lean: stuck: No such name: freeze
def CommOp = interface (def combine: fn commutative (a: int, b: int): int)
def Add = record () implements CommOp (def combine = fn commutative (a: int, b: int): int -> (a + b))
def doCse = fn (o: shared CommOp): int -> (o.combine(3, 10) * 100 + o.combine(10, 3))
assert(doCse(freeze(Add())) == 1313)
```

```hir
;; hir -O0 fn=doCse
fn doCse (o:obj) -> int {pure unique}
  (+:int (*:int (call-iface var(o).combine 3:int 10:int) 100:int) (call-iface var(o).combine 10:int 3:int))
```

```hir
;; hir -O1 fn=doCse
fn doCse (o:obj) -> int {nothrow unique}
  1313:int
```

```hir
;; hir -O2 fn=doCse
fn doCse (o:obj) -> int {nothrow unique}
  1313:int
```

## AEGraph convert simplification: preserves local VarAssign inside box(set local (narrow ...)) at -O2

```babble
# skip verifier-lean: outside the fragment: comparison with null
def f = fn (s: bool, k: int, v: long): long -> (
    var w = 0L; if not s then (w = 1024L)
    var c: long? = null; if k == 1 then (c = v) else if k == 2 then (c = v + 256L)
    if s and c != null then (w = c)
    w
)
assert(f(true, 1, 77L) == 77L and f(true, 2, 3840L) == 4096L and f(true, 0, 9L) == 0L and f(false, 2, 3840L) == 1024L)
```

```hir
;; hir -O0 fn=f
fn f (s:bool, k:int, v:long) -> long {nothrow unique}
  (def w 0:long)
  (if (not var(s)) (box (block (set w 1024:long))))
  (def c null)
  (if (==:bool var(k) 1:int) (box (block (set c (box var(v))))) (if (==:bool var(k) 2:int) (box (block (set c (box (+:long var(v) 256:long)))))))
  (if (and var(s) (!=:bool var(c) null)) (box (block (set w (narrow.nonnull var(c))))))
  var(w)
```

```hir
;; hir -O1 fn=f
fn f (s:bool, k:int, v:long) -> long {nothrow unique}
  (def w 0:long)
  (if (not var(s)) (box (set w 1024:long)))
  (def c null)
  (if (==:bool var(k) 1:int) (box (set c (box var(v)))) (if (==:bool var(k) 2:int) (box (set c (box (+:long var(v) 256:long))))))
  (if (and var(s) (!=:bool var(c) null)) (box (set w (narrow.nonnull var(c)))))
  var(w)
```

```hir
;; hir -O2 fn=f
fn f (s:bool, k:int, v:long) -> long {nothrow unique}
  (def w 0:long)
  (if (not var(s)) (box (set w 1024:long)))
  (def c null)
  (if (==:bool var(k) 1:int) (box (set c (box var(v)))) (if (==:bool var(k) 2:int) (box (set c (box (+:long var(v) 256:long))))))
  (if (and var(s) (!=:bool var(c) null)) (box (set w (narrow.nonnull var(c)))))
  var(w)
```
