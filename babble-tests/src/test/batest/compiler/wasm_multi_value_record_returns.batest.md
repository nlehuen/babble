# WebAssembly 3.0 multi-value unboxed `fastRecord` returns (`BIP068`)

Covers Wasm-only `$r0` multi-value return companions for functions, static methods, class/record `this`-methods, and interface slots (`BIP068-P1`, `BIP068-P2`), caller-side SROA and `RecordBetaReducer` unpacking, identity/eligibility guards (`same`, nullable `Vec3?`, `SelfTailCall`, `try`), `$unboxed` + `$r0` composition, mixed primitive fields, and adversarial `BIP032` parity cases.

```babble
;; babble preamble
def Vec3 = record (x: double, y: double, z: double) ()
```

## Multi-value `(result f64 f64 f64)` with zero `struct.new` on hot path

```babble
;; skip interpreter-lean: unsupported: 'as'
def computeVec = fn (a: double, b: double): Vec3 -> (
    var x = a; var y = b; var z = a + b
    for _ in 0..<4 then ( x = x * 1.1 + y * 0.1; y = y * 1.1 + z * 0.1; z = z * 1.1 + x * 0.05 )
    Vec3(x, y, z)
)
def hotCaller = fn (n: int): double -> (
    var s = 0.0
    for i in 0..<n then ( def v = computeVec(i as double, 1.0); s += v.x + v.y + v.z )
    s
)
assert(hotCaller(5) > 50.0)
```

```hir
;; hir -O0 fn=hotCaller
fn hotCaller (n:int) -> double {pure unique}
  (def s 0.0:double)
  (for-range i ..< 0:int var(n)
    (block
      (def v (call-fn computeVec (as var(i) double|double|) 1.0:double))
      (set s += (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z)))))
  var(s)
```

```hir
;; hir -O1 fn=hotCaller
fn hotCaller (n:int) -> double {pure unique}
  (def s 0.0:double)
  (for-range i ..< 0:int var(n)
    (block
      (def v (call-fn computeVec (as var(i) double|double|) 1.0:double))
      (set s += (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z)))))
  var(s)
```

```hir
;; hir -O2 fn=hotCaller
fn hotCaller (n:int) -> double {pure unique}
  (def s 0.0:double)
  (for-range i ..< 0:int var(n)
    (block
      (def v (call-fn computeVec (as var(i) double|double|) 1.0:double))
      (set s += (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z)))))
  var(s)
```

```wat
;; wat -O1 check fn=computeVec_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

```wat
;; wat -O1 check fn=hotCaller
contains computeVec_r0
!contains struct.new
```

## Chained `$r0` calls and direct projection beta-reduction

```babble
;; babble large="two non-inlined callees plus chained caller and direct projection"
;; skip interpreter-lean: unsupported: 'as'
def leaf = fn (a: double): Vec3 -> (
    var x = a; var y = a + 1.0; var z = a + 2.0
    for i in 0..<4 then ( x = x + (i as double) * 0.5 + y * 0.1; y = y + x * 0.1 + z * 0.05; z = z + y * 0.1 )
    Vec3(x, y, z)
)
def chain = fn (a: double): Vec3 -> (
    var s = 1.0; var t = a
    for i in 0..<3 then ( s = s + (i as double) * 0.5; t = t * 1.1 + s * 0.25 )
    def b = leaf(t)
    Vec3(b.x + 1.0, b.y + 2.0, b.z + 3.0)
)
def useChain = fn (a: double): double -> (
    def p = chain(a)
    p.x + p.y + p.z + leaf(a).y
)
assert(useChain(1.0) > 20.0)
```

```hir
;; hir -O0 fn=useChain
fn useChain (a:double) -> double {pure unique}
  (def p (call-fn chain var(a)))
  (+:double (+:double (+:double (get-field var(p).x) (get-field var(p).y)) (get-field var(p).z)) (get-field (call-fn leaf var(a)).y))
```

```hir
;; hir -O1 fn=useChain
fn useChain (a:double) -> double {pure unique}
  (def p (call-fn chain var(a)))
  (+:double (+:double (+:double (get-field var(p).x) (get-field var(p).y)) (get-field var(p).z)) (get-field (call-fn leaf var(a)).y))
```

```hir
;; hir -O2 fn=useChain
fn useChain (a:double) -> double {pure unique}
  (def p (call-fn chain var(a)))
  (+:double (+:double (+:double (get-field var(p).x) (get-field var(p).y)) (get-field var(p).z)) (get-field (call-fn leaf var(a)).y))
