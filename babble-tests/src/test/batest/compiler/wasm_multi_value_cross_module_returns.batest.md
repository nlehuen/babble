# Cross-module WebAssembly 3.0 multi-value unboxed `fastRecord` returns (`BIP068`)

Covers cross-module `$r0` companions for exported top-level functions, exported class static methods (including `this` references inside static blocks), exported record/class `this`-methods, and cross-module interface implementors and default methods.

```skip
interpreter-lean: virtual modules
```

```babble
;; babble module=mv_lib.ba large="exports record, static/instance methods, top-level fn, and interface/implementors for cross-module $r0"
export def Vec3m = record (x: double, y: double, z: double) (
    def shift = fn (d: double): Vec3m -> (
        var rx = this.x; var ry = this.y; var rz = this.z
        for i in 0..<4 then ( rx += d + (i as double); ry += d * 1.1 + rx * 0.1; rz += d * 1.2 + ry * 0.1 )
        Vec3m(rx, ry, rz)
    )
) static (
    def step = fn (a: double): Vec3m -> ( Vec3m(a, a + 1.0, a + 2.0) )
    def make = fn (a: double): Vec3m -> (
        def p = this.step(a)
        var rx = p.x; var ry = p.y; var rz = p.z
        for i in 0..<4 then ( rx += (i as double) + ry * 0.1; ry += 0.5 + rz * 0.1; rz += 0.5 + rx * 0.1 )
        Vec3m(rx, ry, rz)
    )
)
export def makeTop = fn (a: double): Vec3m -> (
    var rx = a; var ry = a * 2.0; var rz = a * 3.0
    for i in 0..<4 then ( rx += (i as double) * 0.5; ry += rx * 0.1; rz += ry * 0.1 )
    Vec3m(rx, ry, rz)
)
export def XSampler = interface (
    def sample = fn (t: double): Vec3m -> (
        var s = t; for i in 0..<4 then ( s += i as double )
        Vec3m(s, s + 1.0, s + 2.0)
    )
)
export def XImpl = class (def k: double) implements XSampler (
    def sample = fn (t: double): Vec3m -> (
        var s = t * this.k; for i in 0..<4 then ( s += i as double )
        Vec3m(s, s * 2.0, s * 3.0)
    )
)
export def XDef = class () implements XSampler ()
```

## Exported function, static method with `this`, and instance `this`-method

```babble
def mv = import("mv_lib.ba")
def runXMod = fn (a: double): double -> (
    def v1 = mv.makeTop(a)
    def v2 = mv.Vec3m.make(v1.x)
    def v3 = mv.Vec3m(v2.x, v2.y, v2.z).shift(1.0)
    v1.y + v2.z + v3.x + v3.y + v3.z
)
assert(runXMod(2.0) > 50.0)
```

```wat
;; wat -O1 check fn=makeTop_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

```wat
;; wat -O1 check fn=make_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

