# BIP045 zoo: Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP)

[← Enclosure 5 — Function Inlining & Higher-Order Specialization](inlining.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 7 — Loop Motion & Predicate Reordering →](loop_motion.batest.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §8 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Z6.1"></a>

## Z6.1 — `record` Projection Beta-Reduction

Exhibit [Z6.1](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.1) of BIP045.

```babble
def Pair = record (a: int, b: int) ()

def firstSum = fn (x: int, y: int): int -> (
    Pair(x + y, x - y).a
)
```

```babble
;; babble equivalent fn=firstSum
def firstSum = fn (x: int, y: int): int -> (
    x + y
)
```

<a id="Z6.2"></a>

## Z6.2 — `match` Record Destructuring SROA

Exhibit [Z6.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.2) of BIP045.

```babble
;; skip interpreter-lean: unsupported: 'match'
def Point = record (x: int, y: int) ()

def manhattan = fn (a: int, b: int): int -> (
    match Point(a, b)
        case is Point(def x, def y) then (x + y)
)
```

```hir
;; hir -O0 fn=manhattan
fn manhattan (a:int, b:int) -> int {nothrow unique}
  (match (record-new Point var(a) var(b))
    (case (record-pat Point x=(bind x) y=(bind y)) (block (+:int var(x) var(y)))))
```

```hir
;; hir -O2 fn=manhattan
fn manhattan (a:int, b:int) -> int {nothrow unique}
  (block
    (def x var(a))
    (def y var(b))
    (+:int var(a) var(b)))
```

<a id="Z6.2-After"></a>

## Z6.2 — After

The After program of exhibit [Z6.2](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.2), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def manhattan = fn (a: int, b: int): int -> (
    def x = a
    def y = b
    x + y
)
```

<a id="Z6.3"></a>

## Z6.3 — Non-Escaping Local `record` Scalarization (SROA)

Exhibit [Z6.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.3) of BIP045.

```babble
def Vec2 = record (x: double, y: double) (
    def plus = fn (o: Vec2): Vec2 -> (Vec2(this.x + o.x, this.y + o.y))
)

def walk = fn (n: int): double -> (
    var p = Vec2(0.0, 0.0)
    for _ in 0..<n then (
        p = p.plus(Vec2(1.0, 2.0))
    )
    p.x + p.y
)
```

```hir
;; hir -O0 fn=walk
fn walk (n:int) -> double {nothrow unique}
  (def p (record-new Vec2 0.0:double 0.0:double))
  (for-range _ ..< 0:int var(n)
    (block
      (set p (call-method var(p).plus (record-new Vec2 1.0:double 2.0:double)))))
  (+:double (get-field var(p).x) (get-field var(p).y))
```

```hir
;; hir -O2 fn=walk
fn walk (n:int) -> double {nothrow unique}
  (block
    (def $sr_p_0 0.0:double)
    (def $sr_p_1 0.0:double))
  (for-range _ ..< 0:int var(n)
    (block
      (block
        (def $sr_t0 (+:double var($sr_p_0) 1.0:double))
        (def $sr_t1 (+:double var($sr_p_1) 2.0:double))
        (set $sr_p_0 var($sr_t0))
        (set $sr_p_1 var($sr_t1)))))
  (+:double var($sr_p_0) var($sr_p_1))
```

<a id="Z6.3-After"></a>

## Z6.3 — After

The After program of exhibit [Z6.3](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.3), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def walk = fn (n: int): double -> (
    var p_x = 0.0
    var p_y = 0.0
    for _ in 0..<n then (
        p_x = p_x + 1.0
        p_y = p_y + 2.0
    )
    p_x + p_y
)
```

<a id="Z6.4"></a>

## Z6.4 — Flattened `$unboxed` Entry Points for `borrow` `record` Parameters

Exhibit [Z6.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.4) of BIP045.

```babble
def Vec3 = record (x: double, y: double, z: double) ()

def heavyScore = fn (a: Vec3, b: Vec3): double -> (
    ;; Non-trailing return keeps heavyScore out of InlinePass;
    ;; UnboxedBorrowSpecializer still flattens `a` and `b` into 6 scalar params:
    if a.x < 0.0 then (return 0.0)
    a.x * b.x + a.y * b.y + a.z * b.z
)

def caller = fn (t: double): double -> (
    heavyScore(Vec3(t, t + 1.0, t + 2.0), Vec3(1.0, 2.0, 3.0))
)
```

```hir
;; hir -O2 fn=heavyScore$unboxed
fn heavyScore$unboxed (a$x:double, a$y:double, a$z:double, b$x:double, b$y:double, b$z:double) -> double {nothrow unique}
  (block
    (if (<:bool var(a$x) 0.0:double) (return 0.0:double))
    (+:double (+:double (*:double var(a$x) var(b$x)) (*:double var(a$y) var(b$y))) (*:double var(a$z) var(b$z))))
```

```hir
;; hir -O2 fn=caller
fn caller (t:double) -> double {nothrow unique}
  (call-fn heavyScore$unboxed var(t) (+:double var(t) 1.0:double) (+:double var(t) 2.0:double) 1.0:double 2.0:double 3.0:double)
```

<a id="Z6.4-After"></a>

## Z6.4 — After

The After program of exhibit [Z6.4](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.4), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def heavyScore_unboxed = fn (
    a_x: double, a_y: double, a_z: double,
    b_x: double, b_y: double, b_z: double
): double -> (
    if a_x < 0.0 then (return 0.0)
    a_x * b_x + a_y * b_y + a_z * b_z
)

def caller = fn (t: double): double -> (
    heavyScore_unboxed(t, t + 1.0, t + 2.0, 1.0, 2.0, 3.0)
)
```

<a id="Z6.5"></a>

## Z6.5 — FBIP Collection Reuse (`unique` + `move`)

Exhibit [Z6.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.5) of BIP045.

```babble
;; skip interpreter-lean: unsupported: 'list'
def pushItem = fn (xs: mut unique list of int, v: int): mut unique list of int -> (
    def res = list(from: move(xs))
    res.add(v)
    res
)
```

```hir
;; hir -O0 fn=pushItem
fn pushItem (xs:obj, v:int) -> obj {unique}
  (def res (core-new list from=(move var(xs))))
  (jcall List.add var(res) var(v))
  var(res)
```

```hir
;; hir -O2 fn=pushItem
fn pushItem (xs:obj, v:int) -> obj {unique}
  (def res (core-new list$reuse from=(move var(xs))))
  (jcall List.add var(res) var(v))
  var(res)
```

<a id="Z6.5-After"></a>

## Z6.5 — After

The After program of exhibit [Z6.5](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.5), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def pushItem = fn (xs: mut unique list of int, v: int): mut unique list of int -> (
    ;; `xs` is proven unaliased and dead after `move(xs)`:
    ;; reuses `xs` directly in place (falling back to copy only for non-ArrayList inputs)
    xs.add(v)
    xs
)
```

<a id="Z6.6"></a>

## Z6.6 — FBIP In-Place Mutable `record` Reuse

Exhibit [Z6.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.6) of BIP045.

```babble
def Bucket = record (items: list of int, count: int) ()

def bump = fn (b: unique Bucket): Bucket -> (
    Bucket(b.items, b.count + 1)
)
```

```hir
;; hir -O0 fn=bump
fn bump (b:obj) -> obj {nothrow unique}
  (record-new Bucket (get-field var(b).items) (+:int (get-field var(b).count) 1:int))
```

```hir
;; hir -O2 fn=bump
fn bump (b:obj) -> obj {nothrow unique}
  (record-new Bucket (get-field var(b).items) (+:int (get-field var(b).count) 1:int))
```

<a id="Z6.6-After"></a>

## Z6.6 — After

The After program of exhibit [Z6.6](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Z6.6), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
def Bucket = record (items: list of int, count: int) ()

def bump = fn (b: unique Bucket): Bucket -> (
    ;; All new field values are computed first, then written into `b`'s fields in place:
    def newItems = b.items
    def newCount = b.count + 1
    ;; (in-place reuse of `b` — zero Bucket allocation)
    Bucket(newItems, newCount)
)
```

[← Enclosure 5 — Function Inlining & Higher-Order Specialization](inlining.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) · [Enclosure 7 — Loop Motion & Predicate Reordering →](loop_motion.batest.md)