```

```wat
;; wat -O1 check fn=chain_r0
contains (result f64) (result f64) (result f64)
contains leaf_r0
!contains struct.new
```

```wat
;; wat -O1 check fn=useChain
contains chain_r0
contains leaf_r0
!contains struct.new
```

## `If`-joined returns and early `return`

```babble
;; babble large="non-inlined callee with early return and if/else join plus 3-way caller"
;; skip interpreter-lean: unsupported: 'as'
def branchVec = fn (flag: bool, k: double): Vec3 -> (
    var t = k
    for i in 0..<3 then ( t = t + (i as double) + 1.0 )
    if flag then ( return Vec3(t, t * 2.0, t * 3.0) )
    if k > 0.0 then ( Vec3(t + 1.0, t + 2.0, t + 3.0) ) else ( Vec3(-t, -t, -t) )
)
def runB = fn (): double -> (
    def a = branchVec(true, 1.0); def b = branchVec(false, 2.0); def c = branchVec(false, -1.0)
    a.x + a.y + a.z + b.x + b.y + b.z + c.x + c.y + c.z
)
assert(runB() == 57.0)
```

```hir
;; hir -O0 fn=runB
fn runB () -> double {pure unique}
  (def a (call-fn branchVec true:bool 1.0:double))
  (def b (call-fn branchVec false:bool 2.0:double))
  (def c (call-fn branchVec false:bool -1.0:double))
  (+:double (+:double (+:double (+:double (+:double (+:double (+:double (+:double (get-field var(a).x) (get-field var(a).y)) (get-field var(a).z)) (get-field var(b).x)) (get-field var(b).y)) (get-field var(b).z)) (get-field var(c).x)) (get-field var(c).y)) (get-field var(c).z))
```

```hir
;; hir -O1 fn=runB
fn runB () -> double {pure unique}
  (def a (call-fn branchVec true:bool 1.0:double))
  (def b (call-fn branchVec false:bool 2.0:double))
  (def c (call-fn branchVec false:bool -1.0:double))
  (+:double (+:double (+:double (+:double (+:double (+:double (+:double (+:double (get-field var(a).x) (get-field var(a).y)) (get-field var(a).z)) (get-field var(b).x)) (get-field var(b).y)) (get-field var(b).z)) (get-field var(c).x)) (get-field var(c).y)) (get-field var(c).z))
```

```hir
;; hir -O2 fn=runB
fn runB () -> double {pure unique}
  (def a (call-fn branchVec true:bool 1.0:double))
  (def b (call-fn branchVec false:bool 2.0:double))
  (def c (call-fn branchVec false:bool -1.0:double))
  (+:double (+:double (+:double (+:double (+:double (+:double (+:double (+:double (get-field var(a).x) (get-field var(a).y)) (get-field var(a).z)) (get-field var(b).x)) (get-field var(b).y)) (get-field var(b).z)) (get-field var(c).x)) (get-field var(c).y)) (get-field var(c).z))
```

```wat
;; wat -O1 check fn=branchVec_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

## Shared-record return and `same(f(), f())` identity preservation

```babble
;; babble large="tests shared-record return identity and fresh same(f(), f()) non-rewrite"
;; skip interpreter-lean: unsupported: 'as'
def sh = Vec3(7.0, 8.0, 9.0)
def getShared = fn (n: int): Vec3 -> (
    var s = 0; for i in 0..<n then ( s += i + 1 )
    if s < 0 then ( Vec3(0.0, 0.0, 0.0) ) else ( sh )
)
def fresh = fn (k: double): Vec3 -> (
    var t = k; for i in 0..<4 then ( t += i as double )
    Vec3(t, t + 1.0, t + 2.0)
)
def checkId = fn (): bool -> (
    def a = fresh(1.0); def b = fresh(1.0)
    same(a, b) and same(fresh(2.0), fresh(2.0)) and same(getShared(3), sh)
)
assert(checkId())
```

```hir
;; hir -O0 fn=checkId
fn checkId () -> bool {pure unique}
  (def a (call-fn fresh 1.0:double))
  (def b (call-fn fresh 1.0:double))
  (and (and (call name(same) var(a) var(b)) (call name(same) (call-fn fresh 2.0:double) (call-fn fresh 2.0:double))) (call name(same) (call-fn getShared 3:int) name(sh)))
```

```hir
;; hir -O1 fn=checkId
fn checkId () -> bool {pure unique}
  (def a
    (block
      (def t#1 1.0:double)
      (for-range i#1 ..< 0:int 4:int
        (block
          (set t#1 += (as var(i#1) double|double|))))
      (record-new Vec3 var(t#1) (+:double var(t#1) 1.0:double) (+:double var(t#1) 2.0:double))))
  (def b
    (block
      (def t#2 1.0:double)
      (for-range i#2 ..< 0:int 4:int
        (block
          (set t#2 += (as var(i#2) double|double|))))
      (record-new Vec3 var(t#2) (+:double var(t#2) 1.0:double) (+:double var(t#2) 2.0:double))))
  (and (and (call name(same) var(a) var(b)) (block
        (def $try0 name(same))
        (def $try1
          (block
            (def t#3 2.0:double)
            (for-range i#3 ..< 0:int 4:int
              (block
                (set t#3 += (as var(i#3) double|double|))))
            (record-new Vec3 var(t#3) (+:double var(t#3) 1.0:double) (+:double var(t#3) 2.0:double))))
        (call var($try0) var($try1) (call-fn fresh 2.0:double)))) (block
      (def $try2 name(same))
      (def $try3
        (block
          (def s 0:int)
          (for-range i#4 ..< 0:int 3:int
            (block
              (set s += (+:int var(i#4) 1:int))))
          (if (<:bool var(s) 0:int) (record-new Vec3 0.0:double 0.0:double 0.0:double) name(sh))))
      (call var($try2) var($try3) name(sh))))
```

