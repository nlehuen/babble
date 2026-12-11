# BIP045 zoo: Feeding Time — How the Animals Cooperate

[← Enclosure 9 — Representation, Lowering & Backend Optimizations](representation_and_backends.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md)

The exhibits of [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md) §12 (`BIP045-I1`), which describes them and links here: each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` or `wat` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that the document links every exhibit to its case, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode).

<a id="Showcase-A"></a>

## Showcase A — Five-Step Joint Pipeline Saturation (`-O2`)

Exhibit [Showcase A](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Showcase-A) of BIP045.

```babble
;; skip interpreter-lean: unsupported: 'list'
def encode = fn axiom pure nothrow monotone injective (x: int): double -> (
    x * 10.0 + 5.0
)

def jointSat = fn (): double -> (
    def scores = list of double ()
    for x in 0..5000 then (scores.add(encode(x)))
    var total = 0.0
    for s in scores then (
        if s <= encode(50) then (total += s)
    )
    total
)
```

```babble
;; babble equivalent fn=jointSat
def jointSat = fn (): double -> (
    var total = 0.0
    ;; Zero list allocation, zero filter branch, 51 iterations instead of 5,001!
    for x in 0..50 then (
        def s = x * 10.0 + 5.0
        total += s
    )
    total
)
```

<a id="Showcase-B"></a>

## Showcase B — Zero-Allocation Vector Math (`-O1`)

Exhibit [Showcase B](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Showcase-B) of BIP045.

```babble
;; babble large="BIP045 exhibit kept verbatim"
;; skip babblebabble: uses Java classes
def Vec2 = record (x: double, y: double) (
    def plus = fn (o: Vec2): Vec2 -> (Vec2(this.x + o.x, this.y + o.y))
    def scale = fn (k: double): Vec2 -> (Vec2(this.x * k, this.y * k))
)

def march = fn (n: int, k: double): double -> (
    var pos = Vec2(0.0, 0.0)
    for _ in 0..<n then (
        def step = Vec2(1.0, 2.0).scale(java.lang.Math.sqrt(k))
        pos = pos.plus(step)
    )
    pos.x + pos.y
)
```

```hir
;; hir -O0 fn=march
fn march (n:int, k:double) -> double {nothrow unique}
  (def pos (record-new Vec2 0.0:double 0.0:double))
  (for-range _ ..< 0:int var(n)
    (block
      (def step (call-method (record-new Vec2 1.0:double 2.0:double).scale (jcall Math.sqrt var(k))))
      (set pos (call-method var(pos).plus var(step)))))
  (+:double (get-field var(pos).x) (get-field var(pos).y))
```

```hir
;; hir -O2 fn=march
fn march (n:int, k:double) -> double {nothrow unique}
  (block
    (def $sr_pos_0 0.0:double)
    (def $sr_pos_1 0.0:double))
  (block
    (def $licm0 (jcall Math.sqrt var(k)))
    (for-range _ ..< 0:int var(n)
      (block
        (block
          (def $sr_step_0 (*:double 1.0:double var($licm0)))
          (def $sr_step_1 (*:double 2.0:double var($licm0))))
        (block
          (def $sr_t0 (+:double var($sr_pos_0) var($sr_step_0)))
          (def $sr_t1 (+:double var($sr_pos_1) var($sr_step_1)))
          (set $sr_pos_0 var($sr_t0))
          (set $sr_pos_1 var($sr_t1))))))
  (+:double var($sr_pos_0) var($sr_pos_1))
```

<a id="Showcase-B-After"></a>

## Showcase B — After

The After program of exhibit [Showcase B](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md#Showcase-B), which shows the work left at run time rather than an equivalent program, runs in every mode.

```babble
;; skip babblebabble: uses Java classes
def march = fn (n: int, k: double): double -> (
    var pos_x = 0.0
    var pos_y = 0.0
    def licm0 = java.lang.Math.sqrt(k)
    for _ in 0..<n then (
        pos_x = pos_x + 1.0 * licm0
        pos_y = pos_y + 2.0 * licm0
    )
    pos_x + pos_y
)
```

[← Enclosure 9 — Representation, Lowering & Backend Optimizations](representation_and_backends.batest.md) · [BIP045](../../../../../docs/design/05-reference/bip045_the-optimization-zoo.md)
