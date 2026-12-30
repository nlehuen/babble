# FBIP Collection and Record In-Place Reuse

References: BIP014-I4, BIP007-I2, FbipReusePass, CoreCollections

```babble
# babble module=vec_mod.ba
export def ExtVec = record (x: double, y: double) (
    def plus = fn (o: ExtVec): ExtVec -> ( ExtVec(this.x + o.x, this.y + o.y) )
    def neg = fn (): ExtVec -> ( ExtVec(-this.x, -this.y) )
    def mag2 = fn (): double -> ( this.x * this.x + this.y * this.y )
)
```

```babble
# babble preamble
def Vec3 = record (x: double, y: double, z: double) (
    def plus = fn (o: Vec3): Vec3 -> ( Vec3(this.x + o.x, this.y + o.y, this.z + o.z) )
    def dot = fn (o: Vec3): double -> ( this.x * o.x + this.y * o.y + this.z * o.z )
    def swap = fn (): Vec3 -> ( Vec3(this.y, this.x, this.z) )
)
def Holder = record (items: mut list of int, count: int)
def Metric = interface ( def score = fn nothrow (): int -> ( 0 ) )
```

```skip
interpreter-lean: unsupported: 'list'; unsupported: 'map'; virtual modules
```

## FBIP collection reuse for list and set (exact mutable types)

```babble
def addL = fn (xs: mut unique list of int): list of int -> ( def r = list(from: move(xs)); r.add(9); r )
def addS = fn (s: mut unique set of int): set of int -> ( def r = set(from: move(s)); r.add(9); r )
def run = fn (): bool -> ( addL(list(1, 2)).size() == 3 and addS(set(1)).size() == 2 )
assert(run())
```

```hir
;; hir -O0 fn=addL
fn addL (xs:obj) -> obj {unique}
  (def r (core-new list from=(move var(xs))))
  (jcall List.add var(r) 9:int)
  var(r)
```

```hir
;; hir -O1 fn=addL
fn addL (xs:obj) -> obj {unique}
  (def r (core-new list$reuse from=(move var(xs))))
  (jcall List.add var(r) 9:int)
  var(r)
```

```hir
;; hir -O0 fn=addS
fn addS (s:obj) -> obj {unique}
  (def r (core-new set from=(move var(s))))
  (jcall Set.add var(r) 9:int)
  var(r)
```

```hir
;; hir -O1 fn=addS
fn addS (s:obj) -> obj {unique}
  (def r (core-new set$reuse from=(move var(s))))
  (jcall Set.add var(r) 9:int)
  var(r)
```

```hir
;; hir -O2 fn=addS
fn addS (s:obj) -> obj {unique}
  (def r (core-new set$reuse from=(move var(s))))
  (jcall Set.add var(r) 9:int)
  var(r)
```

## FBIP collection reuse for map (exact mutable type) and fallback on TreeMap

```babble
def addM = fn (m: mut unique map of (string, int)): map of (string, int) -> (
    def r = map(from: move(m))
    r.put("b", 2)
    r
)
def run = fn (): bool -> (
    addM(map(entry("a", 1))).size() == 2 and addM(sortedmap(entry("a", 1))).size() == 2
)
assert(run())
```

```hir
;; hir -O0 fn=addM
fn addM (m:obj) -> obj {nothrow unique}
  (def r (core-new map from=(move var(m))))
  (jcall Map.put var(r) "b" 2:int)
  var(r)
```

```hir
;; hir -O1 fn=addM
fn addM (m:obj) -> obj {nothrow unique}
  (def r (core-new map$reuse from=(move var(m))))
  (jcall Map.put var(r) "b" 2:int)
  var(r)
```

```hir
;; hir -O2 fn=addM
fn addM (m:obj) -> obj {nothrow unique}
  (def r (core-new map$reuse from=(move var(m))))
  (jcall Map.put var(r) "b" 2:int)
  var(r)
```

## FBIP list/set reuse falls back cleanly on non-ArrayList/LinkedHashSet inputs