```hir
;; hir -O2 fn=checkId
fn checkId () -> bool {pure unique}
  (def a
    (block
      (def t#1 1.0:double)
      (for-range i#1 ..< 0:int 4:int
        (block
          (set t#1 += (as var(i#1) double|double|))))
      (record-new Vec3 var(t#1) (+:double var(t#1) 1.0:double) (+:double var(t#1) 2.0:double))))
  (def b
    (block
      (def t#2 1.0:double)
      (for-range i#2 ..< 0:int 4:int
        (block
          (set t#2 += (as var(i#2) double|double|))))
      (record-new Vec3 var(t#2) (+:double var(t#2) 1.0:double) (+:double var(t#2) 2.0:double))))
  (and (and (call name(same) var(a) var(b)) (block
        (def $try0 name(same))
        (def $try1
          (block
            (def t#3 2.0:double)
            (for-range i#3 ..< 0:int 4:int
              (block
                (set t#3 += (as var(i#3) double|double|))))
            (record-new Vec3 var(t#3) (+:double var(t#3) 1.0:double) (+:double var(t#3) 2.0:double))))
        (call var($try0) var($try1) (call-fn fresh 2.0:double)))) (block
      (def $try2 name(same))
      (def $try3
        (block
          (def s 0:int)
          (for-range i#4 ..< 0:int 3:int
            (block
              (set s += (+:int var(i#4) 1:int))))
          (if (<:bool var(s) 0:int) (record-new Vec3 0.0:double 0.0:double 0.0:double) name(sh))))
      (call var($try2) var($try3) name(sh))))
```

```wat
;; wat -O1 check fn=checkId
!contains fresh_r0
```

## Disqualified: nullable `Vec3?`, `SelfTailCall`, and `try`

```babble
;; babble large="tests 3 disqualified return patterns: nullable, SelfTailCall, and try"
;; skip interpreter-lean: unsupported: 'as'
def maybeV = fn (f: bool, k: double): Vec3? -> (
    var t = k; for i in 0..<4 then ( t += i as double )
    if f then ( Vec3(t, 1.0, 2.0) ) else ( null )
)
def tailV = fn (n: int, a: double): Vec3 -> (
    if n <= 0 then ( Vec3(a, 1.0, 2.0) ) else ( recurse(n - 1, a + 1.0) )
)
def tryV = fn volatile (k: double): Vec3 -> (
    var t = k; for i in 0..<4 then ( t += i as double )
    try ( if k < 0.0 then ( assert(false) ); Vec3(t, 1.0, 2.0) ) catch _ then ( Vec3(0.0, 0.0, 0.0) )
)
def runDisq = fn volatile (): double -> (
    def m = maybeV(true, 1.0); def t = tailV(5, 0.0); def r = tryV(2.0)
    (if m != null then ( m.x ) else ( 0.0 )) + t.x + r.x
)
assert(runDisq() == 20.0)
```

```hir
;; hir -O0 fn=runDisq
fn runDisq () -> double {volatile unique}
  (def m (call-fn maybeV true:bool 1.0:double))
  (def t (call-fn tailV 5:int 0.0:double))
  (def r (call-fn tryV 2.0:double))
  (+:double (+:double (if (<>:bool var(m) null) (block (get-field (narrow.nonnull var(m)).x)) (block 0.0:double)) (get-field var(t).x)) (get-field var(r).x))
```

```hir
;; hir -O1 fn=runDisq
fn runDisq () -> double {volatile unique}
  (def m
    (block
      (def t#2 1.0:double)
      (for-range i ..< 0:int 4:int
        (block
          (set t#2 += (as var(i) double|double|))))
      (record-new Vec3 var(t#2) 1.0:double 2.0:double)))
  (def t#1 (call-fn tailV 5:int 0.0:double))
  (def r (call-fn tryV 2.0:double))
  (+:double (+:double (if (<>:bool var(m) null) (get-field (narrow.nonnull var(m)).x) 0.0:double) (get-field var(t#1).x)) (get-field var(r).x))
```

