# Cross-module external RecordNew & mut method inlining, NameCache, and staticFieldRaw

References: `BIP061-I4`, `BIP061-D3`, `CrossModuleInlineExporter`, `HirPurity`, `InlineSubstHelper`, `AssignAndMemberEmitter`, `Bootstrap`, `Namespace`, `BabbleType`.

```babble
# babble module=p4_vec.ba
export def Pt = record (x: double, y: double) (
    def add = fn (o: Pt): Pt -> (Pt(this.x + o.x, this.y + o.y))
    def times = fn (k: double): Pt -> (Pt(this.x * k, this.y * k))
) static (
    def origin = this(0.0, 0.0)
    def unitX = this(1.0, 0.0)
)
```

```babble
# babble module=p4_ray.ba
def Pt = import("p4_vec.ba").Pt
export def Ray2 = record (o: Pt, d: Pt) (
    def at = fn (t: double): Pt -> (this.o.add(this.d.times(t)))
)
```

```babble
# babble module=p4_mut.ba
export def BoxMut = class (var seed: int, var tag: string, def k: int = 10) (
    def inc = fn mut (d: int): int -> (
        this.seed = this.seed + d
        this.seed
    )
    def append = fn mut (s: string): string -> (
        this.tag = this.tag + s
        this.tag
    )
)
```

```babble
# babble preamble
def pv = import("p4_vec.ba")
def pr = import("p4_ray.ba")
def pm = import("p4_mut.ba")
def sys = import("std/sys")
```

```skip
interpreter-lean: virtual modules
```

## Cross-module external RecordNew inlines and enables SROA

```babble
def hitSum = fn (r: pr.Ray2, t: double): double -> (
    def p = r.at(t)
    p.x + p.y
)
assert(hitSum(pr.Ray2(pv.Pt(1.0, 2.0), pv.Pt(3.0, 4.0)), 2.0) == 17.0)
```

```hir
;; hir -O0 fn=hitSum
fn hitSum (r:obj, t:double) -> double {nothrow unique}
  (def p (call-method var(r).at var(t)))
  (+:double (get-field var(p).x) (get-field var(p).y))
```

```hir
;; hir -O1 fn=hitSum
fn hitSum (r:obj, t:double) -> double {nothrow unique}
  (block
    (def $this#1 (get-field var(r).o))
    (block
      (def $this#2 (get-field var(r).d))
      (block
        (def $sr_o_0 (*:double (get-field var($this#2).x) var(t)))
        (def $sr_o_1 (*:double (get-field var($this#2).y) var(t)))))
    (block
      (def $sr_p_0 (+:double (get-field var($this#1).x) var($sr_o_0)))
      (def $sr_p_1 (+:double (get-field var($this#1).y) var($sr_o_1)))))
  (+:double var($sr_p_0) var($sr_p_1))
```

```hir
;; hir -O2 fn=hitSum
fn hitSum (r:obj, t:double) -> double {nothrow unique}
  (block
    (def $this#1 (get-field var(r).o))
    (block
      (def $this#2 (get-field var(r).d))
      (block
        (def $sr_o_0 (*:double (get-field var($this#2).x) var(t)))
        (def $sr_o_1 (*:double (get-field var($this#2).y) var(t)))))
    (block
      (def $sr_p_0 (+:double (get-field var($this#1).x) var($sr_o_0)))
      (def $sr_p_1 (+:double (get-field var($this#1).y) var($sr_o_1)))))
  (+:double var($sr_p_0) var($sr_p_1))
```

## Cross-module Lcg32 nextInt, nextDouble, and nextRange inline cleanly

```babble
def draw = fn (r: mut sys.Lcg32): double -> (
    def a = r.nextInt()
    def b = r.nextDouble()
    def c = r.nextRange(1.0, 3.0)
    (a * 0.0) + b + c
)
def r1 = sys.Lcg32(42)
assert(draw(r1) > 1.0 and r1.nextInt() != 42)
```