```babble
# skip babblebabble: uses Java classes
def copyL = fn (xs: mut unique java.lang.Iterable of int): list of int -> ( def r = list(from: move(xs)); r.add(4); r )
def copyS = fn (s: mut unique java.lang.Iterable of int): set of int -> ( def r = set(from: move(s)); r.add(4); r )
def run = fn (): bool -> ( copyL(sortedset(1, 2)).size() == 3 and copyS(sortedset(1, 2)).size() == 3 )
assert(run())
```

```hir
;; hir -O0 fn=copyL
fn copyL (xs:obj) -> obj {unique}
  (def r (core-new list from=(move var(xs))))
  (jcall List.add var(r) 4:int)
  var(r)
```

```hir
;; hir -O1 fn=copyL
fn copyL (xs:obj) -> obj {unique}
  (def r (core-new list$reuse from=(move var(xs))))
  (jcall List.add var(r) 4:int)
  var(r)
```

```hir
;; hir -O2 fn=copyL
fn copyL (xs:obj) -> obj {unique}
  (def r (core-new list$reuse from=(move var(xs))))
  (jcall List.add var(r) 4:int)
  var(r)
```

## FBIP mutable record in-place reuse vs aliased deeply immutable record safety

```babble
def bumpH = fn (h: mut unique Holder, f: bool): Holder -> (
    if f then ( Holder(h.items, h.count + 1) ) else ( Holder(h.items, h.count + 2) )
)
def bumpV = fn (v: unique Vec3): Vec3 -> ( Vec3(v.x + 1.0, v.y, v.z) )
def run = fn (): bool -> (
    def h = bumpH(Holder(list(1), 5), true)
    def v0 = Vec3(1.0, 2.0, 3.0)
    h.count == 6 and bumpV(v0).x == 2.0 and v0.x == 1.0
)
assert(run())
```

```hir
;; hir -O0 fn=bumpH
fn bumpH (h:obj, f:bool) -> obj {nothrow}
  (if var(f) (block (record-new Holder (get-field var(h).items) (+:int (get-field var(h).count) 1:int))) (block (record-new Holder (get-field var(h).items) (+:int (get-field var(h).count) 2:int))))
```

```hir
;; hir -O1 fn=bumpH
fn bumpH (h:obj, f:bool) -> obj {nothrow}
  (if var(f) (record-reuse var(h) Holder (get-field var(h).items) (+:int (get-field var(h).count) 1:int)) (record-reuse var(h) Holder (get-field var(h).items) (+:int (get-field var(h).count) 2:int)))
```

```hir
;; hir -O1 fn=bumpV
fn bumpV (v:obj) -> obj {nothrow unique}
  (record-new Vec3 (+:double (get-field var(v).x) 1.0:double) (get-field var(v).y) (get-field var(v).z))
```

```hir
;; hir -O2 fn=bumpV
fn bumpV (v:obj) -> obj {nothrow unique}
  (record-new Vec3 (+:double (get-field var(v).x) 1.0:double) (get-field var(v).y) (get-field var(v).z))
```

## FBIP record reuse via explicit return and block tail

```babble
def bumpRet = fn (h: mut unique Holder): Holder -> ( return Holder(h.items, h.count + 1) )
def bumpBlk = fn (h: mut unique Holder): Holder -> ( def n = h.count + 2; Holder(h.items, n) )
assert(bumpRet(Holder(list(1), 1)).count == 2 and bumpBlk(Holder(list(1), 1)).count == 3)
```

```hir
;; hir -O0 fn=bumpRet
fn bumpRet (h:obj) -> obj {nothrow}
  (return (record-new Holder (get-field var(h).items) (+:int (get-field var(h).count) 1:int)))
```

```hir
;; hir -O1 fn=bumpRet
fn bumpRet (h:obj) -> obj {nothrow}
  (return (record-reuse var(h) Holder (get-field var(h).items) (+:int (get-field var(h).count) 1:int)))
```

```hir
;; hir -O0 fn=bumpBlk
fn bumpBlk (h:obj) -> obj {nothrow}
  (def n (+:int (get-field var(h).count) 2:int))
  (record-new Holder (get-field var(h).items) var(n))
```

