# Automatic `$u0` unboxed-record interface and method bridges (`BIP061-I7`)

Covers scalarized record passing across `INVOKEINTERFACE` (`bm$<name>$u0`) and Wasm `$ITable_I`, expression-block unwrapping, multi-module `RecordLayout` (`classId == -1`), fallback boxing for escaping/inherited/field-function implementors, diamond inheritance, nullable/mixed params, left-to-right side effects, and TDZ guards.

```babble
# babble module=u0_vec.ba
export def Vec3 = record (x: double, y: double, z: double) (
    def plus = fn (o: Vec3): Vec3 -> ( Vec3(this.x + o.x, this.y + o.y, this.z + o.z) )
    def times = fn (s: double): Vec3 -> ( Vec3(this.x * s, this.y * s, this.z * s) )
)

export def Pt = record (x: double, y: double = 2.0)

export def Big7 = record (a: int, b: int, c: int, d: int, e: int, f: int, g: int)
```

```babble
# babble module=u0_sdf.ba
def vec = import("u0_vec.ba")
def Vec3 = vec.Vec3

export def Sdf = interface (
    def distance: fn io (p: Vec3): double
)

export def Sphere = class (def r: double) implements Sdf (
    def distance = fn (p: Vec3): double -> ( p.x * p.x + p.y * p.y + p.z * p.z - this.r )
)
```

```babble
# babble module=u0_ext.ba
def vec = import("u0_vec.ba")
def sdf = import("u0_sdf.ba")
def Vec3 = vec.Vec3

var saved: Vec3? = null
export def getSaved = fn io (): Vec3? -> ( saved )

export def ExtTranslate = class (def inner: sdf.Sdf, def off: Vec3) implements sdf.Sdf (
    def distance = fn io (p: Vec3): double -> (
        this.inner.distance(Vec3(p.x - this.off.x, p.y - this.off.y, p.z - this.off.z))
    )
)

export def EscapingSdf = class (def bias: double) implements sdf.Sdf (
    def distance = fn io (p: Vec3): double -> (
        saved = p
        p.x + p.y + p.z + this.bias
    )
)
```

```babble
# babble module=u0_mix.ba
def vec = import("u0_vec.ba")
def Vec3 = vec.Vec3

export def Mix = interface (
    def eval = fn mut (p: Vec3): double -> ( p.x + p.y + p.z )
)

export def MixSpec = class () implements Mix (
    def eval = fn (p: Vec3): double -> ( p.x * 2.0 + p.y )
)

export def MixEsc = class () implements Mix (
    var saved: Vec3? = null
    def eval = fn mut (p: Vec3): double -> (
        this.saved = p
        p.z * 3.0
    )
)

export def MixDef = class () implements Mix

def fldFn: fn (p: Vec3): double = fn (p: Vec3): double -> ( p.x - p.z )

export def MixField = class () implements Mix (
    def eval = fldFn
)
```

```babble
# babble module=u0_diamond.ba
def vec = import("u0_vec.ba")
def Vec3 = vec.Vec3

export def Base = interface ( def eval: fn mut (p: Vec3): double )
export def Left = interface extends Base ()
export def Right = interface extends Base ()
export def DS = class () implements Left, Right (
    def eval = fn (p: Vec3): double -> ( p.x + p.y )
)
export def DE = class () implements Left, Right (
    var h: Vec3? = null
    def eval = fn mut (p: Vec3): double -> ( this.h = p; p.z )
)
```

```babble
# babble module=u0_ops.ba
def vec = import("u0_vec.ba")
def Vec3 = vec.Vec3

export def Ops = interface ( def score: fn (a: Vec3, k: int, b: Vec3?): double )
export def Impl = class () implements Ops (
    def score = fn (a: Vec3, k: int, b: Vec3?): double -> (
        a.x * (k as double) + (if b == null then ( 0.0 ) else ( b.y ))
    )
)

export def PI = interface ( def join: fn (a: Vec3, b: Vec3): double )
export def PC = class () implements PI ( def join = fn (a: Vec3, b: Vec3): double -> ( a.x + b.y ) )
```

