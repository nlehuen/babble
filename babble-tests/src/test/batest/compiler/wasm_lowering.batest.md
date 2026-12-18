# WebAssembly 3.0 (WasmGC) lowering invariants

References: BIP025-I2, BIP025-I5, BIP025-D3, BIP025-D7, BIP025-D11, BIP025-D13, BIP024, BIP028-D5, BIP061-I7

## Immutable WasmGC record fields (BIP025-D11)

```babble
def Vec3 = record (x: double, y: double, z: double) (
    def lenSq = fn (): double -> (this.x * this.x + this.y * this.y + this.z * this.z)
)
def v = Vec3(3.0, 4.0, 0.0)
assert(v.lenSq() == 25.0)
```

```hir
;; hir -O0,-O1 record=Vec3
record Vec3 (x:double, y:double, z:double)
  (def lenSq (fn-ref Vec3.lenSq))
  fn Vec3.lenSq () -> double {nothrow unique}
    (+:double (+:double (*:double (get-this-field x) (get-this-field x)) (*:double (get-this-field y) (get-this-field y))) (*:double (get-this-field z) (get-this-field z)))
```

```hir
;; hir -O2 fn=Vec3.lenSq
fn Vec3.lenSq () -> double {nothrow unique}
  (block
    (def $cse0 (get-this-field x))
    (def $cse1 (get-this-field y))
    (def $cse2 (get-this-field z))
    (+:double (+:double (*:double var($cse0) var($cse0)) (*:double var($cse1) var($cse1))) (*:double var($cse2) var($cse2))))
```

```wat
;; wat -O1 check record=Vec3
contains (field $f_x f64)
contains (field $f_y f64)
contains (field $f_z f64)
!contains (field $f_x (mut
!contains (field $f_y (mut
!contains (field $f_z (mut
```

## Constant-stack self tail call lowers to return_call (BIP024)

```babble
def sumTail = fn (n: int, acc: long): long -> (
    if n <= 0 then (acc) else (recurse(n - 1, acc + n))
)
assert(sumTail(1000, 0L) == 500500L)
```

```hir
;; hir -O0 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) (block var(acc)) (block (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n))))))
```

```hir
;; hir -O1 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n)))))
```

```hir
;; hir -O2 fn=sumTail
fn sumTail (n:int, acc:long) -> long {nothrow unique}
  (if (<=:bool var(n) 0:int) var(acc) (tail-call sumTail (-:int var(n) 1:int) (+:long var(acc) (convert[long] var(n)))))
```

```wat
;; wat -O1 check fn=sumTail
contains return_call
```

## Closed-world intersection bitset check uses single i64.and + i64.eq (BIP025-D7)

```babble
# skip interpreter-lean: unsupported: 'is'
def A = interface (
    def a: fn (): int
)
def B = interface (
    def b: fn (): int
)
def Both = record (v: int) implements A, B (
    def a = fn (): int -> (this.v)
    def b = fn (): int -> (this.v * 2)
)
def OnlyA = record (v: int) implements A (
    def a = fn (): int -> (this.v)
)
def isBoth = fn (x: any): bool -> (x is A & B)
assert(isBoth(Both(5)))
assert(not isBoth(OnlyA(5)))
```

```hir
;; hir -O0,-O1 fn=isBoth
fn isBoth (x:obj) -> bool {nothrow unique}
  (is var(x) A&B)
```

```hir
;; hir -O2 fn=isBoth
fn isBoth (x:obj) -> bool {nothrow unique}
  (is var(x) A&B)
```

```wat
;; wat -O1 check fn=isBoth
contains i64.and
contains i64.eq
```

## Single-implementer interface devirtualization avoids ITable lookup (BIP025-D7)

```babble
def Sole = interface (
    def compute: fn (n: int): int
)
def OnlyImpl = record (base: int) implements Sole (
    def compute = fn (n: int): int -> (this.base + n)
)
def runSole = fn (s: Sole, k: int): int -> (s.compute(k))
assert(runSole(OnlyImpl(40), 2) == 42)
```

```hir
;; hir -O0,-O1 fn=runSole
fn runSole (s:obj, k:int) -> int {pure unique}
  (call-iface var(s).compute var(k))
```

