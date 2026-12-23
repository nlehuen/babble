# BIP081: Null-Coalescing `otherwise` Operator

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
|----------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 081                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Date**       | 2026-12-23                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Status**     | Implemented (`BIP081-D1`–`BIP081-D6` settled; `BIP081-I1`–`BIP081-I4` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Depends on** | Static typing and nullables ([bip008_static-typing.md](bip008_static-typing.md)), grammar consistency ([bip069_grammar-consistency-and-readability.md](bip069_grammar-consistency-and-readability.md)), capabilities and `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), static bug checks ([bip066_static-bug-and-hygiene-checks.md](bip066_static-bug-and-hygiene-checks.md)), eleven-engine matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md)) |
| **Scope**      | Add the binary null-coalescing operator `lhs otherwise rhs` across the grammar, front end, interpreter, HIR/JVM/Wasm compiler, formatter, `babblebabble`, and Lean `BabbleFormal/Core`, and migrate safe monorepo `if x != null then (x[!]) else (...)` idioms.                                                                                                                                                                                                                                                                                                            |

---

## 1. Motivation

Babble has strict nullability (`T?`) and safe navigation (`?.`), so nullable fallbacks appear frequently across `examples/` (including `examples/doom/`), `std/`, `babblebabble`, `babble-llm/`, and `babble-zstd/`:

```babble
def mapNum = if activeGame != null then (activeGame!.currentMap) else (launchCfg.mapNum)
def ifaceName = if nameHint != null then (nameHint) else ("interface")
```

Writing an explicit `if x != null then (x[!]) else (fallback)` repeats the nullable expression (or forces an intermediate `def` to avoid double evaluation) and adds ceremony to one of the most common idioms in statically null-safe code.

## 2. Decisions

### `BIP081-D1` — General null-coalescing semantics with keyword `otherwise`

`lhs otherwise rhs` is a general binary null-coalescing operator valid on any nullable expression `lhs` (not coupled exclusively to `?.`):

```babble
def mapNum = activeGame?.currentMap otherwise launchCfg.mapNum
def ifaceName = nameHint otherwise "interface"
def host = cliHost otherwise envHost otherwise "127.0.0.1"
```

* Evaluates `lhs` **once**. If non-null, yields that value (typed as `withoutNull(typeof(lhs))`); if `null`, short-circuits and evaluates `rhs`.
* Right-associative (`a otherwise b otherwise c` parses as `a otherwise (b otherwise c)`).
* `otherwise` is a reserved keyword (`OTHERWISE: 'otherwise';`) and is accepted as a `memberName` (after `.`/`?.`, in `def`/`var` declarations, and in named arguments), matching `BIP069`.
* **Why `otherwise` rather than reusing `else`**: in Babble's flat-nullability type system (`T? = T | null`), `if cond then (a) else (b)` branches on `cond` (preserving `null` or `void` when `cond` is `true`), whereas null-coalescing branches on `lhs != null`. Using `otherwise` keeps `else` exclusively for `if`/`match` branching with zero grammar ambiguity or parenthesization rules, and makes the distinction explicit even when composing with one-armed `if` or `match`:

  ```babble
  # Preserves null from savedGame?.map when useSaved is true:
  if useSaved then (savedGame?.map) else (launchCfg.mapNum)

  # Falls back when useSaved is false OR savedGame is null OR map is null:
  if useSaved then (savedGame?.map) otherwise launchCfg.mapNum
  ```

### `BIP081-D2` — Mid precedence (Kotlin `?:` style, refined for ranges)

In Babble's `BIP069-D7` operator precedence ladder (inside `nonOrExpr`), `otherwise` sits **below** bitwise `|` (and shifts/arithmetic `*`/`+`) and **above** ranges (`..`/`..<`), comparisons (`is`, `in`, `not in`, `<`, `<=`, `==`, `!=`, `>=`, `>`), `not`, `and`, `or`, and assignment:

* `activeGame?.currentMap otherwise launchCfg.mapNum + 1` → `activeGame?.currentMap otherwise (launchCfg.mapNum + 1)`
* `err?.message otherwise "error: " + code` → `err?.message otherwise ("error: " + code)`
* `0..<activeGame?.mapCount otherwise 0` → `0..<(activeGame?.mapCount otherwise 0)`
* `activeGame?.currentMap otherwise 0 == 1` → `(activeGame?.currentMap otherwise 0) == 1`
* `activeGame?.isReady otherwise false and hasInput` → `(activeGame?.isReady otherwise false) and hasInput`
* `1 + optInt otherwise 0` → compile-time type error (`+` on `int` and `int?`)
* `"hi: " + optName otherwise "none"` → compile-time error (`Not nullable: ...`), preventing silent wrong precedence.

### `BIP081-D3` — Control-flow jumps on RHS use standard block parentheses

Because `return`, `break`, `continue`, and `throw` sit at statement/expression level (below `or`) while `(...)` blocks are primary expressions inside `nonOrExpr`, early-exit fallbacks use standard Babble blocks:

```babble
def game = activeGame otherwise (return -1)
def cfg = loadConfig() otherwise (log("missing"); throw Exception("no config"))
```

### `BIP081-D4` — Multiline layout (`NL* OTHERWISE NL*`)

Newlines are permitted both before and after `otherwise` (matching `.`/`?.` and `if`/`match` `else`), since `otherwise` can never start a standalone statement:

```babble
def currentMap =
    activeGame
        ?.currentMap
        otherwise launchCfg.mapNum
```

The formatter preserves leading-`otherwise` line breaks with continuation indentation.

### `BIP081-D5` — Static typing, diagnostics, narrowing, effects, and capabilities

* **Non-nullable `lhs`** (`!canBeNull(lhsType)`): compile-time error `Not nullable: <lhs>`, matching `?.`.
* **Statically `null` `lhs`** (`lhsType == Type.NULL`): allowed (evaluates to `rhs`), emitting a `BIP066` `W0004` warning (`Left-hand side of 'otherwise' is always null`).
* **Unresolved / diverging `lhs`** (`Type.NOTHING` or `Type.ERROR`): propagates `Type.NOTHING` / `Type.ERROR` (with `rhs` still type-checked for diagnostics when `lhs` is `Type.ERROR`).
* **Type joining & expected-type propagation**: propagates `expected` to `rhs` (and `Type.nullable(expected)` where appropriate for `lhs` when `expected` is concrete), then joins `withoutNull(lhsType)` and `rhsType` (widening, common supertype, or union; or `rhsType` alone when `lhsType == Type.NULL`; or `withoutNull(lhsType)` alone when `rhsType == Type.NOTHING`), matching `if-then-else`.
* **Flow-sensitive narrowing**:
  * While type-checking `rhs`, if `lhs` is a narrowable local binding, `lhs` is narrowed to `null`.
  * After `lhs otherwise rhs`, if `rhs` diverges (`Type.NOTHING`, e.g., `activeGame otherwise (return)`), a narrowable local `lhs` is narrowed to non-null for the remainder of the block (unless reassigned inside `rhs`).
* **Effects, capabilities (`BIP053`), initialization, and liveness**: modeled as a dedicated `TypedExpr.NullCoalesce` node with short-circuit semantics (evaluates `lhs` unconditionally, evaluates `rhs` conditionally on the null branch, joins branch capabilities and liveness like `TypedExpr.If`).

### `BIP081-D6` — Lowering and eleven-engine parity

* `Interpreter` evaluates `lhs` once; if non-null, applies any widening on `lhs` and returns it; otherwise evaluates `rhs` and applies any widening on `rhs`.
* `HirBuilder` lowers `TypedExpr.NullCoalesce` into a block binding a fresh temporary `HirVar` to `lhs` followed by `HirExpr.If(tmp != null, tmp, rhs)` (with `left`'s widening applied only on the non-null `then` branch), inheriting all HIR optimizations, JVM bytecode emission, and Wasm 3.0 lowering automatically.
* `examples/babblebabble` and Lean `formal/BabbleFormal/Core` implement `otherwise` at full parity across the eleven-engine matrix (`BIP067`).

## 3. Implementation phases

* **`BIP081-I1`**: Grammar (`Babble.g4`), lexer/formatter, `SyntaxDiagnostics`, `TypedExpr.NullCoalesce`, front-end typing/narrowing/diagnostics/analyzers, `Interpreter`, and `HirBuilder` (JVM + Wasm).
* **`BIP081-I2`**: `examples/babblebabble` (`token.ba`, `lexer.ba`, `ast.ba`, `parser.ba`, `parser_types.ba`, `scopes.ba`, `eval.ba`) and Lean `formal/BabbleFormal/Core` (`Lexer.lean`, `Syntax.lean`, `Parser.lean`, `Eval.lean`).
* **`BIP081-I3`**: `.batest.md` specifications (positive, diagnostic/warning, IR goldens, `-crib` / `BIP032` adversarial trials) and coverage verification.
* **`BIP081-I4`**: Safe migration of monorepo `if x != null then (x[!]) else (...)` idioms across `examples/` (including `examples/doom/`), `std/`, `babble-llm/`, and `babble-zstd/`, plus `README.md`, `docs/ARCHITECTURE.md`, and `docs/design/README.md` updates.