```babble
# babble preamble
def vec = import("u0_vec.ba")
def Vec3 = vec.Vec3

def LSdf = interface (
    def distance: fn (p: Vec3): double
)

def LSphere = class (def r: double) implements LSdf (
    def distance = fn (p: Vec3): double -> ( p.x * p.x + p.y * p.y + p.z * p.z - this.r )
)

def LTranslate = class (def inner: LSdf, def off: Vec3) implements LSdf (
    def distance = fn (p: Vec3): double -> (
        this.inner.distance(Vec3(p.x - this.off.x, p.y - this.off.y, p.z - this.off.z))
    )
)

def LSmoothSub = class (def a: LSdf, def b: LSdf, def k: double) implements LSdf (
    def distance = fn (p: Vec3): double -> (
        def d1 = this.a.distance(p)
        def d2 = this.b.distance(p)
        if d1 > this.k - d2 then ( d1 ) else ( this.k - d2 )
    )
)
```

```skip
interpreter-lean: virtual modules
```

## Single-module SDF chain and expression-block unwrapping

```babble
def raymarch = fn (s: LSdf, ro: Vec3, rd: Vec3, t: double): double -> (
    s.distance(ro + rd * t)
)
def scene = LTranslate(LSmoothSub(LSphere(1.0), LSphere(4.0), 0.5), Vec3(1.0, 0.0, 0.0))
assert(raymarch(scene, Vec3(3.0, 0.0, 0.0), Vec3(1.0, 0.0, 0.0), 1.0) == 8.0)
```

```hir
;; hir -O0 fn=raymarch
fn raymarch (s:obj, ro:obj, rd:obj, t:double) -> double {pure unique}
  (call-iface var(s).distance (call-method var(ro).plus (call-method var(rd).times var(t))))
```

```hir
;; hir -O1,-O2 fn=raymarch
fn raymarch (s:obj, ro:obj, rd:obj, t:double) -> double {pure unique}
  (block
    (block
      (def $sr_o_0 (*:double (get-field var(rd).x) var(t)))
      (def $sr_o_1 (*:double (get-field var(rd).y) var(t)))
      (def $sr_o_2 (*:double (get-field var(rd).z) var(t))))
    (call-iface var(s).distance$u0 (+:double (get-field var(ro).x) var($sr_o_0)) (+:double (get-field var(ro).y) var($sr_o_1)) (+:double (get-field var(ro).z) var($sr_o_2))))
```

```hir
;; hir -O0 fn=LTranslate.distance
fn LTranslate.distance (p:obj) -> double {pure unique}
  (call-iface (get-this-field inner).distance (record-new Vec3 (-:double (get-field var(p).x) (get-field (get-this-field off).x)) (-:double (get-field var(p).y) (get-field (get-this-field off).y)) (-:double (get-field var(p).z) (get-field (get-this-field off).z))))
```

```hir
;; hir -O1 fn=LTranslate.distance$u0
fn LTranslate.distance$u0 (p$x:double, p$y:double, p$z:double) -> double {pure unique}
  (call-iface (get-this-field inner).distance$u0 (-:double var(p$x) (get-field (get-this-field off).x)) (-:double var(p$y) (get-field (get-this-field off).y)) (-:double var(p$z) (get-field (get-this-field off).z)))
```

```hir
;; hir -O2 fn=LTranslate.distance$u0
fn LTranslate.distance$u0 (p$x:double, p$y:double, p$z:double) -> double {pure unique}
  (block
    (def $cse0 (get-this-field off))
    (call-iface (get-this-field inner).distance$u0 (-:double var(p$x) (get-field var($cse0).x)) (-:double var(p$y) (get-field var($cse0).y)) (-:double var(p$z) (get-field var($cse0).z))))
```

## Multi-module RecordLayout and escaping implementor fallback

```babble
def sdf = import("u0_sdf.ba")
def ext = import("u0_ext.ba")
def probe = fn io (s: sdf.Sdf, p: Vec3): double -> ( s.distance(p) )
def tr = ext.ExtTranslate(sdf.Sphere(1.0), Vec3(1.0, 0.0, 0.0))
assert(probe(tr, Vec3(3.0, 1.0, 0.0)) == 4.0)
assert(probe(ext.EscapingSdf(10.0), Vec3(1.0, 2.0, 3.0)) == 16.0)
assert(ext.getSaved() == Vec3(1.0, 2.0, 3.0))
```