```hir
;; hir -O0 fn=draw
fn draw (r:obj) -> double {nothrow unique}
  (def a (call-method var(r).nextInt))
  (def b (call-method var(r).nextDouble))
  (def c (call-method var(r).nextRange 1.0:double 3.0:double))
  (+:double (+:double (*:double (convert[double] var(a)) 0.0:double) var(b)) var(c))
```

```hir
;; hir -O1 fn=draw
fn draw (r:obj) -> double {nothrow unique}
  (def a
    (block
      (set-this-field var(r).seed (+:int (*:int (get-field var(r).seed) 1664525:int) 1013904223:int))
      (get-field var(r).seed)))
  (def b
    (block
      (def s#1
        (block
          (set-this-field var(r).seed (+:int (*:int (get-field var(r).seed) 1664525:int) 1013904223:int))
          (get-field var(r).seed)))
      (def u#1 (if (<:bool var(s#1) 0:int) (+:double (convert[double] var(s#1)) 2.147483648E9:double) (widen[double] var(s#1))))
      (/:double var(u#1) 2.147483648E9:double)))
  (def c (+:double 1.0:double (*:double 2.0:double (block
          (def s#2
            (block
              (set-this-field var(r).seed (+:int (*:int (get-field var(r).seed) 1664525:int) 1013904223:int))
              (get-field var(r).seed)))
          (def u#2 (if (<:bool var(s#2) 0:int) (+:double (convert[double] var(s#2)) 2.147483648E9:double) (widen[double] var(s#2))))
          (/:double var(u#2) 2.147483648E9:double)))))
  (+:double (+:double (*:double (convert[double] var(a)) 0.0:double) var(b)) var(c))
```

```hir
;; hir -O2 fn=draw
fn draw (r:obj) -> double {nothrow unique}
  (def a
    (block
      (set-this-field var(r).seed (+:int (*:int (get-field var(r).seed) 1664525:int) 1013904223:int))
      (get-field var(r).seed)))
  (def b
    (block
      (def s#1
        (block
          (set-this-field var(r).seed (+:int (*:int (get-field var(r).seed) 1664525:int) 1013904223:int))
          (get-field var(r).seed)))
      (def u#1 (if (<:bool var(s#1) 0:int) (+:double (convert[double] var(s#1)) 2.147483648E9:double) (widen[double] var(s#1))))
      (/:double var(u#1) 2.147483648E9:double)))
  (def c (+:double 1.0:double (*:double 2.0:double (block
          (def s#2
            (block
              (set-this-field var(r).seed (+:int (*:int (get-field var(r).seed) 1664525:int) 1013904223:int))
              (get-field var(r).seed)))
          (def u#2 (if (<:bool var(s#2) 0:int) (+:double (convert[double] var(s#2)) 2.147483648E9:double) (widen[double] var(s#2))))
          (/:double var(u#2) 2.147483648E9:double)))))
  (+:double (+:double (*:double (convert[double] var(a)) 0.0:double) var(b)) var(c))
```

## Cross-module primitive and ref mut field assignments handle aliasing and evaluation order

```babble
def step = fn (a: mut pm.BoxMut, b: mut pm.BoxMut): string -> (
    def v = a.inc(5)
    b.append("!" + v)
)
def m1 = pm.BoxMut(1, "x")
def m2 = pm.BoxMut(2, "y")
assert(step(m1, m2) == "y!6" and step(m2, m1) == "x!7" and m1.k == 10)
```

```hir
;; hir -O0 fn=step
fn step (a:obj, b:obj) -> obj {nothrow unique}
  (def v (call-method var(a).inc 5:int))
  (call-method var(b).append (+:obj "!" var(v)))
```

```hir
;; hir -O1 fn=step
fn step (a:obj, b:obj) -> obj {nothrow unique}
  (def v
    (block
      (set-this-field var(a).seed (+:int (get-field var(a).seed) 5:int))
      (get-field var(a).seed)))
  (block
    (def s (+:obj "!" var(v)))
    (set-this-field var(b).tag (+:obj (get-field var(b).tag) var(s)))
    (get-field var(b).tag))
```

