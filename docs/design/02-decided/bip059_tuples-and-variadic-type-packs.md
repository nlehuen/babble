# BIP059: Tuple Types & Variadic Type Parameter Packs (Arbitrary-Arity Polymorphism)

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 059                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Date**          | 2026-12-06                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Status**        | Decided (`BIP059-D1`–`BIP059-D12` settled; `BIP059-P0`–`BIP059-P7` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Depends on**    | Static typing ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md)), core types ([bip011_core-types.md](../04-implemented/bip011_core-types.md)), HOF effects ([bip017_higher-order-function-effects.md](../04-implemented/bip017_higher-order-function-effects.md)), optional/variadic/overloaded arguments ([bip021_optional-variadic-overloaded-arguments.md](../04-implemented/bip021_optional-variadic-overloaded-arguments.md)), WebAssembly 3.0 ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), unified `CallContract` ([bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md)), and 2×3 capabilities & `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)) |
| **Amends**        | Variadic/overloaded arguments ([bip021_optional-variadic-overloaded-arguments.md](../04-implemented/bip021_optional-variadic-overloaded-arguments.md), adding heterogeneous pack rest parameters `Args...` alongside homogeneous `T...` and fixing generic-callback capability transfer during constraint collection), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md), adding `case is tuple(...)` destructuring & product exhaustiveness), `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md), adding guest `tuple` & `Args...` parity), and standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md), generalizing `std/func.compose` and adding `memo`, `memoFix`, `Memo`, `MemoFix`, `partial`)                                                                                                                                                                                                                                                                                                                                                   |
| **Scope**         | First-class structural `tuple of (...)` product types (`t.get(i)` literal-narrowed / dynamic-union, `t.size()`, `Iterable`, lexicographic `Comparable`, reified-on-elements `is`/`as`, `case is tuple(...)` destructuring, `tuple(...)` `toString()`) paired with variadic type parameter packs (`Args...` / `Args...: Bound`) across generic functions, classes, records, interfaces, and type aliases; zero-monomorphization lowering across Java `Interpreter`, unified `HIR`, JVM bytecode, WebAssembly 3.0 (`wasm-js`/`wasm-bare`), and pure-Babble `babblebabble`; generic-callback capability-transfer inference fixes; and arbitrary-arity pure combinators in `std/func.ba`                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Compatibility** | Purely additive to existing language semantics (`tuple` has zero identifier collisions across the repository; existing `BIP021` homogeneous `xs: T...` varargs are unchanged). Generalizing `std/func.compose` from `of (A, B, C)` to `of (Args..., B, C)` is source-compatible for all inferred call sites (`compose(f, g)`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |

---

## 1. Motivation & Design Rationale

### 1.1 The Problem: No Arbitrary-Arity Polymorphism

Today Babble supports generic type parameters (`fn of (K, V)`), effect-polymorphic captured callbacks (`fn calling f`, `BIP017-D5`), and 2×3 reference capabilities (`BIP053`), which already make **fixed-arity** generic higher-order functions (HOFs) such as 1-argument `memo(f)`, `memoFix(step)`, and `compose(f, g)` work cleanly across all backends.

However, Babble has no way to abstract over **function arity**:

- Every arity requires a separate definition (`memo0`, `memo`, `memo2`, `memo3`, …), and [`std/func.ba`](../../../babble-core/src/main/resources/org/babblelang/std/func.ba)'s `compose` is restricted to 1-argument `f`.
- `BIP021` rest parameters (`xs: T...`) are **homogeneous**: every argument shares a single element type `T`, so they cannot capture a heterogeneous parameter list like `(int, string, Point)` with static type fidelity.
- While prototyping `memoFix` and overloaded `memo`, two generic-callback inference bugs also surfaced in [`TypeAlgebra.java`](../../../babble-core/src/main/java/org/babblelang/analysis/TypeAlgebra.java): capability-transfer checks (`Capability.implicitTransfer`) reject unsolved `Type.TypeVar`s *during* constraint collection before `CallSolver` / `OverloadCallResolver` substitute and re-verify concrete types, forcing explicit `memoFix of (int, long)` and breaking generic `shared V` callbacks inside `overload (...)`.

### 1.2 Why `tuple` Alongside `record`?

A Babble `record` is **nominal and fixed-arity**: its fields have declared names and a fixed count (`record (first: A, second: B)`). It cannot:

1. **Reify a variadic type parameter pack (`Args...`) into a single storable value.** Inside `memo` (`fn of (Args..., R)`), the parameter count (`0..N`) is unknown and has no field names; `tuple of (Args...)` gives `args` a concrete, structurally equal, hashable type usable as a `map` key (`map of (tuple of (Args...), Box of R)`).
2. **Capture and spread arbitrary positional argument lists.** `fn (args: Args...)` packs `0..N` heterogeneous positional arguments into a `tuple of (Args...)`, and `f(...args)` spreads any `tuple` back into positional arguments at a call site (`f(a, ...rest)`).
3. **Concatenate and slice heterogeneous types.** `tuple of (A, Rest...)`, `tuple of (A..., B...)`, `tuple(a, ...rest)`, and `case is tuple(def h, ...def tail)` compose and split variable-arity heterogeneous products.
4. **Provide structural equivalence and positional indexing.** Two `tuple of (int, string)` values share the same type across modules without importing a nominal `Pair` class, support `t.size()`, `t.get(i)` (narrowed to `Ti` on literal `i`, union on dynamic `i`), `Iterable`, and lexicographic `Comparable`.

By intentionally keeping `tuple`'s element surface minimal — **`t.get(i)`**, **`t.size()`**, **`...t` spread**, and **`case is tuple(...)` destructuring** (omitting `_0`/`_1` field accessors) — `record` remains the idiomatic choice for named domain data while `tuple` supplies the exact structural product needed for arbitrary-arity polymorphism.

### 1.3 Goals and Non-Goals

**Goals (`BIP059-D1`–`D12`):**

1. First-class structural `tuple of (...)` types and variadic type parameter packs (`Args...` / `Args...: Bound`) across generic functions, classes, records, interfaces, and type aliases.
2. Zero-monomorphization runtime representation across all five execution surfaces (`Interpreter`, JVM bytecode `-O0`/`-O1`/`-O2`, WebAssembly 3.0 `wasm-js`/`wasm-bare`, and `babblebabble`), reusing Babble's existing erased argument-array calling convention.
3. Full `BIP053` 2×3 capability soundness (`AliasHeap`, viewpoint adaptation, `BorrowLiveness`, `freeze` deep-uniqueness gate) and `BIP017` `calling f` effect forwarding.
4. Full `BIP038` `match` destructuring (`case is tuple(def a, ...def tail)`) and product exhaustiveness.
5. `Iterable` and lexicographic `Comparable` support on `tuple`, plus reified-on-elements `is` / `as` checks.
6. Fix the `TypeAlgebra` constraint-collection capability-transfer bug blocking `memoFix` inference and generic `shared V` overloads.
7. Ship arbitrary-arity pure-only memoization (`memo`, `memoFix`, `Memo`, `MemoFix`), generalized `compose`, and `partial` in `std/func.ba`.

**Non-goals:**

- **No capability-carrying packs** (`BIP059-D2`): packs follow `BIP053-D11` (capability-free data types with a uniform `capPrefix` per occurrence). Mixed per-slot capability packs remain out of scope.
- **No `_0`/`_1` tuple field accessors** (`BIP059-D1`): `t.get(i)` + `t.size()` + `case is tuple(...)` are the sole element-inspection forms.
- **No `def (a, b) = t` binding destructuring:** remains in the backlog (`BIP005-D3`); `match` destructuring covers pattern binding today.
- **No `memoIo` in `std/func.ba`** (`BIP059-D11`): memoizing side-effecting `io` functions is discouraged in the standard library (users who genuinely need an I/O cache can write a 7-line `fn io calling f` wrapper or use a `map` directly).

---

## 2. Settled Design Decisions (`BIP059-D1`–`D12`)

|      ID      |                         Decision                         |                                                                                                                                                                                            Summary                                                                                                                                                                                            |
|--------------|----------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP059-D1`  | **Minimal `tuple` surface (complementary to `record`)**  | `tuple` exposes `t.get(i)` (compile-time narrowed to `Ti` on integer literal `i` with compile-time bounds check; union `T0 \| ... \| Tn-1` on dynamic `int` `i`; compile error on `tuple of ()`), `t.size()`, `...t` spread, and `case is tuple(...)` destructuring. No `_0`/`_1` field accessors.                                                                                            |
| `BIP059-D2`  | **Capability-free packs (`BIP053-D11`) & generic types** | On generic functions, `Args...` ranges over capability-free data types `(T0, T1, ...)`; each occurrence applies one uniform capability prefix (`Args...`, `shared Args...`, `mut Args...`, `mut shared Args...`). Generic `class`/`record`/`interface`/`type` declarations also accept `Args...` (for `Memo` and `MemoFix`).                                                                  |
| `BIP059-D3`  | **Pure `SLL(1)` grammar**                                | Add `TUPLE: 'tuple'` to `coreCollectionKeyword`; allow `rest=ELLIPSIS?` on `typeParameters`/`typeParam`; allow `typeArg: type pack=ELLIPSIS?` and empty `()` only inside parenthesized `OF '(' ... ')'` (keeping `fn (xs: list of int...)` unambiguous). Explicit pack type arguments pass a `tuple` type (`of (tuple of (int, string), long)`).                                              |
| `BIP059-D4`  | **Pack placement**                                       | At most one **trailing** pack in `fn` parameter lists (`fn (A, Rest...)`, matching `BIP021` `restIndex`); **arbitrary** prefix, suffix, and multi-pack splices in `tuple of (...)` (`tuple of (A, Rest...)`, `tuple of (A..., B...)`, `tuple of (Init..., Last)`).                                                                                                                            |
| `BIP059-D5`  | **`BIP021` parameter interop**                           | Inferring `Args...` from a passed function matches its **full positional arity** (optional positional params become required positional, dropping names and defaults); optional keyword-only params are ignored (invoked with defaults); required keyword-only params and unpinned homogeneous `T...` rest params are rejected (explicit `of (tuple of (...), ...)` pins homogeneous rest).   |
| `BIP059-D6`  | **Per-element pack upper bounds**                        | `of (Args...: Bound)` requires every `Ti <: Bound` (vacuously satisfied by `tuple of ()`; self-referential `Args` in its own bound is rejected), and `t.get(i)` on `tuple of (Args...)` returns `Bound` instead of `any?`.                                                                                                                                                                    |
| `BIP059-D7`  | **`Iterable` + lexicographic `Comparable` traits**       | Every `tuple` implements `Iterable` over its element union (`T0 \| ... \| Tn-1`, `nothing` for `tuple of ()`, `Bound` for `tuple of (Args...: Bound)` — enabling `for x in t`, `func.seq(t)`, `list(...t)`, `set(...t)`). Every `tuple` whose elements are all non-null `Comparable` implements lexicographic `Comparable` (enabling `sortedset`/`sortedmap`/`<`/`<=`/`>`/`>=`/`.compareTo`). |
| `BIP059-D8`  | **Reified-on-elements `is` / `as`**                      | `x is tuple` tests any `Tuple`; `x is tuple of (T0, ..., Tn-1)` and `x as tuple of (T0, ..., Tn-1)` check `instanceof Tuple`, exact arity, and each element's runtime type (rejecting erased inner type arguments like `list of int` with the standard diagnostic, matching `array`).                                                                                                         |
| `BIP059-D9`  | **`toString()` format**                                  | Constructor style: `tuple()`, `tuple(42)`, `tuple(1, a)` (matching Babble's `tuple(...)` syntax and `record` style, avoiding ambiguity with `(...)` blocks and 1-tuples).                                                                                                                                                                                                                     |
| `BIP059-D10` | **Zero-monomorphization runtime**                        | Single erased `Tuple` on JVM (`java.base`-only, `Tuple.EMPTY` singleton), WasmGC `$tuple = (struct (field (ref $anyarr)))` + `$tuple_empty`, and `TupleVal` in `babblebabble`, with `packRestIndex` prologue packing and tuple-spread unpacking across all 5 execution modes.                                                                                                                 |
| `BIP059-D11` | **Pure-only `std/func.ba` memo API**                     | Export arbitrary-arity `memo` (pure via `fn axiom pure`), `memoFix` (pure recursive), and zero-`axiom`, zero-`io` hermetic classes `Memo of (Args..., R)` & `MemoFix of (Args..., R)` (omitting `memoIo`), plus generalized `compose` (`fn of (Args..., B, C)`) and `partial` (`fn of (A, Rest..., R)`).                                                                                      |
| `BIP059-D12` | **Generic callback capability-transfer inference fix**   | Defer `Capability.implicitTransfer` rejection in `TypeAlgebra.monomorphicRelates`/`paramRelates` while collecting constraints (`store != null`) on unsolved `TypeVar`s, because `CallSolver` and `OverloadCallResolver` re-verify concrete instantiated signatures with `store == null` post-substitution.                                                                                    |

---

## 3. Architecture & Pipeline Overview

```mermaid
flowchart TD
    G["Babble.g4 (Pure SLL: TUPLE, Args... in typeParameters, typeArg ELLIPSIS in OF parens)"]
    T["Type Model (Type.Tuple, Type.TypeVar.variadic, TuplePackAlgebra, TupleTypeAnnotations)"]
    TC["Type & Match Checking (TupleTypeChecker, CallSolver, OverloadCallResolver, MatchDestructureTyper, MatchExhaustiveness)"]
    EC["BIP052/BIP053 Effects & Capabilities (TupleEffectAnalyzer, AliasHeap, CapabilityVerifier, TypedModuleSummary)"]
    HIR["HIR & Optimizer (TupleLiteral, TupleGet, TupleSize, packRestIndex, TupleSpread)"]
    INT["Java Interpreter (Interpreter.java + Tuple/Arguments/Spreads)"]
    JVM["JVM Backend (Tuple.java runtime, CallEmitter, ClassGen, MatchSupport)"]
    WASM["WebAssembly 3.0 Backend (WasmTypeSystem $tuple, WasmTupleOpsGen, WasmTrampolineEmitter, WasmCallEmitter)"]
    BB["babblebabble Guest Parity (lexer/parser/ast/values/eval/match_eval)"]
    STD["std/func.ba (memo, memoFix, Memo, MemoFix, compose, partial) + Specs"]

    G --> T --> TC --> EC --> HIR
    EC --> INT
    HIR --> JVM
    HIR --> WASM
    G --> BB
    JVM --> STD
    WASM --> STD
    INT --> STD
    BB --> STD
```

### 3.1 Zero-Monomorphization Runtime Calling Convention (`BIP059-D10`)

Every Babble execution mode already routes generic/indirect calls through a uniform argument-array calling convention (`Callable.call(rt, Object[] args, String[] names, CallSite)` on JVM, `$call(env, (ref $anyarr), names)` in Wasm, `list of Val` in `babblebabble`):

```mermaid
sequenceDiagram
    participant Caller as Caller: m(1, "a") [static type fn(int, string): string]
    participant Closure as Memo Closure [packRestIndex = 0]
    participant Cache as map of (tuple of (Args...), Box of R)
    participant Target as Target f [fn(int, string): string]

    Caller->>Closure: Callable.call(rt, [1, "a"], null, site)
    Note over Closure: Prologue sees packRestIndex=0<br/>packs args[0..2) into Tuple([1, "a"])
    Closure->>Cache: cache.get(Tuple([1, "a"]))
    alt Cache miss
        Closure->>Target: f(...args) -> Callable.call(rt, args.elements(), null, site)
        Note over Target: Unpacks [1, "a"] to direct typed f(int, String)
        Target-->>Closure: "a:1"
        Closure->>Cache: cache.put(Tuple([1, "a"]), Box("a:1"))
    end
    Closure-->>Caller: "a:1"
```

- **Direct calls to a known `packRestIndex` function** pack trailing arguments into a `TupleLiteral` at the call site (identical to `BIP021`'s `restIndex` list packing).
- **Indirect calls to an instantiated pack closure** (e.g., `m(1, "a")` where `m` has static type `fn (int, string): string`) pass `[1, "a"]` via the standard `Callable.call` / Wasm `$call` trampoline; the closure's prologue checks `packRestIndex` and slices `args[packRestIndex..]` into a `Tuple`.
- **Spreading a `tuple` into a call (`f(...args)`):**
  - When `f` is indirect or polymorphic, `Spreads.expandArgs` (JVM) / `$tuple_expand` (Wasm) flattens the `Tuple` elements into the argument array (zero-copy when `...args` is the sole argument).
  - When `f` is a direct concrete callee and `t` is a concrete-arity tuple (e.g., `def t = tuple(1, "a"); add(...t)`), `-O1`/`-O2` unpacks `t.get(0), t.get(1)` directly into the unboxed `$spec` call with zero allocation.

---

## 4. Grammar, Type System & Semantics

### 4.1 Pure `SLL(1)` Grammar (`Babble.g4`, `BIP059-D3`)

```antlr
coreCollectionKeyword: LIST | SET | SORTEDSET | MAP | SORTEDMAP | ENTRY | ARRAY | TUPLE;

typeParameters: ID rest=ELLIPSIS?
              | '(' NL* typeParam (NL* ',' NL* typeParam)* NL* ')';

typeParam: ID rest=ELLIPSIS? (':' type)?;

typeArg: type pack=ELLIPSIS?;

typeArguments: '(' NL* (typeArg (NL* ',' NL* typeArg)*)? NL* ')'
             | capPrefix? nonParenNullableType;

simpleType: typeName ( OF ( '(' NL* (typeArg (NL* ',' NL* typeArg)*)? NL* ')' nullMod=('?' | '!')?
                          | capPrefix? nonParenNullableType )
                     | nullMod=('?' | '!')? );

TUPLE: 'tuple';
```

**Why pack `ELLIPSIS` is parenthesized inside `OF '(' ... ')'`:**
Putting `pack=ELLIPSIS?` on the unparenthesized single-argument form (`OF capPrefix? nonParenNullableType`) would make `fn (xs: list of int...)` ambiguous between `list of (int...)` and homogeneous rest `(list of int)...`. Restricting `typeArg`'s `pack=ELLIPSIS?` to parenthesized `OF '(' ... ')'` keeps `Babble.g4` 100% predicate-free `SLL(1)` (`ParserGrammarTestCase`) while supporting:

- `tuple of ()`, `tuple of int`, `tuple of (int)`, `tuple of (int, string)`
- `tuple of (Args...)`, `tuple of (int, Rest...)`, `tuple of (A..., B...)`, `tuple of (Init..., Last)`
- `fn (args: Args...)`, `fn (args: shared Args...)`, `fn (A, Rest...): R` (already parsed by `fnParam` / `fnTypeParam`!)
- `f(...args)`, `tuple(a, ...rest)`, `tuple(...a, ...b)` (already parsed by `callParameter`!)
- `case is tuple(def a, def b)`, `case is tuple(def h, ...def tail)` (already parsed by `typeOrDestructurePattern`!)
- `memo of (tuple of (int, string), long)` (explicit pack instantiation using a `tuple` type!)

### 4.2 Type Model (`Type.java` & `TuplePackAlgebra.java`)

- **`Type.TypeVar`:** adds `boolean variadic` (default `false`). A variadic `TypeVar` declared as `Args...` or `Args...: Bound` must only appear in a pack-expansion position (`fn (... Args...)` or `tuple of (... Args...)`); bare `def x: Args` is diagnosed (`Variadic type parameter Args must be expanded with ...`). Self-referential bounds (`Args...: Args`) are rejected.
- **`Type.Parameter`:** adds `boolean packRest` (and `Type.Function.packRestIndex()`), mutually exclusive with homogeneous `BIP021` `rest` (`restIndex()`). At most one trailing pack parameter is allowed per `fn` parameter list (`BIP059-D4`).
- **`Type.Tuple(List<TupleElem> elements)`:** where `record TupleElem(Type type, Capability capability, boolean spread)`:
  - Splicing a concrete `Type.Tuple` flattens canonically (`tuple of (int, (tuple of (string, bool))...)` → `tuple of (int, string, bool)`).
  - `elementUnion()`: returns `Type.NOTHING` for `tuple of ()`, or the union of all element types (using `effectiveBound()` for uninstantiated pack spreads).
  - **Subtyping (`BIP059-D7`):**
    - Concrete tuples relate element-wise (read-only covariant under `const borrowed` views, invariant on `mut` slots).
    - `tuple of (...) <: Iterable of E` whenever `elementUnion() <: E`.
    - `tuple of (...) <: Comparable of (tuple of (...))` iff every element type (and every pack bound) is non-null `Comparable` of itself (`tuple of ()` is trivially `Comparable`).
  - **Pack substitution:**
    - Substituting `Args -> Type.Tuple(T0, ..., Tn-1)` into `fn (Fixed..., args: cap Args...)` expands the pack parameter into `N` positional parameters `p0: cap' T0, ..., p(n-1): cap' T(n-1)` (dropping `cap` on deeply immutable `Ti`).
    - Substituting into `Type.Tuple` splices elements into arbitrary prefix/suffix/multi-pack positions and normalizes.
  - **Pack constraint collection & `BIP021` interop (`BIP059-D5`, `BIP059-D6`):**
    - Matching `from: fn (...): R` against `to: fn (Fixed..., Args...): R` slices `from`'s positional parameters (fixed + optional positional at full arity) after `Fixed`, ignores optional keyword-only parameters, rejects required keyword-only parameters and unpinned homogeneous `T...` rest parameters, binds `Args` to the resulting `Type.Tuple`, and validates `Ti <: Bound` for every `Ti` when `Args...: Bound` is declared.

### 4.3 `t.get(i)`, `t.size()`, `is` / `as`, and `match` (`BIP059-D1`, `BIP059-D8`)

- **`t.size()`:** returns `int` (constant-folded in HIR when `t`'s arity is statically known).
- **`t.get(i)`:**
  - Requires `i: int`.
  - On `tuple of ()`: compile-time error (`Cannot index empty tuple of ()`).
  - On a concrete tuple with an integer literal `k`: compile-time bounds check (`0 <= k < N`) and narrowed static type `Tk`.
  - On `tuple of (Prefix..., Args...)` with literal `k < prefixLen`: narrowed static type `Tk`; for literal `k >= prefixLen` (when trailing pack `Args...: Bound`): returns `Bound` (runtime bounds check).
  - On dynamic `int` `i`: returns `t.elementUnion()` (runtime `IndexOutOfBoundsException` if out of bounds, matching `list.get(i)`).
- **Reified `is` / `as` (`BIP059-D8`):**
  - `x is tuple` / `x as tuple`: tests `x instanceof Tuple`.
  - `x is tuple of (T0, ..., Tn-1)` / `x as tuple of (T0, ..., Tn-1)`: validates each `Ti` is reifiable (rejecting erased inner type arguments such as `list of int`), then checks `instanceof Tuple`, exact arity `N`, and `Types.isInstance(t.get(i), Ti)` per element.
- **`BIP038` `match` destructuring & exhaustiveness:**
  - `case is tuple(def a, def b)` and `case def t: tuple of (int, string)(def a, def b)` bind each positional slot to its static type `Tk` (arity mismatch on a concrete tuple is a compile error).
  - `case is tuple(def head, ...def tail)` binds `tail` to the suffix `Type.Tuple` (e.g., `tuple of (string, bool)` on `tuple of (int, string, bool)`).
  - Exhaustiveness on concrete `Type.Tuple` uses product-type decomposition (identical to `record` exhaustiveness: e.g., `case is tuple(true, _)` + `case is tuple(false, _)` is exhaustive on `tuple of (bool, int)`).

### 4.4 `BIP053` Capabilities & `BIP017` Effects (`BIP059-D2`)

- **Deep immutability (`ModalKindTable`):** `tuple of (T0, ..., Tn-1)` is deeply immutable iff concrete and every `Ti` is deeply immutable (`tuple of ()` is deeply immutable).
- **Stored positions & views:** Matches `record` rules — `tuple of (Box, int)` in a stored position defaults elements to `const shared`; `mut tuple of (mut Box, int)` holds `mut shared Box`; a `const borrowed` parameter `fn (t: tuple of (Box, int))` is a read-only covariant view (`const borrowed` elements).
- **`t.get(i)` viewpoint adaptation:** returns `cap(t) ▷ cap(element_i)`.
- **`t.iterator()`:** returns `mut borrowed Iterator of E` borrowing `t` (`BorrowLiveness` keeps `t` live and un-frozen while the iterator is live).
- **Pack parameter capabilities & `f(...args)`:** `args: cap Args...` binds `args` in the callee's `AliasHeap` as `cap tuple of (cap Args...)`. Spreading `f(...args)` checks element capability transfer (`const shared` from `shared Args...` transfers cleanly to `const borrowed` in `f: fn (Args...)`, while rejecting `mut` targets).
- **`BIP017-D5` `calling f`:** `capturedCallings` survives pack instantiation so `compose(pureA, pureB)` stays pure and `compose(ioA, pureB)` becomes `io`.

### 4.5 Flagship `std/func.ba` API (`BIP059-D11`)

```babble
;; Arbitrary-arity pure memoizer (rejects io callbacks; usable inside pure callers)
export def memo = fn of (Args..., R) (
    f: shared fn (Args...): shared R
): mut shared fn (shared Args...): shared R -> (
    def cache = map of (tuple of (Args...), Box of R) ()
    fn axiom pure (args: shared Args...): shared R -> (
        def hit = cache.get(args)
        if hit != null then (hit.value)
        else (
            def v = f(...args)
            cache.put(args, Box(v))
            v
        )
    )
)

;; Arbitrary-arity pure recursive memoizer (Args & R inferred with no explicit `of (...)`)
export def memoFix = fn of (Args..., R) (
    step: shared fn (fn (shared Args...): shared R, Args...): shared R
): mut shared fn (shared Args...): shared R -> (
    def cache = map of (tuple of (Args...), Box of R) ()
    def rec: mut shared fn (shared Args...): shared R = fn axiom pure (args: shared Args...): shared R -> (
        def hit = cache.get(args)
        if hit != null then (hit.value)
        else (
            def v = step(rec, ...args)
            cache.put(args, Box(v))
            v
        )
    )
    rec
)

;; Zero-axiom, zero-io hermetic memoizer classes (pure on local mut unique instances)
export def Memo of (Args..., R) = class (
    private def f: shared fn (Args...): shared R
) (
    private def cache: mut map of (tuple of (Args...), Box of R) = map of (tuple of (Args...), Box of R) ()
    def apply = fn mut (args: shared Args...): shared R -> (
        def hit = this.cache.get(args)
        if hit != null then (hit.value)
        else (
            def v = this.f(...args)
            this.cache.put(args, Box(v))
            v
        )
    )
)

export def MemoFix of (Args..., R) = class (
    private def step: shared fn (mut MemoFix of (Args..., R), Args...): shared R
) (
    private def cache: mut map of (tuple of (Args...), Box of R) = map of (tuple of (Args...), Box of R) ()
    def apply = fn mut (args: shared Args...): shared R -> (
        def hit = this.cache.get(args)
        if hit != null then (hit.value)
        else (
            def v = this.step(this, ...args)
            this.cache.put(args, Box(v))
            v
        )
    )
)

;; Generalized compose & partial application
export def compose = fn of (Args..., B, C) (
    f: fn (Args...): B,
    g: fn (B): C
): fn calling (f, g) (Args...): C -> (
    fn calling (f, g) (args: Args...): C -> (g(f(...args)))
)

export def partial = fn of (A, Rest..., R) (
    f: fn (A, Rest...): R,
    first: A
): fn calling f (Rest...): R -> (
    fn calling f (rest: Rest...): R -> (f(first, ...rest))
)
```

---

## 5. Phased Implementation Plan (`BIP059-P0`–`P7`)

To respect the `1,250`-line soft / `2,000`-line hard production LOC limits enforced by `ArchitectureBoundaryTestCase` (`TypeAlgebra.java`, `TypeAnnotations.java`, `CoreEffectAnalyzer.java`, `TypeChecker.java`, and `Interpreter.java` are all currently between `1,921` and `1,999` LOC), all substantial new logic lives in dedicated sibling classes (`TuplePackAlgebra`, `TupleTypeAnnotations`, `TupleTypeChecker`, `TupleEffectAnalyzer`, `WasmTupleOpsGen`, `Tuple`) with minimal dispatch hooks in existing files.

|      Phase      |                         Scope                          |                                                                                                                                                                                                                                                         Key Deliverables                                                                                                                                                                                                                                                         |
|-----------------|--------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP059-P0`** | **Generic callback capability-transfer inference fix** | Defer `Capability.implicitTransfer` rejection in `TypeAlgebra.monomorphicRelates`/`paramRelates` while collecting constraints (`store != null`) on unsolved `TypeVar`s (`BIP059-D12`); add `.batest.md` regression tests for `memoFix` inference and generic `shared V` overloads.                                                                                                                                                                                                                                               |
| **`BIP059-P1`** | **Grammar, formatter & type model**                    | Pure-`SLL(1)` `TUPLE` + `Args...` + parenthesized `typeArg` grammar (`Babble.g4`), `Formatter`, `Type.Tuple`, `Type.TypeVar.variadic`, `Type.Parameter.packRest`, `TuplePackAlgebra`, `TupleTypeAnnotations`, `TypeDisplay`, `ModalKindTable`, `TypeVariance`, and `TypedModuleSummary` persistence.                                                                                                                                                                                                                             |
| **`BIP059-P2`** | **Type checking, `match` & `BIP053` capabilities**     | `TupleTypeChecker` (`tuple(...)` with spread, `t.get(i)` literal narrowing / dynamic union / bounds errors, `t.size()`, `Iterable`/`Comparable` dispatch, `f(...t)` tuple spread, reified `is`/`as`), `MatchDestructureTyper`/`MatchExhaustiveness` (`case is tuple(...)` & `...def tail`), `TupleEffectAnalyzer` (`AliasHeap`, viewpoint adaptation, `BorrowLiveness`, `calling f`), and `TypedTree` nodes.                                                                                                                     |
| **`BIP059-P3`** | **JVM runtime, `Interpreter`, `HIR` & JVM backend**    | `java.base`-only `Tuple.java` (`Tuple.EMPTY`, `Iterable`, lexicographic `Comparable`, `Values.equals`/`hashCode`, `tuple(...)` `toString`), `Arguments.Binder` `packRest` mode, `Spreads.expandArgs`, `Types.tuple`, `MatchSupport`, `Interpreter` hooks, `HIR` (`TupleLiteral`, `TupleGet`, `TupleSize`, `packRestIndex`, `-O1`/`-O2` size/get folding & direct spread unpacking), and JVM bytecode emission (`HirEmitter`, `CallEmitter`, `ClassGen`).                                                                         |
| **`BIP059-P4`** | **WebAssembly 3.0 backend**                            | `$tuple` WasmGC struct + `$tuple_empty` (`WasmTypeSystem`), `WasmTupleOpsGen` (construction, concat, `get`/`size`/slice, iterator, structural `equals`/`hash`/lexicographic `compare`/`toString`), `WasmTrampolineEmitter` `packRestIndex`, `WasmCallEmitter` tuple spread, `WasmTypeDesc` reified `is`/`as`, and `WasmMatchEmitter` destructuring across `wasm-js` and `wasm-bare`.                                                                                                                                             |
| **`BIP059-P5`** | **`babblebabble` guest parity**                        | Sync `examples/babblebabble/` (`token.ba`, `lexer.ba`, `ast.ba`, `parser.ba`, `parser_types.ba`, `values.ba`, `eval.ba`, `match_eval.ba`, `operators.ba`) for `TK_TUPLE`, `Args...`, `TupleVal`, `Iterable`/`Comparable`/`toString`, `packRest`, `...t` spread, reified `is`/`as`, and `case is tuple(...)` — keeping 0 portable `.batest.md` divergences and Level-2 self-hosting green.                                                                                                                                        |
| **`BIP059-P6`** | **`std/func.ba` combinators & docs**                   | Generalize `std/func.compose` to `Args...`; export pure-only `memo`, `memoFix`, `Memo`, `MemoFix`, and `partial` (`BIP059-D11`); update `README.md`, `docs/ARCHITECTURE.md`, and `AGENTS.md`.                                                                                                                                                                                                                                                                                                                                    |
| **`BIP059-P7`** | **Coverage & `BIP032` adversarial verification**       | Comprehensive `.batest.md` suites (`tuples.batest.md`, `variadic_type_packs.batest.md`, `match_tuples.batest.md`, `tuple_and_pack_capabilities.batest.md`, `tuple_optimizations.batest.md`), `-crib` JDWP coverage probing (`>= 90%` line & branch on all new/modified classes), preemptive `BIP032` soundness hunt (laundering `mut` refs, smuggling `io` callbacks, `null` keys/values, `BorrowLiveness`, `Comparable` edge cases), and full `./src/tools/ci_gate.sh` + `examples/raytracer` + `examples/babblebabble` parity. |

---

## 6. Verification & Exit Criteria

- `ParserGrammarTestCase` (pure `SLL`, zero predicates), `FormatterTestCase`, `RuntimeBoundaryTestCase` (`java.base`-only `babble-runtime`), `ArchitectureBoundaryTestCase` (zero files over `2,000` LOC), `AxiomsTestCase`, and `StdContractTestCase` all green.
- Full 5-way parity across `interpret`, `-O0`, `-O1`, `-O2`, WebAssembly 3.0 (`wasm-js` / `wasm-bare`), and `examples/babblebabble/` (`0` portable `.batest.md` divergences and Level-2 self-hosting green).
- `-crib` two-pass verification (`BIP032`, `BIP041`): `>= 90%` line and branch coverage on all new/modified core classes (confirmed by 7-scope `-Pbatest` JaCoCo gate) and `0` unfixed soundness escapes.
- Byte-identical `examples/raytracer/assets/scene.ppm`, `mvn spotless:check`, `python3 src/tools/move_bip.py --check`, and full `./src/tools/ci_gate.sh` green.