```hir
;; hir -O2 fn=runSole
fn runSole (s:obj, k:int) -> int {pure unique}
  (call-iface var(s).compute var(k))
```

```wat
;; wat -O1 check fn=runSole
contains ref.cast (ref $C0_OnlyImpl)
contains _compute
!contains call_ref
```

## Exact-match interface methods need no itable thunk (BIP025-D7)

A method whose parameter and return kinds match its interface slot is declared with the slot's signature: it receives `(ref $Object)`, casts `this` once on entry, and the itable holds it directly. A call through the interface calls the slot's dispatcher, which jumps on the receiver's class id straight to that method and reaches the itable (its one `return_call_ref`) only for a class it does not know (BIP025-D15).

```babble
def Tree = interface (
    def sum: fn (depth: int): int
)
def Leaf = record (v: int) implements Tree (
    def sum = fn (depth: int): int -> (this.v * depth)
)
def Node = class (def l: Tree, def r: Tree) implements Tree (
    def sum = fn (depth: int): int -> (this.l.sum(depth + 1) + this.r.sum(depth + 1))
)
def t = Node(Node(Leaf(1), Leaf(2)), Leaf(3))
assert(t.sum(0) == 9)
```

```hir
;; hir -O0,-O1 fn=Node.sum
fn Node.sum (depth:int) -> int {pure unique}
  (+:int (call-iface (get-this-field l).sum (+:int var(depth) 1:int)) (call-iface (get-this-field r).sum (+:int var(depth) 1:int)))
```

```hir
;; hir -O2 fn=Node.sum
fn Node.sum (depth:int) -> int {pure unique}
  (block
    (def $cse0 (+:int var(depth) 1:int))
    (+:int (call-iface (get-this-field l).sum var($cse0)) (call-iface (get-this-field r).sum var($cse0))))
```

```wat
;; wat -O1,-O2 check fn=sum
count 2 (param $$thisObj (ref $Object))
contains ref.cast (ref $C1_Node)
count 2 call $dispatch_
contains br_table
count 2 return_call $M0_fn
count 1 call_ref
!contains thunk_
```

## Generic interface methods keep a boxing thunk (BIP025-D7)

```babble
def Fold of T = interface (
    def go: fn (x: T): T
)
def Leaf = record (k: int) implements Fold of int (
    def go = fn (x: int): int -> (x + this.k)
)
def Node = class (def a: Fold of int, def b: Fold of int) implements Fold of int (
    def go = fn (x: int): int -> (this.b.go(this.a.go(x * 2)))
)
def t: Fold of int = Node(Node(Leaf(1), Leaf(2)), Leaf(3))
assert(t.go(5) == 26)
```

```hir
;; hir -O0,-O1,-O2 fn=Node.go
fn Node.go (x:int) -> int {pure unique}
  (call-iface (get-this-field b).go (call-iface (get-this-field a).go (*:int var(x) 2:int)))
```

```wat
;; wat -O1 check fn=go
contains func $thunk_C1_I0_go
contains call $unbox_int
!contains $thisObj
```

## Default parameters keep an adapting thunk (BIP025-D7)

```babble
# skip verifier-lean: outside the fragment: default arguments
def D = interface (
    def f: fn (n: int): int
)
def Z = record (q: int) implements D (
    def f = fn (n: int): int -> (n)
)
def N = class (def c: D) implements D (
    def f = fn (n: int, k: int = 3): int -> (this.c.f(n + k))
)
assert(N(N(Z(0))).f(1) == 7)
```

```hir
;; hir -O0,-O1,-O2 fn=N.f
fn N.f (n:int, k:int=3:int) -> int {pure unique}
  (call-iface (get-this-field c).f (+:int var(n) var(k)))
```

```wat
;; wat -O1 check fn=f
contains func $thunk_C1_I0_f
!contains func $thunk_C0_I0_f
```

## One exact-match method fills slots of two interfaces (BIP025-D7)

