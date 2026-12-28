# Annotated Binding SROA and Transitive `classRef` Forwarding

References: `BIP061-I1` (`BIP061-D1`), `LoweringAnalyzer`, `ScalarReplacePass`, `RecordLayout`.

```babble
# babble module=vec3_p1.ba
export def Vec3 = record (x: double, y: double, z: double) (
    def minus = fn (o: Vec3): Vec3 -> ( Vec3(this.x - o.x, this.y - o.y, this.z - o.z) )
    def times = fn (k: double): Vec3 -> ( Vec3(this.x * k, this.y * k, this.z * k) )
)
```

```babble
# babble preamble
def Demo = import("org.babblelang.tests").JavaClassDemo
def vec3Mod = import("vec3_p1.ba")
def Vec3 = vec3Mod.Vec3

def Sphere = class (def center: Vec3, def invRadius: double) (
    def normal = fn (p: Vec3): Vec3 -> ( (p - this.center) * this.invRadius )
)

def Light = class (def q: Vec3) (
    def delta = fn (p: Vec3, k: double): Vec3 -> ( (this.q - p) * k )
)
```

```skip
babblebabble: uses Babble's own Java classes
interpreter-lean: virtual modules
wasm: not portable: Java package import: org.babblelang.tests
```

## Type-annotated local def and var records scalarize at O1 and O2

```babble
def dotDiff = fn (a: Vec3, b: Vec3): double -> (
    def d: Vec3 = Vec3(a.x - b.x, a.y - b.y, a.z - b.z)
    var s: Vec3 = Vec3(d.x * 2.0, d.y * 2.0, d.z * 2.0)
    s = Vec3(s.x + 1.0, s.y + 1.0, s.z + 1.0)
    s.x + s.y + s.z
)
assert(dotDiff(Vec3(3.0, 4.0, 5.0), Vec3(1.0, 2.0, 3.0)) == 15.0)
```

```hir
;; hir -O0 fn=dotDiff
fn dotDiff (a:obj, b:obj) -> double {nothrow unique}
  (def d (record-new Vec3 (-:double (get-field var(a).x) (get-field var(b).x)) (-:double (get-field var(a).y) (get-field var(b).y)) (-:double (get-field var(a).z) (get-field var(b).z))))
  (def s (record-new Vec3 (*:double (get-field var(d).x) 2.0:double) (*:double (get-field var(d).y) 2.0:double) (*:double (get-field var(d).z) 2.0:double)))
  (set s (record-new Vec3 (+:double (get-field var(s).x) 1.0:double) (+:double (get-field var(s).y) 1.0:double) (+:double (get-field var(s).z) 1.0:double)))
  (+:double (+:double (get-field var(s).x) (get-field var(s).y)) (get-field var(s).z))
```

```hir
;; hir -O1 fn=dotDiff
fn dotDiff (a:obj, b:obj) -> double {nothrow unique}
  (block
    name(Vec3)
    (def $sr_d_0 (-:double (get-field var(a).x) (get-field var(b).x)))
    (def $sr_d_1 (-:double (get-field var(a).y) (get-field var(b).y)))
    (def $sr_d_2 (-:double (get-field var(a).z) (get-field var(b).z))))
  (block
    name(Vec3)
    (def $sr_s_0 (*:double var($sr_d_0) 2.0:double))
    (def $sr_s_1 (*:double var($sr_d_1) 2.0:double))
    (def $sr_s_2 (*:double var($sr_d_2) 2.0:double)))
  (block
    name(Vec3)
    (def $sr_t0 (+:double var($sr_s_0) 1.0:double))
    (def $sr_t1 (+:double var($sr_s_1) 1.0:double))
    (def $sr_t2 (+:double var($sr_s_2) 1.0:double))
    (set $sr_s_0 var($sr_t0))
    (set $sr_s_1 var($sr_t1))
    (set $sr_s_2 var($sr_t2)))
  (+:double (+:double var($sr_s_0) var($sr_s_1)) var($sr_s_2))
```

```hir
;; hir -O2 fn=dotDiff
fn dotDiff (a:obj, b:obj) -> double {nothrow unique}
  (block
    name(Vec3)
    (block
      (def $sr_d_0 (-:double (get-field var(a).x) (get-field var(b).x)))
      (def $sr_d_1 (-:double (get-field var(a).y) (get-field var(b).y)))
      (def $sr_d_2 (-:double (get-field var(a).z) (get-field var(b).z))))
    (block
      (def $sr_s_0 (*:double var($sr_d_0) 2.0:double))
      (def $sr_s_1 (*:double var($sr_d_1) 2.0:double))
      (def $sr_s_2 (*:double var($sr_d_2) 2.0:double)))
    (block
      (def $sr_t0 (+:double var($sr_s_0) 1.0:double))
      (def $sr_t1 (+:double var($sr_s_1) 1.0:double))
      (def $sr_t2 (+:double var($sr_s_2) 1.0:double))
      (set $sr_s_0 var($sr_t0))
      (set $sr_s_1 var($sr_t1))
      (set $sr_s_2 var($sr_t2))))
  (+:double (+:double var($sr_s_0) var($sr_s_1)) var($sr_s_2))
```

