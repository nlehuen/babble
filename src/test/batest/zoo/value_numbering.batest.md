# BIP045 zoo: Enclosure 3 — Value Numbering, CSE & Store Forwarding (`-O2`)

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §5 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

## Z3.1 — Dominator-Scoped Global Value Numbering (GVN) & Lazy CSE

*Level: `-O2` | Targets: JVM, Wasm | Pass: `HirAeGraphPass.java`*

Tracks value numbers down the dominator tree for pure arithmetic, pure deterministic Babble/Java calls, field reads, `arr.size()`, and module export reads. When a dominated expression computes a value already computed earlier, it reuses an existing live variable (zero cost) or lazily hoists a `def $cse0 = ...` right before the first occurrence.

> *Soundness boundary:* Never merges calls that return fresh mutable objects (like `list()` or mutable class instances) because two calls must return distinct identities (`not same(list(), list())`).

```babble
def hypot2 = fn (d: double): double -> (
    def a = java.lang.Math.sqrt(d) + 1.0
    def b = java.lang.Math.sqrt(d) * 2.0
    a + b
)
```

```babble
;; babble equivalent fn=hypot2
def hypot2 = fn (d: double): double -> (
    def cse0 = java.lang.Math.sqrt(d)
    def a = cse0 + 1.0
    def b = cse0 * 2.0
    a + b
)
```

## Z3.2 — Commutative Operand Canonicalization in GVN

*Level: `-O2` | Targets: JVM, Wasm | Pass: `HirAeGraphPass.java`*

Canonicalizes operand order by value ID for commutative binary operators (`+`, `*`, `==`, `!=` — never string `+`) and `commutative` Babble/Java functions so swapped expressions receive the exact same value number.

> *Soundness boundary:* Only pure deterministic `nothrow @TERMINATING` calls marked `commutative` (verified by `AlgebraicVerifier` or curated axiom) have their arguments canonicalized.

```babble
def mix = fn commutative (a: int, b: int): int -> (
    a * a + b * b + 1
)

def sym = fn (x: int, y: int): int -> (
    mix(x, y) + mix(y, x)
)
```

```babble
;; babble equivalent fn=sym
def mix = fn commutative (a: int, b: int): int -> (
    a * a + b * b + 1
)

def sym = fn (x: int, y: int): int -> (
    def cse0 = mix(x, y)
    cse0 + cse0
)
```

## Z3.3 — Alias-Partitioned Store-to-Load Forwarding (RLE)

*Level: `-O2` | Targets: JVM, Wasm | Pass: `HirAeGraphPass.java`*

Forwards a dominating store `obj.x = v` directly to subsequent dominated reads `obj.x` (on both Babble class fields and Java fields), keeping forwarded values alive across writes to **provably disjoint alias classes** (such as `frozen` objects or distinct `unique` parameters).

> *Soundness boundary:* Any write to a potentially aliasing `shared` class or any impure call bumps the shared memory epoch and immediately invalidates forwarded `shared` loads, while leaving `frozen` and disjoint `unique` loads intact.

```babble
def Box = class (v0: int) (
    var v = v0
    def setAndDouble = fn mut (nv: int): int -> (
        this.v = nv
        this.v + this.v
    )
)

def disjoint = fn (unique a: Box, unique b: Box): int -> (
    def x = a.v
    b.v = 20  ;; disjoint unique param: cannot alias `a`!
    x + a.v
)
```

```babble
;; babble equivalent fn=Box.setAndDouble fn=disjoint
def Box = class (v0: int) (
    var v = v0
    def setAndDouble = fn mut (nv: int): int -> (
        this.v = nv
        nv + nv
    )
)

def disjoint = fn (unique a: Box, unique b: Box): int -> (
    def x = a.v
    b.v = 20
    x + x
)
```