```hir
;; hir -O2 fn=runDisq
fn runDisq () -> double {volatile unique}
  (def m
    (block
      (def t#2 1.0:double)
      (for-range i ..< 0:int 4:int
        (block
          (set t#2 += (as var(i) double|double|))))
      (record-new Vec3 var(t#2) 1.0:double 2.0:double)))
  (def t#1 (call-fn tailV 5:int 0.0:double))
  (def r (call-fn tryV 2.0:double))
  (+:double (+:double (if (<>:bool var(m) null) (get-field (narrow.nonnull var(m)).x) 0.0:double) (get-field var(t#1).x)) (get-field var(r).x))
```

```wat
;; wat -O1 check fn=runDisq
!contains maybeV_r0
!contains tailV_r0
!contains tryV_r0
```

## Recursion (`SelfRecurseCall`)

```babble
;; skip interpreter-lean: unsupported: 'as'
def recSum = fn (n: int): Vec3 -> (
    if n <= 0 then (
        Vec3(0.0, 0.0, 0.0)
    ) else (
        def p = recurse(n - 1)
        Vec3(p.x + (n as double), p.y + 1.0, p.z + 2.0)
    )
)
def runRec = fn (n: int): double -> ( def r = recSum(n); r.x + r.y + r.z )
assert(runRec(6) == 39.0)
assert(recSum(6) == Vec3(21.0, 6.0, 12.0))
```

```hir
;; hir -O0 fn=runRec
fn runRec (n:int) -> double {pure unique}
  (def r (call-fn recSum var(n)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```hir
