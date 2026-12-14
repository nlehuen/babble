# Cross-module calls: in-module vs imported functions and static methods

References: BIP005, BIP006, BIP014; targets `HirBuilder`, `InlinePass`, `MirLowerer`, `CallEmitter`

Each pair calls the same function twice over: defined in the case's own module, and imported
from `geo.ba`. Both in-module and non-cyclic cross-module calls lower to `DirectBabbleCall` at
`-O0`, inline small pure exports at `-O1`/`-O2`, and lower non-inlineable pure cross-module calls
to first-class `export_get` + `call` in `MIR` (eligible for GVN/CSE and LICM hoisting).

```babble
;; babble module=geo.ba
def helperSq = fn (x: double): double -> ( x * x )
export def sq = fn (x: double): double -> ( x * x )
export def sqAlias = helperSq
export def bigSq = fn (x: double): double -> ( if x < 0.0 then ( return x * x ); x * x )
export def P = record (x: double, y: double) () static (
    def make = fn (k: double): P -> ( this(k, k) )
)
def secretOffset = 10
export def D = record (a: int, b: int = secretOffset, c: bool = true) ()
export def K_BOOL: bool = true
export def K_BYTE: byte = 3
export def K_SHORT: short = 4
export def K_INT: int = 10
export def K_LONG: long = 100L
export def K_FLOAT: float = 1.5f
export def K_DOUBLE: double = 2
export def K_CHAR: char = 'A'
export def K_ALIAS: int = secretOffset
export def K_NULLABLE: int? = 42
```

```babble
;; babble module=facade.ba
def geo = import("geo.ba")
export def sq = geo.sq
export def bigSq = geo.bigSq
export def K_INT: int = geo.K_INT
```

```babble
;; babble module=dyn_mod.ba
def pick = fn (): string -> ( "geo.ba" )
def _ = fn io () -> ( import(pick()) )
export def bigSq = fn (x: double): double -> ( if x < 0.0 then ( return x * x ); x * x )
export def K_DYN: int = 7
```

```babble
;; babble module=ray2.ba
export def Ray2 = record (ox: double, dx: double) (
    def invDx: double = 1.0 / this.dx

    init (dx: double) -> (
        this(0.0, dx)
    )

    def at = fn (t: double): double -> ( this.ox + this.dx * t )
)
```

## In-module function call

```babble
def sq = fn (x: double): double -> ( x * x )
def f = fn (a: double): double -> ( sq(a) + 1.0 )
println(f(3.0))
```

```stdout
10.0
```

```hir
;; hir -O0 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (call-fn sq var(a)) 1.0:double)
```

```hir
;; hir -O1 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (*:double var(a) var(a)) 1.0:double)
```

```hir
;; hir -O2 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (*:double var(a) var(a)) 1.0:double)
```

## Cross-module function call

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def f = fn (a: double): double -> ( geo.sq(a) + 1.0 )
println(f(3.0))
```

```stdout
10.0
```

```hir
;; hir -O0 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (call-fn geo.ba#sq var(a)) 1.0:double)
```

```hir
;; hir -O1 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (*:double var(a) var(a)) 1.0:double)
```

```hir
;; hir -O2 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (*:double var(a) var(a)) 1.0:double)
```

## In-module call in a loop

```babble
def sq = fn (x: double): double -> ( x * x )
def f = fn (a: double, n: int): double -> (
    var s = 0.0
    var i = 0
    while i < n then (
        s += sq(a)
        i += 1
    )
    s
)
println(f(3.0, 4))
```

```stdout
36.0
```

```hir
;; hir -O0 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (call-fn sq var(a)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (*:double var(a) var(a)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (*:double var(a) var(a)))
      (set i += 1:int)))
  var(s)
```

## Cross-module call in a loop

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def f = fn (a: double, n: int): double -> (
    var s = 0.0
    var i = 0
    while i < n then (
        s += geo.sq(a)
        i += 1
    )
    s
)
println(f(3.0, 4))
```

```stdout
36.0
```