```hir
;; hir -O0 fn=probe
fn probe (s:obj, p:obj) -> double {io}
  (call-iface var(s).distance var(p))
```

```hir
;; hir -O1,-O2 fn=probe
fn probe (s:obj, p:obj) -> double {io}
  (call-iface var(s).distance$u0 (get-field var(p).x) (get-field var(p).y) (get-field var(p).z))
```

## Mixed specialized, escaping, inherited default, and dynamic-field implementors

```babble
def mix = import("u0_mix.ba")
def e = mix.MixEsc()
def evalOne = fn (m: mut mix.Mix, p: Vec3): double -> ( m.eval(p) )
def p = Vec3(2.0, 3.0, 4.0)
def sum = evalOne(mix.MixSpec(), p) + evalOne(e, p) + evalOne(mix.MixDef(), p) + evalOne(mix.MixField(), p)
assert(sum == 26.0 and e.saved == Vec3(2.0, 3.0, 4.0))
```

```hir
;; hir -O0 fn=evalOne
fn evalOne (m:obj, p:obj) -> double {unique}
  (call-iface var(m).eval var(p))
```

```hir
;; hir -O1,-O2 fn=evalOne
fn evalOne (m:obj, p:obj) -> double {unique}
  (call-iface var(m).eval$u0 (get-field var(p).x) (get-field var(p).y) (get-field var(p).z))
```

## Mixed unboxed, non-unboxed primitive, and nullable record parameters

```babble
def ops = import("u0_ops.ba")
def run = fn (o: ops.Ops, a: Vec3, b: Vec3?): double -> ( o.score(a, 3, b) )
assert(run(ops.Impl(), Vec3(2.0, 0.0, 0.0), null) == 6.0)
assert(run(ops.Impl(), Vec3(2.0, 0.0, 0.0), Vec3(0.0, 5.0, 0.0)) == 11.0)
```

```hir
;; hir -O0 fn=run
fn run (o:obj, a:obj, b:obj) -> double {pure unique}
  (call-iface var(o).score var(a) 3:int var(b))
```

```hir
;; hir -O1,-O2 fn=run
fn run (o:obj, a:obj, b:obj) -> double {pure unique}
  (call-iface var(o).score$u0 (get-field var(a).x) (get-field var(a).y) (get-field var(a).z) 3:int var(b))
```

## Diamond interface inheritance with specialized and escaping implementors

```babble
def dm = import("u0_diamond.ba")
def go = fn (l: mut dm.Left, r: mut dm.Right, p: Vec3): double -> ( l.eval(p) + r.eval(p) )
def d = dm.DE()
assert(go(dm.DS(), d, Vec3(2.0, 5.0, 9.0)) == 16.0)
assert(d.h == Vec3(2.0, 5.0, 9.0))
```

```hir
;; hir -O0 fn=go
fn go (l:obj, r:obj, p:obj) -> double {unique}
  (+:double (call-iface var(l).eval var(p)) (call-iface var(r).eval var(p)))
```

```hir
;; hir -O1 fn=go
fn go (l:obj, r:obj, p:obj) -> double {unique}
  (+:double (call-iface var(l).eval$u0 (get-field var(p).x) (get-field var(p).y) (get-field var(p).z)) (call-iface var(r).eval$u0 (get-field var(p).x) (get-field var(p).y) (get-field var(p).z)))
```

```hir
;; hir -O2 fn=go
fn go (l:obj, r:obj, p:obj) -> double {unique}
  (block
    (def $cse0 (get-field var(p).x))
    (def $cse1 (get-field var(p).y))
    (def $cse2 (get-field var(p).z))
    (+:double (call-iface var(l).eval$u0 var($cse0) var($cse1) var($cse2)) (call-iface var(r).eval$u0 var($cse0) var($cse1) var($cse2))))
```

## Record with more than six fields stays boxed

```babble
def Big7 = vec.Big7
def BigI = interface ( def sum7: fn (b: Big7): int )
def BigImpl = class () implements BigI (
    def sum7 = fn (b: Big7): int -> ( b.a + b.b + b.c + b.d + b.e + b.f + b.g )
)
def callBig = fn (i: BigI, b: Big7): int -> ( i.sum7(b) )
assert(callBig(BigImpl(), Big7(1, 2, 3, 4, 5, 6, 7)) == 28)
```

