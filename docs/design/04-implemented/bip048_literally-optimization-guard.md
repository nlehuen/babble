# BIP048: `literally` optimization guard

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
|----------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 048                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Date**       | 2026-11-29                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Status**     | Implemented (`BIP048-D1`–`BIP048-D10` settled; `BIP048-I1`–`BIP048-I4` implemented, see §9)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Depends on** | Predicate-free single-bracket `()` grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md), `RM006`), pure-by-default effects ([bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md), `RM008`), self tail calls & `forever` ([bip024_tail-calls.md](bip024_tail-calls.md)), unified structured `HIR` & `-O1`/`-O2` Nanopass optimizer ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md), [bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md), [bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md), `RM018`), `.batest.md` v2 & IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)) |
| **Scope**      | A `literally ( ... )` expression-level optimization barrier that preserves its body at `-O0` HIR under `-O1`/`-O2`, acts as an opaque, non-removable, non-hoistable value boundary to surrounding code, remains transparent to Babble's static type and effect systems, prints as `(literally ...)` in canonical HIR goldens, lowers cleanly to the interpreter, JVM bytecode, and WebAssembly 3.0, and aligns `forever` (`BIP024-D9`) to the same `forever ( ... )` block syntax                                                                                                                                                                                                                                                                                                                                                                               |

---

## 1. Summary & Motivation

### 1.1 The problem

Babble's `-O1` and `-O2` optimizer ([BIP014](../06-archived/bip014_optimization-passes.md), [BIP039](../06-archived/bip039_mir-deorbitation.md), [BIP042](bip042_egraph-pipeline-rewrites.md), catalogued in [BIP045](../05-reference/bip045_the-optimization-zoo.md)) aggressively folds constants, propagates values and scalar bounds across branches (`HirSccpPass`, [BIP047](bip047_scalar-bounds.md)), deduplicates pure subexpressions (`HirAeGraphPass`), rewrites algebraic identities and loops (`HirEGraphSimplifyPass`, `PipelineRewritePass`), scalar-replaces `record`s (`ScalarReplacePass`), hoists loop-invariant expressions (`HirLicmPass`), and eliminates dead code (`HirDcePass`).

That aggressiveness creates friction in three concrete situations:

1. **Writing `.batest.md` optimizer and backend tests:**
   Testing a specific `-O1`/`-O2` optimization or backend lowering (e.g., testing how `x + 1` lowers when `x` is a runtime `int`, verifying division-by-zero traps at runtime, or checking `HirEmitter` / `WasmWriter` codegen for an arithmetic op) currently forces authors to invent dummy parameters, wrapper functions, mutable `var` globals, or `io`/`volatile` tricks just to stop constant folding or DCE from collapsing the entire test to a single constant.
2. **Micro-benchmarking:**
   Timing a pure computation in a loop requires preventing the compiler from hoisting the computation out of the loop, folding its constant inputs, deduplicating repeated calls, or eliminating the unused result via DCE.
3. **Inspecting exact emitted bytecode or WebAssembly:**
   When debugging `HirEmitter` or `WasmWriter` with `-Dbabble.dumpIr=hir` or `-Dbabble.dumpClasses`, authors occasionally need to freeze one subexpression at its `-O0` shape while letting the rest of the function optimize normally.

### 1.2 What this proposal introduces

`BIP048` adds a single keyword, **`literally`**, taking a parenthesized block:

```babble
;; The addition (3 + 4) is NOT constant-folded at -O1/-O2,
;; `x` is opaque to surrounding passes (so `x + 1` is NOT folded to 8),
;; and `literally (...)` is never dropped by DCE even if unused.
def x = literally ( 3 + 4 )
x + 1
```

Its core invariant is simple:

> **Inside `literally ( ... )`, `-O1` and `-O2` produce the exact same HIR as `-O0`.**
> Outside `literally ( ... )`, the expression produces an opaque value of the block's static type that is immune to DCE, CSE, and LICM hoisting, while remaining completely transparent to Babble's static type and effect systems.

---

## 2. State of the Art (SOTA)

Production compilers and benchmarking harnesses solve optimization-barrier and de-optimization problems across three distinct granularities: **value barriers** (library intrinsics), **function-level de-optimization attributes**, and **region/statement-level barriers**.

