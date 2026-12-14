# Native C++17 objects, 2x3 capability smart pointers, and cycle-ring invariants

References: BIP050-I2, BIP050-D2, BIP050-D3, BIP050-D5, BIP053, BIP064-I4

## Unboxed <= 32 B pure-scalar record value structs and interface companion dispatch (BIP050-D5)

```babble
def Metric = interface (
    def normSq: fn (): double
)
def Vec2 = record (x: double, y: double) implements Metric (
    def normSq = fn (): double -> (this.x * this.x + this.y * this.y)
)
def measure = fn (m: Metric): double -> (m.normSq())
println(measure(Vec2(3.0, 4.0)))
```

```stdout
25.0
```

```hir
;; hir -O0,-O1 fn=measure
fn measure (m:obj) -> double {pure unique}
  (call-iface var(m).normSq)
```

```hir
;; hir -O2 fn=measure
fn measure (m:obj) -> double {pure unique}
  (call-iface var(m).normSq)
```

```cpp
// cpp -O1,-O2 check module
contains struct Pod_
contains struct ITable_
contains kIsAcyclic = true
```

## 2x3 capability smart pointers: mut unique to frozen unique_ptr (BIP050-D2, BIP053)

```babble
;; skip interpreter-lean: unsupported: 'export'
export def Counter = class (var n: int) (
    def add = fn mut (d: int) -> (this.n += d)
)
export def makeFrozen = fn (v: int): unique Counter -> (
    def c: mut unique Counter = Counter(v)
    c.add(5)
    freeze(move(c))
)
println(makeFrozen(37).n)
```

```stdout
42
```

```hir
;; hir -O0 fn=makeFrozen
fn makeFrozen (v:int) -> obj {nothrow unique}
  (def c (direct-new Counter var(v)))
  (call-method var(c).add 5:int)
  (freeze (move var(c)))
```

```hir
;; hir -O1,-O2 fn=makeFrozen
fn makeFrozen (v:int) -> obj {nothrow unique}
  (def c (direct-new Counter var(v)))
  (set-this-field var(c).n += 5:int)
  (freeze (move var(c)))
```

```cpp
// cpp -O1,-O2 check module
contains babble::unique_ptr<
contains babble::bb_freeze
```

## Allocating vs zero-RC borrowed returns via loan_ptr (BIP050-D2, BIP053)

```babble
;; skip interpreter-lean: unsupported: 'export'
export def LabelBox = record (tag: string, count: int) ()
export def borrowOrFresh = fn (fresh: bool, existing: LabelBox): borrowed LabelBox -> (
    if fresh then (LabelBox("new", 9)) else (existing)
)
def b = LabelBox("old", 1)
println(borrowOrFresh(false, b).tag, ":", borrowOrFresh(true, b).count)
```

```stdout
old:9
```

```hir
;; hir -O0 fn=borrowOrFresh
fn borrowOrFresh (fresh:bool, existing:obj) -> obj {nothrow unique}
  (if var(fresh) (block (record-new LabelBox "new" 9:int)) (block var(existing)))
```

```hir
;; hir -O1,-O2 fn=borrowOrFresh
fn borrowOrFresh (fresh:bool, existing:obj) -> obj {nothrow unique}
  (if var(fresh) (record-new LabelBox "new" 9:int) var(existing))
```

```cpp
// cpp -O1,-O2 check module
contains babble::loan_ptr<
```

## Negative-offset mut shared cycle-collector hooks on non-acyclic classes (BIP050-D3)

```babble
;; skip interpreter-lean: unsupported: non-null assertion '!'
def sys = import("std/sys")
def CyclicNode = class (def id: int, var next: mut shared CyclicNode? = null) ()
def linkTwo = fn io (): int -> (
    def a: mut shared CyclicNode = CyclicNode(1)
    def b: mut shared CyclicNode = CyclicNode(2)
    a.next = b
    b.next = a
    discard(sys.collectCycles())
    a.next!.id
)
println(linkTwo())
```

```stdout
2
```

```hir
;; hir -O0 fn=linkTwo
fn linkTwo () -> int {io}
  (def a (direct-new CyclicNode 1:int))
  (def b (direct-new CyclicNode 2:int))
  (set-this-field var(a).next var(b))
  (set-this-field var(b).next var(a))
  (call name(discard) (call-fn std/sys#collectCycles))
  (get-field (nonnull (get-field var(a).next)).id)
```