```hir
;; hir -O0 fn=callBig
fn callBig (i:obj, b:obj) -> int {pure unique}
  (call-iface var(i).sum7 var(b))
```

```hir
;; hir -O1,-O2 fn=callBig
fn callBig (i:obj, b:obj) -> int {nothrow unique}
  (+:int (+:int (+:int (+:int (+:int (+:int (get-field var(b).a) (get-field var(b).b)) (get-field var(b).c)) (get-field var(b).d)) (get-field var(b).e)) (get-field var(b).f)) (get-field var(b).g))
```

## Record with default field fallback

```babble
def Pt = vec.Pt
def PtI = interface ( def mag: fn mut (p: Pt): double )
def PtE = class () implements PtI (
    var last: Pt? = null
    def mag = fn mut (p: Pt): double -> ( this.last = p; p.x + p.y )
)
def callPt = fn (i: mut PtI, p: Pt): double -> ( i.mag(p) )
def pe = PtE()
assert(callPt(pe, Pt(3.0)) == 5.0)
assert(pe.last == Pt(3.0, 2.0))
```

```hir
;; hir -O0 fn=callPt
fn callPt (i:obj, p:obj) -> double {unique}
  (call-iface var(i).mag var(p))
```

```hir
;; hir -O1,-O2 fn=callPt
fn callPt (i:obj, p:obj) -> double {unique}
  (call-iface var(i).mag$u0 (get-field var(p).x) (get-field var(p).y))
```

## Literally barrier keeps boxed interface call

```babble
def runLit = fn (s: LSdf, p: Vec3): double -> ( literally ( s.distance(p) ) )
assert(runLit(LSphere(2.0), Vec3(3.0, 0.0, 0.0)) == 7.0)
```

```hir
;; hir -O0,-O1,-O2 fn=runLit
fn runLit (s:obj, p:obj) -> double {pure unique}
  (literally (block (call-iface var(s).distance var(p))))
```

## Left-to-right side effects across receiver and multiple unboxed arguments

```babble
def ops = import("u0_ops.ba")
def r = fn (l: mut list of string): ops.PI -> ( l.add("r"); ops.PC() )
def v = fn (l: mut list of string, s: string, d: double): Vec3 -> ( l.add(s); Vec3(d, d, d) )
def go = fn (l: mut list of string): double -> (
    r(l).join(Vec3((l.add("a"); 2.0), 0.0, 0.0), v(l, "b", 5.0))
)
def g = list of string()
assert(go(g) == 7.0 and g == list("r", "a", "b"))
```

```hir
;; hir -O0 fn=go
fn go (l:obj) -> double {unique}
  (call-iface (call-fn r var(l)).join (record-new Vec3 (block
        (jcall List.add var(l) "a")
        2.0:double) 0.0:double 0.0:double) (call-fn v var(l) "b" 5.0:double))
```

```hir
;; hir -O1 fn=go
fn go (l:obj) -> double {unique}
  (block
    (def $u0_recv
      (block
        (jcall List.add var(l) "r")
        (direct-new PC)))
    (def $u0_a
      (block
        (jcall List.add var(l) "a")
        2.0:double))
    (jcall List.add var(l) "b")
    (call-iface var($u0_recv).join$u0 var($u0_a) 0.0:double 0.0:double 5.0:double 5.0:double 5.0:double))
```

```hir
;; hir -O2 fn=go
fn go (l:obj) -> double {unique}
  (block
    (def $u0_recv
      (block
        (jcall List.add var(l) "r")
        (direct-new PC)))
    (block
      (jcall List.add var(l) "a")
      2.0:double)
    (jcall List.add var(l) "b")
    (call-iface var($u0_recv).join$u0 2.0:double 0.0:double 0.0:double 5.0:double 5.0:double 5.0:double))
```

## Method TDZ parity on unboxed interface companion dispatch

```babble
def TdzI = interface ( def compute: fn (p: Vec3): double )
def earlyCall = fn (x: TdzI, p: Vec3): double -> ( x.compute(p) )
def BadTdz = class () implements TdzI (
    def early = earlyCall(this, Vec3(1.0, 2.0, 3.0))
    def compute = fn (p: Vec3): double -> ( p.x + p.y )
)
BadTdz()
```

```error
Member used before definition: compute
```