```hir
;; hir -O2 fn=step
fn step (a:obj, b:obj) -> obj {nothrow unique}
  (def v
    (block
      (set-this-field var(a).seed (+:int (get-field var(a).seed) 5:int))
      (get-field var(a).seed)))
  (block
    (def s (+:obj "!" var(v)))
    (set-this-field var(b).tag (+:obj (get-field var(b).tag) var(s)))
    (get-field var(b).tag))
```

## Fast-record $new default caches names and reads public immutable static def directly

```babble
def mkNode = fn (): double -> (
    def base = pv.Pt.origin
    def Node = record (p: pv.Pt = pv.Pt.unitX, q: pv.Pt = base)
    def n = Node()
    n.p.x + n.q.y
)
assert(mkNode() == 1.0)
```

```hir
;; hir -O0 fn=mkNode
fn mkNode () -> double {nothrow unique}
  (def base (select (export name(pv).Pt).origin))
  (def Node (class-ref Node))
  (def n (call var(Node)))
  (+:double (get-field (get-field var(n).p).x) (get-field (get-field var(n).q).y))
```

```hir
;; hir -O1 fn=mkNode
fn mkNode () -> double {nothrow unique}
  (def base (select (export name(pv).Pt).origin))
  (def Node (class-ref Node))
  (def n (call var(Node)))
  (+:double (get-field (get-field var(n).p).x) (get-field (get-field var(n).q).y))
```

```hir
;; hir -O2 fn=mkNode
fn mkNode () -> double {nothrow unique}
  (def base (select (export name(pv).Pt).origin))
  (def Node (class-ref Node))
  (def n (call var(Node)))
  (+:double (get-field (get-field var(n).p).x) (get-field (get-field var(n).q).y))
```

## Uninitialized static def field throws Member used before definition

```babble
def TdzStatic = class () static (
    def readEarly = this.targetVal
    def targetVal = 7
)
TdzStatic.targetVal
```

```error
Member used before definition: targetVal
```

## Nested scope shadowing preserves parent NameCache correctness across epoch bumps

```babble
# skip babblebabble: reports a different diagnostic
def readThrough = fn (x: int): int -> (
    def outer = x
    var f: fn (): int = fn (): int -> ( outer )
    def inner = if x > 0 then ( def outer = x + 100; f() + outer ) else ( f() )
    inner
)
assert(readThrough(5) == 110 and readThrough(0) == 0)
```

```diagnostic
warning[W0018]: Mutable variable 'f' is never reassigned; declare it with 'def'
  --> <input>:7:5
   |
 7 |     var f: fn (): int = fn (): int -> ( outer )
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ never reassigned after initialization
   |
   = help: replace 'var f' with 'def f'
```

```hir
;; hir -O0 fn=readThrough
fn readThrough (x:int) -> int {pure unique}
  (def outer#1 var(x))
  (def f (fn-ref f))
  (def inner
    (if (>:bool var(x) 0:int)
      (block
        (def outer#2 (+:int var(x) 100:int))
        (+:int (call var(f)) var(outer#2)))
      (block (call var(f)))))
  var(inner)
```

```hir
;; hir -O1 fn=readThrough
fn readThrough (x:int) -> int {pure unique}
  (def outer#1 var(x))
  (def f (fn-ref f))
  (def inner
    (if (>:bool var(x) 0:int)
      (block
        (def outer#2 (+:int var(x) 100:int))
        (+:int (call var(f)) var(outer#2)))
      (call var(f))))
  var(inner)
```

```hir
;; hir -O2 fn=readThrough
fn readThrough (x:int) -> int {pure unique}
  (def outer#1 var(x))
  (def f (fn-ref f))
  (def inner
    (if (>:bool var(x) 0:int)
      (block
        (def outer#2 (+:int var(x) 100:int))
        (+:int (call var(f)) var(outer#2)))
      (call var(f))))
  var(inner)
```
