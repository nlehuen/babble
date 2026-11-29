# BIP045 zoo: Enclosure 4 — Dead-Code, Dead-Store & Exception Pruning

The exhibits of [BIP045](../../../../docs/design/bip045_the-optimization-zoo.md) §6 (`BIP045-I1`): each case is an exhibit's Before program, and its `babble equivalent` block (`BIP029-D12`) is the After program, which must compile to the same canonical HIR at `-O2`. Representation exhibits pin their transformation with `hir` goldens instead, and run their After program in a case of its own. `OptimizationZooTestCase` checks that these programs are the ones the document shows, and checks what only Java can observe (AOT cross-module inlining, JVM bytecode, Wasm at `-O2`).

## Z4.1 — Backward-Liveness Dead-Store & Dead-Accumulator Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirDcePass.java` (`HirLiveness`)*

Computes backward liveness over frame-scoped functions to delete unused local `def`s, overwritten `var` assignments, and even **dead loop-carried accumulators** whose final value is never read — while keeping side-effecting right-hand sides.

> *Soundness boundary:* Dead compound assignments like `dead //= k` or `dead mod= k` are removed only when `k` is provably a non-zero constant, because division by zero must still throw.

```babble
def sumOnly = fn (n: int): int -> (
    var live = 0
    var dead = 1
    var i = 0
    while i < n then (
        live += i
        dead = dead * 3 + 1
        i += 1
    )
    live
)
```

```babble
;; babble equivalent fn=sumOnly
def sumOnly = fn (n: int): int -> (
    var live = 0
    var i = 0
    while i < n then (
        live += i
        i += 1
    )
    live
)
```

## Z4.2 — Unused Pure Expression & `discard(...)` Elimination

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirDcePass.java`*

Drops non-final pure, `nothrow`, `@TERMINATING` expressions whose values are ignored (including unused pure `range` literals, pure `@TERMINATING` `for` loops, and pure `@TERMINATING` interface calls), and removes `discard(pureExpr)` wrappers.

> *Soundness boundary:* Never drops an expression that may throw, perform `io`, mutate state, or fail to terminate (`@TERMINATING` is required so an infinite loop is never silently deleted).

```babble
def work = fn (x: int): int -> (
    discard(x * x + 1)
    discard(0..x)
    x + 1
)
```

```babble
;; babble equivalent fn=work
def work = fn (x: int): int -> (
    x + 1
)
```

## Z4.3 — Unreachable Code Truncation

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirDcePass.java`, `HirSccpPass.java`*

Truncates dead statements immediately following an unconditional control-flow transfer (`return`, `break`, `continue`, or `throw`).

> *Soundness boundary:* Truncation applies strictly within the same sequential statement list after an unconditional jump; enclosing `finally` blocks still run as required by `BIP028`.

```babble
def early = fn io (x: int): int -> (
    if x < 0 then (
        return 0
        println("unreachable")
    )
    x
)
```

```babble
;; babble equivalent fn=early
def early = fn io (x: int): int -> (
    if x < 0 then (
        return 0
    )
    x
)
```

## Z4.4 — Dead `catch` Elimination on `nothrow` `try` Blocks

*Level: `-O1`, `-O2` | Targets: JVM, Wasm | Pass: `HirDcePass.java`*

When a `try` body is statically proven pure, `nothrow`, and `@TERMINATING`, no exception can ever be thrown: all `catch` clauses are deleted, and if there is no `finally`, the `try` wrapper disappears entirely.

> *Soundness boundary:* If the `try` has a non-empty `finally` block, only the dead `catch` clauses are removed while `finally` is preserved.

```babble
def safeAdd = fn (a: int, b: int): int -> (
    try (
        a + b
    ) catch e: exception then (
        -1
    )
)
```

```stderr
Warning: try block cannot throw; catch clause is unreachable
```

```babble
;; babble equivalent fn=safeAdd
def safeAdd = fn (a: int, b: int): int -> (
    a + b
)
```