## Transitive classRef forwarding across inlined method chain

```babble
def run = fn (s: Sphere, p: Vec3): Vec3 -> ( s.normal(p) )
def out = run(Sphere(Vec3(1.0, 2.0, 3.0), 0.5), Vec3(5.0, 6.0, 7.0))
assert(out.x == 2.0 and out.y == 2.0 and out.z == 2.0)
```

```hir
;; hir -O0 fn=Sphere.normal
fn Sphere.normal (p:obj) -> obj {nothrow unique}
  (call-method (call-method var(p).minus (get-this-field center)).times (get-this-field invRadius))
```

```hir
;; hir -O1,-O2 fn=Sphere.normal
fn Sphere.normal (p:obj) -> obj {nothrow unique}
  (block
    (block
      (def o (get-this-field center))
      (block
        (def $sr_$this_0 (-:double (get-field var(p).x) (get-field var(o).x)))
        (def $sr_$this_1 (-:double (get-field var(p).y) (get-field var(o).y)))
        (def $sr_$this_2 (-:double (get-field var(p).z) (get-field var(o).z)))))
    (def k (get-this-field invRadius))
    (record-new Vec3 (*:double var($sr_$this_0) var(k)) (*:double var($sr_$this_1) var(k)) (*:double var($sr_$this_2) var(k))))
```

## Field-receiver classRef forwarding unwraps local $this alias

```babble
def sample = fn (l: Light, p: Vec3, k: double): Vec3 -> ( l.delta(p, k) )
def d = sample(Light(Vec3(5.0, 7.0, 9.0)), Vec3(1.0, 3.0, 5.0), 0.5)
assert(d.x == 2.0 and d.y == 2.0 and d.z == 2.0)
```

```hir
;; hir -O0 fn=Light.delta
fn Light.delta (p:obj, k:double) -> obj {nothrow unique}
  (call-method (call-method (get-this-field q).minus var(p)).times var(k))
```

```hir
;; hir -O1,-O2 fn=Light.delta
fn Light.delta (p:obj, k:double) -> obj {nothrow unique}
  (block
    (block
      (def $this (get-this-field q))
      (block
        (def $sr_$this_0 (-:double (get-field var($this).x) (get-field var(p).x)))
        (def $sr_$this_1 (-:double (get-field var($this).y) (get-field var(p).y)))
        (def $sr_$this_2 (-:double (get-field var($this).z) (get-field var(p).z)))))
    (record-new Vec3 (*:double var($sr_$this_0) var(k)) (*:double var($sr_$this_1) var(k)) (*:double var($sr_$this_2) var(k))))
```

## Multi-hop VarRead and block classRef forwarding into escaping RecordNew

```babble
def chain = fn (p: Vec3, k: double): Vec3 -> (
    def a = p
    def b = (def c = a.times(2.0); c)
    b.times(k)
)
def res = chain(Vec3(1.0, -2.0, 3.0), 0.5)
assert(res == Vec3(1.0, -2.0, 3.0))
```

```hir
;; hir -O0 fn=chain
fn chain (p:obj, k:double) -> obj {nothrow unique}
  (def a var(p))
  (def b
    (block
      (def c (call-method var(a).times 2.0:double))
      var(c)))
  (call-method var(b).times var(k))
```

```hir
;; hir -O1 fn=chain
fn chain (p:obj, k:double) -> obj {nothrow unique}
  (def a var(p))
  (block
    (block
      (def $sr_c_0 (*:double (get-field var(a).x) 2.0:double))
      (def $sr_c_1 (*:double (get-field var(a).y) 2.0:double))
      (def $sr_c_2 (*:double (get-field var(a).z) 2.0:double)))
    (block
      (def $sr_b_0 var($sr_c_0))
      (def $sr_b_1 var($sr_c_1))
      (def $sr_b_2 var($sr_c_2))))
  (record-new Vec3 (*:double var($sr_b_0) var(k)) (*:double var($sr_b_1) var(k)) (*:double var($sr_b_2) var(k)))
```

