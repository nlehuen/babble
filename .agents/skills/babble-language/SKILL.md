---
name: babble-language
description: >-
  Progressive guide to writing readable, idiomatic, well-documented, efficient,
  and compact Babble code (.ba and .batest.md), covering syntax, doc comments &
  @deprecated conventions, types, control flow, nominal data modeling, flagsets,
  bounded scalars, slices, tensors, ownership and mutability capabilities,
  function effects, structured parallelism, stdlib portability, compiler
  optimizations, testing, and tooling. Use whenever writing, documenting,
  editing, reviewing, optimizing, or testing Babble source files (.ba) or
  specification tests (.batest.md).
---

# Babble Language Guide for Coding Agents

Ground-truth guide synchronized with [`docs/GRAMMAR.md`](../../../docs/GRAMMAR.md), [`BIP044`](../../../docs/design/05-reference/bip044_babble-hierarchies.md), [`BIP045`](../../../docs/design/05-reference/bip045_the-optimization-zoo.md), all implemented BIPs, and `std/`.

## Progressive Reference Map

Read this file once per Babble session for core syntax, commenting/documentation rules, control flow, functions, modules, and nominal types. Load the focused reference below only when your task touches that area:

|                                              Topic                                              |                                            Reference File                                            |
|-------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|
| Bounded integers, collections, arrays, borrowed slices, BLAS-1, tensors & dimension constraints | [references/bounds-collections-slices-tensors.md](./references/bounds-collections-slices-tensors.md) |
| Type system (mutability & ownership capabilities), function effects, parallelism & Java interop | [references/capabilities-effects-parallelism.md](./references/capabilities-effects-parallelism.md)   |
| Standard library modules (`std/*`) & JVM / WebAssembly portability                              | [references/stdlib-and-portability.md](./references/stdlib-and-portability.md)                       |
| Compiler optimizations, zero-cost abstractions & performance tips                               | [references/performance-and-optimizer.md](./references/performance-and-optimizer.md)                 |
| Testing (pure-Babble & `.batest.md` specs), static checks, formatter & CLI/MCP tooling          | [references/testing-hygiene-and-tooling.md](./references/testing-hygiene-and-tooling.md)             |

---

## 0. The 60-Second Mental Model

Babble is a statically typed, expression-oriented, garbage-collected language compiling to **JDK 25 JVM bytecode** and **WebAssembly 3.0 (`WasmGC`)**, with a thread-safe reference **Interpreter** that every optimization must match bit-for-bit.

1. **One bracket pair (`()`), mandatory blocks:** Blocks, calls, parameter lists, tuples, and grouping all use parentheses—there are **no `{}` braces or `[]` brackets** anywhere in Babble syntax. Every body after `->`, `then`, `else` (except `else if`), `do`, `try`, `catch`, `finally`, `forever`, `literally`, and `parallel` **must** be wrapped in `(...)`, even for a single expression (`fn (x: int): int -> (x + 1)`, `if c then (a) else (b)`).
2. **Three orthogonal static axes (`BIP044`):** Every static judgment sits at `(Data Type, Reference Capability, Function Effect)`.
3. **Safe, compact defaults:** Bindings default to immutable (`def`), parameters/returns default to `const borrowed`, stored fields/elements default to `const shared` (deeply immutable), and functions default to `pure` and `threadsafe`. Write keywords only to opt out (`var`, `mut`, `shared`, `volatile`, `io`) or request stronger guarantees (`unique`, `nothrow`, algebraic laws).
4. **Exceptions are strictly exceptional:** All backends optimize for zero-overhead non-throwing paths. Use `T?` + `otherwise` for expected absence or parse failures, and `hasNext()`/`next()` iterators—never exceptions for control flow.

```mermaid
flowchart LR
    DT["1. Data Types\nscalars, record, class, enum,\nflagset, interface, tuple, array,\nslice, range, tensor, A | B,\nA & B, T?, int(> 0), Send, Sync"]
    RC["2. Reference Capabilities\n{const, mut} x {unique, borrowed, shared}\nDefault: const borrowed (slots)\nconst shared (stored heap)"]
    FE["3. Function Effects\nnothrow <: pure <: volatile <: io\n+ threadsafe, @TERMINATING,\nalgebraic laws, calling f"]
    DT --- RC --- FE
```

### Idiomatic Babble Anti-Patterns to Avoid

|                                          Avoid                                          |                                                                    Prefer                                                                    |
|-----------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------|
| String/int tag constants (`BK_*`) and long `if`/`else if` tag chains                    | `enum` / `enum of T` (or `sealed interface` ADTs) with exhaustive `match`                                                                    |
| Manual `parseOp(s: string)` switch/chains for value-backed enums                        | Built-in `E.fromValue(v)` (`nothrow`, returns `E?`); fail loudly (`otherwise (throw ...)`) on impossible internal tags instead of defaulting |
| `if m.containsKey(k) then (m.get(k)!) else (fallback)`                                  | `m.getOrDefault(k, fallback)`, `m.getOrBuild(k, fn () -> (...))`, or `m.getOrFill(k, fn () -> (...))` (single bucket lookup)                 |
| Duplicating operator/lookup tables across `babble-syntax`, `babble-lsp`, `babblebabble` | Share a single canonical definition in the lowest common module (`babble-syntax` or `std/*`)                                                 |
| Purely forwarding wrapper functions around `std/*`                                      | Call `std/*` directly                                                                                                                        |
| Javadoc/JSDoc `@param`/`@return` tags or `##`/`/**` doc delimiters                      | Attach `#` / `#( ... #)` comments directly to each parameter and `: ReturnType` (`BIP103`, see §1.2)                                         |
| Copy-pasting docs onto `export def X = m.X` re-exports or `interface` implementations   | Rely on automatic `BIP103` doc inheritance; add a comment only for facade- or implementation-specific behavior                               |

---

## Stage 1: Core Syntax, Bindings, Literals & Expressions

### 1.1 Structure & Identifiers