```wat
;; wat -O1 check fn=shift_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

```hir
;; hir -O0 fn=runXMod
fn runXMod (a:double) -> double {pure unique}
  (def v1 (call-fn mv_lib.ba#makeTop var(a)))
  (def v2 (call-static (export name(mv).Vec3m).make mv_lib.ba#Vec3m.make (get-field var(v1).x)))
  (def v3 (call-method (record-new Vec3m (get-field var(v2).x) (get-field var(v2).y) (get-field var(v2).z)).shift 1.0:double))
  (+:double (+:double (+:double (+:double (get-field var(v1).y) (get-field var(v2).z)) (get-field var(v3).x)) (get-field var(v3).y)) (get-field var(v3).z))
```

```hir
;; hir -O1 fn=runXMod
fn runXMod (a:double) -> double {pure unique}
  (block
    (def rx var(a))
    (def ry (*:double var(a) 2.0:double))
    (def rz (*:double var(a) 3.0:double))
    (for-range i ..< 0:int 4:int
      (block
        (set rx += (*:double (as var(i) double|double|) 0.5:double))
        (set ry += (*:double var(rx) 0.1:double))
        (set rz += (*:double var(ry) 0.1:double))))
    (block
      (def $sr_v1_0 var(rx))
      (def $sr_v1_1 var(ry))
      (def $sr_v1_2 var(rz))))
  (def v2 (call-static (export name(mv).Vec3m).make mv_lib.ba#Vec3m.make var($sr_v1_0)))
  (def v3 (call-method (record-new Vec3m (get-field var(v2).x) (get-field var(v2).y) (get-field var(v2).z)).shift 1.0:double))
  (+:double (+:double (+:double (+:double var($sr_v1_1) (get-field var(v2).z)) (get-field var(v3).x)) (get-field var(v3).y)) (get-field var(v3).z))
```

```hir
;; hir -O2 fn=runXMod
fn runXMod (a:double) -> double {pure unique}
  (block
    (def rx var(a))
    (def ry (*:double var(a) 2.0:double))
    (def rz (*:double var(a) 3.0:double))
    (for-range i ..< 0:int 4:int
      (block
        (set rx += (*:double (as var(i) double|double|) 0.5:double))
        (set ry += (*:double var(rx) 0.1:double))
        (set rz += (*:double var(ry) 0.1:double))))
    (block
      (def $sr_v1_0 var(rx))
      (def $sr_v1_1 var(ry))
      (def $sr_v1_2 var(rz))))
  (block
    (def $cse0 (export name(mv).Vec3m))
    (def v2 (call-static var($cse0).make mv_lib.ba#Vec3m.make var($sr_v1_0)))
    (def $cse1 (get-field var(v2).z))
    (def v3 (call-method (record-new Vec3m (get-field var(v2).x) (get-field var(v2).y) var($cse1)).shift 1.0:double))
    (+:double (+:double (+:double (+:double var($sr_v1_1) var($cse1)) (get-field var(v3).x)) (get-field var(v3).y)) (get-field var(v3).z)))
```

## Cross-module interface implementor and default method

```babble
def mv = import("mv_lib.ba")
def evalX = fn (s: mv.XSampler, t: double): double -> ( def v = s.sample(t); v.x + v.y + v.z )
assert(evalX(mv.XImpl(2.0), 1.0) == 48.0)
assert(evalX(mv.XDef(), 1.0) == 24.0)
```

```wat
;; wat -O1 check fn=sample_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

```hir
;; hir -O0 fn=evalX
fn evalX (s:obj, t:double) -> double {pure unique}
  (def v (call-iface var(s).sample var(t)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O1 fn=evalX
fn evalX (s:obj, t:double) -> double {pure unique}
  (def v (call-iface var(s).sample var(t)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O2 fn=evalX
fn evalX (s:obj, t:double) -> double {pure unique}
  (def v (call-iface var(s).sample var(t)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

## Cross-module identity preservation (`same`)

```babble
def mv = import("mv_lib.ba")
def checkId = fn (): bool -> (
    def a = mv.makeTop(1.0)
    def b = mv.makeTop(1.0)
    same(a, b) and (a == b)
)
assert(checkId())
```

```hir
;; hir -O0 fn=checkId
fn checkId () -> bool {pure unique}
  (def a (call-fn mv_lib.ba#makeTop 1.0:double))
  (def b (call-fn mv_lib.ba#makeTop 1.0:double))
  (and (call name(same) var(a) var(b)) (==:bool var(a) var(b)))
```

```hir
;; hir -O1 fn=checkId
fn checkId () -> bool {pure unique}
  (def a
    (block
      (def rx#1 1.0:double)
      (def ry#1 2.0:double)
      (def rz#1 3.0:double)
      (for-range i#1 ..< 0:int 4:int
        (block
          (set rx#1 += (*:double (as var(i#1) double|double|) 0.5:double))
          (set ry#1 += (*:double var(rx#1) 0.1:double))
          (set rz#1 += (*:double var(ry#1) 0.1:double))))
      (record-new Vec3m var(rx#1) var(ry#1) var(rz#1))))
  (def b
    (block
      (def rx#2 1.0:double)
      (def ry#2 2.0:double)
      (def rz#2 3.0:double)
      (for-range i#2 ..< 0:int 4:int
        (block
          (set rx#2 += (*:double (as var(i#2) double|double|) 0.5:double))
          (set ry#2 += (*:double var(rx#2) 0.1:double))
          (set rz#2 += (*:double var(ry#2) 0.1:double))))
      (record-new Vec3m var(rx#2) var(ry#2) var(rz#2))))
  (and (call name(same) var(a) var(b)) (==:bool var(a) var(b)))
```

```hir
;; hir -O2 fn=checkId
fn checkId () -> bool {pure unique}
  (block
    (def a
      (block
        (def rx#1 1.0:double)
        (def ry#1 2.0:double)
        (def rz#1 3.0:double)
        (for-range i#1 ..< 0:int 4:int
          (block
            (set rx#1 += (*:double (as var(i#1) double|double|) 0.5:double))
            (set ry#1 += (*:double var(rx#1) 0.1:double))
            (set rz#1 += (*:double var(ry#1) 0.1:double))))
        (record-new Vec3m var(rx#1) var(ry#1) var(rz#1))))
    (def b
      (block
        (def rx#2 1.0:double)
        (def ry#2 2.0:double)
        (def rz#2 3.0:double)
        (for-range i#2 ..< 0:int 4:int
          (block
            (set rx#2 += (*:double (as var(i#2) double|double|) 0.5:double))
            (set ry#2 += (*:double var(rx#2) 0.1:double))
            (set rz#2 += (*:double var(ry#2) 0.1:double))))
        (record-new Vec3m var(rx#2) var(ry#2) var(rz#2)))))
  (and (call name(same) var(a) var(b)) (==:bool var(a) var(b)))
```