|           Ecosystem            |                             Mechanism                              |      Granularity       |             Stops DCE?              |            Stops folding *inside* args?             |  Stops CSE / LICM?  |                        Runtime cost                        |
|--------------------------------|--------------------------------------------------------------------|------------------------|-------------------------------------|-----------------------------------------------------|---------------------|------------------------------------------------------------|
| **Rust**                       | `std::hint::black_box(x)`                                          | Value                  | Yes                                 | **No** (`black_box(3 + 4)` folds to `black_box(7)`) | Yes (opaque output) | Near-zero (inline asm / dummy fence)                       |
| **C / C++ (Google Benchmark)** | `benchmark::DoNotOptimize(x)`, `ClobberMemory()`                   | Value / memory         | Yes                                 | **No** (arg evaluated before barrier)               | Yes                 | Near-zero (`asm volatile("" : "+r,m"(x))`)                 |
| **C / C++ (Clang / GCC)**      | `[[clang::optnone]]`, `__attribute__((optimize("O0")))`            | Whole function         | Yes (within fn)                     | Yes (whole fn unoptimized)                          | Yes (within fn)     | Full `-O0` overhead for entire function                    |
| **LLVM IR**                    | `optnone` fn attr, `@llvm.sideeffect()`, empty `asm sideeffect`    | Function / instruction | Yes                                 | Only with `optnone`                                 | Yes                 | Zero–low (blocks passes, no real instruction)              |
| **Java / JVM (JMH)**           | `Blackhole.consume(x)`, `@CompilerControl(DONT_INLINE \| EXCLUDE)` | Value / method         | Yes                                 | **No** for `Blackhole`; Yes for `EXCLUDE`           | Yes                 | Near-zero (JIT intrinsic in modern OpenJDK)                |
| **Go**                         | `//go:noinline`, package-level `var Sink T`                        | Function / store       | Yes                                 | Only via `noinline` boundary                        | Yes                 | Call overhead or global store                              |
| **Zig**                        | `std.mem.doNotOptimizeAway(x)`                                     | Value                  | Yes                                 | **No** (arg folded before barrier)                  | Yes                 | Near-zero (`asm volatile`)                                 |
| **Haskell (GHC)**              | `{-# NOINLINE f #-}`, `GHC.Exts.lazy`                              | Binding / expression   | Partially (`NOINLINE` + strictness) | Only behind `NOINLINE`                              | Yes (`NOINLINE`)    | Call / thunk overhead                                      |
| **C# / .NET**                  | `[MethodImpl(NoOptimization \| NoInlining)]`                       | Whole method           | Yes (within method)                 | Yes (whole method)                                  | Yes                 | Full unoptimized method                                    |
| **Swift**                      | `@_optimize(none)`                                                 | Whole function         | Yes (within fn)                     | Yes (whole fn)                                      | Yes                 | Full `-O0` function                                        |
| **Babble (`BIP048`)**          | `literally ( ... )`                                                | **Expression / block** | **Yes**                             | **Yes** (whole subtree stays `-O0` HIR)             | **Yes**             | **Zero extra runtime instructions** (stripped at emission) |

### Key observations from the SOTA

1. **Value-only barriers (`black_box`, `DoNotOptimize`, JMH `Blackhole.consume`) do not protect their argument expression.**
   In Rust, `std::hint::black_box(3 + 4)` still constant-folds `3 + 4` to `7` at compile time before passing `7` to `black_box`. To prevent folding the addition itself, benchmark authors must wrap *every* input: `black_box(3) + black_box(4)`, and then wrap the result *again* (`black_box(black_box(3) + black_box(4))`) to prevent DCE.
   In Babble, `literally ( 3 + 4 )` protects both the interior computation *and* the result boundary in a single construct — and `literally ( 3 ) + literally ( 4 )` still works whenever a test specifically wants the `+` itself to be visible to the optimizer while its operands remain opaque.
2. **Function-level de-optimization (`optnone`, `@CompilerControl(EXCLUDE)`, `NoOptimization`) is too coarse.**
   Wrapping a single test expression in an unoptimized helper function forces boilerplate, introduces a call boundary that alters register/local allocation, and cannot guard a single expression inside an otherwise `-O2`-optimized loop or function.