- **Statements** are separated by newlines or `;`. Newlines are ignored after continuation tokens (operators, commas, `=`, `->`, `then`, `do`, `else`, `otherwise`, and `:` before a `fn` return type) and before `.` / `?.` (for multi-line chains), `otherwise`, or `->` in a `fn` header (`BIP103`). A newline before `(` is **not** ignored—it ends the statement (`foo\n(bar)` is two statements, not a call `foo(bar)`). Line 1 may start with `#!/usr/bin/env babble`.
- **Trailing commas:** Allowed in every comma-separated `(...)` list (except directly after a bare `...` keyword-only separator). Keep trailing commas on multi-line lists.
- **Contextual names:** `io`, `sealed` (before `interface`), `dim`, `shape`, `dyn`, `Send`, `Sync`, and the 13 built-in type names (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception`) work as ordinary variable and parameter names (`def list = 1`, `def entry = ...`, `def range = 0..<n`, `def slice = ...`, `def flagset = 1`). In type position, bare built-in names always denote the built-in type (never shadowed by a variable, though qualified `slice.Foo` still resolves `slice` as a value) and cannot name user types or type parameters (`def f of list = ...` and `def list = class (...)` are errors). After `.` / `?.`, in named arguments (`from: xs`), and on `export def` / class members, **any** keyword is a valid `memberName` (e.g., `tensor.where(...)`).

### 1.2 Commenting & Documentation Guidelines (`BIP103`)

Babble uses Go-style comment-driven documentation with **no special `##` or `/**` delimiter**: ordinary `#` single-line comments and non-nesting `#( ... #)` block comments render as Markdown across LSP hover, completions, `signatureHelp`, symbols, and `babble -mcp`.

- **What to comment (high signal, zero noise):**
  - **Modules & `export def` APIs:** Document every non-trivial `.ba` module (file header) and `export def` declaration (purpose, units/invariants, when a `T?` return yields `null`, or when an exception is thrown), following English punctuation (no space before `:` or `;`).
  - **First paragraph = summary (`BIP103-D6`):** Make the opening paragraph (before the first blank line or code fence) a standalone 1–2 sentence summary—`babble -mcp`'s `babble_symbols` extracts it as each symbol's `doc` summary.
  - **Never restate the static signature:** Do not repeat in prose what Babble types, nullability (`T` vs. `T?`), bounds (`int(> 0)`, `dim`), capabilities (`mut`, `shared`, `unique`), or effects (`io`, `volatile`, `nothrow`, `threadsafe`) already guarantee.
  - **Internal remarks stay internal:** Comment *why* (invariants, bit layouts, capability/optimizer constraints, RFC/BIP citations, or the `# reason` required inside empty `catch` blocks by `W0015`), never *what* obvious code does. Keep implementation notes inside bodies—or separated by a blank line above a declaration—so they do not attach as public hover docs.
- **Markdown normalization (`BIP103-D1`):** `#` strips `#` and **at most one** leading space (preserving extra indentation for Markdown lists and ```` ```babble ```` code blocks); `#( ... #)` trims outer blank lines and auto-dedents common interior horizontal whitespace.
- **Module-header docs require a blank line (`BIP103-D2`):** Place a contiguous standalone comment block at the top of the file (after an optional line-1 `#!/usr/bin/env babble`; `#@` directives are skipped) **followed by at least one blank line** before the first code token (`def`, `export def`, etc.). Without a blank line, the top comment attaches to the first declaration instead of the module's `moduleDoc` (shown on `import("...")` string hover, import-binding hover, and import completions).
- **Declaration attachment, precedence & directives (`BIP103-D1`, `BIP084`):**
  - **Leading doc comments:** Contiguous standalone comment lines directly above a declaration with **zero blank lines** in between (follow section banners like `# --- Decoders ---` with a blank line so they do not attach to the next symbol). `#@ keep-sorted:*` and `#@ formatter:*` directives are skipped transparently without breaking a leading doc block above them.
  - **Trailing same-line comments:** Attach to compact declarations (`record`/`class` fields, `fn`/`init` parameters, `enum` members, constants, single-line `interface` members) when only `,` or `;` separates the declaration from `#` (`def a = 1; def b = 2  # doc` attaches only to `b`, and trailing comments on code lines never leak onto the next line; `babble -format` uses two spaces before trailing `#` and column-aligns consecutive trailing comments).
  - **Leading wins over trailing:** When a declaration has both a leading comment and a trailing same-line comment, **the leading comment wins** so trailing `# TODO` remarks never overwrite public docs.
- **Syntax-attached parameter & return-type docs — NO `@param` / `@return` tags (`BIP103-D3`, `BIP103-I1`):**
  - Never write `@param`, `@return`, `@returns`, or `@throws` tags (they are not parsed and leave `signatureHelp` parameter docs empty).
  - **Parameters** (`fn`, `init`, `class`, `record`, and `interface` `fn`-type members): place a leading comment above each parameter or a trailing `# ...` comment on the parameter's line. This populates hover `**Parameters:**`, per-parameter Markdown `signatureHelp`, and call-site named-argument label hover (`area(width: 3.0)`).
  - **Return types** (enabled by `BIP103-I1` optional newlines after `:` before a return type and before `->` in `fn` headers): attach via (1) a leading comment after `:` + newline, (2) a trailing `# ...` on the `: Ret` line (with `-> (` on the next line, or after `): Ret -> (` on a multiline body; note that on a single-line `interface` signature `def f: fn (): double # Doc` with no leading comment, the trailing comment documents `f` itself), or (3) an inline `#( ... #)` block comment adjacent to `Ret` (`: double #( Half of x. #) -> (...)`).
- **`@deprecated [reason]` (`BIP103-D4`):** The **only** structured `@tag` in Babble—written at the start of a doc line outside ```` ``` ```` / `~~~` fences (case-sensitive, optional `:`/`-` stripped, reason continuing across non-blank lines until a blank line or fence). Renders a `> **Deprecated:** ...` hover banner, tags completions/symbols (`Deprecated`), sets `deprecated: true` in MCP `babble_symbols`, and emits usage-site LSP `Hint` diagnostics (automatically suppressed inside enclosing `@deprecated` declarations).
- **Doc inheritance — never copy-paste prose (`BIP103-D5`):**
  - **Re-exports** (`export def Reader = core.Reader`): inherit target body, parameter, return, overload, and `@deprecated` docs automatically; adding a comment on the alias overrides only the body overview while keeping target parameter/return docs and `@deprecated`.
  - **`overload (...)`:** Put the shared summary on the outer `def` and concise arm-specific leading/param/return comments on each `fn` arm (`signatureHelp` merges outer + arm docs).
  - **`interface` implementations & `init`:** Concrete `class`/`record`/`enum`/sub-`interface` members automatically inherit missing body, parameter, return, and `@deprecated` docs from parent interfaces (even across modules); `Type(...)` calls pull parameter docs from header params or matching `init (...) -> (...)` constructors.

```babble
# 2D geometry primitives and measurements.
#
# All linear units are meters unless noted otherwise.

# Axis-aligned rectangle dimensions.
export def Rect = record (
    width: double,   # Horizontal extent in meters.
    height: double,  # Vertical extent in meters.
)

# Computes the area of a rectangle.
export def area = fn (
    # Width in meters (must be finite).
    width: double,
    height: double,  # Height in meters (must be finite).
):
    # Area in square meters.
    double -> (
    width * height
)

# Legacy area helper kept for v1 callers.
# @deprecated Use `area(r.width, r.height)` instead.
export def rectArea = fn (r: Rect): double -> (area(r.width, r.height))
```

### 1.3 `def` vs. `var` & Discard Bindings (`BIP034`, `BIP066`)

- **`def`** declares a non-reassignable binding; **`var`** declares a reassignable binding. Both require an initializer outside `interface` and `init`-initialized class fields.
- **Default to `def` everywhere** (`W0018` warns on never-reassigned `var`):
  - Definitely-initialized `def` locals captured by closures are **value-captured** (zero heap `Cell`).
  - Top-level `def` constants at the top of a module fold into raw constants intra- and cross-module.
  - `def` fields become `ACC_FINAL` (JVM) / immutable struct fields (WasmGC) and support flow-sensitive field-chain narrowing.
  - Flow narrowing on a `def` survives closure capture; narrowing on a `var` is invalidated across closures and loops.
- **Strictly `def`-only positions:** `export def`, `interface` members, `record` fields, public `static` members (only `private var` is allowed in `static`), generic `def f of T`, `type` aliases, `for` variables, `catch` variables, and `match` pattern variables.
- **Discard unused bindings semantically:** use unnamed `_` (never collides with other `_` in the same scope) or `_name` across `def _ = expr`, `for _ in 0..<n do (...)`, `fn (_, x) -> (...)`, `catch _: Ex (...)`, and `else def _ (...)`.

### 1.4 Core Scalars & Literals

Babble has **11 non-nullable core scalars** (all unboxed on JVM and WasmGC except `string`, which is `@NotNull java.lang.String`):

|          Family          |                  Types                   |                                                                                                                    Literal Forms & Notes                                                                                                                     |
|--------------------------|------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Integral (discrete)**  | `byte`, `short`, `int`, `long`           | `42`, `1_000_000`, `0xFD2F_B528`, `0b1010_0101`, `0o755`; `long` requires uppercase `L` (`42L`, `0xFFL`); leading-zero decimals are rejected. Un-suffixed ints adapt contextually to `byte`/`short`/`long`/`float*`/`double` with compile-time range checks. |
| **Character (discrete)** | `char`                                   | `'a'`, `'\n'`, `'\x42'`, `'\u0041'`. **Strictly non-numeric** (no arithmetic or implicit widening to `int`; convert via `int(c)` and `char(n)`).                                                                                                             |
| **Floating-point**       | `float16`, `bfloat16`, `float`, `double` | `1.5f16`, `1.5bf16`, `1.5f`, `1.5` / `1.5d`, hex-floats `0x1.8p1f`.                                                                                                                                                                                          |
| **Boolean & String**     | `bool`, `string`                         | `true`, `false`; `"..."`, `r"..."`, `"""..."""`, `r"""..."""`.                                                                                                                                                                                               |

**Implicit widening DAG (narrowing is never implicit):**
- `byte -> short -> int -> long -> float -> double`
- `float16 -> float -> double` and `bfloat16 -> float -> double` (never implicitly between `float16` and `bfloat16`).

**Arithmetic & conversions:**
- `+`, `-`, `*` on `byte`/`short`/`int` wrap modulo $2^{32}$ as `int`; on `long` wrap modulo $2^{64}$.
- **`/` is always floating-point** (`7 / 2 == 3.5`; `/ 0` yields `Infinity`/`NaN`, never throws).
- **`//` and `%` are floored integer division and modulo** (`-7 // 2 == -4`, `-1 % 5 == 4`, invariant `a == b * (a // b) + a % b`, integral types only; throws on divisor `0`).
- **Checked vs. wrapping conversions:** `byte(x)`..`double(x)`, `float16(x)`, `bfloat16(x)`, `char(x)`, `bool(x)`, `string(x)` are range-checked (throwing on overflow or bad parse; `byte(200)` throws). For `nothrow` bit truncation, use **`byte.wrap(v)`**, **`short.wrap(v)`**, **`int.wrap(v)`**; for unsigned widening into bounded integers, use **`b.toUnsignedInt(): int(0..255)`**, **`s.toUnsignedInt(): int(0..65535)`**, **`i.toUnsignedLong(): long(0..4294967295L)`** (`BIP077`).

**Strings (`BIP026`):**
- `"..."` and raw `r"..."` are single-line. Raw `r"..."` treats `\` literally (so `r"C:\Users\ada\"` needs no escaping, and raw strings cannot contain `"`); `"..."` supports `\xHH`, `\uXXXX`, and `\u{1..10FFFF}`.
- `"""..."""` and `r"""..."""` require a newline after the opening delimiter and strip incidental indentation anchored on the closing `"""` (`"""..."""` also supports `\s` and `\<newline>`).

```babble
def path = r"C:\Users\ada\"
def emoji = "\u{1F680}"
def sql = """
    SELECT id, name
    FROM users
    WHERE active = 1
    """
```

### 1.5 Operator Precedence & Assignments

From **tightest** to **loosest** (exact [`docs/GRAMMAR.md`](../../../docs/GRAMMAR.md) order):

| Level |                                                                               Operators                                                                               |                                                                         Associativity / Notes                                                                         |
|-------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| 1     | Primary atoms, `( ... )`, `if`, `match`, `while`, `for`, `forever (...)`, `literally (...)`, `parallel`, `try`, `class`/`record`/`interface`/`enum`, `fn`, `overload` | —                                                                                                                                                                     |
| 2     | `.m`, `?.m` > `!` (non-null) > `of TypeArgs` > `(args)`                                                                                                               | `.` binds tighter than `of` → write `(array of int).of(1, 2)` and `(tensor of (float, 3, 4)).zeros()`, while `list of int ()` and `array of int (10)` need no parens. |
| 3     | Unary `-x`, `~x`                                                                                                                                                      | Prefix                                                                                                                                                                |
| 4     | `x as T`                                                                                                                                                              | Left                                                                                                                                                                  |
| 5     | `*`, `/`, `//`, `%`                                                                                                                                                   | Left                                                                                                                                                                  |
| 6     | `+`, `-`                                                                                                                                                              | Left                                                                                                                                                                  |
| 7     | `<<`, `>>`, `>>>`                                                                                                                                                     | Left (shift amounts checked `0..31` / `0..63`, `E0237`)                                                                                                               |
| 8     | `&` > `^` > `\|`                                                                                                                                                      | Left (above comparisons; parenthesize mixed bitwise+arithmetic for `W0012`)                                                                                           |
| 9     | `otherwise`                                                                                                                                                           | **Right** (`a otherwise b otherwise c`). Below arithmetic (`1 + (opt otherwise 0)`), above ranges (`0..<opt otherwise 0`).                                            |
| 10    | `..`, `..<`                                                                                                                                                           | **Non-associative** (`0..<n - 1` needs no parens; `(0..<10).step(2)` needs parens for `.`).                                                                           |
| 11    | `is` > `in`, `not in` > `<`, `<=`, `==`, `!=`, `>=`, `>`                                                                                                              | **Non-associative** (`a < b < c` is `E0006`; write `a < b and b < c`).                                                                                                |
| 12    | `not` > `and` > `or`                                                                                                                                                  | Left (`W0012` warns on unparenthesized mixed `and`/`or`).                                                                                                             |
| 13    | `=`, `+=`, `-=`, `*=`, `/=`, `//=`, `%=`, `&=`, `\|=`, `^=`, `<<=`, `>>=`, `>>>=`                                                                                     | Right. Receiver & index evaluated once; works on `.at(i)` l-values (`array`, `slice`, `list`).                                                                        |
| 14    | `return [e]`, `break [e]`, `continue`, `throw e`                                                                                                                      | Prefix (no newline before operand).                                                                                                                                   |

### 1.6 Everyday Essentials (Quick Bridge Before Stage 2)

- **Functions & everyday effects at a glance:** `def add = fn (a: int, b: int): int -> (a + b)` (no shorthand `x -> x + 1` lambdas). Functions are **pure by default** and class methods default to read-only `this`—write **`fn io`** if the function calls `println` or performs I/O, **`fn mut`** on a class method that mutates `this`, and **`fn nothrow`** to guarantee no exceptions. Parameters default to immutable `def` (opt in to reassigning a parameter locally with `fn (var n: int)`).
- **Coming from Java / Python / Rust / TS:**
  - **No `new` keyword:** construct Babble and Java objects by calling the type (`Point(1, 2)`, `text.StringBuilder()`).
  - **No `[]` indexing:** use `.at(i)` on `array`, `slice`, and `list` (read, assign, and compound-assign `xs.at(i) += 1`), `.get(k)` / `.put(k, v)` on `map`, and `.length()`, `.charAt(i)`, `.substring(start, end)`, `.indexOf(...)`, `.startsWith(...)`/`.endsWith(...)` on `string` (all portable across JVM and Wasm).
  - **No string interpolation:** concatenate with `+` (when either side is `string`, `+` coerces the other operand to `string`) or use `std/text.StringBuilder`. `print`/`println` concatenate multiple arguments directly with **no automatic spaces**.
  - **Top-level execution:** `.ba` scripts run top-level statements directly (no `main()` required); read CLI arguments via `import("std/sys").args`.
  - **Named args vs. defaults:** call sites pass named arguments with `:` (`join("a", sep: "/")`), while definitions give default values with `=` (`sep: string = ", "`).
  - **Reserved variable names:** `type`, `string`, `int`..`double`, `bool`, `char`, `any`, `void`, `in`, `is`, `as`, `of`, `mut`, `pure`, `volatile`, and control-flow/declaration keywords are lexer keywords and **cannot** be local variable or parameter names (though they are legal after `.` and in named arguments). The 13 built-in names (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `slice`, `range`, `tuple`, `tensor`, `flagset`, `exception`) *can* be local/parameter names (shadowing built-in factories in expressions, never types in type position).
- **Prelude built-ins & core types (always in scope via `std/atoms`):**
  - Built-ins: `print`, `println`, `assert`, `classof`, `discard`, `exception`, `move`, `freeze`, `Iterable`, `Iterator`, `Comparable`, `Comparator`, and `same(a, b)` (value equality with total FP ordering on scalars/strings/ranges/records; reference identity on mutable classes/collections/arrays/modules).
  - Special types: `any` (non-null top), `any?` (nullable top), `null`, `void` (procedural return), `nothing` (diverging `return`/`throw`).
- **Basic collections at a glance:** `def xs = list(1, 2, 3)` (`xs.add(4)`, `xs.at(0)`, `xs.size()`, `xs.isEmpty()`), `def m = map(entry("a", 1))` (`m.get("a")` returns `int?`, `m.getOrDefault("a", 0)`, `m.getOrBuild(k, fn () -> (...))`, `m.getOrFill(k, fn () -> (...))` for single-lookup lazy insert, `m.put("b", 2)`, `m.containsKey("a")`; entries from `m.entrySet()` use `.getKey()`/`.getValue()`), `def s = set("x", "y")` (`s.add("z")`, `s.contains("x")`), `def a = array of int (10)` (`a.at(0) = 5`, `a.size()`). See [references/bounds-collections-slices-tensors.md](./references/bounds-collections-slices-tensors.md) for full APIs.

---

## Stage 2: Control Flow, Ranges, Pattern Matching & Exceptions

### 2.1 Expression-Oriented Control Flow

Blocks, `if`, `while`, `for`, `match`, `try`, and `parallel` are all expressions:
- A block evaluates to its last expression (`()` is `null`).
- `if c then (a) else if d then (b) else (e)` joins branch types; `if c then (a)` without `else` has type `T?` (and emits void in statement position).
- `while cond do (...)` and `for x in xs do (...)` evaluate to the last iteration's value (or `break expr`), or `null` if zero iterations run—so a loop expression's static type is **always nullable `T?`** (even `while true do (break 42)`; unwrap with `otherwise` if needed).
- **`for` iterables:** works on `range`, `flagset of E` (zero-allocation ascending-bit scan), `array of T`, `slice of T`, `tensor` (slices axis 0), `Iterable of T`, one-shot `Iterator of T` (requires `mut`), and duck-typed Babble iterables (`iterator()` → `hasNext(): bool`, `next(): T`). `string` and `map` are not directly iterable—use `0..<s.length()` / `s.toCharArray()` and `m.entrySet()` / `m.keySet()` / `m.values()`.

### 2.2 Ranges (`BIP031`) & Membership (`in` / `not in`)

`lo..hi` (inclusive) and `lo..<hi` (half-open) create immutable covariant `range of T` values (`.contains(x)`, `.start()`, `.end()`, `.inclusive()`, `.isEmpty()`). Discrete ranges (`byte`, `short`, `int`, `long`, `char`, and Babble `enum`s) also support `.step(k)` (`k > 0`) and `.reversed()`.

- **Prefer `for i in 0..<n do (...)` over manual `while` loops:** inline `lo..hi`, `lo..<hi`, `.step(k)`, and `.reversed()` compile to **allocation-free counted primitive loops** on JVM and WasmGC (with bounds-check elision on `arr.at(i)`), and are statically `@TERMINATING`.
- **`x in c` / `x not in c`** tests membership on ranges, `flagset of E` (single bitwise AND), collections, maps (keys), and arrays with static type compatibility (`3L in 2..5` is a compile error).

```babble
var sum = 0
for i in 0..<arr.size() do (
    sum += arr.at(i)
)
for i in (0..<10).step(2).reversed() do (
    println(i)
)
def isLetter = c in 'a'..'z' or c in 'A'..'Z'
```

### 2.3 Exhaustive Pattern Matching (`BIP038`, `BIP069`)

`match` is exhaustive by default (missing cases are compile errors; redundant `else` triggers `W0002`). Contiguous unguarded constant cases (`int`/`byte`/`short`/`char`/`enum`/`string`) compile to $O(1)$ JVM `TABLESWITCH`/`LOOKUPSWITCH` and Wasm `br_table`.

```babble
def classify = fn (v: int | string | Point?): string -> (
    match v
        case null then ("missing")
        case 0 or 1 then ("bit")
        case 2..<10 then ("digit")                         # zero-alloc range check
        case < 0 then ("negative")
        case is Point(0, def y) if y > 0 then ("+y:" + y)  # record destructuring + pure guard
        case is Point(x: def px, ...) then ("x:" + px)     # partial named destructuring
        case is string then ("str:" + v.length())          # v narrowed to string
        else def other ("other:" + other)                  # no `then` on `else def`
)
```

- Use `or` for pattern disjunction (`case 1 or 2`) and `|` inside `is` for union types (`case is int | long`).
- **All pattern expressions and `if` guards must be pure** (no `io`, no outer mutation, no `move`). Guarded arms do not count toward exhaustiveness.
- Use `else (...)` or `else def x (...)` for catch-all arms (never bare `case _` or unguarded `case def x`).
- Sequence & tuple destructuring (`case is list()`, `case is list(def head, ...def tail)`, `case is array(...)`, `case is tuple(def a, def b)`, `case is tuple(def a, ...def tail)`) checks lengths exhaustively; trailing `...def tail` allocates a fresh slice (unlike `def (a, b) = t`, `match` always requires `case is tuple(...)` with inner `def`). Record destructuring works on Babble and Java `record`s (including generic records via raw constructor + typed inner bindings, e.g., `case is Box(def v: int)`) and is scalar-replaced (zero heap allocation) on local records. To bind the matched value itself (e.g., when matching a non-variable expression), write `case def p: Point` or `case def p: Point(def x, def y)`.

### 2.4 Null Safety, `otherwise` & Field-Chain Narrowing (`BIP077`, `BIP081`)

Plain types (`T`, including `any`) are **non-nullable**. Append `?` (`T?`) for nullable types, and `T!` in a type position to strip nullability (`(T?)! == T`). On generics, `?` attaches to the exact token it touches: **`list? of int`** is a nullable list of non-null `int`s, while **`list of int?`** is a non-null list of nullable `int`s.

```babble
def renderTitle = fn (cfg: AppConfig?): string -> (
    def title = cfg?.ui?.title otherwise "Untitled"
    def theme = cfg?.theme otherwise (return title)   # block parens around return/break/throw!
    title + " [" + theme.name + "]"
)
```

- `lhs otherwise rhs` evaluates `lhs` once, short-circuits `rhs`, and narrows `lhs` to non-null after diverging fallbacks (`otherwise (return)` / `otherwise (throw ...)`).
- `?.` and `otherwise` are compile errors on provably non-null receivers (`W0004` warns when `lhs` is statically `null`).
- **Field-chain narrowing (`BIP077`, `BIP099`, `BIP100`):** `if obj.a.b != null` or `obj.a.b otherwise (return)` narrows `def` field chains unconditionally (until a `var` root is reassigned), and also narrows Babble `var` fields in two sound tiers: unconditionally through `const shared`/`const unique`/deeply-immutable receivers (Tier 1), and flow-sensitively through `const borrowed`/`mut` receivers until a field write to that field name, potentially-mutating call, loop, or nested closure (Tier 2). Pure calls on `string`, core collections, and `Map.Entry` with scalar or `string` arguments (`ent.getKey()`, `s.trim()`, `m.get(k)`) keep it (`BIP100`). Interface getters and Java fields are not narrowed.
- Use postfix `e!` only when an invariant guarantees non-null (throws `E0602` on `null`).

### 2.5 Self Tail Calls & `forever (...)` (`BIP024`, `BIP048`)

Self-recursive calls (`recurse(...)`, self-call by `def` name, or `this.m(...)` in a class/record method) in strict tail position compile to **$O(1)$ stack loops** on Interpreter, JVM, and Wasm (`return_call`)—no annotation needed:

```babble
def sumTo = fn (n: int, acc: int = 0): int -> (
    if n <= 0 then (acc) else (recurse(n - 1, acc + n))
)
```

- Tail calls do not trigger across `try` (with `catch`/`finally`), rest parameters (`T...`), spread calls (`...xs`), interface defaults, mutual recursion, or implicit widening/casts on return. Inside an `overload` arm, `recurse(...)` calls that arm itself (call the overload set by name to dispatch across arms); `recurse` is forbidden in `init`.
- Because `nothrow` is inferred automatically, any non-throwing function (even unannotated) or `while true do (...)` loop with no exit fails with `E0308` unless **`forever (...)`** directly wraps that single recursive call or `while true` expression (`def spin = fn (): int -> (forever (recurse()))`; a multi-statement `forever (a; while true do (...))` still fails `E0308`).

### 2.6 Exception Handling (`BIP028`)

`try`, `catch`, `finally`, and `throw` are expressions (`throw` has type `nothing`, so `if ok then (v) else (throw err)` types as `T`). Throw any `java.lang.Throwable`, core `exception("msg")` / `exception("msg", cause)`, or **any Babble `record`/`class`/`interface` instance**:

```babble
def ConfigError = record (path: string, reason: string)

def loadOrDefault = fn io (path: string): AppConfig -> (
    try (
        loadConfig(path)          # may throw ConfigError or core exception on I/O/format failure
    ) catch e: ConfigError (
        println("config error in ", e.path, ": ", e.reason)
        defaultConfig()
    ) catch: exception (
        defaultConfig()
    ) catch (
        # catch-all catches non-Error Throwables + unwrapped Babble throws
        defaultConfig()
    )
)
```

*(For expected absence or malformed user input like parsing an integer, prefer `nothrow` nullable returns such as `import("std/text").parseInt(s) otherwise 8080` instead of `try`/`catch`.)*

- Bare `try (...)` without `catch`/`finally` is invalid; `return`/`break`/`continue` cannot escape `finally`; `finally` attaches secondary throws via `addSuppressed`; never catch/throw `null`, `T?`, scalars, `string`, `array`, or erased generic args (`catch e: Box`, not `Box of int`). Moving a `unique` local inside `try` conservatively marks it moved in `catch`/`finally`, and narrowing on any `var` assigned inside `try` is evicted on entry to `catch`/`finally`. Keep `finally` `nothrow` to avoid extra Wasm `try_table` overhead.
- When several pure operands of one expression throw, `-O2` may raise any one of their exceptions (`BIP096-D4`), inside `try` as well: do not rely on `a() + b()` raising the one of `a()`. Pin the order with `literally (a() + b())`, or bind the operands to locals around a side effect. No exception is ever dropped.

---

## Stage 3: Functions, Overloads, Generics, Tuples & Modules

### 3.1 Functions, Type Inference & `: void`

- **Optional annotations:** Non-exported, non-escaping, non-interface, called functions/methods/constructors infer parameter types from call sites (or defaults/expected function types); return types infer from the body (including self-recursion).
- **Required annotations:** `export`ed APIs, escaping lambdas, `interface` methods, inline `fn` alternatives inside `overload (...)` (both parameter and return types), uncalled functions, and mutual recursion cycles.
- **Procedural `: void` (`BIP077`):** Functions returning `: void` implicitly discard their trailing expression and allow bare `return` (omit any trailing `null`).
- **Factory return capabilities:** Bare `: T` in a return type means `const borrowed` (read-only, non-storable). Deeply immutable types (scalars, `enum`, `def`-only `record`/`class`) cross freely, but functions returning freshly created heap objects (`list`, `map`, `array`, `tensor`, mutable `class`) for callers to store should annotate `: shared T`, `: unique T`, or `: mut unique T` (or omit the return type on non-exported helpers to infer it). See [references/capabilities-effects-parallelism.md](./references/capabilities-effects-parallelism.md).

### 3.2 Optional, Named, Keyword-Only, Variadic & Spread Arguments (`BIP021`)

```babble
def text = import("std/text")

def join = fn (
    parts: string...,                  # rest param: borrowed Iterable of string
    sep: string = ", ",                # keyword-only automatically (follows rest param)
    prefix: string = "",
): string -> (
    def sb = text.StringBuilder()
    sb.append(prefix)
    var first = true
    for p in parts do (
        if not first then (sb.append(sep))
        sb.append(p)
        first = false
    )
    sb.toString()
)

# Without a rest param, a bare `...` separator introduces keyword-only parameters:
def scale = fn (k: double, ..., centerX: double = 0.0, centerY: double = 0.0): double -> (
    k + centerX + centerY
)

join("a", "b", "c", sep: " / ")
join(...list("x", "y"), prefix: "[")
scale(2.0, centerX: 1.0)
```

- Never put a required positional parameter after an optional parameter (place required keyword-only params after `...`). Defaults evaluate per call in callee scope.
- Function types mark optionals with `= ...` and keyword-only sections with `...`: `fn (k: double, ..., around: Point = ...): Shape`. Nullable rest elements use `xs: int?...`.
- Named arguments bind statically at zero runtime cost (not available on Java methods); positional args may follow named args only while every preceding named arg is in its own positional slot.
- Spread `...seq` passes an `Iterable`, `array`, or `tuple` into a sequence parameter (`T...`, `Iterable`, `list`, `array`, Java varargs), or unpacks a `tuple` across multiple positional parameters.

### 3.3 Closed Overload Sets (`overload (...)`, `BIP021`)

```babble
def show = overload (
    fn (n: int): string -> ("int:" + n),
    fn (s: string): string -> ("str:" + s),
)
def showAny = fn (x: int | string): string -> (show(x))  # auto-splits union at runtime
```

- Ambiguity is rejected at `overload (...)` construction: overlapping pairs require a strictly more specific meet alternative (e.g., `(int, int)` for `(int, double)` + `(double, int)`; `Shape & Named` for `Shape` + `Named`).
- Union splitting requires runtime-distinguishable alternatives (not erased generic unions like `list of int | list of string`). Extend cleanly via `overload (show, fn (b: bool): string -> ("" + b))`.

### 3.4 Generics (`of`), Type Aliases (`BIP023`) & Intersections (`BIP022`)

- **Named generic `def` (functions, records, classes, interfaces):** For named generic declarations, put `of` on `def` (never on `record`, `class`, or `interface`). Use bare `of T` for a single unbounded type argument, and parenthesized `of (A, B)` / `of (T: Bound)` for multiple arguments, bounds, dims, or packs:

  ```babble
  export def Box of T = record (value: T) (
      def map of U = fn (f: fn (T): shared U): Box of U -> (Box(f(this.value)))
  )

  def biggest of (T: Comparable of T) = fn (a: T, b: T): T -> (
      if a.compareTo(b) > 0 then (a) else (b)
  )
  ```
- **First-class polymorphic functions:** Use `fn of T (...)` only when you need a first-class polymorphic function value (e.g., callbacks passed to `withDims` or higher-rank parameters): `def id = fn of T (t: T): T -> (t)` has type `fn of T (t: T): T` and instantiates at each call site.
- **Upper bounds, erasure & variance:** Bounds use `of (T: Bound)` or `of (T: A & B)`; unconstrained `T` may bind nullable types (add `: any` or use `T!` when non-null is needed). Type arguments are erased at runtime (`x is Box of int` / `x as T` are compile errors; test raw `x is Box`). Immutable `record`s are covariant in their type parameters (`Box of int <: Box of any`), whereas mutable `class`es are invariant (unless viewed through `const borrowed`).
- **Type aliases (`BIP023`):** `export def Pair of (A, B) = type entry of (A, B)`. Transparent in types (`is`, `as`, `T?`), not a runtime value.
- **Intersections (`BIP022`):** `A & B` over **interfaces only** (`&` binds tighter than `|`, so `(A & B)?` needs parens). `if s is Named` narrows `s: Shape` to `s: Shape & Named`.

### 3.5 Tuples, `def` Destructuring & Variadic Type Packs (`BIP059`, `BIP077`)

- **Tuples** (`tuple()`, `tuple(1, "a")`, `tuple(a, ...rest)`): `.size()`, literal-narrowed `.get(0)` (dynamic `int` index returns element union), structural `==`/`Comparable`/`Iterable`, reified `x is tuple of (int, string)`.
- **Irrefutable `def` destructuring (`BIP077`):** Unpacks `tuple`s (not `entry of (K, V)`) and `record`s inline—without inner `def` keywords—and composes with `otherwise (return)`. Record destructuring may use all-positional or all-named fields (never mixed):

  ```babble
  def (lo, hi) = bounds
  def (k, v) = maybePair otherwise (return)
  def Config(hiddenDim: dModel, numHeads: nHeads, ...) = model.config
  ```
- **Variadic type packs (`Args...`):** Always parenthesize pack expansions inside `of (...)` (`tuple of (Args...)`), with at most one trailing pack in `fn` parameters. Inside the body, `args: Args...` has type `tuple of (Args...)` (unlike homogeneous `T...` which is `Iterable of T`), and explicit pack instantiation passes a tuple type (`tap of (tuple of (int, string), int)`):

  ```babble
  def tap of (Args..., R) = fn (f: fn (Args...): R, args: Args...): R -> (
      f(...args)
  )
  ```

### 3.6 Modules (`BIP005`, `BIP006`)

Every `.ba` file is a module executed **once per evaluation** (`same(import("a.ba"), import("a.ba"))`).

- Mark public APIs with top-level `export def` (never `export var`; `E0125` forbids exposing non-exported nominal types in exported signatures). An importer reads an exported value with its declared or inferred capability: bare `export def xs: list of int` is `const shared` everywhere, so write `mut` when importers may mutate it.
- **Static imports (always prefer string literals):** `import("vec3.ba")` (relative to calling file), `import("std/math")` (stdlib, no `.ba`), `import("org")` (Java root package; `java`/`javax` are pre-bound). Re-export via `export def Vec3 = import("vec3.ba").Vec3`.
- Avoid dynamic `import(expr)` (untyped, rejected on Wasm, disables JVM AOT tree-shaking). Cyclic module imports work only when cross-module export reads occur inside explicitly-typed function bodies (reading a cyclic peer's export during top-level initialization fails with `E0120`), and `implements`/`extends` cannot cross an import cycle—keep shared interfaces in an acyclic file.

---

## Stage 4: Nominal Data Modeling — `record`, `class`, `interface`, `enum`

### 4.1 Choosing the Right Construct

|     Construct      |                                                                     Choose When                                                                      |                                                                                                  Equality / `same()`                                                                                                   |                                                                                                                                        Mutability & Performance                                                                                                                                        |
|--------------------|------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`record`**       | Immutable value data (`Vec3`, `Ray`, `Config`, error payloads, read-only open collection views)                                                      | Structural `==` & `hashCode` (incl. `private` fields; or content-based when implementing `list`..`entry`, `BIP106`); `same()` by value; auto `toString`                                                                | All fields `def`. Unlocks scalar replacement (SROA), unboxed `$u0` interface bridges (`<= 6` primitive fields), payload-only JVM classes, immutable WasmGC structs.                                                                                                                                    |
| **`class`**        | Mutable state, buffers, handles, caches, identity-bearing entities, open collection & Java interface impls                                           | Reference identity (`==` ignores custom `equals`!), except a class or `record` implementing `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry` (`BIP106`) or `java.util.*`: compared by contents, which may throw | Supports `var` fields, `mut` methods, multiple `init` constructors. Non-escaping classes also get scalar replacement (`BIP077`).                                                                                                                                                                       |
| **`interface`**    | Polymorphism, traits/reuse (no class inheritance), Java interface facades; prefix with **`sealed interface`** (`BIP099`) for closed same-module ADTs | Nominal (`implements`/`extends`)                                                                                                                                                                                       | Stateless: required `def` members + default methods (`super` / `super(I)`). Cheap `i64` bitmask `is` on Wasm; single-impl devirtualizes. `sealed interface` unlocks exhaustive `match`, subtraction, JVM `PermittedSubclassesAttribute`, and deep immutability/`Sync` when all variants are immutable. |
| **`enum`**         | Closed finite nominal set or wire-tag mapping (`enum of T`)                                                                                          | Singleton identity; `<`..`>` by declaration order                                                                                                                                                                      | Deeply immutable (`const shared`, `Send & Sync`), exhaustive `match` (`TABLESWITCH`/`br_table`), `EnumRange` progressions.                                                                                                                                                                             |
| **`flagset of E`** | Compact zero-allocation bitmask over a Babble `enum` (`<= 64` flags)                                                                                 | Bitmask value equality (distinct enums never equal; never equals raw `int`/`long`)                                                                                                                                     | Deeply immutable (`const shared`, `Send & Sync`, rejects `mut`), single unboxed `int`/`long`, zero-alloc bit-scan `for e in fs`, `size(): int(0..N)`.                                                                                                                                                  |
| **`tuple`**        | Unnamed multi-value return or `Args...` pack                                                                                                         | Structural `==`, `Comparable`                                                                                                                                                                                          | Minimal surface (`.get(i)`, `def (a, b) = t`, `...t`). Use `record` once fields deserve names.                                                                                                                                                                                                         |

### 4.2 `record` & Operator Overloading (`BIP002`)

Omit empty `()` bodies on data-only records (`export def Point = record (x: double, y: double)`). Define operator methods on `record`/`class` (left operand dispatches; compound assignments `+=`, `*=`, etc. dispatch automatically):
- Arithmetic: `+` `plus`, `-` `minus`, `*` `times`, `/` `div`, `//` `floorDiv`, `%` `mod`, unary `-` `neg`
- Bitwise: `&` `bitAnd`, `|` `bitOr`, `^` `bitXor`, `<<` `shl`, `>>` `shr`, `>>>` `ushr`, unary `~` `bitNot`
- Ordering operators (`<`, `<=`, `>`, `>=`) are **not** overloadable on Babble `record`/`class` types (even when implementing `Comparable`); call `a.compareTo(b) < 0` explicitly.

```babble
export def Vec3 = record (x: double, y: double, z: double) (
    def plus = fn (o: Vec3): Vec3 -> (Vec3(this.x + o.x, this.y + o.y, this.z + o.z))
    def neg = fn (): Vec3 -> (Vec3(-this.x, -this.y, -this.z))
    def times = overload (
        fn (k: double): Vec3 -> (Vec3(this.x * k, this.y * k, this.z * k)),
        fn (o: Vec3): Vec3 -> (Vec3(this.x * o.x, this.y * o.y, this.z * o.z)),
    )
    def dot = fn (o: Vec3): double -> (this.x * o.x + this.y * o.y + this.z * o.z)
)
static (
    # `static (...)` follows the body; inside `static`, `this` is the enclosing class/record constructor
    def zero = this(0.0, 0.0, 0.0)
)
```

### 4.3 `class`, `init` Constructors & `private` (`BIP002`, `BIP040`)

- **Always use explicit `this.field` / `this.method()`**—bare names are strictly lexical.
- **Header parameters:** Every `record` param is a public `def` field. In `class (x: int, def id: int, var count: int = 0)`, bare `x` is constructor-only while `def`/`var` declares a field.
- **`private` is object-private:** reachable only syntactically via `this.secret` inside the class's own body/methods/closures (never `other.secret`). Record patterns can only skip a private field with `_` or `...`, never bind or test it.
- **Declarative bodies & `init` (`BIP040`):** Bodies allow only fields, methods, and `init` clauses—put construction logic and temporaries inside `init` so temporaries stay on the stack:
  - Primary initializer: `[private] init [effects] ( ... )` (cannot be mixed with parameterized `init (params) -> (...)` on `class ()`; on `class ()` with overloaded constructors, write the 0-arg overload as `init () -> (...)`).
  - Explicit / secondary constructors: `[private] init [effects] (params) -> ( ... )` (on `class ()`, root or delegating via `this(...)`; on `class (params)`/`record (params)`, every path delegates via `this(...)`). Do not reference `this` before `this(...)` or place `this(...)` inside loops, closures, or partial branches.
  - `mut` is forbidden on `init` (initializing `this` is always allowed); `record` `init` cannot be `io` or `volatile`.
- **Definite single-assignment:** Initialize all `def` and `var` fields before reading them or escaping/calling methods on `this` to unlock `ACC_FINAL`, immutable WasmGC fields, nominal JVM descriptors, and zero uninitialized-field (TDZ) runtime guards.

```babble
export def Ring = class (def cap: int(> 0)) (
    private def buf: mut array of int
    private var head: int = 0
    private var len: int = 0

    init (
        this.buf = array of int (this.cap)
    )

    def push = fn mut (v: int): void -> (
        def idx = (this.head + this.len) % this.cap
        this.buf.at(idx) = v
        if this.len < this.cap then (this.len += 1) else (this.head = (this.head + 1) % this.cap)
    )
)
```

### 4.4 `interface`, `sealed interface` (`BIP099`) & `super`

Reuse behavior via `interface` defaults (`extends` / `implements`); disambiguate conflicting defaults with `super(InterfaceName).m()` (`InterfaceName` must be a **directly** `implements`/`extends` parent, not a grandparent, and `super` must be called directly—never used as a value). Interface default methods (including arms inside `overload (...)`) must be inline `fn` literals (not references to existing function variables). For one-off anonymous instances, invoke an anonymous class/record inline: `def origin = (record () (def x = 0; def y = 0))()`.

Use **`sealed interface`** for closed algebraic data types (ADTs): all direct subtypes must live in the same declaring module (exported if the sealed interface is `export`ed, with no open sub-interfaces and no local/anonymous implementations of top-level sealed interfaces). `sealed interface`s support exhaustive `match` (including generic subtype specialization/pruning and nested `sealed interface` flattening), `if x is A then ... else ...` subtraction, and greatest-fixpoint deep immutability / `Send` / `Sync` for recursive immutable hierarchies:

```babble
export def Expr = sealed interface ()
export def Num = record (value: int) implements Expr
export def Add = record (left: Expr, right: Expr) implements Expr

def eval = fn (e: Expr): int -> (
    match e
    case is Num(def v) then (v)
    case is Add(def l, def r) then (eval(l) + eval(r))
)
```

```babble
export def Shape = interface (
    def area: fn (): double
    def describe = fn (): string -> ("area=" + this.area())
)

export def Circle = record (r: double) implements Shape (
    def area = fn (): double -> (3.141592653589793 * this.r * this.r)
    def describe = fn (): string -> ("circle(" + super.describe() + ")")
)
```

- **Open collection interfaces (`BIP106`):** `list of E`, `set of E`, `sortedset of E`, `map of (K, V)`, `sortedmap of (K, V)`, and `entry of (K, V)` can appear in `implements` and `extends` on every target (while `array`, `slice`, `tensor`, `tuple`, `flagset`, `range`, `exception`, and scalars remain closed, `E0122`). Omitting required change members produces a statically checked read-only collection (`E0312` on conversion to `mut` or direct calls to omitted mutators); overriding `equals`, `hashCode`, or `toString` is rejected (`E0121`) so content-based `==`, hashing, and formatting stay symmetric across all implementations. See [references/bounds-collections-slices-tensors.md](./references/bounds-collections-slices-tensors.md).

### 4.5 Enumerations (`enum` & `enum of T`, `BIP056`)

Use `enum` (symbolic) or `enum of T` (value-backed for any exact-equality `const shared` type, including unions like `int | string` or `record`s—excluding all floating scalars `float16`/`bfloat16`/`float`/`double`) for closed state machines and wire tags:

```babble
export def BlockType = enum of int (
    def RAW = 0
    def RLE = 1
    def COMPRESSED = 2
    def RESERVED = 3
    def UNCOMPRESSED = RAW       # alias: same singleton, excluded from values(), accepted by valueOf()

    def isLiteral = fn (): bool -> (this == BlockType.RAW or this == BlockType.RLE)
)
```

- **Built-ins:** `.name`, `.ordinal` (`int`, `0..<N`; range-tracked by `-O2` SCCP), `.value` (value-backed), `.compareTo(other)`, `E.values(): shared list of E`, `E.valueOf(name): E?`, `E.fromValue(v): E?` (`nothrow`, injective: `E.fromValue(e.value) == e`).
- **Nominal isolation:** `BlockType` is not an `int`; bridge explicitly via `.value` / `.fromValue(v)`.
- **Ranges & `match`:** Always qualify cases (`case BlockType.RAW`), use declaration-order ranges (`BlockType.RAW..BlockType.COMPRESSED`), and omit `else` when all canonical constants are covered.

### 4.6 Type-Safe Unboxed Flagsets (`flagset of E`, `BIP082`)

Use **`flagset of E`** (contextual keyword) for zero-allocation, deeply immutable (`const shared`, `Send & Sync`) bitmasks over any Babble `enum` `E` with `<= 64` canonical constants:
- **Symbolic `enum`:** Dense ordinal bit layout (`1 << e.ordinal`); lowers to unboxed `int` (`N <= 32`) or `long` (`33 <= N <= 64`).
- **Sparse `enum of int` / `enum of long`:** Every canonical constant must have a distinct compile-time single-bit power-of-two value (`0x0001`, `0x0020`, `1L << 63`, ...); uses each constant's exact wire bit.

```babble
export def LineFlag = enum of int (
    def BLOCKING = 0x0001
    def TWOSIDED = 0x0004
    def SECRET = 0x0020
    def MAPPED = 0x0100
)

var flags = flagset(LineFlag.TWOSIDED, LineFlag.MAPPED)   # inferred `flagset of LineFlag`
flags |= LineFlag.SECRET                                  # compound `|=`, `&=`, `^=` on `var`
def passable = LineFlag.BLOCKING not in flags and flags.hasAny(flagset(LineFlag.TWOSIDED))

# Wire-format bridging (`nothrow`, composes with `otherwise`):
def strict = (flagset of LineFlag).fromBits(raw) otherwise (throw exception("reserved bit set"))
def tolerant = (flagset of LineFlag).fromBitsTruncating(raw)   # masks out unknown bits
def wire: int = tolerant.bits

# Zero-allocation ascending-bit scan (`trailingZeros` / `ctz` + `m &= m - 1`):
for f in flags do (println(f.name))
```

- **Construction & factories:** `flagset(E.A, E.B)` (inferred from args), `flagset()` (when expected type is `flagset of E`), `flagset of E ()` / `(flagset of E).empty`, `(flagset of E).all`, `(flagset of E).of(...)`, `(flagset of E).fromBits(raw): (flagset of E)?`, `(flagset of E).fromBitsTruncating(raw): flagset of E`.
- **Operations & members:** `|` (union), `&` (intersection), `^` (symmetric difference), `~` (masked complement within `E`'s valid bits), `|=`/`&=`/`^=` (combinable with another `flagset of E` or a single `E`), `e in fs` / `e not in fs`, `.bits` (`int`/`long`), `.has(e)`, `.hasAll(other)`, `.hasAny(other)`, `.with(e)`, `.without(e)`, `.isEmpty()`, `.size(): int(0..N)`, `.toString()` (`"flagset(A, B)"`), `.hashCode()`, `.equals(other)`. Bare `E.A | E.B` is intentionally rejected—start with `flagset(E.A, E.B)`.
- **Nominal & capability safety:** `flagset of E` is never assignable to `int`/`long` or another `flagset of F`, and `mut flagset of E` is rejected (use `var fs: flagset of E` for reassignable bindings/fields). For arbitrary `> 64`-entry non-enum integer bit sets, use `std/collections.BitSet`.
