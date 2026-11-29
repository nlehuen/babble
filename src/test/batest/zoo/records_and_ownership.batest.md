# BIP045 zoo: Enclosure 6 — `record` & Ownership Optimizations (SROA & FBIP)

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §8 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

## Z6.1 — `record` Projection Beta-Reduction

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `RecordBetaReducer.java`*

Reduces immediate field projection from a freshly constructed `fastRecord` (`Pair(a, b).first -> a`) without allocating the `record` at all — often triggered right after `InlinePass` inlines a method that returns a `record`.

> *Soundness boundary:* If an unselected sibling argument has side effects (e.g., `Pair(x, log()).a`), all arguments are still evaluated strictly left-to-right and the chosen field is saved in a temporary local before returning it.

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

## Z6.2 — `match` Record Destructuring SROA

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `RecordBetaReducer.java`, `ScalarReplacePass.java`*

When `match` destructures an immediate `RecordNew` or a scalarized local `record` variable, resolves the matching arm statically and binds the field values straight into locals — zero `record` allocation and zero runtime type tests!

> *Soundness boundary:* Requires unguarded matching arm with direct field bindings or wildcards, and pure skipped earlier arms; falls back to normal `match` codegen when a guard or nested pattern needs runtime testing.

```babble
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

## Z6.2 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def manhattan = fn (a: int, b: int): int -> (
    def x = a
    def y = b
    x + y
)
```

## Z6.3 — Non-Escaping Local `record` Scalarization (SROA)

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `ScalarReplacePass.java`*

Replaces non-escaping local `record` variables — including loop-carried `var`s reassigned to fresh `record`s, copies, and `if` joins — with separate unboxed scalar locals for each field, eliminating all heap allocation inside hot loops!

> *Soundness boundary:* Any use of the local other than field projection, `match` destructuring, or copying into another non-escaping local (e.g., returning it, storing it in a list, or passing it to a non-inlined, non-unboxed call) disqualifies it via fixed-point escape analysis.

```babble
def Vec2 = record (x: double, y: double) (
    def plus = fn (o: Vec2): Vec2 -> (Vec2(this.x + o.x, this.y + o.y))
)

def walk = fn (n: int): double -> (
    var p = Vec2(0.0, 0.0)
    for i in 0..<n then (
        p = p.plus(Vec2(1.0, 2.0))
    )
    p.x + p.y
)
```

```hir
;; hir -O0 fn=walk
fn walk (n:int) -> double {nothrow unique}
  (def p (record-new Vec2 0.0:double 0.0:double))
  (for-range i ..< 0:int var(n)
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
  (for-range i ..< 0:int var(n)
    (block
      (block
        (def $sr_t0 (+:double var($sr_p_0) 1.0:double))
        (def $sr_t1 (+:double var($sr_p_1) 2.0:double))
        (set $sr_p_0 var($sr_t0))
        (set $sr_p_1 var($sr_t1)))))
  (+:double var($sr_p_0) var($sr_p_1))
```

## Z6.3 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def walk = fn (n: int): double -> (
    var p_x = 0.0
    var p_y = 0.0
    for i in 0..<n then (
        p_x = p_x + 1.0
        p_y = p_y + 2.0
    )
    p_x + p_y
)
```

## Z6.4 — Flattened `$unboxed` Entry Points for `borrow` `record` Parameters

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `UnboxedBorrowSpecializer.java`*

For non-inlined, capture-free functions taking `@BORROWED` `record` parameters accessed solely via field reads, synthesizes a companion `$unboxed` function accepting the record's fields as flat scalar parameters and rewrites qualifying call sites so callers never allocate a temporary `record` just to pass it!

> *Soundness boundary:* Skips recursive functions, closures with captured locals, and parameters that escape or are reassigned; respects JVM's 250-slot parameter limit.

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

## Z6.4 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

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

## Z6.5 — FBIP Collection Reuse (`unique` + `move`)

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `FbipReusePass.java`*

Rewrites `list(from: move(xs))`, `set(from: move(s))`, and `map(from: move(m))` on a statically `unique`, non-frozen collection into Functional-But-In-Place (FBIP) reuse — mutating the moved collection's backing storage directly instead of allocating and copying a new collection!

> *Soundness boundary:* Never reuses `frozen` or deeply immutable inputs, and falls back dynamically to a fresh copy if the runtime instance is not an exact mutable `ArrayList` / `LinkedHashSet` / `LinkedHashMap` (e.g., `sortedmap` or `List.of()`).

```babble
def pushItem = fn (unique xs: list of int, v: int): list of int -> (
    def res = list(from: move(xs))
    res.add(v)
    res
)
```

```hir
;; hir -O0 fn=pushItem
fn pushItem (xs:obj, v:int) -> obj {pure unique}
  (def res (core-new list from=(move var(xs))))
  (jcall List.add var(res) var(v))
  var(res)
```

```hir
;; hir -O2 fn=pushItem
fn pushItem (xs:obj, v:int) -> obj {pure unique}
  (def res (core-new list$reuse from=(move var(xs))))
  (jcall List.add var(res) var(v))
  var(res)
```

## Z6.5 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def pushItem = fn (unique xs: list of int, v: int): list of int -> (
    ;; `xs` is proven unaliased and dead after `move(xs)`:
    ;; reuses `xs` directly in place (falling back to copy only for non-ArrayList inputs)
    xs.add(v)
    xs
)
```

## Z6.6 — FBIP In-Place Mutable `record` Reuse

*Level: `-O1`, `-O2` | Targets: JVM only | Pass: `FbipReusePass.java`*

Inside a function taking a `unique` parameter `p` of a non-deeply-immutable local `fastRecord` (one containing a mutable component, where `EffectChecker` enforces strict sole ownership) that does not escape, rewrites a tail-position `R(e1, e2, ...)` construction to evaluate all field arguments and overwrite `p`'s fields in place — zero allocation!

> *Soundness boundary:* Intentionally disabled on WebAssembly 3.0 (`BIP025-D11`) so WasmGC `record` struct fields stay strictly immutable, and disabled on deeply immutable records (`record Vec3(...)`) where `EffectChecker` permits aliased callers.

```babble
def Bucket = record (items: list of int, count: int) ()

def bump = fn (unique b: Bucket): Bucket -> (
    Bucket(b.items, b.count + 1)
)
```

```hir
;; hir -O0 fn=bump
fn bump (b:obj) -> obj {nothrow}
  (record-new Bucket (get-field var(b).items) (+:int (get-field var(b).count) 1:int))
```

```hir
;; hir -O2 fn=bump
fn bump (b:obj) -> obj {nothrow}
  (record-reuse var(b) Bucket (get-field var(b).items) (+:int (get-field var(b).count) 1:int))
```

## Z6.6 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def Bucket = record (items: list of int, count: int) ()

def bump = fn (unique b: Bucket): Bucket -> (
    ;; All new field values are computed first, then written into `b`'s fields in place:
    def newItems = b.items
    def newCount = b.count + 1
    ;; (in-place reuse of `b` — zero Bucket allocation)
    Bucket(newItems, newCount)
)
```