3. **Compiler-known IR nodes beat volatile/asm hacks.**
   Legacy C/C++ (`volatile` reads) and legacy JMH (`Blackhole` volatile fields) distorted memory traffic and polluted effect/alias analyses. Modern designs (Rust's `black_box` MIR intrinsic, modern JMH's JIT-recognized `Blackhole.consume`, LLVM's `llvm.sideeffect`) make the barrier first-class in the IR so the optimizer respects it directly without emitting spurious memory accesses. Babble's `HirExpr.Literally` follows this same principle, with zero runtime overhead in emitted JVM bytecode and WebAssembly 3.0.
4. **Compiler barriers vs. downstream runtime JITs / external post-processors.**
   Just as Rust's `black_box` governs `rustc`/LLVM (not CPU out-of-order execution) and Go's `//go:noinline` governs the Go compiler, Babble's `literally ( ... )` governs **Babble's own HIR optimizer** (`-O1` and `-O2`). Downstream engines outside Babble's control — specifically HotSpot C1/C2 JIT on the JVM and external Binaryen `wasm-opt` when `-wasm-opt` is passed to `babblec` — are not constrained by `literally` (see §7.2).

---

## 3. Syntax, Grammar & Formatting

### 3.1 Grammar (`BIP048-D1`)

`literally` is a new lexer keyword (`LITERALLY: 'literally';`) and a primary expression alternative in `src/main/antlr4/org/babblelang/parser/Babble.g4`:

```antlr
expression:
    ...
    | LITERALLY NL* block    # literallyExpression
    ...
```

**Why mandatory `block` (`literally ( ... )`) instead of prefix `literally expression` (`BIP048-D1`):**

Babble uses a single bracket type `()` for both grouping and blocks ([BIP012](../06-archived/bip012_grammar-improvements.md)). A low-precedence prefix form like `forever expression` creates a subtle precedence trap: `literally (3 + 4) + 5` would parse as `literally ((3 + 4) + 5)` instead of `(literally (3 + 4)) + 5`, because `(3 + 4)` is a `block` expression and `+ 5` continues it. Requiring `block` makes the guarded region visually and syntactically unambiguous in every context:

- `def x = literally ( 3 + 4 )` — valid, guards `3 + 4`.
- `literally ( 3 ) + literally ( 4 )` — unambiguous: guards `3` and `4` separately, leaving `+` exposed to the optimizer.
- `literally ( 3 + 4 ) + 5` — unambiguous: `(literally ( 3 + 4 )) + 5`.
- `literally ( def a = 1; a + 2 )` — multi-statement block works naturally.
- `literally 3 + 4` — syntax error (missing `(`).
- Pure `SLL` prediction is preserved with zero predicates and zero ambiguity (`LITERALLY` uniquely starts `literallyExpression`, followed immediately by optional newlines and `block`).

### 3.2 `memberName` & identifier compatibility (`BIP048-D2`)

Following Babble's convention for contextual member names (`forever`, `match`, `case`, `init`, `record`, `mod`, etc. in `Babble.g4`), `LITERALLY` is added to the `memberName` rule so `obj.literally` remains valid for Java interop and member access, while `literally` is reserved in expression/declaration positions.

### 3.3 Formatting (`Babblefmt`)

`Babblefmt` formats `literallyExpression` identically to other keyword-followed-by-block constructs (`try (...)`, `init (...)`):

- Single-line block: `literally (3 + 4)` (one space between `literally` and `(`).
- Multi-line block:

  ```babble
  literally (
      def a = 3
      a + 4
  )
  ```
- Formatter idempotence is automatically verified across all `.batest.md` specs by `FormatterTestCase`.

### 3.4 Aligning `forever` to `forever ( ... )` (`BIP048-D10`)

To keep Babble's expression-modifier keywords uniform — `try (...)`, `init (...)`, `literally (...)`, and `forever (...)` — `BIP048` also updates `foreverExpression` in `Babble.g4` (amending [BIP024](bip024_tail-calls.md) `BIP024-D9`):

```antlr
expression:
    ...
    | LITERALLY NL* block    # literallyExpression
    | FOREVER NL* block      # foreverExpression
    ...
```

- Previously, `forever` was a low-precedence prefix alternative (`FOREVER expression`), which suffered from the same precedence ambiguity (`forever (e) + 1` parsed as `forever ((e) + 1)`).
- Requiring `block` makes `forever ( recurse(n + 1) )` and `forever ( while true then ( ... ) )` syntactically identical in shape to `literally ( ... )`, removes `forever` from the low-precedence tail of `expression`, and keeps pure `SLL` parsing.
- `TailCalls.acknowledgedLoop` adapts to unwrap `ForeverExpressionContext.block()` when it contains a single `while true` expression (preserving the existing rule that `forever ( i += 1 ; while true then ( i += 1 ) )` does not acknowledge the inner loop).
- `TailCalls.FOREVER_HINT` is updated accordingly (`wrap the expression with forever (...)`), along with existing `forever` test cases, `Babblefmt`, and [BIP024](bip024_tail-calls.md) / `README.md` examples.

---

## 4. Static Semantics: Types, Effects, Scoping & Analysis

### 4.1 Transparent to types and effects (`BIP048-D3`)

`literally ( body )` is **completely transparent** to all front-end static analyses:

- **Scoping (`BlockScopes`, `Resolver`):** `body` is a regular Babble `block` with its own lexical scope. Bindings declared inside `literally ( ... )` do not leak outside; outer bindings remain visible inside.
- **Static typing (`TypeChecker`, [BIP008](bip008_static-typing.md)):** `literally ( body )` has the exact static type and capability (`QualType`) of `body` (including `null`, `nothing`, `T?`, unions, intersections, generics, and `{const, mut} × {unique, borrowed, shared}` capabilities from [BIP053](bip053_unified-capabilities-alias-heap-and-typed-tree.md) / [BIP044](../05-reference/bip044_babble-hierarchies.md)). Flow-sensitive narrowing (`if x is int then (...)`) inside `body` works identically to a normal block, and `HirNarrowAnnotator` runs unchanged.
- **Effects (`EffectChecker`, [BIP016](../06-archived/bip016_consolidating-effect-annotations.md), [BIP017](bip017_higher-order-function-effects.md)):** `literally ( body )` has the exact `BIP016` effect of `body`. A `pure` expression inside `literally ( ... )` stays `pure`, so `literally ( ... )` is freely usable inside `pure` functions, `nothrow` functions, and `init` constructors.
- **Other front-end checks:** `BIP024` termination checking, `BIP038` `match` exhaustiveness/reachability, and `BIP040` `FieldInitAnalysis` all traverse `body` normally.

### 4.2 Local-only, non-transitive (`BIP048-D4`)

`literally ( ... )` protects only its own subtree and does **not** transitively taint enclosing function signatures or summaries:

```babble
def f = fn (): int -> ( literally ( 3 + 4 ) )
f() + f()
```

Here `f` is still `pure` in the type/effect system and in inter-procedural summaries. If a caller calls `f() + f()`, the optimizer *may* still CSE or hoist the outer calls to `f()` (or inline `f`, leaving `literally ( 3 + 4 ) + literally ( 3 + 4 )`, which will *not* be CSE'd once inlined). If a caller wants to prevent CSE/DCE of `f()` itself without relying on inlining, the caller writes `literally ( f() )`.

---

## 5. Optimization Boundary Semantics

### 5.1 The three-way wall (`BIP048-D5`, `BIP048-D6`, `BIP048-D7`)

```mermaid
flowchart LR
    OuterIn["Outer bindings<br/>(def a = 3)"] -->|"No const-prop in;<br/>liveness/def-use sees read"| Wall["literally ( body )"]
    subgraph Wall ["HirExpr.Literally (opaque wall)"]
        Body["body<br/>Exact -O0 HIR<br/>(all -O1/-O2 passes skip)"]
    end
    Wall -->|"Opaque value of type T;<br/>immune to DCE, CSE, LICM"| OuterOut["Outer expressions<br/>(x + 1)"]
```

1. **Inside (`BIP048-D5` — exact `-O0` HIR):**
   Every `-O1` and `-O2` optimization pass in `PassManager` skips the interior of `HirExpr.Literally`. Mandatory front-end / `-O0` structural lowerings (`HirBuilder`, `HirNarrowAnnotator`, `HirConvertMaterializer`, and `HirTryNormalize`) still run normally so that `literally ( body )` at `-O1`/`-O2` produces the **exact same HIR** for `body` as compiling at `-O0`.
2. **Outside → Inside (`BIP048-D6` — strict wall with liveness preserved):**
   Outer constant values and aliases are **never** substituted into `literally ( ... )`.

   ```babble
   def a = 3
   def x = literally ( a + 4 )
   ```

   Here `a` is **not** replaced with `3` inside `literally`; `body` continues to read local `a`. Crucially, liveness and def-use collectors (`HirDcePass`, `HirSlotAllocator`, `HirNameInitAnalysis`) **do** walk into `literally` to record reads/writes of outer variables, so `def a = 3` is recognized as live and is never eliminated by DCE.

3. **Inside → Outside (`BIP048-D5` — full barrier):**
   To every enclosing pass, `HirExpr.Literally` is an opaque, non-removable, non-hoistable, non-CSEable expression whose only known property is its static type `meta.type()`:

   - **No constant or bounds propagation out:** in `def x = literally ( 3 + 4 ); x + 1`, `x` is `OVERDEFINED` (full-range `IntBounds.TOP`) in `HirSccpPass` and opaque in `HirEGraphSimplifyPass` / `HirAeGraphPass`, so `x + 1` is not folded to `8`.
   - **Immune to DCE:** in `def x = literally ( 3 + 4 ); 0`, `literally ( 3 + 4 )` is always evaluated (never dropped, even when `valueNeeded == false`).
   - **No CSE / GVN / LICM / reordering:** `literally ( 3 + 4 ) + literally ( 3 + 4 )` evaluates both occurrences; `literally ( 3 + 4 )` inside a `while`/`for` loop is never hoisted out of the loop.
   - **Pins which exception is raised:** when both operands of `a() + b()` throw, the optimizer may raise either exception ([BIP096](bip096_exception-aware-optimizations-and-nothrow-inference.md), `BIP096-D4`). A `try` that relies on the leftmost one writes `literally (a() + b())` (`BIP096-D6`).
4. **Inlining (`BIP048-D7`):**
   - Calls **inside** `literally ( ... )` are never inlined.
   - A function **containing** `literally ( ... )` **may** still be inlined into its callers by `InlinePass`. When inlining, `InlinePass` binds call arguments to fresh locals (alpha-renaming parameter/local slots as usual) and preserves the `HirExpr.Literally` wrapper intact — it must **not** substitute constant argument expressions directly into `Literally`'s body. For example, inlining `def f = fn (a: int) -> ( literally ( a + 1 ) )` at `f(3)` binds `def a$1 = 3; literally ( a$1 + 1 )`, preserving the strict wall of `BIP048-D6`.

### 5.2 Pass-by-pass contract in `PassManager`

|            Pass            |        Tier         |                                                                                                                                                Behavior on `HirExpr.Literally(body, meta)`                                                                                                                                                |
|----------------------------|---------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `HirTryNormalize`          | `-O0`, `-O1`, `-O2` | **Recurses into `body`** (mandatory pre-emission normalization, part of `-O0` lowering).                                                                                                                                                                                                                                                  |
| `HirPurity` / `IrEffect`   | Analysis            | `HirEffectAnalysis` gives the node `IrEffect.IMPURE_THROW` and `HirPurity` reports it impure where it stands, so DCE, LICM, AEGraph, and predicate reordering uniformly treat it as an unmovable, unremovable side-effect barrier; inside a callee whose summary is being computed, `HirPurity` looks through it to `body` (`BIP048-D4`). |
| `HirEGraphSimplifyPass`    | `-O1`               | Does **not** recurse into `body`; returns the `Literally` node unchanged.                                                                                                                                                                                                                                                                 |
| `HirSccpPass`              | `-O2`               | Does **not** rewrite `body`; treats the node's lattice value as `OVERDEFINED` (and full-range `IntBounds.TOP` for `BIP047` CVRP); conservatively marks any outer `var` mutated inside `body` as `OVERDEFINED`.                                                                                                                            |
| `HirAeGraphPass`           | `-O2`               | Does **not** recurse into `body`; treats `Literally` as opaque and non-CSEable (and invalidates outer memory/store-to-load facts if `body` may write).                                                                                                                                                                                    |
| `PipelineRewritePass`      | `-O2`               | Does **not** lift or rewrite loops/pipelines inside `body`, and treats a `Literally` inside a loop body as an unliftable barrier (aborts lifting that loop).                                                                                                                                                                              |
| `HirStdFuncRewriter`       | `-O1`, `-O2`        | Does **not** recognize or fuse `std/func` pipelines inside `body`.                                                                                                                                                                                                                                                                        |
| `RecordBetaReducer`        | `-O1`, `-O2`        | Does **not** recurse into `body`.                                                                                                                                                                                                                                                                                                         |
| `UnboxedBorrowSpecializer` | `-O1`, `-O2`        | Does **not** rewrite calls inside `body` to unboxed entry points; a borrowed `record` parameter read inside `body` is not flattened.                                                                                                                                                                                                      |
| `InlinePass`               | `-O1`, `-O2`        | Does **not** inline calls inside `body`. May inline a callee whose body contains `Literally`, alpha-renaming locals without substituting constants into `body`.                                                                                                                                                                           |
| `ScalarReplacePass`        | `-O1`, `-O2`        | Does **not** recurse into `body`; any outer `record` local referenced inside `body` is treated as **escaped** (cannot be scalar-replaced).                                                                                                                                                                                                |
| `FbipReusePass`            | `-O1`, `-O2`        | Does **not** recurse into `body`; any `unique` binding used inside `body` is treated as escaping/consumed conservatively.                                                                                                                                                                                                                 |
| `HirDcePass`               | `-O1`, `-O2`        | Never drops `Literally` itself (even if unused) and never drops statements inside `body`. **Walks `body`** during backward liveness to mark all outer `VarRead` / `NameRead` references as live.                                                                                                                                          |
| `HirLicmPass`              | `-O1`, `-O2`        | Never hoists `Literally` out of a loop and never hoists expressions from inside `body`.                                                                                                                                                                                                                                                   |
| `HirPredicateReorderPass`  | `-O1`, `-O2`        | Never reorders predicates inside `body` and treats `Literally` as impure (not reorderable relative to sibling predicates).                                                                                                                                                                                                                |

---

## 6. HIR Representation, Canonical Printing & Backends

### 6.1 `HirExpr.Literally` (`BIP048-D8`)

Add one record to the sealed `HirExpr` hierarchy (`src/main/java/org/babblelang/ir/hir/HirExpr.java`):

```java
record Literally(HirExpr body, ExprMeta meta) implements HirExpr {}
```

- **`HirBuilder`** lowers `literallyExpression` to `new HirExpr.Literally(lowerBlock(ctx.block()), meta)`.
- **`HirTreeRewrite`** provides a default traversal case for `Literally` (passes that wish to skip `Literally` override/short-circuit it, while analysis/verification/renaming walkers traverse `body`).
- **`HirVerifier`** verifies `body` recursively and checks that the node's primitive kind matches `body`'s.
- **`HirCanonicalPrinter` & `HirPrinter` (`BIP048-D8`):** Prints `Literally` as an explicit S-expression `(literally <body>)` so `.batest.md` `hir` goldens can directly assert that a `literally` barrier survived `-O1`/`-O2` with its exact `-O0` interior intact.

Canonical HIR golden at `-O0`, `-O1` and `-O2` for `def f = fn (): int -> ( def x = literally ( 3 + 4 ); x + 1 )` (`src/test/batest/compiler/literally_barrier.batest.md`):

```lisp
fn f () -> int {nothrow unique}
  (def x (literally (block (+:int 3:int 4:int))))
  (+:int var(x) 1:int)
```

### 6.2 Execution & code generation (`BIP048-D9`)

`Literally` has **zero runtime representation** — it is stripped transparently at execution / code-emission time:

- **Interpreter (`Interpreter`):** Evaluates `ctx.block()` directly (the interpreter does not optimize, so parity is automatic).
- **JVM bytecode (`HirEmitter`):** Emits `literally.body()` directly with the enclosing `valueNeeded` flag (if `valueNeeded == false` and `body` leaves a value on the operand stack, pops it as usual). No wrapper method, no synthetic field, no runtime call.
- **WebAssembly 3.0 (`WasmFuncEmitter`):** Emits `literally.body()` directly with the enclosing `valueNeeded` flag (`drop` if unused and non-void). No extra Wasm instructions.

---

## 7. Decisions & Non-Goals

### 7.1 Settled decisions

|      ID      |                                                                                                                              Decision                                                                                                                              |
|--------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP048-D1`  | Syntax is `literally ( ... )` (`LITERALLY NL* block` in `Babble.g4`), requiring parentheses to keep precedence unambiguous and preserve pure `SLL` parsing.                                                                                                        |
| `BIP048-D2`  | `literally` is added to `memberName` for interop compatibility and formatted by `Babblefmt` as `literally (...)`.                                                                                                                                                  |
| `BIP048-D3`  | `literally ( ... )` is transparent to Babble's static type (`BIP008`), capability (`BIP044`), effect (`BIP016`/`BIP017`), termination (`BIP024`), exhaustiveness (`BIP038`), and field-init (`BIP040`) analyses.                                                   |
| `BIP048-D4`  | `literally ( ... )` is strictly local to its own subtree and does not transitively taint the `BIP016` effect or optimizer summary of an enclosing `pure` function at its call sites.                                                                               |
| `BIP048-D5`  | Inside `literally ( ... )`, all `-O1`/`-O2` optimizer passes skip the subtree (preserving exact `-O0` HIR, while `-O0` lowerings including `HirTryNormalize` still run). Outside, `literally` is an opaque value barrier immune to DCE, CSE, LICM, and reordering. |
| `BIP048-D6`  | Outer constants are never substituted into `literally ( ... )`, while liveness and def-use analyses still walk inside so outer bindings read inside `literally` are not eliminated by DCE or broken by SROA.                                                       |
| `BIP048-D7`  | Calls inside `literally ( ... )` are never inlined. Functions containing `literally ( ... )` may still be inlined into callers, preserving the `Literally` node and binding arguments to fresh locals rather than substituting constants into it.                  |
| `BIP048-D8`  | Represented as `HirExpr.Literally(HirExpr body, ExprMeta meta)` and printed as `(literally ...)` in canonical HIR dumps and `.batest.md` `hir` goldens.                                                                                                            |
| `BIP048-D9`  | Lowered transparently with zero runtime overhead in `Interpreter`, JVM `HirEmitter`, and WebAssembly 3.0 `WasmWriter`.                                                                                                                                             |
| `BIP048-D10` | Align `forever` ([BIP024](bip024_tail-calls.md) `BIP024-D9`) to the same `FOREVER NL* block` syntax (`forever ( ... )`), unifying Babble's block-modifier keywords and eliminating `forever`'s low-precedence prefix ambiguity.                                    |

### 7.2 Non-goals & limitations

- **No declaration-level `literally fn` / `literally def`:** Putting `literally ( ... )` around a function body already guards the entire body without adding declaration-modifier grammar complexity.
- **Downstream JIT / external post-processors:** `literally` governs Babble's own `-O1`/`-O2` compiler passes. It does not emit HotSpot JIT intrinsics (like JMH `Blackhole`) and does not stop external Binaryen `wasm-opt -O3` (when `-wasm-opt` is explicitly passed to `babblec`) from optimizing emitted Wasm instructions.

---

## 8. Implementation Plan

- **`BIP048-I1` — Grammar, front-end analysis, interpreter, formatter & `forever ( ... )` alignment:**
  Add `LITERALLY` token, `literallyExpression` (`LITERALLY NL* block`), and `memberName` entry to `Babble.g4`; change `foreverExpression` to `FOREVER NL* block` (`BIP048-D10`) and update `TailCalls` + existing `forever` tests/docs; wire `literallyExpression` through `BlockScopes`, `TypeChecks`, `Resolver`, `TypeChecker`, `EffectChecker`, `FieldInitAnalysis`, `Interpreter`, and `Babblefmt`.
- **`BIP048-I2` — `HirExpr.Literally`, HIR infrastructure & backends:**
  Add `HirExpr.Literally` to `HirExpr`, `HirBuilder`, `HirTreeRewrite`, `HirVerifier`, `HirNarrowAnnotator`, `HirConvertMaterializer`, `HirNameInitAnalysis`, `HirSlotAllocator`, `HirTryNormalize`, `HirPrinter`, `HirCanonicalPrinter`, JVM `HirEmitter`, and WebAssembly 3.0 `WasmWriter`.
- **`BIP048-I3` — `-O1` & `-O2` optimizer barrier integration:**
  Implement the pass-by-pass contract of §5.2 across `HirPurity`/`IrEffect`, `HirEGraphSimplifyPass`, `HirSccpPass`, `HirAeGraphPass`, `PipelineRewritePass`, `InlinePass`, `ScalarReplacePass`, `FbipReusePass`, `HirDcePass`, `HirLicmPass`, and `HirPredicateReorderPass`.
- **`BIP048-I4` — Specification tests & documentation:**
  Add `.batest.md` specs under `src/test/batest/` covering behavioral parity (4 JVM modes + Wasm 3.0), canonical `hir` goldens proving every barrier property (no folding inside, opaque result outside, DCE immunity, LICM/CSE blocking, strict outer-constant wall with live outer `def`, inlining in vs out, `pure` function compatibility, SROA escape), `FormatterTestCase` idempotence, and `README.md` / `docs/ARCHITECTURE.md` / `docs/design/04-implemented/bip024_tail-calls.md` updates.

---

## 9. Implementation notes

All four phases landed together (`BIP048-I1`–`BIP048-I4`). Points the design left open, as implemented:

- **Front end.** `literally ( ... )` and `forever ( ... )` are `nonOrExpr` alternatives next to `try`, so they bind tighter than any operator around them (`literally (3) + literally (4)`); a bare operand such as `literally 3` is a syntax error. Both lower to `TypedExpr.Literally` / `TypedExpr.Forever` around an ordinary block. A `literally ( ... )` statement is exempt from the *unused pure expression* error: keeping a computation is what it is for. `TailCalls` sees through `literally`: a self tail call inside it stays a tail call, and a recursion without a base case is still reported (its hint now reads `wrap the expression with forever (...)`).
- **`HirExpr.Literally` metadata.** The node carries its block's `ExprMeta` without scalar bounds (`ExprMeta.withoutBounds()`), so `BIP047` bounds never flow out of it.
- **Rewriting passes vs. walkers.** `HirRewriter.rewriteChildren` descends into `body`, so liveness, slot allocation, renaming, verification and effect walkers see it; each rewriting pass short-circuits on `HirExpr.Literally` itself. Variable-tracking passes use `org.babblelang.opt.HirLiterally.collectVarIds` to treat every variable the body touches as escaping (`ScalarReplacePass`, `FbipReusePass`, `UnboxedBorrowSpecializer`).
- **`HirSccpPass`.** It still evaluates `body` (without rewriting it) so its effect on the flow stays sound, then forgets every variable `body` assigns, and leaves the function's return bounds unknown when `body` holds a `return`. `HirAeGraphPass` likewise bumps the versions of variables written inside and applies the body's write barriers.
- **`InlinePass`.** A parameter read inside a `literally` of the callee is bound to a fresh local instead of being substituted (`BIP048-D7`).
- **Nested functions.** A function or class declared inside `literally ( ... )` is a separate compilation unit and is optimized normally; to guard its body, wrap the body itself.
- **Specs.** `src/test/batest/control/literally.batest.md` (language behaviour and the `BIP032` adversarial trials: control flow, aliasing, side effects, overflow, exceptions, closures, pipelines, records) and `src/test/batest/compiler/literally_barrier.batest.md` (`hir` goldens at `-O0`, `-O1` and `-O2` for every barrier property), plus `forever ( ... )` cases in `src/test/batest/functions/tail_calls.batest.md`.