;; hir -O1 fn=runRec
fn runRec (n:int) -> double {pure unique}
  (def r (call-fn recSum var(n)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```hir
;; hir -O2 fn=runRec
fn runRec (n:int) -> double {pure unique}
  (def r (call-fn recSum var(n)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```wat
;; wat -O1 check fn=recSum_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

## `$unboxed` borrow parameter + `$r0` return combo

```babble
;; skip interpreter-lean: unsupported: 'as'
def scaleBorrow = fn (v: Vec3, s: double): Vec3 -> (
    var rx = v.x; var ry = v.y; var rz = v.z
    for i in 0..<4 then ( rx = rx * s + (i as double); ry = ry * s + 0.5; rz = rz * s - 0.5 )
    Vec3(rx, ry, rz)
)
def runBorrow = fn (): double -> (
    def t = scaleBorrow(Vec3(1.0, 2.0, 3.0), 2.0)
    t.x + t.y + t.z
)
assert(runBorrow() == 107.0)
```

```hir
;; hir -O0 fn=runBorrow
fn runBorrow () -> double {pure unique}
  (def t (call-fn scaleBorrow (record-new Vec3 1.0:double 2.0:double 3.0:double) 2.0:double))
  (+:double (+:double (get-field var(t).x) (get-field var(t).y)) (get-field var(t).z))
```

```hir
;; hir -O1 fn=runBorrow
fn runBorrow () -> double {pure unique}
  (block
    (def rx 1.0:double)
    (def ry 2.0:double)
    (def rz 3.0:double)
    (for-range i ..< 0:int 4:int
      (block
        (set rx (+:double (*:double var(rx) 2.0:double) (as var(i) double|double|)))
        (set ry (+:double (*:double var(ry) 2.0:double) 0.5:double))
        (set rz (-:double (*:double var(rz) 2.0:double) 0.5:double))))
    (block
      (def $sr_t_0 var(rx))
      (def $sr_t_1 var(ry))
      (def $sr_t_2 var(rz))))
  (+:double (+:double var($sr_t_0) var($sr_t_1)) var($sr_t_2))
```

```hir
;; hir -O2 fn=runBorrow
fn runBorrow () -> double {pure unique}
  (block
    (def rx 1.0:double)
    (def ry 2.0:double)
    (def rz 3.0:double)
    (for-range i ..< 0:int 4:int
      (block
        (set rx (+:double (*:double var(rx) 2.0:double) (as var(i) double|double|)))
        (set ry (+:double (*:double var(ry) 2.0:double) 0.5:double))
        (set rz (-:double (*:double var(rz) 2.0:double) 0.5:double))))
    (block
      (def $sr_t_0 var(rx))
      (def $sr_t_1 var(ry))
      (def $sr_t_2 var(rz))))
  (+:double (+:double var($sr_t_0) var($sr_t_1)) var($sr_t_2))
```

```wat
;; wat -O1 check fn=scaleBorrow_unboxed_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

## Mixed `int`/`long`/`double`/`bool` fields

```babble
;; babble large="4-field mixed primitive record with non-inlined loop callee"
;; skip interpreter-lean: unsupported: 'as'
def Mixed = record (a: int, b: long, c: double, d: bool) ()
def makeMixed = fn (n: int): Mixed -> (
    var iv = n; var lv = (n as long) * 10L; var dv = (n as double) * 0.5
    for i in 0..<4 then ( iv = iv + i; lv = lv + (i as long) * 3L; dv = dv + (i as double) * 0.25 )
    Mixed(iv, lv, dv, iv mod 2 == 0)
)
def runMixed = fn (): long -> (
    def m = makeMixed(5)
    (m.a as long) + m.b + long(m.c) + (if m.d then ( 1L ) else ( 0L ))
)
assert(runMixed() == 83L)
```

```hir
;; hir -O0 fn=runMixed
fn runMixed () -> long {pure unique}
  (def m (call-fn makeMixed 5:int))
  (+:long (+:long (+:long (as (get-field var(m).a) long|long|) (get-field var(m).b)) (convert.checked[long] (get-field var(m).c))) (if (get-field var(m).d) (block 1:long) (block 0:long)))
```

```hir
;; hir -O1 fn=runMixed
fn runMixed () -> long {pure unique}
  (def m (call-fn makeMixed 5:int))
  (+:long (+:long (+:long (as (get-field var(m).a) long|long|) (get-field var(m).b)) (convert.checked[long] (get-field var(m).c))) (if (get-field var(m).d) 1:long 0:long))
```

```hir
;; hir -O2 fn=runMixed
fn runMixed () -> long {pure unique}
  (def m (call-fn makeMixed 5:int))
  (+:long (+:long (+:long (as (get-field var(m).a) long|long|) (get-field var(m).b)) (convert.checked[long] (get-field var(m).c))) (if (get-field var(m).d) 1:long 0:long))
```

```wat
;; wat -O1 check fn=makeMixed_r0
contains (result i32) (result i64) (result f64) (result i32)
!contains struct.new
```

## Class/record `this`-methods and static methods

```babble
;; babble large="tests both static method and instance this-method $r0 companions"
;; skip interpreter-lean: unsupported: 'as'
def Pt3 = record (x: double, y: double, z: double) (
    def shift = fn (d: double): Pt3 -> (
        var rx = this.x; var ry = this.y; var rz = this.z
        for i in 0..<4 then ( rx += d + (i as double); ry += d * 1.1 + rx * 0.1; rz += d * 1.2 + ry * 0.1 )
        Pt3(rx, ry, rz)
    )
) static (
    def make = fn (a: double): Pt3 -> (
        var rx = a; var ry = a + 1.0; var rz = a + 2.0
        for i in 0..<4 then ( rx += (i as double) + ry * 0.1; ry += 0.5 + rz * 0.1; rz += 0.5 + rx * 0.1 )
        Pt3(rx, ry, rz)
    )
)
def runM = fn (): double -> (
    def a = Pt3.make(1.0)
    def b = Pt3(a.x, a.y, a.z).shift(2.0)
    b.x + b.y + b.z
)
assert(runM() > 50.0)
```

```hir
;; hir -O0 fn=runM
fn runM () -> double {pure unique}
  (def a (call-static name(Pt3).make make 1.0:double))
  (def b (call-method (record-new Pt3 (get-field var(a).x) (get-field var(a).y) (get-field var(a).z)).shift 2.0:double))
  (+:double (+:double (get-field var(b).x) (get-field var(b).y)) (get-field var(b).z))
```

```hir
;; hir -O1 fn=runM
fn runM () -> double {pure unique}
  (def a (call-static name(Pt3).make make 1.0:double))
  (def b (call-method (record-new Pt3 (get-field var(a).x) (get-field var(a).y) (get-field var(a).z)).shift 2.0:double))
  (+:double (+:double (get-field var(b).x) (get-field var(b).y)) (get-field var(b).z))
```

```hir
;; hir -O2 fn=runM
fn runM () -> double {pure unique}
  (def a (call-static name(Pt3).make make 1.0:double))
  (def b (call-method (record-new Pt3 (get-field var(a).x) (get-field var(a).y) (get-field var(a).z)).shift 2.0:double))
  (+:double (+:double (get-field var(b).x) (get-field var(b).y)) (get-field var(b).z))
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

## Interface `$r0` slots: exact implementor, optional-param thunk, and default method (`BIP068-P2`)

```babble
;; babble large="tests 3 interface implementors (exact, optional-param thunk, inherited default)"
;; skip interpreter-lean: unsupported: 'as'
def Sampler = interface (
    def sample = fn (t: double): Vec3 -> (
        var s = t; for i in 0..<4 then ( s = s + (i as double) )
        Vec3(s, s + 1.0, s + 2.0)
    )
)
def ExactS = class (def k: double) implements Sampler (
    def sample = fn (t: double): Vec3 -> (
        var s = t * this.k; for i in 0..<4 then ( s = s + (i as double) )
        Vec3(s, s * 2.0, s * 3.0)
    )
)
def OptS = class (def b: double) implements Sampler (
    def sample = fn (t: double, bonus: double = 10.0): Vec3 -> ( Vec3(this.b + t, bonus, this.b - t) )
)
def DefS = class () implements Sampler ()
def evalS = fn (s: Sampler, t: double): double -> ( def v = s.sample(t); v.x + v.y + v.z )
assert(evalS(ExactS(2.0), 1.0) == 48.0)
assert(evalS(OptS(5.0), 2.0) == 20.0)
assert(evalS(DefS(), 1.0) == 24.0)
```

```hir
;; hir -O0 fn=evalS
fn evalS (s:obj, t:double) -> double {pure unique}
  (def v (call-iface var(s).sample var(t)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O1 fn=evalS
fn evalS (s:obj, t:double) -> double {pure unique}
  (def v (call-iface var(s).sample var(t)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O2 fn=evalS
fn evalS (s:obj, t:double) -> double {pure unique}
  (def v (call-iface var(s).sample var(t)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```wat
;; wat -O1 check fn=sample_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

```wat
;; wat -O1 check fn=evalS
contains call_ref
!contains struct.new
```

## Adversarial `BIP032`: mid-companion throw, side-effect order, NaN / `-0.0`

```babble
;; babble large="adversarial BIP032 parity: exception, side-effect ordering, NaN and -0.0"
var log = ""
def boom = fn io (fail: bool, v: double): Vec3 -> (
    if fail then ( log = log + "boom;"; assert(false) )
    log = log + "ok;"; Vec3(v, v + 1.0, v + 2.0)
)
def side = fn io (tag: string, x: double): double -> ( log = log + tag + ";"; x )
def ord = fn io (a: double, b: double): Vec3 -> ( log = log + "body;"; Vec3(a, b, a + b) )
def flts = fn io (nz: double, nan: double): Vec3 -> ( Vec3(nz, nan, 6.0) )
def runAdv = fn io (): double -> (
    def o = ord(side("a", 1.0), side("b", 2.0))
    def sf = flts(-0.0, 0.0 / 0.0)
    assert(1.0 / sf.x < 0.0 and not (sf.y == 0.0) and not (sf.y < 0.0) and not (sf.y > 0.0) and sf.z == 6.0)
    var caught = false
    try ( def b = boom(true, 3.0); assert(b.x > 0.0) ) catch _ then ( caught = true )
    assert(caught)
    def g = boom(false, 1.0)
    o.x + o.y + o.z + g.x + g.y + g.z
)
assert(runAdv() == 12.0 and log == "a;b;body;boom;ok;")
```

```hir
;; hir -O0 fn=runAdv
fn runAdv () -> double {io}
  (def o (call-fn ord (call-fn side "a" 1.0:double) (call-fn side "b" 2.0:double)))
  (def sf (call-fn flts -0.0:double (/:double 0.0:double 0.0:double)))
  (call name(assert) (and (and (and (and (<:bool (/:double 1.0:double (get-field var(sf).x)) 0.0:double) (not (==:bool (get-field var(sf).y) 0.0:double))) (not (<:bool (get-field var(sf).y) 0.0:double))) (not (>:bool (get-field var(sf).y) 0.0:double))) (==:bool (get-field var(sf).z) 6.0:double)))
  (def caught false:bool)
  (try
    (block
      (def b (call-fn boom true:bool 3.0:double))
      (call name(assert) (>:bool (get-field var(b).x) 0.0:double)))
    (catch _
      (set caught true:bool)))
  (call name(assert) var(caught))
  (def g (call-fn boom false:bool 1.0:double))
  (+:double (+:double (+:double (+:double (+:double (get-field var(o).x) (get-field var(o).y)) (get-field var(o).z)) (get-field var(g).x)) (get-field var(g).y)) (get-field var(g).z))
```

```hir
;; hir -O1 fn=runAdv
fn runAdv () -> double {io}
  (def o (call-fn ord (call-fn side "a" 1.0:double) (call-fn side "b" 2.0:double)))
  (def sf (call-fn flts -0.0:double NaN:double))
  (call name(assert) (and (and (and (and (<>:bool (get-field var(sf).y) 0.0:double) (==:bool (get-field var(sf).z) 6.0:double)) (<:bool (/:double 1.0:double (get-field var(sf).x)) 0.0:double)) (not (<:bool (get-field var(sf).y) 0.0:double))) (not (>:bool (get-field var(sf).y) 0.0:double))))
  (def caught false:bool)
  (try
    (block
      (def b (call-fn boom true:bool 3.0:double))
      (call name(assert) (>:bool (get-field var(b).x) 0.0:double)))
    (catch _
      (set caught true:bool)))
  (call name(assert) var(caught))
  (def g (call-fn boom false:bool 1.0:double))
  (+:double (+:double (+:double (+:double (+:double (get-field var(o).x) (get-field var(o).y)) (get-field var(o).z)) (get-field var(g).x)) (get-field var(g).y)) (get-field var(g).z))
```

```hir
;; hir -O2 fn=runAdv
fn runAdv () -> double {io}
  (def o (call-fn ord (call-fn side "a" 1.0:double) (call-fn side "b" 2.0:double)))
  (def sf (call-fn flts -0.0:double NaN:double))
  (block
    (def $cse0 (get-field var(sf).y))
    (call name(assert) (and (and (and (and (<>:bool var($cse0) 0.0:double) (not (<:bool var($cse0) 0.0:double))) (not (>:bool var($cse0) 0.0:double))) (==:bool (get-field var(sf).z) 6.0:double)) (<:bool (/:double 1.0:double (get-field var(sf).x)) 0.0:double))))
  (def caught false:bool)
  (try
    (block
      (def b (call-fn boom true:bool 3.0:double))
      (call name(assert) (>:bool (get-field var(b).x) 0.0:double)))
    (catch _
      (set caught true:bool)))
  (call name(assert) var(caught))
  (def g (call-fn boom false:bool 1.0:double))
  (+:double (+:double (+:double (+:double (+:double (get-field var(o).x) (get-field var(o).y)) (get-field var(o).z)) (get-field var(g).x)) (get-field var(g).y)) (get-field var(g).z))
```

## Deep recursion parity (80 frames)

```babble
;; skip interpreter-lean: unsupported: 'as'
def deepRec = fn (n: int): Vec3 -> (
    if n <= 0 then ( Vec3(0.0, 0.0, 0.0) )
    else (
        def p = recurse(n - 1)
        Vec3(p.x + (n as double), p.y + 1.0, p.z - 0.5)
    )
)
def runDeep = fn (n: int): double -> ( def r = deepRec(n); r.x + r.y + r.z )
assert(runDeep(80) == 3280.0)
```

```hir
;; hir -O0 fn=runDeep
fn runDeep (n:int) -> double {pure unique}
  (def r (call-fn deepRec var(n)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```hir
;; hir -O1 fn=runDeep
fn runDeep (n:int) -> double {pure unique}
  (def r (call-fn deepRec var(n)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```hir
;; hir -O2 fn=runDeep
fn runDeep (n:int) -> double {pure unique}
  (def r (call-fn deepRec var(n)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

## Single-implementer interface devirtualization with `$r0`

```babble
;; skip interpreter-lean: unsupported: 'as'
def Sole = interface ( def gen: fn (k: double): Vec3 )
def Only = class (def bias: double) implements Sole (
    def gen = fn (k: double): Vec3 -> (
        var t = k + this.bias; for i in 0..<4 then ( t += i as double )
        Vec3(t, t + 1.0, t + 2.0)
    )
)
def runSole = fn (s: Sole, k: double): double -> ( def v = s.gen(k); v.x + v.y + v.z )
assert(runSole(Only(3.0), 1.0) == 33.0)
```

```hir
;; hir -O0 fn=runSole
fn runSole (s:obj, k:double) -> double {pure unique}
  (def v (call-iface var(s).gen var(k)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O1 fn=runSole
fn runSole (s:obj, k:double) -> double {pure unique}
  (def v (call-iface var(s).gen var(k)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O2 fn=runSole
fn runSole (s:obj, k:double) -> double {pure unique}
  (def v (call-iface var(s).gen var(k)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```wat
;; wat -O1 check fn=runSole
contains gen_r0
!contains call_ref
!contains struct.new
```

## Loop-carried var reassigned from `$r0` and `If`-joined `$r0` / `DirectNew`

```babble
;; skip interpreter-lean: unsupported: 'as'
def mkA = fn io (k: double): Vec3 -> (
    var t = k; var u = k + 1.0
    for i in 0..<4 then ( t += (i as double) + u * 0.1; u += t * 0.05 )
    Vec3(t, t * 2.0, t * 3.0)
)
def runL = fn io (n: int): double -> (
    var v = mkA(0.0)
    for i in 1..n then ( v = if i mod 2 == 0 then ( mkA(i as double) ) else ( Vec3(v.x + 1.0, v.y + 2.0, v.z + 3.0) ) )
    v.x + v.y + v.z
)
assert(runL(5) > 60.0)
```

```hir
;; hir -O0 fn=runL
fn runL (n:int) -> double {io}
  (def v (call-fn mkA 0.0:double))
  (for-range i .. 1:int var(n)
    (block
      (set v (if (==:bool (mod:int var(i) 2:int) 0:int) (block (call-fn mkA (as var(i) double|double|))) (block (record-new Vec3 (+:double (get-field var(v).x) 1.0:double) (+:double (get-field var(v).y) 2.0:double) (+:double (get-field var(v).z) 3.0:double)))))))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O1 fn=runL
fn runL (n:int) -> double {io}
  (def v (call-fn mkA 0.0:double))
  (for-range i .. 1:int var(n)
    (block
      (set v (if (==:bool (mod:int var(i) 2:int) 0:int) (call-fn mkA (as var(i) double|double|)) (record-new Vec3 (+:double (get-field var(v).x) 1.0:double) (+:double (get-field var(v).y) 2.0:double) (+:double (get-field var(v).z) 3.0:double))))))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O2 fn=runL
fn runL (n:int) -> double {io}
  (def v (call-fn mkA 0.0:double))
  (for-range i .. 1:int var(n)
    (block
      (set v (if (==:bool (mod:int var(i) 2:int) 0:int) (call-fn mkA (as var(i) double|double|)) (record-new Vec3 (+:double (get-field var(v).x) 1.0:double) (+:double (get-field var(v).y) 2.0:double) (+:double (get-field var(v).z) 3.0:double))))))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```wat
;; wat -O1 check fn=runL
contains mkA_r0
!contains struct.new
```

## Combined `$u0` param + record return on interface stays boxed soundly

```babble
;; babble large="tests interface method with both $u0 record param and record return"
def Transform = interface ( def apply: fn (p: Vec3): Vec3 )
def Shift = class (def dx: double) implements Transform (
    def apply = fn (p: Vec3): Vec3 -> ( Vec3(p.x + this.dx, p.y, p.z) )
)
def Scale = class (def k: double) implements Transform (
    def apply = fn (p: Vec3): Vec3 -> ( Vec3(p.x * this.k, p.y * this.k, p.z * this.k) )
)
def runT = fn (t: Transform, p: Vec3): double -> ( def r = t.apply(p); r.x + r.y + r.z )
assert(runT(Shift(5.0), Vec3(1.0, 2.0, 3.0)) == 11.0)
assert(runT(Scale(2.0), Vec3(1.0, 2.0, 3.0)) == 12.0)
```

```hir
;; hir -O0 fn=runT
fn runT (t:obj, p:obj) -> double {pure unique}
  (def r (call-iface var(t).apply var(p)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```hir
;; hir -O1 fn=runT
fn runT (t:obj, p:obj) -> double {pure unique}
  (def r (call-iface var(t).apply$u0 (get-field var(p).x) (get-field var(p).y) (get-field var(p).z)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

```hir
;; hir -O2 fn=runT
fn runT (t:obj, p:obj) -> double {pure unique}
  (def r (call-iface var(t).apply$u0 (get-field var(p).x) (get-field var(p).y) (get-field var(p).z)))
  (+:double (+:double (get-field var(r).x) (get-field var(r).y)) (get-field var(r).z))
```

## Recursive class method and inherited sub-interface `$r0` slot

```babble
def RecBox = class (def step: double) (
    def build = fn (n: int): Vec3 -> (
        if n <= 0 then ( Vec3(0.0, 0.0, 0.0) )
        else ( def p = recurse(n - 1); Vec3(p.x + this.step, p.y + 1.0, p.z + 2.0) )
    )
)
def runRB = fn (b: RecBox, n: int): double -> ( def v = b.build(n); v.x + v.y + v.z )
assert(runRB(RecBox(2.0), 4) == 20.0)
```

```hir
;; hir -O0 fn=runRB
fn runRB (b:obj, n:int) -> double {nothrow unique}
  (def v (call-method var(b).build var(n)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O1 fn=runRB
fn runRB (b:obj, n:int) -> double {nothrow unique}
  (def v (call-method var(b).build var(n)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O2 fn=runRB
fn runRB (b:obj, n:int) -> double {nothrow unique}
  (def v (call-method var(b).build var(n)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```wat
;; wat -O1 check fn=build_r0
contains (result f64) (result f64) (result f64)
!contains struct.new
```

## Sub-interface inheriting `$r0` method from super-interface

```babble
;; skip interpreter-lean: unsupported: 'as'
def BG = interface ( def gen: fn (k: double): Vec3 )
def SG = interface extends BG ()
def G1 = class (def s: double) implements SG (
    def gen = fn (k: double): Vec3 -> ( var t = k * this.s; for i in 0..<4 then ( t += i as double ); Vec3(t, t + 1.0, t + 2.0) )
)
def runS = fn (g: SG, k: double): double -> ( def v = g.gen(k); v.x + v.y + v.z )
assert(runS(G1(2.0), 1.0) == 27.0)
```

```hir
;; hir -O0 fn=runS
fn runS (g:obj, k:double) -> double {pure unique}
  (def v (call-iface var(g).gen var(k)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O1 fn=runS
fn runS (g:obj, k:double) -> double {pure unique}
  (def v (call-iface var(g).gen var(k)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```

```hir
;; hir -O2 fn=runS
fn runS (g:obj, k:double) -> double {pure unique}
  (def v (call-iface var(g).gen var(k)))
  (+:double (+:double (get-field var(v).x) (get-field var(v).y)) (get-field var(v).z))
```