```babble
def Area = interface (
    def area: fn (): double
)
def Shape = interface extends Area (
    def sides: fn (): int
)
def Sized = interface (
    def area: fn (): double
)
def Sq = record (s: double) implements Shape, Sized (
    def area = fn (): double -> (this.s * this.s)
    def sides = fn (): int -> (4)
)
def a: Area = Sq(3.0)
def z: Sized = Sq(2.0)
assert(a.area() + z.area() == 13.0)
```

```hir
;; hir -O0,-O1 fn=Sq.area
fn Sq.area () -> double {nothrow unique}
  (*:double (get-this-field s) (get-this-field s))
```

```hir
;; hir -O2 fn=Sq.area
fn Sq.area () -> double {nothrow unique}
  (block
    (def $cse0 (get-this-field s))
    (*:double var($cse0) var($cse0)))
```

```wat
;; wat -O1 check fn=area
!contains thunk_
contains (param $$thisObj (ref $Object))
```

## Unboxed-record companions fill itable slots without a thunk (BIP025-D7, BIP061-I7)

```babble
def V = record (x: double, y: double)
def S = interface (
    def d: fn (p: V): double
)
def C = class (def r: double) implements S (
    def d = fn (p: V): double -> (p.x * p.y - this.r)
)
def s: S = C(1.0)
assert(s.d(V(2.0, 3.0)) == 5.0)
```

```hir
;; hir -O0,-O1,-O2 fn=C.d
fn C.d (p:obj) -> double {nothrow unique}
  (-:double (*:double (get-field var(p).x) (get-field var(p).y)) (get-this-field r))
```

```wat
;; wat -O1,-O2 check module
!contains thunk_
contains _d_u0 (type
count 2 (param $$thisObj (ref $Object))
```

## An escaping implementer keeps a boxing companion thunk (BIP025-D7, BIP061-I7)

```babble
def V = record (x: double, y: double)
def S = interface (
    def d: fn io (p: V): double
)
var last: V? = null
def E = class () implements S (
    def d = fn io (p: V): double -> (
        last = p
        p.x
    )
)
def s: S = E()
assert(s.d(V(2.0, 3.0)) == 2.0)
```

```hir
;; hir -O0,-O1,-O2 fn=E.d
fn E.d (p:obj) -> double {io}
  (set-name last var(p))
  (get-field var(p).x)
```

```wat
;; wat -O1,-O2 check module
count 1 (func $thunk_
contains call $C0_V$new
contains func $thunk_C1_I0_d_u0
```

## Interface default methods fill itable slots without a thunk (BIP025-D7)

```babble
def G = interface (
    def n: fn (): int
    def twice = fn (): int -> (this.n() * 2)
)
def K = record (v: int) implements G (
    def n = fn (): int -> (this.v)
)
def g: G = K(4)
assert(g.twice() == 8)
```

```hir
;; hir -O0,-O1,-O2 fn=G.twice
fn twice () -> int {pure}
  (*:int (call-iface this.n) 2:int)
```

```wat
;; wat -O1,-O2 check module
!contains thunk_
```

## Matching default parameters need no adapting thunk (BIP025-D7)

```babble
# skip verifier-lean: outside the fragment: default arguments
def R = interface (
    def f: fn (n: int, k: int = ...): int
)
def A = record (b: int) implements R (
    def f = fn (n: int, k: int = 3): int -> (n * k + this.b)
)
def r: R = A(1)
assert(r.f(2) + r.f(2, 5) == 18)
```

```hir
;; hir -O0,-O1,-O2 fn=A.f
fn A.f (n:int, k:int=3:int) -> int {nothrow unique}
  (+:int (*:int var(n) var(k)) (get-this-field b))
```

```wat
;; wat -O1,-O2 check module
!contains thunk_
contains (param $$thisObj (ref $Object))
```

## Statement-position ifs and blocks materialize no value (BIP025-D7)

```babble
def pick = fn (a: double, b: double, c: double): double -> (
    var best: double = a
    var n: int = 0
    if b < best then (best = b; n = n + 1)
    if c < best then (best = c; n = n + 1) else (n = n - 1)
    best + n
)
assert(pick(3.0, 1.0, 2.0) == 1.0)
assert(pick(3.0, 2.0, 1.0) == 3.0)
```