```hir
;; hir -O2 fn=chain
fn chain (p:obj, k:double) -> obj {nothrow unique}
  (block
    (block
      (def $sr_c_0 (*:double (get-field var(p).x) 2.0:double))
      (def $sr_c_1 (*:double (get-field var(p).y) 2.0:double))
      (def $sr_c_2 (*:double (get-field var(p).z) 2.0:double)))
    (block
      (def $sr_b_0 var($sr_c_0))
      (def $sr_b_1 var($sr_c_1))
      (def $sr_b_2 var($sr_c_2))))
  (record-new Vec3 (*:double var($sr_b_0) var(k)) (*:double var($sr_b_1) var(k)) (*:double var($sr_b_2) var(k)))
```

## Side-effecting receiver does not duplicate effects when forwarding

```babble
var calls = 0
def nextVec = fn io (x: double): Vec3 -> ( calls += 1; Vec3(x, x + 1.0, x + 2.0) )
def calc = fn io (x: double): Vec3 -> ( (nextVec(x) - Vec3(1.0, 1.0, 1.0)) * 2.0 )
def v = calc(3.0)
assert(calls == 1 and v == Vec3(4.0, 6.0, 8.0))
```

```hir
;; hir -O0 fn=calc
fn calc (x:double) -> obj {io}
  (call-method (call-method (call-fn nextVec var(x)).minus (record-new Vec3 1.0:double 1.0:double 1.0:double)).times 2.0:double)
```

```hir
;; hir -O1 fn=calc
fn calc (x:double) -> obj {io}
  (block
    (def $this#1
      (block
        (def $this#2 (call-fn nextVec var(x)))
        (block
          name(Vec3)
          (def $sr_o_0 1.0:double)
          (def $sr_o_1 1.0:double)
          (def $sr_o_2 1.0:double))
        (record-new Vec3 (-:double (get-field var($this#2).x) var($sr_o_0)) (-:double (get-field var($this#2).y) var($sr_o_1)) (-:double (get-field var($this#2).z) var($sr_o_2)))))
    (record-new Vec3 (*:double (get-field var($this#1).x) 2.0:double) (*:double (get-field var($this#1).y) 2.0:double) (*:double (get-field var($this#1).z) 2.0:double)))
```

```hir
;; hir -O2 fn=calc
fn calc (x:double) -> obj {io}
  (block
    (def $this#1
      (block
        (def $this#2 (call-fn nextVec var(x)))
        (block
          name(Vec3)
          (def $sr_o_2 1.0:double))
        (record-new Vec3 (-:double (get-field var($this#2).x) 1.0:double) (-:double (get-field var($this#2).y) 1.0:double) (-:double (get-field var($this#2).z) 1.0:double))))
    (record-new Vec3 (*:double (get-field var($this#1).x) 2.0:double) (*:double (get-field var($this#1).y) 2.0:double) (*:double (get-field var($this#1).z) 2.0:double)))
```

## Runtime as casts and Java Object boundary checks remain enforced

```babble
def bad = fn (raw: any?): Vec3 -> ( raw as Vec3 )
assert(try ( bad("not-a-vec"); false ) catch _ ( true ))
assert(try ( bad(Demo.first(list("oops"))); false ) catch _ ( true ))
```

```hir
;; hir -O0,-O1,-O2 fn=bad
fn bad (raw:obj) -> obj {pure unique}
  (as var(raw) babble|Vec3|vec3_p1.ba#Vec3)
```

## Reassigned var union widening preserves runtime values

```babble
def pick = fn (flag: bool): double -> (
    var x: Vec3 | double = Vec3(2.0, 3.0, 4.0)
    if flag then ( x = 9.0 )
    match x
        case is Vec3(def v, _, _) then (v)
        case def d: double then (d)
)
assert(pick(false) == 2.0 and pick(true) == 9.0)
```

```hir
;; hir -O0 fn=pick
fn pick (flag:bool) -> double {nothrow unique}
  (def x (record-new Vec3 2.0:double 3.0:double 4.0:double))
  (if var(flag) (box (block (set x (box 9.0:double)))))
  (match var(x)
    (case (record-pat Vec3 x=(bind v) y=_ z=_) (block var(v)))
    (case (bind d (is double)) (block var(d))))
```

```hir
;; hir -O1,-O2 fn=pick
fn pick (flag:bool) -> double {nothrow unique}
  (def x (record-new Vec3 2.0:double 3.0:double 4.0:double))
  (if var(flag) (box (set x (box 9.0:double))))
  (match var(x)
    (case (record-pat Vec3 x=(bind v) y=_ z=_) var(v))
    (case (bind d (is double)) var(d)))
```