```hir
;; hir -O1 fn=linkTwo
fn linkTwo () -> int {io}
  (def a (direct-new CyclicNode 1:int))
  (def b (direct-new CyclicNode 2:int))
  (set-this-field var(a).next var(b))
  (set-this-field var(b).next var(a))
  (get-field (nonnull (get-field var(a).next)).id)
```

```hir
;; hir -O2 fn=linkTwo
fn linkTwo () -> int {io}
  (def a (direct-new CyclicNode 1:int))
  (def b (direct-new CyclicNode 2:int))
  (set-this-field var(a).next var(b))
  (set-this-field var(b).next var(a))
  (get-field (nonnull (get-field var(a).next)).id)
```

```cpp
// cpp -O1,-O2 check module
contains kIsAcyclic = false
contains babble::mut_shared_ptr<
contains babble::bb_collect_cycles
```

## Overlap-safe forward RLE ArrayOp.COPY and ArrayOp.FILL (BIP064-I4, BIP050-I2)

```babble
;; skip interpreter-lean: unsupported: 'export'
export def rleExpand = fn (seed: byte): int -> (
    def buf = array of byte (8)
    for i in 0..<2 then (buf.set(i, seed))
    for i in 0..<6 then (buf.set(i + 2, buf.get(i)))
    int(buf.get(7))
)
println(rleExpand(byte(9)))
```

```stdout
9
```

```hir
;; hir -O0,-O1 fn=rleExpand
fn rleExpand (seed:byte) -> int {pure unique}
  (def buf (array-new SIZE 8:int))
  (for-range i#1 ..< 0:int 2:int
    (block
      (array-op SET var(buf) var(i#1) var(seed))))
  (for-range i#2 ..< 0:int 6:int
    (block
      (array-op SET var(buf) (+:int var(i#2) 2:int) (array-op GET var(buf) var(i#2)))))
  (proven-convert[int] (array-op GET var(buf) 7:int))
```

```hir
;; hir -O2 fn=rleExpand
fn rleExpand (seed:byte) -> int {pure unique}
  (def buf (array-new SIZE 8:int))
  (array-op FILL var(buf) 0:int 2:int var(seed))
  (array-op COPY var(buf) 2:int var(buf) 0:int 6:int)
  (proven-convert[int] (array-op GET var(buf) 7:int))
```

```cpp
// cpp -O2 check fn=rleExpand
contains babble::bb_prim_arr_fill
contains babble::bb_prim_arr_copy
```

## Sibling closure direct calls with transitive per-eval class capture (BIP050-I2, BIP050-I4)

```babble
;; skip interpreter-lean: unsupported: 'export'
export def evalBvh = fn (k: int): int -> (
    def N = interface (def f: fn (x: int): int)
    def L = class (def v: int) implements N (def f = fn (x: int): int -> (this.v + x + k))
    def build = fn (lo: int, hi: int): N -> (
        if hi - lo <= 1 then (L(lo)) else (recurse(lo, (lo + hi) // 2))
    )
    def run = fn (): int -> (build(3, 7).f(5))
    run()
)
println(evalBvh(10))
```

```stdout
18
```

```hir
;; hir -O0,-O1,-O2 fn=evalBvh
fn evalBvh (k:int) -> int {pure unique}
  (def N (iface-ref N))
  (def L (class-ref L))
  (def build (fn-ref build))
  (def run (fn-ref run))
  (call-fn run)
```

```cpp
// cpp -O2 check module
contains reinterpret_cast<const Env_
```

## Sibling closure calling local per-eval static method and overload set (BIP050-I2, BIP050-I4)

```babble
;; skip interpreter-lean: unsupported: 'export'
export def evalSib = fn (k: int): int -> (
    def C = class (def v: int) () static (
        def bonus = fn (): int -> (k * 2)
    )
    def ov = overload(
        fn (n: int): int -> (C(n).v + k),
        fn (s: string): int -> (s.length() + k)
    )
    def run = fn (x: int | string): int -> (C.bonus() + ov(4) + ov(x))
    run("ab")
)
println(evalSib(10))
```

```stdout
46
```

```hir
;; hir -O0,-O1,-O2 fn=evalSib
fn evalSib (k:int) -> int {nothrow unique}
  (def C (class-ref C))
  (def ov (overload (fn-ref ov#1) (fn-ref ov#2)))
  (def run (fn-ref run))
  (call-fn run "ab")
```

```cpp
// cpp -O2 check module
contains babble::TypeIds::kOverloadSet
```