```hir
;; hir -O1 fn=bumpBlk
fn bumpBlk (h:obj) -> obj {nothrow}
  (def n (+:int (get-field var(h).count) 2:int))
  (record-reuse var(h) Holder (get-field var(h).items) var(n))
```

```hir
;; hir -O2 fn=bumpBlk
fn bumpBlk (h:obj) -> obj {nothrow}
  (def n (+:int (get-field var(h).count) 2:int))
  (record-reuse var(h) Holder (get-field var(h).items) var(n))
```

## FBIP record reuse disqualifier when unique parameter escapes before tail construction

```babble
def esc = fn (h: mut unique Holder): Holder -> ( def xs = list of mut Holder (h); Holder(xs.get(0).items, h.count + 1) )
assert(esc(Holder(list(1), 9)).count == 10)
```

```hir
;; hir -O0,-O1 fn=esc
fn esc (h:obj) -> obj {pure}
  (def xs (core-new list var(h)))
  (record-new Holder (get-field (jcall List.get var(xs) 0:int).items) (+:int (get-field var(h).count) 1:int))
```

```hir
;; hir -O2 fn=esc
fn esc (h:obj) -> obj {pure}
  (def xs (core-new list var(h)))
  (record-new Holder (get-field (jcall List.get var(xs) 0:int).items) (+:int (get-field var(h).count) 1:int))
```

## FBIP reuse disqualifiers: reassigned unique param and reordered named args

```babble
def f1 = fn (var h: mut unique Holder): Holder -> ( h = Holder(list(1), h.count + 1); Holder(h.items, h.count) )
def f2 = fn (h: mut unique Holder): Holder -> ( return Holder(count: h.count + 1, items: h.items) )
assert(f1(Holder(list(1), 1)).count == 2 and f2(Holder(list(1), 2)).count == 3)
```

```hir
;; hir -O0,-O1 fn=f1
fn f1 (h:obj) -> obj {nothrow}
  (set h (record-new Holder (core-new list 1:int) (+:int (get-field var(h).count) 1:int)))
  (record-new Holder (get-field var(h).items) (get-field var(h).count))
```

```hir
;; hir -O0,-O1 fn=f2
fn f2 (h:obj) -> obj {nothrow}
  (return (record-new Holder (+:int (get-field var(h).count) 1:int) (get-field var(h).items)))
```

```hir
;; hir -O2 fn=f2
fn f2 (h:obj) -> obj {nothrow}
  (return (record-new Holder (+:int (get-field var(h).count) 1:int) (get-field var(h).items)))
```

## FBIP reuse disqualifier: non-reuse branches and mismatched record type

```babble
def O = record (xs: mut list of int, n: int)
def f1 = fn (h: mut unique Holder, fl: bool): int -> ( if fl then ( h.count ) else ( 0 ) )
def f2 = fn (h: mut unique Holder): O -> ( O(h.items, h.count + 1) )
assert(f1(Holder(list(1), 5), true) == 5 and f2(Holder(list(1), 4)).n == 5)
```

```hir
;; hir -O0,-O1 fn=f2
fn f2 (h:obj) -> obj {nothrow}
  (record-new O (get-field var(h).items) (+:int (get-field var(h).count) 1:int))
```

```hir
;; hir -O2 fn=f2
fn f2 (h:obj) -> obj {nothrow}
  (record-new O (get-field var(h).items) (+:int (get-field var(h).count) 1:int))
```

## FBIP reuse disqualifier: cross-module unique record parameter

```babble
def m = import("vec_mod.ba")
def f = fn (v: unique m.ExtVec): m.ExtVec -> ( m.ExtVec(v.x + 1.0, v.y) )
assert(f(m.ExtVec(2.0, 3.0)).x == 3.0)
```

```hir
;; hir -O0,-O1 fn=f
fn f (v:obj) -> obj {nothrow unique}
  (record-new ExtVec (+:double (get-field var(v).x) 1.0:double) (get-field var(v).y))
```

```hir
;; hir -O2 fn=f
fn f (v:obj) -> obj {nothrow unique}
  (record-new ExtVec (+:double (get-field var(v).x) 1.0:double) (get-field var(v).y))
```