```hir
;; hir -O0 fn=pick
fn pick (a:double, b:double, c:double) -> double {nothrow unique}
  (def best var(a))
  (def n 0:int)
  (if (<:bool var(b) var(best)) (box (block
        (set best var(b))
        (set n (+:int var(n) 1:int)))))
  (if (<:bool var(c) var(best))
    (block
      (set best var(c))
      (set n (+:int var(n) 1:int)))
    (block (set n (-:int var(n) 1:int))))
  (+:double var(best) (convert[double] var(n)))
```

```hir
;; hir -O1 fn=pick
fn pick (a:double, b:double, c:double) -> double {nothrow unique}
  (def best var(a))
  (def n 0:int)
  (if (<:bool var(b) var(best)) (box (block
        (set best var(b))
        (set n (+:int var(n) 1:int)))))
  (if (<:bool var(c) var(best))
    (block
      (set best var(c))
      (set n (+:int var(n) 1:int)))
    (set n (-:int var(n) 1:int)))
  (+:double var(best) (convert[double] var(n)))
```

```hir
;; hir -O2 fn=pick
fn pick (a:double, b:double, c:double) -> double {nothrow unique}
  (def best var(a))
  (def n 0:int)
  (if (<:bool var(b) var(a)) (box (block
        (set best var(b))
        (set n 1:int))))
  (if (<:bool var(c) var(best))
    (block
      (set best var(c))
      (set n (+:int var(n) 1:int)))
    (set n (-:int var(n) 1:int)))
  (+:double var(best) (convert[double] var(n)))
```

```wat
;; wat -O1,-O2 check fn=pick
!contains call $box_
!contains if (result
```

## Nothrow finally elides inner suppression handler (BIP025-D13, BIP028-D5)

```babble
# skip verifier-lean: outside the fragment: typed catch
var cleanup = 0
def safeFinally = fn io (boom: bool): int -> (
    try (
        if boom then (throw exception("boom"))
        10
    ) finally (
        cleanup = cleanup + 1
    )
)
assert(safeFinally(false) == 10)
assert(cleanup == 1)
def caught = try (
    safeFinally(true)
    false
) catch _: exception (
    true
)
assert(caught)
assert(cleanup == 2)
```

```hir
;; hir -O0 fn=safeFinally
fn safeFinally (boom:bool) -> int {io}
  (try
    (block
      (if var(boom) (block (throw (jnew BabbleException "boom"))))
      10:int)
    (finally
      (set-name cleanup (+:int name(cleanup) 1:int))))
```

```hir
;; hir -O1 fn=safeFinally
fn safeFinally (boom:bool) -> int {io}
  (try
    (block
      (if var(boom) (throw (jnew BabbleException "boom")))
      10:int)
    (finally
      (set-name cleanup (+:int name(cleanup) 1:int))))
```

```hir
;; hir -O2 fn=safeFinally
fn safeFinally (boom:bool) -> int {io}
  (try
    (block
      (if var(boom) (throw (jnew BabbleException "boom")))
      10:int)
    (finally
      (set-name cleanup (+:int name(cleanup) 1:int))))
```

```wat
;; wat -O1 check fn=safeFinally
contains try_table
!contains $add_suppressed
```

## Power-of-two mod and floorDiv lower to bitmask and shift (BIP031)

```babble
def pow2DivMod = fn (x: int): int -> ( (x // 8) + (x % 8) )
assert(pow2DivMod(-7) == 0 and pow2DivMod(19) == 5)
```

```hir
;; hir -O0 fn=pow2DivMod
fn pow2DivMod (x:int) -> int {nothrow unique}
  (+:int (//:int var(x) 8:int) (%:int var(x) 8:int))
```

```hir
;; hir -O1 fn=pow2DivMod
fn pow2DivMod (x:int) -> int {nothrow unique}
  (+:int (//:int var(x) 8:int) (%:int var(x) 8:int))
```

```hir
;; hir -O2 fn=pow2DivMod
fn pow2DivMod (x:int) -> int {nothrow unique}
  (+:int (//:int var(x) 8:int) (%:int var(x) 8:int))
```

```wat
;; wat -O1 check fn=pow2DivMod
contains i32.shr_s
contains i32.and
!contains $floor_div_i32
!contains $floor_mod_i32
```

