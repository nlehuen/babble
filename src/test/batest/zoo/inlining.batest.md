# BIP045 zoo: Enclosure 5 — Function Inlining & Higher-Order Specialization

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §7 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

```babble
;; babble module=vec2.ba
export def Vec2 = record (x: double, y: double) (
    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
)
```

## Z5.1 — Small Free-Function & Class/Record Method Inlining

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `InlinePass.java`*

Inlines small (`<= 35` HIR nodes by default, tunable via `-Dbabble.inlineNodes`), non-recursive, capture-free, non-`io` free functions and compiled `record`/class methods, substituting constant or non-reassigned local arguments directly and alpha-renaming locals.

> *Soundness boundary:* Preserves every inlined expression's original source line number (`BIP014-D5`) for exact stack-trace parity with the interpreter; caps expansion at 32 inlines per enclosing function to prevent code bloat.

```babble
def Vec2 = record (x: double, y: double) (
    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
)

def norm2 = fn (v: Vec2): double -> (
    v.dot(v)
)
```

```babble
;; babble equivalent fn=norm2
def Vec2 = record (x: double, y: double) (
    def dot = fn (o: Vec2): double -> (this.x * o.x + this.y * o.y)
)

def norm2 = fn (v: Vec2): double -> (
    v.x * v.x + v.y * v.y
)
```

## Z5.2 — AOT Cross-Module Function & `fastRecord` Method Inlining

*Level: `babblec -O1`, `-O2` | Targets: JVM AOT | Pass: `InlinePass.java`*

During ahead-of-time `babblec` compilation, exports self-contained small (`<= 25` HIR nodes) pure, `nothrow`, `@TERMINATING` functions and `fastRecord` methods across module boundaries so imported math libraries inline cleanly into callers.

> *Soundness boundary:* Only self-contained `pure nothrow @TERMINATING` functions and `fastRecord` methods with no private/module-local references are exported for cross-module inlining, so separate compilation invariants remain intact.

```babble
;; in vec2.ba:
;; export def Vec2 = record (x: double, y: double) (
;;     def dot = fn (o: Vec2): double -> ( this.x * o.x + this.y * o.y )
;; )

def vec2 = import("vec2.ba")
def len2 = fn (v: vec2.Vec2): double -> (
    v.dot(v)
)
```

## Z5.2 — After

The After program of the exhibit, which illustrates the work left at run time rather than an equivalent program, runs in every mode.

```babble
def vec2 = import("vec2.ba")
def len2 = fn (v: vec2.Vec2): double -> (
    v.x * v.x + v.y * v.y
)
```

## Z5.3 — `borrow`-Lambda Devirtualization & Closure Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `InlinePass.java`*

When a higher-order function accepts a `@BORROWED` callback parameter (the default in `BIP016`) and is called with a capture-free lambda literal, inlining substitutes the lambda directly into the call site, turning an indirect closure call into a direct call that inlines on the next fixed-point round — eliminating both the closure allocation and the indirect call!

> *Soundness boundary:* Requires a `@BORROWED` parameter (not `shared`, which might store the closure past the call) and a capture-free lambda literal.

```babble
def applyTwice = fn calling f (x: int, f: fn (int): int): int -> (
    f(f(x))
)

def quad = fn (n: int): int -> (
    applyTwice(n, fn (v: int): int -> (v * 2))
)
```

```babble
;; babble equivalent fn=quad
def quad = fn (n: int): int -> (
    def v = n * 2
    v * 2
)
```
