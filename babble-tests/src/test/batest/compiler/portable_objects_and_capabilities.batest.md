# Portable objects, 2x3 capability semantics, and collection parity

References: BIP053, BIP064-I4

## Pure-scalar record values and interface companion dispatch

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
;; hir -O0 fn=measure
fn measure (m:obj) -> double {pure unique}
  (call-iface var(m).normSq)
```

```hir
;; hir -O1 fn=measure
fn measure (m:obj) -> double {nothrow unique}
  (+:double (*:double (get-field var(m).x) (get-field var(m).x)) (*:double (get-field var(m).y) (get-field var(m).y)))
```

```hir
;; hir -O2 fn=measure
fn measure (m:obj) -> double {nothrow unique}
  (block
    (def $cse0 (get-field var(m).x))
    (def $cse1 (get-field var(m).y))
    (+:double (*:double var($cse0) var($cse0)) (*:double var($cse1) var($cse1))))
```

## 2x3 capability transitions: mut unique to frozen unique (BIP053)

```babble
# skip interpreter-lean: unsupported: 'export'
export def Counter = class (var n: int) (
    def add = fn mut (d: int) -> (this.n += d)
)
export def makeFrozen = fn (v: int): unique Counter -> (
    def c: mut unique Counter = Counter(v)
    c.add(5)
    freeze(c)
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
  (freeze var(c))
```

```hir
;; hir -O1,-O2 fn=makeFrozen
fn makeFrozen (v:int) -> obj {nothrow unique}
  (def c (direct-new Counter var(v)))
  (set-this-field var(c).n += 5:int)
  (freeze var(c))
```

## Fresh vs borrowed returns under capability annotations (BIP053)

```babble
# skip interpreter-lean: unsupported: 'export'
export def LabelBox = record (tag: string, count: int)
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

## Cycle-collecting mut shared class graph and std/sys.collectCycles()

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def sys = import("std/sys")
def CyclicNode = class (def id: int, var next: mut shared CyclicNode? = null)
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

## Overlap-safe forward RLE ArrayOp.COPY and ArrayOp.FILL (BIP064-I4)

```babble
# skip interpreter-lean: unsupported: 'export'
export def rleExpand = fn (seed: byte): int -> (
    def buf = array of byte (8)
    for i in 0..<2 do (buf.set(i, seed))
    for i in 0..<6 do (buf.set(i + 2, buf.get(i)))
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

## Sibling closure direct calls with transitive per-eval class capture

```babble
# skip interpreter-lean: unsupported: 'export'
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

## Sibling closure calling local per-eval static method and overload set

```babble
# skip interpreter-lean: unsupported: 'export'
export def evalSib = fn (k: int): int -> (
    def C = class (def v: int) static (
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

## Nested records, nullable record fields, and safe-select lowering

```babble
# skip interpreter-lean: unsupported: 'export'
export def V3 = record (x: double, y: double, z: double)
export def Ray = record (o: V3, dx: double) (def ix: double = 1.0 / this.dx)
export def Hit = record (a: V3, r: Ray?)
export def hitX = fn (h: Hit?): double -> (
    def r = h?.r
    if r != null then (r.o.x + r.ix) else (-1.0)
)
def r = Ray(V3(3.0, 0.0, 0.0), 0.5)
assert(hitX(Hit(V3(1.0, 0.0, 0.0), r)) == 5.0 and hitX(null) == -1.0)
```

```hir
;; hir -O0 fn=hitX
fn hitX (h:obj) -> double {nothrow unique}
  (def r (safe-select var(h).r))
  (if (!=:bool var(r) null) (block (+:double (get-field (get-field (narrow.nonnull var(r)).o).x) (get-field (narrow.nonnull var(r)).ix))) (block -1.0:double))
```

```hir
;; hir -O1,-O2 fn=hitX
fn hitX (h:obj) -> double {nothrow unique}
  (def r (safe-select var(h).r))
  (if (!=:bool var(r) null) (+:double (get-field (get-field (narrow.nonnull var(r)).o).x) (get-field (narrow.nonnull var(r)).ix)) -1.0:double)
```

## Direct interface dispatch and borrowed interface return parity (BIP053)

```babble
# skip interpreter-lean: unsupported: 'export'
export def Box = class (var n: int)
export def Src = interface (def pick: fn (f: bool, b: Box): borrowed Box)
def S1 = class () implements Src (
    def pick = fn (f: bool, b: Box): borrowed Box -> (if f then (Box(9)) else (b))
)
export def runSrc = fn io (s: Src, b: Box): int -> (s.pick(false, b).n + s.pick(true, b).n)
assert(runSrc(S1(), Box(2)) == 11)
```

```hir
;; hir -O0 fn=runSrc
fn runSrc (s:obj, b:obj) -> int {io}
  (+:int (get-field (call-iface var(s).pick false:bool var(b)).n) (get-field (call-iface var(s).pick true:bool var(b)).n))
```

```hir
;; hir -O1,-O2 fn=runSrc
fn runSrc (s:obj, b:obj) -> int {io}
  (+:int (get-field (call-iface var(s).pick false:bool var(b)).n) (get-field (call-iface var(s).pick true:bool var(b)).n))
```

## SelfTailCall borrowed heap parameter lifetime parity (BIP053)

```babble
# skip interpreter-lean: unsupported: 'export'
export def Box = class (var n: int)
export def walk = fn (k: int, b: Box, a: int): int -> (
    if k <= 0 then (a) else (recurse(k - 1, Box(b.n + 1), a + b.n))
)
assert(walk(3, Box(2), 0) == 9)
```

```hir
;; hir -O0 fn=walk
fn walk (k:int, b:obj, a:int) -> int {nothrow unique}
  (if (<=:bool var(k) 0:int) (block var(a)) (block (tail-call walk (-:int var(k) 1:int) (direct-new Box (+:int (get-field var(b).n) 1:int)) (+:int var(a) (get-field var(b).n)))))
```

```hir
;; hir -O1,-O2 fn=walk
fn walk (k:int, b:obj, a:int) -> int {nothrow unique}
  (if (<=:bool var(k) 0:int) var(a) (tail-call walk (-:int var(k) 1:int) (direct-new Box (+:int (get-field var(b).n) 1:int)) (+:int var(a) (get-field var(b).n))))
```

## Indexed List subList and covariant record-array for-loop lowering

```babble
# skip interpreter-lean: unsupported: 'export'
def Pair = record (u: int, v: int)
export def sumAll = fn (xs: list of int, a: array of any): int -> (
    var s = 0
    for x in xs.subList(1, 3) do (s += x)
    for p in a do (if p is Pair then (s += p.u * 10 + p.v))
    s
)
assert(sumAll(list(10, 20, 30, 40), (array of Pair).of(Pair(3, 4), Pair(5, 6))) == 140)
```

```hir
;; hir -O0 fn=sumAll
fn sumAll (xs:obj, a:obj) -> int {pure unique}
  (def s 0:int)
  (for x in (jcall List.subList var(xs) 1:int 3:int)
    (block
      (set s += var(x))))
  (for p in var(a)
    (block
      (if (is var(p) Pair) (box (block (set s += (+:int (*:int (get-field (narrow.is[Pair] var(p)).u) 10:int) (get-field (narrow.is[Pair] var(p)).v))))))))
  var(s)
```

```hir
;; hir -O1 fn=sumAll
fn sumAll (xs:obj, a:obj) -> int {pure unique}
  (def s 0:int)
  (for x in (jcall List.subList var(xs) 1:int 3:int)
    (block
      (set s += var(x))))
  (for p in var(a)
    (block
      (if (is var(p) Pair) (box (set s += (+:int (*:int (get-field (narrow.is[Pair] var(p)).u) 10:int) (get-field (narrow.is[Pair] var(p)).v)))))))
  var(s)
```

```hir
;; hir -O2 fn=sumAll
fn sumAll (xs:obj, a:obj) -> int {pure unique}
  (def s 0:int)
  (for x in (jcall List.subList var(xs) 1:int 3:int)
    (block
      (set s += var(x))))
  (for p in var(a)
    (block
      (if (is var(p) Pair) (box (set s += (+:int (*:int (get-field (narrow.is[Pair] var(p)).u) 10:int) (get-field (narrow.is[Pair] var(p)).v)))))))
  var(s)
```