## Counted range loop lowers to unboxed Wasm loop without range allocation (BIP031)

```babble
def sumCounted = fn (n: int): int -> (
    var acc = 0
    for i in 0..<n do ( acc += i )
    acc
)
assert(sumCounted(6) == 15 and sumCounted(0) == 0)
```

```hir
;; hir -O0 fn=sumCounted
fn sumCounted (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O1 fn=sumCounted
fn sumCounted (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```hir
;; hir -O2 fn=sumCounted
fn sumCounted (n:int) -> int {nothrow unique}
  (def acc 0:int)
  (for-range i ..< 0:int var(n)
    (block
      (set acc += var(i))))
  var(acc)
```

```wat
;; wat -O1 check fn=sumCounted
contains loop
contains i32.ne
contains br 1
!contains $range_int
!contains $range_iter
```

## Each linked module gets an init guard and its functions a generic entry (BIP025-D3)

The closed-world linker gives every module a `$M<n>_state` guard (0 uninit, 1 initing, 2 done),
a `$M<n>_mod` module value and a `$M<n>_init` function; the entry module's init runs from
`_start` and initializes `lib.ba` once through its guard. Each function is labelled
`$M<module>_fn<id>_<name>`, with a `$generic` entry for first-class calls.

```babble
# babble module=lib.ba
export def twice = fn (x: int): int -> (x * 2)
```

```babble
# skip interpreter-lean: stuck: No such name: import
def lib = import("lib.ba")
def n = 21
println(lib.twice(n))
```

```stdout
42
```

```hir
;; hir -O0,-O1,-O2 fn=twice in=lib.ba
fn twice (x:int) -> int {nothrow unique}
  (*:int var(x) 2:int)
```

```wat
;; wat -O1,-O2 check module
contains (global $M0_state (mut i32) (i32.const 0))
contains (global $M1_state (mut i32) (i32.const 0))
contains (global $M0_mod (mut (ref null $ModuleVal))
contains (global $M1_mod (mut (ref null $ModuleVal))
regex ^  \(func \$M0_init 
regex ^  \(func \$M1_init 
count 1 call $M1_init
regex ^  \(func \$M1_fn\d+_twice \(type \$t\d+\) \(param \$x i32\) \(result i32\)$
regex ^  \(func \$M1_fn\d+_twice\$generic \(type \$GenericCallSig\)
contains (export "_start" (func $_start))
contains (export "_babble_run" (func $_babble_run))
contains (export "_babble_result_js" (func $_babble_result_js))
contains (export "_babble_error_js" (func $_babble_error_js))
```

## The entry module exports its scalar functions to the host (BIP025-I4)

A top-level `export def` function of the entry module whose parameters and result are all scalars becomes a WebAssembly export with its unboxed signature, so the host or another Wasm module links to it directly. A `string` parameter or result, an optional parameter, a function that is not exported, and a name the loader already exports (`_start`) stay internal.

```babble
# skip interpreter-lean: unsupported: 'export'
export def scale = fn (x: double, k: int): double -> (x * k)
export def pos = fn (n: long): bool -> (n > 0)
export def str = fn (s: string): string -> (s)
export def opt = fn (x: int, t: int = 7): int -> (x + t)
export def _start = fn (): int -> (1)
def hide = fn (x: int): int -> (x * 2)
assert(scale(1.5, 2) == 3.0 and pos(long(3)) and str("a") == "a")
assert(opt(1) + hide(2) + _start() == 13)
```

```hir
;; hir -O0,-O1,-O2 fn=scale
fn scale (x:double, k:int) -> double {nothrow unique}
  (*:double var(x) (convert[double] var(k)))
```

```wat
;; wat -O1,-O2 check module
regex ^  \(export "scale" \(func \$M0_fn\d+_scale\)\)$
regex ^  \(export "pos" \(func \$M0_fn\d+_pos\)\)$
regex ^  \(func \$M0_fn\d+_scale \(type \$t\d+\) \(param \$x f64\) \(param \$k i32\) \(result f64\)$
!contains (export "str"
!contains (export "opt"
!contains (export "hide"
count 1 (export "_start"
contains (export "_start" (func $_start))
```