```hir
;; hir -O0 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (call-fn geo.ba#sq var(a)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (*:double var(a) var(a)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (*:double var(a) var(a)))
      (set i += 1:int)))
  var(s)
```

## Non-inlineable cross-module call (direct INVOKESTATIC, pure export_get and CSE)

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def f = fn (a: double): double -> ( geo.bigSq(a) + geo.bigSq(a) )
assert(f(3.0) == 18.0)
```

```hir
;; hir -O0,-O1 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (call-fn geo.ba#bigSq var(a)) (call-fn geo.ba#bigSq var(a)))
```

```hir
;; hir -O2 fn=f
fn f (a:double) -> double {nothrow unique}
  (block
    (def $cse0 (export name(geo).bigSq))
    (def $cse1 (call-fn geo.ba#bigSq var(a)))
    (+:double var($cse1) var($cse1)))
```

## Non-inlineable cross-module call in a loop (LICM hoisting)

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def f = fn (a: double, n: int): double -> (
    var s = 0.0
    var i = 0
    while i < n then (
        s += geo.bigSq(a)
        i += 1
    )
    s
)
assert(f(3.0, 4) == 36.0)
```

```hir
;; hir -O0 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (call-fn geo.ba#bigSq var(a)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O1 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (call-fn geo.ba#bigSq var(a)))
      (set i += 1:int)))
  var(s)
```

```hir
;; hir -O2 fn=f
fn f (a:double, n:int) -> double {nothrow unique}
  (def s 0.0:double)
  (def i 0:int)
  (while (<:bool var(i) var(n))
    (block
      (set s += (call-fn geo.ba#bigSq var(a)))
      (set i += 1:int)))
  var(s)
```

## Cross-module alias and transitive re-export

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def fac = import("facade.ba")
def f = fn (a: double): double -> ( geo.sqAlias(a) + fac.sq(a) + fac.bigSq(a) )
assert(f(3.0) == 27.0)
```

```hir
;; hir -O0 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (+:double (call-fn geo.ba#sqAlias var(a)) (call-fn geo.ba#sq var(a))) (call-fn geo.ba#bigSq var(a)))
```

```hir
;; hir -O1 fn=f
fn f (a:double) -> double {nothrow unique}
  (+:double (+:double (*:double var(a) var(a)) (*:double var(a) var(a))) (call-fn geo.ba#bigSq var(a)))
```

```hir
;; hir -O2 fn=f
fn f (a:double) -> double {nothrow unique}
  (block
    (def $cse0 (*:double var(a) var(a)))
    (+:double (+:double var($cse0) var($cse0)) (call-fn geo.ba#bigSq var(a))))
```

## Dynamic-import module keeps export_get conservatively throwing

```babble
;; skip interpreter-lean: virtual modules
;; skip wasm, native: not portable: dynamic import
def dyn = import("dyn_mod.ba")
def f = fn (a: double): double -> ( dyn.bigSq(a) )
assert(f(3.0) == 9.0)
```

```hir
;; hir -O0,-O1 fn=f
fn f (a:double) -> double {nothrow unique}
  (call-fn dyn_mod.ba#bigSq var(a))
```

```hir
;; hir -O2 fn=f
fn f (a:double) -> double {nothrow unique}
  (call-fn dyn_mod.ba#bigSq var(a))
```

## In-module static method

```babble
def P = record (x: double, y: double) () static (
    def make = fn (k: double): P -> ( this(k, k) )
)
def f = fn (k: double): double -> ( P.make(k).x )
println(f(2.0))
```

```stdout
2.0
```

```hir
;; hir -O0 fn=f
fn f (k:double) -> double {nothrow unique}
  (get-field (call-static name(P).make make var(k)).x)
```

```hir
;; hir -O1 fn=f
fn f (k:double) -> double {nothrow unique}
  var(k)
```

```hir
;; hir -O2 fn=f
fn f (k:double) -> double {nothrow unique}
  var(k)
```

## Cross-module static method

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def f = fn (k: double): double -> ( geo.P.make(k).x )
println(f(2.0))
```

```stdout
2.0
```

```hir
;; hir -O0 fn=f
fn f (k:double) -> double {nothrow unique}
  (get-field (call-static (export name(geo).P).make geo.ba#P.make var(k)).x)
```

```hir
;; hir -O1 fn=f
fn f (k:double) -> double {nothrow unique}
  var(k)
```

```hir
;; hir -O2 fn=f
fn f (k:double) -> double {nothrow unique}
  var(k)
```

## Cross-module defaulted fast-record constructor

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def secretOffset = 999
def f = fn (k: int): int -> (
    def d1 = geo.D(k)
    def d2 = geo.D(k, 2, false)
    d1.a + d1.b + d2.b + (if d1.c then ( 1 ) else ( 0 )) + (if d2.c then ( 1 ) else ( 0 ))
)
println(f(5))
```

```stdout
18
```

```hir
;; hir -O0 fn=f
fn f (k:int) -> int {nothrow unique}
  (def d1 (record-new D var(k)))
  (def d2 (record-new D var(k) 2:int false:bool))
  (+:int (+:int (+:int (+:int (get-field var(d1).a) (get-field var(d1).b)) (get-field var(d2).b)) (if (get-field var(d1).c) (block 1:int) (block 0:int))) (if (get-field var(d2).c) (block 1:int) (block 0:int)))
```

```hir
;; hir -O1 fn=f
fn f (k:int) -> int {nothrow unique}
  (def d1 (record-new D var(k)))
  (block
    (def $sr_d2_1 2:int)
    (def $sr_d2_2 false:bool))
  (+:int (+:int (+:int (+:int (get-field var(d1).a) (get-field var(d1).b)) var($sr_d2_1)) (if (get-field var(d1).c) 1:int 0:int)) (if var($sr_d2_2) 1:int 0:int))
```

```hir
;; hir -O2 fn=f
fn f (k:int) -> int {nothrow unique}
  (block
    (def $cse0 (export name(geo).D))
    (def d1 (record-new D var(k)))
    (def $sr_d2_2 false:bool))
  (+:int (+:int (+:int (get-field var(d1).a) (get-field var(d1).b)) 2:int) (if (get-field var(d1).c) 1:int 0:int))
```

## Cross-module std/math constant propagation

```babble
;; skip interpreter-lean: virtual modules
def math = import("std/math")
def f = fn (x: double): double -> (
    if x < math.INFINITY and x > math.NEG_INFINITY then ( x + 2.0 * math.PI ) else ( math.NAN )
)
println(f(1.0) > 7.28 and math.isNaN(f(math.INFINITY)))
```

```stdout
true
```

```hir
;; hir -O0 fn=f
fn f (x:double) -> double {nothrow unique}
  (if (and (<:bool var(x) (export name(math).INFINITY)) (>:bool var(x) (export name(math).NEG_INFINITY))) (block (+:double var(x) (*:double 2.0:double (export name(math).PI)))) (block (export name(math).NAN)))
```

```hir
;; hir -O1 fn=f
fn f (x:double) -> double {nothrow unique}
  (if (and (<:bool var(x) Infinity:double) (>:bool var(x) -Infinity:double)) (+:double var(x) 6.283185307179586:double) NaN:double)
```

```hir
;; hir -O2 fn=f
fn f (x:double) -> double {nothrow unique}
  (if (and (<:bool var(x) Infinity:double) (>:bool var(x) -Infinity:double)) (+:double var(x) 6.283185307179586:double) NaN:double)
```

## Cross-module primitive constant exports across all primitive kinds and aliases

```babble
;; skip interpreter-lean: virtual modules
def geo = import("geo.ba")
def fac = import("facade.ba")
def f = fn (): double -> (
    def d: double = geo.K_INT
    (if geo.K_BOOL then ( 1 ) else ( 0 )) + geo.K_BYTE + geo.K_SHORT + d + geo.K_LONG + geo.K_FLOAT + geo.K_DOUBLE + geo.K_ALIAS + fac.K_INT + (if geo.K_CHAR == 'A' then ( 1 ) else ( 0 ))
)
println(f())
```

```stdout
142.5
```

```hir
;; hir -O0 fn=f
fn f () -> double {nothrow unique}
  (def d (widen[double] (export name(geo).K_INT)))
  (+:double (+:double (+:double (+:double (+:double (+:double (+:double (convert[double] (+:int (+:int (if (export name(geo).K_BOOL) (block 1:int) (block 0:int)) (convert[int] (export name(geo).K_BYTE))) (convert[int] (export name(geo).K_SHORT)))) var(d)) (convert[double] (export name(geo).K_LONG))) (convert[double] (export name(geo).K_FLOAT))) (export name(geo).K_DOUBLE)) (convert[double] (export name(geo).K_ALIAS))) (convert[double] (export name(fac).K_INT))) (convert[double] (if (==:bool (export name(geo).K_CHAR) 'A') (block 1:int) (block 0:int))))
```

```hir
;; hir -O1 fn=f
fn f () -> double {nothrow unique}
  142.5:double
```

```hir
;; hir -O2 fn=f
fn f () -> double {nothrow unique}
  142.5:double
```

## Cross-module constant propagation preserves side-effecting receiver, dynamic-import barrier, and nullable exports

```babble
;; skip interpreter-lean: virtual modules
;; skip wasm, native: not portable: dynamic import
def geo = import("geo.ba")
def dyn = import("dyn_mod.ba")
def f = fn io (): int -> (
    (println("side"); geo).K_INT + dyn.K_DYN + (if geo.K_NULLABLE != null then ( 1 ) else ( 0 ))
)
println(f())
```

```stdout
side
18
```

```hir
;; hir -O0 fn=f
fn f () -> int {io}
  (+:int (+:int (export (block
          (call name(println) "side")
          name(geo)).K_INT) (export name(dyn).K_DYN)) (if (<>:bool (export name(geo).K_NULLABLE) null) (block 1:int) (block 0:int)))
```

```hir
;; hir -O1 fn=f
fn f () -> int {io}
  (+:int (+:int (export (block
          (call name(println) "side")
          name(geo)).K_INT) (export name(dyn).K_DYN)) (if (<>:bool (export name(geo).K_NULLABLE) null) 1:int 0:int))
```

```hir
;; hir -O2 fn=f
fn f () -> int {io}
  (+:int (+:int (export (block
          (call name(println) "side")
          name(geo)).K_INT) (export name(dyn).K_DYN)) (if (<>:bool (export name(geo).K_NULLABLE) null) 1:int 0:int))
```

## Cross-module derived-field record with delegating init and inlined method

```babble
;; skip interpreter-lean: virtual modules
def r2 = import("ray2.ba")
def f = fn (d: double): double -> (
    def r0 = r2.Ray2(1.0, d)
    def r1 = r2.Ray2(d)
    r0.at(2.0) + r1.invDx
)
println(f(4.0))
```

```stdout
9.25
```

```hir
;; hir -O0 fn=f
fn f (d:double) -> double {nothrow unique}
  (def r0 (record-new Ray2 1.0:double var(d)))
  (def r1 (record-new Ray2#1 var(d)))
  (+:double (call-method var(r0).at 2.0:double) (get-field var(r1).invDx))
```

```hir
;; hir -O1 fn=f
fn f (d:double) -> double {nothrow unique}
  (def r0 (record-new Ray2 1.0:double var(d)))
  (def r1 (record-new Ray2#1 var(d)))
  (+:double (+:double (get-field var(r0).ox) (*:double (get-field var(r0).dx) 2.0:double)) (get-field var(r1).invDx))
```

```hir
;; hir -O2 fn=f
fn f (d:double) -> double {nothrow unique}
  (block
    (def $cse0 (export name(r2).Ray2))
    (def r0 (record-new Ray2 1.0:double var(d)))
    (def r1 (record-new Ray2#1 var(d))))
  (+:double (+:double (get-field var(r0).ox) (*:double (get-field var(r0).dx) 2.0:double)) (get-field var(r1).invDx))
```
