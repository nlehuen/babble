# BIP056: Enumerations (`enum`)

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|----------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 056                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**       | 2026-12-06 (originally 2026-12-04; refined after `BIP053-I3` & `BIP055`)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Status**     | Decided (`BIP056-D1`–`BIP056-D15` settled; `BIP056-P1`–`BIP056-P5` planned, see §14)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on** | Object model ([bip002_object-model.md](../04-implemented/bip002_object-model.md)), static typing & unions ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md)), predicate-free grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md)), pure-by-default effects ([bip016_consolidating-effect-annotations.md](../06-archived/bip016_consolidating-effect-annotations.md)), WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), ranges ([bip031_ranges.md](../04-implemented/bip031_ranges.md)), immutable `def` ([bip034_immutable-def-and-mutable-var.md](../04-implemented/bip034_immutable-def-and-mutable-var.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), unified structured `HIR` ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md)), scalar bounds ([bip047_scalar-bounds.md](../03-in-progress/bip047_scalar-bounds.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), unified `CallContract` ([bip052_unified-call-contract-and-effect-checker.md](../04-implemented/bip052_unified-call-contract-and-effect-checker.md)), unified 2×3 capabilities & canonical `TypedTree` (`BIP053-I1`–`I3`, [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), multi-module Maven reactor ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)) |
| **Amends**     | Object model ([bip002_object-model.md](../04-implemented/bip002_object-model.md)), ranges ([bip031_ranges.md](../04-implemented/bip031_ranges.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Scope**      | First-class closed nominal `enum` declarations — both symbolic (`enum (...)`) and value-backed (`enum of T (...)` for exact-equality `const shared` types including heterogeneous unions such as `enum of int \| string`, disallowing `float`/`double`), with explicit constant aliasing (`def ALIAS = CANONICAL`), methods, interfaces, declaration-order total ordering with portable discrete `EnumRange` (`E.A..E.B`, `.step`, `for`, `match` range arms) and smart value-order delegation, deep immutability (`BIP053-I3`), exhaustive `BIP038` `match` checking (including relational and range patterns), real JVM `java.lang.Enum` and WebAssembly 3.0 lowering, `-O1`/`-O2` constant/bounds/E-graph optimizations, and `std` `*ErrorKind` + `babblebabble` + `raytracer` adoption                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |

---

## 1. Summary & Motivation

### 1.1 The problem

Babble already supports closed pattern-match exhaustiveness over `bool`, `T?`, unions (`A | B`), Java `enum`s, and Java `sealed` classes ([BIP038](../04-implemented/bip038_pattern-matching.md)), and leaves an explicit extension hook in `MatchExhaustiveness` for Babble-native closed types (`BIP038-D3`). Yet Babble itself has no native `enum` declaration. Today, Babble code has only three awkward workarounds:

1. **Raw scalar constants** (`def CANCELLED = 1`, `def RUNNING = 0`, `def SUCCESS = "Yes!"`): type-unsafe (`int | string` admits arbitrary values like `42` or `"typo"`), impossible to check for exhaustiveness in `match`, and prone to silent cross-domain collisions.
2. **Sealed-record boilerplate** (used across `std/` in `BIP051-D15` for `IoErrorKind`, `NetErrorKind`, `SysErrorKind`, and `FfiErrorKind`): requires a private `_Seal = record () ()`, manual static singletons `this("NOT_FOUND", _Seal())`, manual `toString()`, no `values()` / `valueOf()` / `fromValue()`, no declaration-order comparison, and **no `match` exhaustiveness checking** (every `match e.kind` must include a defensive `else`).
3. **Unions of empty `record`s** (`def Cancelled = record () ()`, `def State = type Cancelled | Running | Success`): verbose, emits one class per variant, offers no `.name` / `.ordinal` / `.value` / `values()`, and cannot cleanly attach a uniform backing type or shared methods without also defining an interface.

### 1.2 What this proposal introduces

`BIP056` introduces first-class nominal **`enum`** declarations in both **value-backed** and **symbolic** forms:

```babble
;; Value-backed enum with a heterogeneous union backing type
def state = enum of int | string (
    def CANCELLED = 1
    def RUNNING = 0
    def SUCCESS = "Yes!"

    def isTerminal = fn (): bool -> (
        match this
            case state.CANCELLED | state.SUCCESS then (true)
            case state.RUNNING then (false)
    )
)

;; Exhaustive match — no `else` required; omitting `state.SUCCESS` is a compile error:
;;   Non-exhaustive match: missing state.SUCCESS
def describe = fn (s: state): string -> (
    match s
        case state.CANCELLED then ("cancelled (" + s.value + ")")
        case state.RUNNING then ("running (" + s.value + ")")
        case state.SUCCESS then ("done: " + s.value)
)

;; Symbolic enum (no backing value) — supports explicit aliases too!
def Color = enum implements Describable (
    def RED
    def GREEN
    def BLUE
    def GREY
    def GRAY = GREY             ;; explicit alias for GREY (same singleton & ordinal)

    def describe = fn (): string -> (this.name)
)

;; Declaration-order comparison + refactoring alias — inserting IN_REVIEW between
;; DRAFT and PUBLISHED preserves DRAFT < IN_REVIEW < PUBLISHED without renumbering
;; stored values, and `def REVIEWING = IN_REVIEW` aliases it cleanly during a refactor!
def Workflow = enum of int (
    def DRAFT = 10
    def IN_REVIEW = 25
    def REVIEWING = IN_REVIEW   ;; explicit alias for IN_REVIEW (not returned by values())
    def PUBLISHED = 20
)
assert(Workflow.DRAFT < Workflow.IN_REVIEW and Workflow.IN_REVIEW < Workflow.PUBLISHED)
assert(Workflow.REVIEWING == Workflow.IN_REVIEW)
assert(Workflow.values().size() == 3)
```

Every Babble `enum` is:

- **Nominal and closed:** `state` is its own distinct type (not a subtype of `int | string`), so arbitrary `1` or `"Yes!"` values cannot forge a `state`, and two different `enum of int` types never collide.
- **Explicitly aliasable without duplicate-value bugs:** `def REVIEWING = IN_REVIEW` (or `def GRAY = GREY` on symbolic enums) creates a refactoring alias sharing the exact same singleton, `.ordinal`, and canonical `.name` — excluded from `E.values()`, accepted by `E.valueOf(name)`, and deduplicated in `match` — while accidental duplicate backing values (`def A = 1; def B = 1`) are rejected at compile time.
- **Exhaustively matchable:** `BIP038` `match` verifies every canonical variant (top-level, `state?`, unions `state | Other`, nested `record`s, `list`/`array` elements, relational arms like `case < Workflow.PUBLISHED`, and discrete range arms like `case Priority.LOW..Priority.MEDIUM`), reports minimal counterexample witnesses, catches unreachable cases (including matching both a constant and its alias), and warns on redundant `else`.
- **Declaration-ordered with discrete ranges & smart lowering:** `<`, `<=`, `>`, `>=`, `compareTo`, and portable discrete `EnumRange` (`E.A..E.B`, `E.A..<E.B`, `.step(k)`, `for p in E.A..E.B`) follow declaration order (`ordinal`), while the compiler statically detects value-order monotonicity (`STRICTLY_INCREASING` / `STRICTLY_DECREASING` / `DISTINCT_UNORDERED`) to delegate comparisons and unlock `monotone`/`injective` algebraic rewrites.
- **Intrinsically deeply immutable & portable:** zero-capture singletons (`ModalKind.ALWAYS`), compiling to real `java.lang.Enum<E>` classes on JVM (`TABLESWITCH` in `MatchEmitter`) and immutable WasmGC structs (`br_table` in `WasmMatchEmitter`) on WebAssembly 3.0 (`wasm-js` and `wasm-bare`).

---

## 2. State of the Art (SOTA)

|      Language / Ecosystem       |                          Symbolic & Value-Backed Enums                          |                                  Heterogeneous Backing Values                                   |                                 Nominal vs. Subtype of Backing Type                                  |                      Duplicate Values & Aliasing                       |                                          Exhaustive `match`                                           |                              Declaration Ordering                               |                                     Compilation Strategy                                      |
|---------------------------------|---------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------|
| **Java (`enum`)**               | Nominal constants with custom constructor fields & methods                      | Via `Object` field (untyped union)                                                              | Strictly nominal (`extends Enum<E>`)                                                                 | Duplicate fields allowed; aliases only as manual `static final` fields | Yes (`switch` expression, JEP 441)                                                                    | Yes (`Enum.compareTo` by `ordinal`)                                             | `ACC_ENUM` class extending `java.lang.Enum<E>`, `TABLESWITCH` on `ordinal()`                  |
| **Kotlin (`enum class`)**       | Nominal constants with constructor properties & methods                         | Via `Any` property                                                                              | Strictly nominal                                                                                     | Duplicate properties allowed; aliases only in `companion object`       | Yes (`when` expression)                                                                               | Yes (`Comparable<E>` by `ordinal`)                                              | JVM `java.lang.Enum<E>`                                                                       |
| **Swift (`enum : RawValue`)**   | Plain enums + raw-value enums (`enum E: Int`) + associated values               | Single homogeneous `RawValue` only (no union)                                                   | Strictly nominal (`rawValue` / `init?(rawValue:)`)                                                   | Duplicate raw values forbidden; manual `static let` aliases            | Yes (`switch`)                                                                                        | Opt-in (`Comparable`)                                                           | Tagged integer / specialized layout                                                           |
| **TypeScript (`enum`)**         | Numeric, string, and heterogeneous (`A = 1, B = "Yes!"`)                        | Yes (`number \| string`)                                                                        | **Leaky** for numeric enums (`number` assignable to/from enum in TS < 5.0; reverse-mapped JS object) | Duplicates allowed (silently overwrite reverse map)                    | Partial (`never` check)                                                                               | Raw JS comparison (broken on heterogeneous enums)                               | Runtime JS object / `const enum` inlining                                                     |
| **Python (`Enum` / `IntEnum`)** | `Enum` (nominal) and `IntEnum` (subtype of `int`)                               | Yes (`Any`)                                                                                     | Nominal (`Enum`) or subtype (`IntEnum`)                                                              | Implicit: duplicate value silently becomes an alias (breaks symbolic)  | Static checkers only (`mypy`/`pyright`)                                                               | None on `Enum`; value order on `IntEnum`                                        | Dynamic Python class / metaclass                                                              |
| **Rust (`enum`)**               | Unit enums + `#[repr(i32)]` discriminants + full tagged unions                  | Homogeneous integer discriminants only                                                          | Strictly nominal (`as i32` cast)                                                                     | Duplicates forbidden; `pub const ALIAS: Self = Self::A;`               | Yes (`match`)                                                                                         | `#[derive(PartialOrd, Ord)]` (declaration order)                                | Dense integer tag / niche optimization                                                        |
| **Scala 3 (`enum`)**            | Simple enums, parameterized enums, and full ADTs                                | Via `Int \| String` union parameter                                                             | Strictly nominal                                                                                     | Duplicate parameters allowed; aliases in companion object              | Yes (`match`)                                                                                         | No default `Ordered`                                                            | Sealed class hierarchy / `java.lang.Enum` for simple enums                                    |
| **Babble (`BIP056`)**           | Symbolic `enum (...)` & value-backed `enum of T (...)` + methods + `implements` | **Yes** — any exact-equality `const shared` `T`, including unions (`int \| string`) & `record`s | **Strictly nominal** (`.value: T`, `.name`, `.ordinal`, `fromValue(v): E?`)                          | **Distinct values + explicit aliases (`def B = A`)** on all enums      | **Yes** (Maranget matrix: top-level, `E?`, unions, nested records/seqs, relational & discrete ranges) | **Yes** (declaration order + discrete `EnumRange` + smart value-order analysis) | Real JVM `java.lang.Enum<E>` + `TABLESWITCH`; WasmGC immutable struct singletons + `br_table` |

### Key lessons from SOTA

1. **Avoid TypeScript's leaky assignability and reverse-map bugs:** Allowing raw `int` to flow silently into an `enum of int` breaks exhaustiveness soundness. Keeping `enum` strictly nominal (`BIP056-D3`) makes `match` exhaustiveness 100% sound without runtime validation on every match, while `.value` and `E.fromValue(v): E?` provide clean, explicit, `nothrow` conversion at boundaries.
2. **Heterogeneous unions work natively in Babble:** Unlike Swift/Rust/Java, Babble already has first-class union types (`int | string`, `BIP008`) and deeply immutable `record`s (`BIP002`). Parameterizing `enum of T` by any deeply immutable `T` makes `enum of int | string` fall out with zero special-case type machinery.
3. **Explicit constant aliases (`def B = A`) beat implicit value-collision aliasing:** Python treats accidental duplicate values (`OK = 0; TIMEOUT = 0`) as silent aliases, masking copy-paste bugs while failing to work on symbolic enums. Requiring canonical constants to have **distinct** backing values and providing **explicit** `def REVIEWING = IN_REVIEW` aliasing catches duplicate-value typos at compile time, works uniformly on both symbolic and value-backed enums, guarantees `.value` is always injective (`E.fromValue(e.value) == e`), keeps `E.values()` free of duplicates, and lets `E.valueOf` + `match` support safe incremental renames.
4. **Declaration-order comparison decouples logical order from persisted values:** Evolving wire/storage schemas frequently require inserting a new state between existing states without renumbering historical codes (`DRAFT = 10`, `IN_REVIEW = 25`, `PUBLISHED = 20`). Defining ordering strictly by declaration order solves this cleanly, while static monotonicity analysis recovers raw-value comparison and algebraic laws whenever backing values happen to be strictly ordered.

---

## 3. Syntax, Grammar & Formatting

### 3.1 Grammar (`BIP056-D1`)

`enum` is added as a reserved keyword (`ENUM: 'enum';`) in `src/main/antlr4/org/babblelang/parser/Babble.g4`, and added to `memberName` so Java interop and member accesses like `obj.enum` remain valid (matching `record`, `match`, `case`, `init`, `type`, `literally`).

In `nonOrExpr`, right alongside `classExpression`, `interfaceExpression`, and `objectExpression`:

```antlr
nonOrExpr:
    ...
    | ENUM (OF NL* valueType=type)? (IMPLEMENTS typeList)? NL* enumBlock=block
          (NL* STATIC NL* staticBlock=block)?                 # enumExpression
    ...
```

**Pure `SLL` verification (zero predicates, zero ambiguity):**

- `ENUM` uniquely starts `enumExpression` (LL(1)).
- After `ENUM`, the optional `OF` starts `OF NL* valueType=type`. In `Babble.g4`, `type` is `nullableType (('|' | '&') NL* nullableType)*`. Neither `IMPLEMENTS` nor `(` can ever follow a completed `nullableType` inside `type`, so:
  - `enum of int | string (...)` consumes `int | string` as `valueType`, stops at `(`, and parses `(...)` as `enumBlock`.
  - `enum of (int | string) (...)` consumes `(int | string)` as a `parenType`, stops at the second `(`, and parses it as `enumBlock`.
  - `enum of list of int implements Describable (...)` consumes `list of int`, stops at `implements`, parses `Describable`, then parses `(...)` as `enumBlock`.
  - `enum (...)` skips both `OF` and `IMPLEMENTS` and parses `(...)` as `enumBlock`.
  - `enum (...) static (...)` mirrors `classExpression` and `interfaceExpression` identically.
- `enumExpression` lives in `nonOrExpr` (never colliding with `|` in `bitOrOp` or `match` OR-patterns, since `|` inside `of int | string` is consumed inside the `type` rule before `enumBlock`).
- `ParserGrammarTestCase` verifies pure-`SLL` parsing across all `.batest.md` specs.

### 3.2 Enum body structure (`BIP056-D2`)

An `enum` declaration is bound like any other nominal type in Babble (`def Name = enum ...`, `export def Name = enum ...`, `private def Name = enum ...`). Generic type parameters on the binding (`def Name of T = enum ...`) are rejected (`Enum declarations cannot have type parameters: <Name>`), because enum constants are closed static singletons.

Inside `enumBlock`:

1. **Non-empty canonical constant list:** Every `enum` must declare **at least one** canonical constant (`Enum must declare at least one constant`). For empty namespaces, Babble already provides `object ()`; for uninhabited types, `nothing`.
2. **Canonical enum constants:**
   - **Symbolic enum** (`enum (...)`, no `of T`): a canonical constant is written `def NAME` (no `= expr`, no `: type`, no `private`, no `export`). Writing `def NAME = expr` where `expr` is neither a function/overload method nor an earlier constant of this enum is a compile error (`Symbolic enum constant cannot have a value: <NAME>. Add 'of <type>' to the enum declaration or refer to an existing constant to define an alias`).
   - **Value-backed enum** (`enum of T (...)`): a canonical constant is written `def NAME = expr` (non-function, non-`overload`, not a bare alias to an earlier constant of this enum; no `private`, no `export`, and **no `: type` annotation** — preserving Babble's universal invariant that `def x: U` always types `x` as `U`, whereas `E.NAME` has type `E` and `E.NAME.value` has type `T`). Writing `def NAME` without `= expr` is a compile error (`Enum constant <NAME> must specify a value of type <T>`); writing `def NAME: U = expr` is a compile error (`Enum constant cannot have a type annotation: <NAME>`).
   - Constant and alias names share one namespace and must be unique within the enum (`Duplicate enum constant: <NAME>`) and cannot collide with built-in instance/static member names (`name`, `ordinal`, `value`, `values`, `valueOf`, `fromValue`, `toString`, `compareTo`).
   - Canonical constants are assigned sequential 0-based `ordinal`s (`0, 1, ..., N - 1`) strictly in source declaration order.
3. **Explicit constant aliases (`def ALIAS = TARGET`):**
   - Supported uniformly in **both** symbolic `enum (...)` and value-backed `enum of T (...)` declarations (no `private`, no `export`, no `: type`).
   - `TARGET` must be a bare identifier naming an **earlier** canonical constant (or earlier alias, resolved transitively to its canonical constant) of the same enum. Forward references or cycles (`def A = B; def B = A`) are compile errors (`Cannot reference enum constant before its declaration: <TARGET>`).
   - Because an enum cannot use itself as its own backing type `of E`, a bare identifier naming an earlier constant of `E` inside `enum of T (...)` is **100% unambiguous** with a backing value of type `T` (its target has type `E`, never `T`).
   - Aliases do **not** allocate a new singleton, do **not** increment `N` or shift subsequent `ordinal`s, and are **never** returned by `E.values()` (see §4.2).
4. **Instance methods:**
   - Both symbolic and value-backed enums may declare instance methods using `[private] def m = fn ... -> (...)` or `[private] def m = overload (...)` (identical to `class` and `record`).
   - Because `of T` must be a non-function deeply immutable type (`BIP056-D4`), distinguishing canonical constants, constant aliases (`def ALIAS = TARGET`), and methods (`def m = fn ...` or `def m = overload (...)`) is 100% unambiguous with zero extra syntax.
   - `fn mut` instance methods are rejected (`Enum method cannot be mut: <m>`), because enum constants are deeply immutable (`BIP056-D8`).
   - Instance methods may read `this`, `this.name`, `this.ordinal`, `this.value` (on `enum of T`), call sibling methods, and exhaustively `match this`.
   - `def toString = fn (): string -> (...)` may override the default `toString()` (which returns `this.name`). Overriding `equals`, `hashCode`, or `compareTo` is forbidden so identity equality and declaration-order comparison remain sound invariants.
5. **Forbidden body constructs:**
   - `var` fields (`Enum cannot declare mutable fields: <name>`).
   - `init` constructors (`Enum cannot declare init constructors`).
   - `private` on constants or aliases (`Enum constant cannot be private: <NAME>`).
   - Stray non-declaration expressions inside `enumBlock` (same declarative body rule as `BIP040` `class`/`record` bodies).
6. **Optional `static (...)` block:**
   - Mirrors `class`/`record`/`interface` `static (...)` blocks: may declare static helper methods (`def parse = fn ...`) and static derived constants (`def ALL_ACTIVE = ...`).
   - Static names cannot shadow enum constants, aliases, or built-in statics (`values`, `valueOf`, `fromValue`).
   - Inside `static (...)`, `this` refers to the enum's `ClassValue` (so `this.CANCELLED` and `this.values()` work, consistent with `class` `static` blocks).
7. **Interfaces (`implements`):**
   - `enum [of T] implements I1, I2 (...)` checks all required interface methods and read-only `def` fields against the enum's instance methods, built-in methods (`toString`, `compareTo`), and built-in read-only `def` fields (`.name`, `.ordinal`, and `.value` on `enum of T`). For example, an enum implementing `interface Named (def name: string)` satisfies `name` automatically via its built-in `.name` field (with interface field getters emitted on JVM and Wasm).
   - Implementing an interface that declares `mut` methods or `var` fields is rejected (`Enum cannot implement mut interface method: <I.m>`), since enum constants are deeply immutable.
   - Interfaces with default methods (`BIP002`) work identically to `class`/`record`.

### 3.3 Formatting (`Babblefmt`)

`Babblefmt` formats `enumExpression` using the same spacing and block rules as `classExpression` and `interfaceExpression`:

- `enum (def A; def B)` or multi-line:

  ```babble
  def state = enum of int | string (
      def CANCELLED = 1
      def RUNNING = 0
      def SUCCESS = "Yes!"
  )
  ```
- Single space around `of`, `implements`, `static`, and before `(`.
- Standard 4-space indentation inside `enumBlock` and `staticBlock`, preserving comments and blank lines between constants and methods.
- Formatter idempotence is verified across all `.batest.md` specs by `FormatterTestCase`.

---

## 4. Type System, Nominal Semantics & Backing Values

### 4.1 Nominal type & lattice placement (`BIP056-D3`)

An `enum` expression produces a **`Type.ClassValue`** referencing a `TypeDescriptor` (wrapped by `TypeNode` in the front end) with `ClassShape.Kind.ENUM`. Its instances (enum constants and values of that enum) have static type **`Type.Instance(enumDescriptor, List.of())`**.

```mermaid
flowchart TB
    TOP["any? >: any"]
    UNI["Unions (state | int, state?)"]
    IFACE["Interfaces & Intersections\n(Comparable of state, Describable)"]
    ENUM["Nominal Enum Type: state\n(NOT <: int | string)"]
    BACK["Backing Type T: int | string\n(accessed explicitly via s.value)"]
    BOT["nothing"]

    BOT --> ENUM --> IFACE --> UNI --> TOP
    BOT --> BACK --> UNI
    ENUM -. ".value : T\nE.fromValue(v : T) : E?" .-> BACK
```

Key subtyping rules:

1. **Nominal isolation:** `state` is **not** a subtype of its backing type `T` (`!(state <: int | string)`), and `T` is **not** a subtype of `state` (`!(int | string <: state)`).
2. **No cross-enum compatibility:** Two distinct `enum` declarations with identical constants and backing types (`def A = enum of int (def X = 1)` and `def B = enum of int (def X = 1)`) are distinct nominal types (`!(A <: B)`, `!(B <: A)`).
3. **Standard supertype participation:** `E <: any`, `E <: any?`, `E <: E?`, `E <: I` for every implemented interface `I`, `E <: Comparable of E` (see §5), and `E <: (E | Other)`.
4. **Type aliases (`BIP023`):** `def S = type state` is transparent for type annotations, `is S`, `as S`, and `match` typing (and, consistent with `BIP023-D6`, reading a type alias as a value expression remains disallowed; value aliasing uses `def S = state`).
5. **Not callable as a constructor:** Attempting `state(...)` is a compile error (`Cannot instantiate enum: state. Use enum constants or state.fromValue(...)`).

### 4.2 Backing type `of T`, distinct values & explicit constant aliasing (`BIP056-D4`)

When `of T` is specified:

1. **Allowed backing types (`BIP053-I3` `const shared` stored-position rules):** `T` may be **any exact-equality, non-function, `const shared` stored data type** (following the same stored-position capability rules as `record` `def` fields under `BIP053-I3`, while excluding IEEE-754 floating-point types):
   - All seven exact-equality core scalars (`byte`, `short`, `int`, `long`, `bool`, `char`, `string`) and `null` (so nullable unions like `int?` or `int | string?` work!).
   - Unions of allowed backing types (e.g., `int | string`, `int | long | string`).
   - Babble `record`s and `const shared` `class`es whose stored capability is `const shared` (matching `record` `def` fields).
   - `const shared` core collections (`list`, `set`, `sortedset`, `map`, `sortedmap`, `array`, `entry` with `const shared` elements, e.g., `enum of list of int`).
   - Other Babble `enum`s and Java `enum`s (never `E` itself: self-referential `of E` is rejected).
   - `range of E` (`BIP031`) and curated immutable Java types (`BigInteger`, `BigDecimal`, `Duration`, etc.).
   - **Rejected:**
     - `float` and `double` (and unions containing `float` or `double`, such as `int | double`): `Enum backing type cannot be float or double: <T>`. Disallowing IEEE-754 floats eliminates `NaN != NaN` and `-0.0 == 0.0` equality hazards and guarantees universal `.value` injectivity (`E.fromValue(e.value) == e`, `a.value == b.value <=> a == b`).
     - Explicit `mut`, `borrowed`, or `unique` capabilities on `of T` or nested type arguments (`Enum backing type must be const shared: <T>`).
     - `any`, `void`, `nothing`, `E` itself, and `fn` / `overload` types (`Enum backing type must be deeply immutable: <T>`).
2. **Constant initializer checking & purity:**
   - Each canonical constant initializer `def NAME = expr` is type-checked with expected type `T` and stored `const shared` capability transfer (applying standard Babble integral widening such as `byte`/`short`/`int` → `long` when `T` is `long`, or union compatibility for `int | string`, and implicit freezing of fresh `mut unique` temporaries such as `list(1, 2)` under `BIP053-I3`).
   - Each initializer must be **pure** (`@HERMETIC @DETERMINISTIC`, no `io`, no `volatile`, no mutation of enclosing state, no non-local `return`/`break`/`continue`, and no capture of enclosing locals; `Enum constant initializer must be pure: <NAME>`).
   - Initializers are evaluated once in declaration order when the enum is initialized; an initializer may call pure functions, construct `record`s or `const shared` collections, or read earlier constants' `.value` (forward references to later constants in the same enum are rejected to avoid uninitialized-constant cycles).
3. **Distinct backing values required:**
   - Every canonical constant of an `enum of T` must hold a **distinct** backing value (as compared by Babble `==`, including cross-integral equality such as `1 == 1L` in `enum of int | long`).
   - For compile-time constant initializers, a duplicate backing value is a **compile error** guiding the author to explicit aliasing:
     `Duplicate enum value: 25 (already used by IN_REVIEW). To define an alias, write 'def REVIEWING = IN_REVIEW'`
   - For pure runtime initializers whose values cannot be compared statically (e.g., calling a pure helper or constructing a `record` or `list`), duplicate detection runs once during enum initialization (`<clinit>` / Wasm `$start` / `Interpreter`) and throws `BabbleException("Duplicate enum value: ...")`, guaranteeing that `.value` is **universally injective** across all `enum of T` types.
4. **Explicit constant aliasing (`def ALIAS = TARGET`):**
   - The **only** way to alias an enum constant is by explicitly referencing an earlier constant (or alias) by name, which works identically for both value-backed and symbolic enums:

     ```babble
     def Workflow = enum of int (
         def DRAFT = 10          ;; canonical, ordinal 0
         def IN_REVIEW = 25      ;; canonical, ordinal 1
         def REVIEWING = IN_REVIEW   ;; alias -> IN_REVIEW (ordinal 1)
         def PUBLISHED = 20      ;; canonical, ordinal 2
     )

     def Color = enum (
         def GREY                ;; canonical, ordinal 0
         def GRAY = GREY         ;; alias -> GREY (ordinal 0)
         def RED                 ;; canonical, ordinal 1
     )
     ```
   - Exact semantics of aliases across every operation:
     - **Identity (`==` / `!=`):** An alias resolves to the **exact same singleton instance** as its canonical target (`Workflow.REVIEWING == Workflow.IN_REVIEW` is `true`; `Color.GRAY == Color.GREY` is `true`).
     - **Instance fields (`.name`, `.ordinal`, `.value`):** Reading fields through an alias yields the canonical constant's fields (`Workflow.REVIEWING.name == "IN_REVIEW"`, `Workflow.REVIEWING.ordinal == 1`, `Workflow.REVIEWING.value == 25`; `Color.GRAY.name == "GREY"`, `Color.GRAY.ordinal == 0`).
     - **Ordering (`<`, `<=`, `>`, `>=`, `compareTo`):** An alias has the exact same declaration-order rank as its canonical constant (`Workflow.DRAFT < Workflow.REVIEWING`, `Workflow.REVIEWING < Workflow.PUBLISHED`, `Workflow.REVIEWING.compareTo(Workflow.IN_REVIEW) == 0`). Aliases do **not** consume an ordinal slot, so canonical ordinals remain dense `0..N-1` (`Workflow.PUBLISHED.ordinal == 2`).
     - **Enumeration (`E.values()`):** Returns **only the `N` canonical constants** in declaration order (`Workflow.values()` returns `[DRAFT, IN_REVIEW, PUBLISHED]`, size 3; `Color.values()` returns `[GREY, RED]`, size 2) — **aliases are never included**. Iterating `for s in Workflow.values()` visits every distinct enum value exactly once.
     - **Name lookup (`E.valueOf(name: string): E?`):** Accepts **both canonical names and alias names**, always returning the canonical singleton (`Workflow.valueOf("IN_REVIEW") == Workflow.IN_REVIEW` and `Workflow.valueOf("REVIEWING") == Workflow.IN_REVIEW`; `Color.valueOf("GRAY") == Color.GREY`), or `null` if unknown. This lets persisted config/wire strings using either the old or new name parse cleanly during a refactor.
     - **Value lookup (`E.fromValue(v: T): E?`):** Returns the **unique** canonical constant with `c.value == v` (`Workflow.fromValue(25) == Workflow.IN_REVIEW`), or `null` if none matches. Because canonical backing values are guaranteed distinct, `E.fromValue(e.value) == e` holds universally for every `e: E`.
     - **Pattern matching (`match`):** Matching an alias (`case Workflow.REVIEWING`) is statically equivalent to matching its canonical constant (`case Workflow.IN_REVIEW`); covering both is an `Unreachable case` error (see §7.2).

### 4.3 Built-in instance & static members (`BIP056-D5`)

#### Instance members (on any `e: E`)

|          Member          |            Type             |   Availability   |           Effects           |                                                           Notes                                                           |
|--------------------------|-----------------------------|------------------|-----------------------------|---------------------------------------------------------------------------------------------------------------------------|
| `e.name`                 | `string`                    | All enums        | `pure nothrow @TERMINATING` | Canonical declared constant identifier (`"CANCELLED"`). Read-only `def` field.                                            |
| `e.ordinal`              | `int`                       | All enums        | `pure nothrow @TERMINATING` | 0-based canonical declaration index (`0..N-1`). `BIP047` `IntBounds` is `[0, N-1]`. Read-only `def` field.                |
| `e.value`                | `shared T` (`const shared`) | `enum of T` only | `pure nothrow @TERMINATING` | Backing value of static type `T` with `const shared` capability (absent on symbolic `enum (...)`). Read-only `def` field. |
| `e.toString()`           | `string`                    | All enums        | `pure nothrow` (default)    | Defaults to returning `this.name`. Overridable by `def toString = fn (): string -> (...)`.                                |
| `e.compareTo(other: E)`  | `int`                       | All enums        | `pure nothrow @TERMINATING` | Declaration-order comparison (`< 0`, `0`, `> 0`), matching `Comparable of E` (§5). Non-overridable.                       |
| `a == b`, `a != b`       | `bool`                      | All enums        | `pure nothrow @TERMINATING` | Constant identity equality (`a.ordinal == b.ordinal`). Non-overridable.                                                   |
| `a < b`, `<=`, `>`, `>=` | `bool`                      | All enums        | `pure nothrow @TERMINATING` | Declaration-order comparison (§5). Non-overridable.                                                                       |

#### Static members (on the enum declaration value `E`)

|          Member           |                Type                 |   Availability   |                     Effects                     |                                                                              Notes                                                                               |
|---------------------------|-------------------------------------|------------------|-------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `E.<CONST>`               | `E`                                 | All enums        | `pure nothrow @TERMINATING`                     | Singleton constant (for canonical constants and aliases alike). Read-only.                                                                                       |
| `E.values()`              | `shared list of E` (`const shared`) | All enums        | `pure nothrow @TERMINATING`                     | Deeply immutable shared list of all `N` **canonical** constants in declaration order (**excludes aliases**; cached; zero allocation per call).                   |
| `E.valueOf(name: string)` | `E?`                                | All enums        | `pure nothrow @TERMINATING`                     | Returns the canonical constant matching `name` (canonical **or alias** name), or `null` if none exists (`BIP051-D8` Tier 1 nullable absence).                    |
| `E.fromValue(v: T)`       | `E?`                                | `enum of T` only | `pure` (`nothrow` when `T`'s `==` is `nothrow`) | Takes `const borrowed` `T`; returns the **unique** canonical constant with `c.value == v`, or `null` if none matches (`E.fromValue(e.value) == e` always holds). |

*(Under `BIP053-I3`'s 2×3 capability grid, `E.values()` returns `const shared` — written `shared list of E` in return position — and `e.value` yields `const shared`, while `E.fromValue(v: T)` accepts any `const borrowed` `T` including mutable or borrowed collections without requiring a freeze.)*

---

## 5. Declaration-Order Total Ordering, Discrete `EnumRange` & Smart Comparator Lowering (`BIP056-D6`, `BIP056-D7`, `BIP056-D15`)

### 5.1 Semantics: declaration-order total ordering (`BIP056-D6`)

Every Babble `enum` `E` carries a built-in, strict, total ordering defined by **declaration order**:

$$a < b \iff a.\text{ordinal} < b.\text{ordinal}$$

- **Operators:** `a < b`, `a <= b`, `a > b`, `a >= b` are valid on any two expressions of the same enum type `E` (comparing two different enum types is a compile error, `Cannot compare <E1> and <E2>`).
- **Interface & collections:** Every Babble `enum` automatically implements `Comparable of E` (matching `java.lang.Enum<E> implements Comparable<E>` on JVM and `std/atoms` ordering contracts on Wasm), so `sortedset of E`, `sortedmap of (E, V)`, `min`/`max`, and sorting work out of the box.
- **Schema-evolution motivation:** Ordering by declaration order rather than raw value order lets authors insert a new constant between two existing constants **without renumbering persisted backing values**:

  ```babble
  ;; Version 1 shipped DRAFT = 10, PUBLISHED = 20 (persisted in databases/files).
  ;; Version 2 inserts IN_REVIEW = 25 between them without migrating stored records:
  def DocState = enum of int (
      def DRAFT = 10        ;; ordinal 0
      def IN_REVIEW = 25    ;; ordinal 1
      def PUBLISHED = 20    ;; ordinal 2
  )
  assert(DocState.DRAFT < DocState.IN_REVIEW)
  assert(DocState.IN_REVIEW < DocState.PUBLISHED)
  assert(DocState.DRAFT < DocState.PUBLISHED)
  ```
- **Matches `BIP038` relational & range patterns:** Because `E` supports `<`, `<=`, `>`, `>=` and discrete `EnumRange`, both relational patterns (`case < DocState.PUBLISHED`) and range patterns (`case DocState.DRAFT..DocState.IN_REVIEW`) work naturally and participate in `MatchExhaustiveness` (§7.3).

### 5.2 Portable discrete `EnumRange` (`BIP056-D15`, amending `BIP031`)

Because every Babble `enum` `E` has a finite, closed, declaration-ordered domain `{0, 1, ..., N - 1}`, `ClassShape.Kind.ENUM` is a **first-class discrete range element** (`Type.isDiscreteRangeElement(E) == true`, matching `IntRange`/`CharRange` semantics 1:1):

- **Syntax & operations:** `E.A..E.B` (inclusive) and `E.A..<E.B` (exclusive), producing `range of E`, supporting `.start`, `.end`, `.step`, `.isInclusive`, `.isEmpty()`, `.size()`, `.contains(e)` / `e in r`, `.step(k)` (positive or negative non-zero `int` step), `.reversed()`, and `for p in E.A..E.B` iteration — all mapped directly over canonical ordinals `0..N-1` and returning the canonical singletons.
- **100% portable:** Unlike `ComparableRange` (which is JVM-only and non-iterable), `EnumRange` is natively supported across `Interpreter`, JVM (`org.babblelang.runtime.jvm.EnumRange`), WebAssembly 3.0 (immutable WasmGC struct holding `(startOrd: i32, endOrd: i32, step: i32, inclusive: i32, values: (ref $list))` on both `wasm-js` and `wasm-bare`), and `babblebabble` (`BIP035`).
- **`match` integration:** Constant-endpoint enum ranges (`case Priority.LOW..Priority.MEDIUM`, `case Priority.LOW..<Priority.CRITICAL`, and optional constant `.step(k)`) decompose directly into finite sets of `Pat.BabbleEnumConst` ordinals in `MatchExhaustiveness` (§7.3).

### 5.3 Smart compiler comparator & monotonicity analysis (`BIP056-D7`)

At compile time, `TypeChecker` / `LoweringAnalyzer` inspects every `enum of T`'s canonical constants (`v_0, v_1, ..., v_{N-1}`, excluding aliases) whose initializers are compile-time constants of a totally ordered exact-equality scalar type (`byte`, `short`, `int`, `long`, `char`, `string`) and classifies its **value-order relationship** into one of four lattice states stored on `TypeDescriptor` and `HirClass`:

```mermaid
flowchart TD
    START["Inspect canonical enum of T values\nv_0, v_1, ..., v_{N-1} (guaranteed distinct)"] --> CONST{"All v_i compile-time\ncomparable scalars?"}
    CONST -- "No\n(symbolic, union, record, expr)" --> NONMONO["ValueOrder.NONE\nCompare via declaration ordinal\n(.value still injective for enum of T)"]
    CONST -- "Yes" --> INC{"v_0 < v_1 < ... < v_{N-1}?"}
    INC -- "Yes" --> SINC["ValueOrder.STRICTLY_INCREASING\nordinal order == raw value order\n(.value is injective + monotone)"]
    INC -- "No" --> DEC{"v_0 > v_1 > ... > v_{N-1}?"}
    DEC -- "Yes" --> SDEC["ValueOrder.STRICTLY_DECREASING\nordinal order == reversed raw value order\n(.value is injective + antitone)"]
    DEC -- "No" --> INJO["ValueOrder.DISTINCT_UNORDERED\nCompare via declaration ordinal\n(.value is injective)"]
```

How the compiler exploits `ValueOrder` across lowering and optimization:

1. **Direct value-order delegation (`STRICTLY_INCREASING` / `STRICTLY_DECREASING`):**
   - When the compiler knows `a < b` is equivalent to `a.value < b.value` (for `STRICTLY_INCREASING`) or `a.value > b.value` (for `STRICTLY_DECREASING`), it may **delegate comparison directly to the backing value** whenever the backing value is already in a register/local (or in a scalar-unboxed internal representation) with zero ordinal lookup or rank table.
   - For `STRICTLY_INCREASING` numeric enums (`byte`/`short`/`int`/`long`/`char`), `E.fromValue(v)` lowers to a **dense `TABLESWITCH` / binary search** over the sorted constant values instead of a linear scan or `HashMap` lookup!
   - When `ValueOrder` is `DISTINCT_UNORDERED` or `NONE` (e.g., `DocState` with `10, 25, 20`, or `state` with `1, 0, "Yes!"`), the comparator uses the stored declaration-order `ordinal` (`java.lang.Enum.ordinal()` on JVM; immutable `(field i32)` slot `0` on WasmGC) — still O(1) (`IF_ICMPLT` / `i32.lt_s`) with zero runtime sorting or table lookups on `E` instances!
2. **E-graph & algebraic laws (`BIP042` / `HirEGraphSimplifyPass`):**
   - Because canonical backing values are guaranteed distinct (`BIP056-D4`), `.value` is **universally `injective`** for every `enum of T`, enabling everywhere:
     - `a.value == b.value` ⟹ `a == b`
     - `E.fromValue(e.value)` ⟹ `e` (eliminates nullability and lookup completely!)
   - `STRICTLY_INCREASING`: `.value` is additionally statically certified **`monotone`**:
     - `a.value < b.value` ⟹ `a < b` (and `<=`, `>`, `>=`)
   - `STRICTLY_DECREASING`: `.value` is additionally statically certified **antitone**:
     - `a.value < b.value` ⟹ `a > b` (and `<=`, `>`, `>=` inverted)

---

## 6. Ownership, Deep Immutability & Effects (`BIP056-D8`)

Following Babble's 3-axis coordinate system ([BIP044](../05-reference/bip044_babble-hierarchies.md)):

1. **Zero-capture singleton invariant:** An `enum` declaration may appear at top level, inside a `static` block, or locally inside a function block, **provided it captures zero enclosing local variables** (neither in constant initializers nor in instance/static methods). Capturing an enclosing local (whether `def` or `var`) is a compile error (`Enum cannot capture enclosing variable: <name>`). This guarantees every `enum` has unique, call-independent singleton constants and prevents loop-scoped identity soundness bugs.
2. **Deep immutability (`ModalKindTable` & `BIP053-I3`):** Every Babble `enum` returns `ModalKind.ALWAYS` from `ModalKindTable.isDeeplyImmutable` (and `ModalKind.ALWAYS` from `hasValueIdentity`), because `of T` is `const shared`, `var` fields are forbidden, and captures are forbidden. Consequently:
   - Enum values cross all 6 cells of `BIP053-I3`'s `{const, mut} × {unique, borrowed, shared}` capability grid freely without requiring `move` or `freeze`, and satisfy return-through-borrow unconditionally.
   - `freeze(e)` is accepted and preserves `E` (just like scalars and stateless objects).
   - Enums are automatically `Send & Sync` for `BIP043` structured parallelism.
3. **Function effects (`BIP016` / `BIP017` / `BIP052`):**
   - Constant reads (`E.CANCELLED`), built-in field reads (`e.name`, `e.ordinal`, `e.value`), comparisons (`==`, `!=`, `<`, `<=`, `>`, `>=`, `compareTo`), `E.values()`, and `E.valueOf(s)` are **`pure nothrow @TERMINATING`**.
   - `E.fromValue(v)` is **`pure @TERMINATING`** (and `nothrow` whenever `T`'s `==` is `nothrow`, which includes all scalars, scalar unions, enums, and pure records).
   - User-defined enum methods follow normal `BIP016`/`BIP017`/`BIP052` effect inference and checking (pure by default; `io`, `volatile`, `nothrow`, `calling f` allowed; `mut` forbidden).
   - Inside `BIP038` `match` patterns and `if` guards, reading `E.CANCELLED`, `.name`, `.ordinal`, `.value`, and comparisons are always pure and accepted by `MatchEffectAnalyzer`.

---

## 7. Pattern Matching (`match`) & Exhaustiveness (`BIP056-D9`, `BIP056-D10`)

### 7.1 Qualified enum constant patterns (`BIP056-D9`)

Consistent with `BIP038-D1` (Java enums), Babble enum constants in `match` patterns are **always written in qualified form** (`case state.CANCELLED`, `case mod.state.CANCELLED`):

```babble
def next = fn (s: state): state -> (
    match s
        case state.RUNNING then (state.SUCCESS)
        case state.CANCELLED | state.SUCCESS then (s)
)
```

- **Why qualified-only:** Unqualified identifiers in Babble `match` patterns (`case x`) are ordinary value expressions evaluated in the enclosing lexical scope (`BIP038-D1`). Requiring `state.CANCELLED` avoids silent shadowing bugs when a local variable or parameter shares a name with an enum constant, keeps `Babble.g4` and `Resolver` uniform, and matches Java enum patterns (`case DayOfWeek.MONDAY`) identically.
- **No raw-value cross-matching:** Because `state` is nominal (`BIP056-D3`):
  - `match s` (`s: state`) with `case 1` is a compile error: `Impossible pattern: state cannot match 1`.
  - `match raw` (`raw: int | string`) with `case state.CANCELLED` is a compile error: `Impossible pattern: int | string cannot match state.CANCELLED`.
  - `match s` (`s: state`) with `case OtherEnum.CANCELLED` is a compile error: `Impossible pattern: state cannot match OtherEnum.CANCELLED`.
  - To match a raw `int | string` via `state`, convert explicitly with `match state.fromValue(raw)` (scrutinee type `state?`, matching `case state.CANCELLED`, `case state.RUNNING`, `case state.SUCCESS`, `case null`!).
- **Value aliases work:** If `def S = state` (immutable `def` bound to the enum's `ClassValue`), `case S.CANCELLED` resolves via `StaticRefs` to the same `TypeDescriptor` and is recognized as `Pat.BabbleEnumConst`.

### 7.2 Maranget exhaustiveness, reachability & narrowing (`BIP056-D10`)

`MatchExhaustiveness` (`BIP038` §5) gains a new pattern node **`Pat.BabbleEnumConst(TypeDescriptor enumDescriptor, String name, int ordinal)`** alongside `Pat.EnumConst` (Java enums):

```mermaid
flowchart LR
    S["Scrutinee Type S\n(E, E?, E | Other, Record(..., E), list of E)"] --> D["MatchExhaustiveness\nDecompose E into ordinals {0, ..., N-1}"]
    D --> C["Check each arm:\nBabbleEnumConst / Relational / Or / TypePat"]
    C --> U{"Useful against\nmatrix P?"}
    U -- "No" --> ERR_U["Error: Unreachable case"]
    U -- "Yes" --> M["Add unguarded arm to P"]
    M --> END{"Uncovered ordinal\nor witness left?"}
    END -- "Yes, no else" --> ERR_NE["Error: Non-exhaustive match:\nmissing state.SUCCESS"]
    END -- "No, has else" --> WARN_E["Warning: Redundant else"]
    END -- "No, no else" --> OK["Exhaustive ✓"]
```

All `BIP038` composition rules work automatically:

1. **Top-level enum & alias canonicalization:** Covering all `N` canonical constants (`state.CANCELLED`, `state.RUNNING`, `state.SUCCESS`) via individual arms or OR-patterns (`case state.CANCELLED | state.RUNNING`) is exhaustive without `else`. An alias pattern (`case Workflow.REVIEWING`) resolves at compile time to its canonical `Pat.BabbleEnumConst(Workflow, "IN_REVIEW", 1)`:
   - Covering `Workflow.DRAFT`, `Workflow.IN_REVIEW`, `Workflow.PUBLISHED` is exhaustive (aliases never need separate arms).
   - Covering `Workflow.DRAFT`, `Workflow.REVIEWING`, `Workflow.PUBLISHED` is equally exhaustive (supporting incremental rename refactors).
   - Matching **both** `case Workflow.IN_REVIEW` and `case Workflow.REVIEWING` (or `case Workflow.IN_REVIEW | Workflow.REVIEWING`) is a compile-time error: `Unreachable case: already matched by earlier case`.
2. **Counterexample witnesses:** Missing constants always report the first uncovered **canonical** constant in declaration order: `Non-exhaustive match: missing state.SUCCESS` (or `Non-exhaustive match: missing Workflow.IN_REVIEW`).
3. **Nullables (`state?`):** Covering all `N` constants plus `case null` is exhaustive without `else`. After `case null`, remaining arms narrow `s` from `state?` to `state`.
4. **Unions (`state | int`, `state | Color`):** Covering all constants of `state` subtracts `state` completely from the remaining union type, so `else def rest then (...)` narrows `rest` to `int` (or `Color`), and `case is int` makes the match exhaustive without `else`!
5. **Nested `record` destructuring:** `record Job(status: state, retry: bool)` matched with `case is Job(state.CANCELLED, _)` etc. decomposes both the `record` and `enum` columns in Maranget's matrix, producing nested witnesses like `Non-exhaustive match: missing Job(state.SUCCESS, false)`.
6. **Nested `list` / `array` destructuring:** `is list()` + `is list(state.CANCELLED, ...)` + `is list(state.RUNNING, ...)` + `is list(state.SUCCESS, ...)` over `list of state` is exhaustive without `else`.
7. **Guards & reachability:**
   - Guarded arms (`case state.CANCELLED if cond then (...)`) do **not** contribute to exhaustiveness (`BIP038-D3`).
   - Duplicate or fully-covered arms are compile errors: `Unreachable case: already matched by earlier case`.
   - `else (...)` after exhaustive arms emits the non-fatal warning `Redundant else: match is already exhaustive`.

### 7.3 Relational & discrete range patterns on enums (`case < E.C`, `case E.A..E.B`)

Because Babble enums have a finite, closed, declaration-ordered domain `{0, 1, ..., N-1}`, both relational patterns (`<`, `<=`, `>`, `>=`, `==`, `!=`) whose RHS is a compile-time enum constant `E.K` (ordinal `k`) and discrete enum range patterns (`E.A..E.B`, `E.A..<E.B`, with optional constant `.step(s)`) map directly to finite subsets of `{0, ..., N-1}` inside `MatchExhaustiveness`!

```babble
def Priority = enum (
    def LOW
    def MEDIUM
    def HIGH
    def CRITICAL
)

def bucket = fn (p: Priority): string -> (
    match p
        case Priority.LOW..Priority.MEDIUM then ("normal")   ;; covers {LOW, MEDIUM}
        case >= Priority.HIGH then ("urgent")                ;; covers {HIGH, CRITICAL}
)                                                            ;; Exhaustive — no `else` needed!
```

- `case < E.K` expands to the finite disjunction of ordinals `{0, ..., k - 1}` (if `k == 0`, it is statically empty → `Impossible pattern: Priority cannot match < Priority.LOW`!).
- `case <= E.K` covers `{0, ..., k}`; `case > E.K` covers `{k + 1, ..., N - 1}` (impossible if `k == N - 1`); `case >= E.K` covers `{k, ..., N - 1}`; `case == E.K` covers `{k}`; `case != E.K` covers `{0..N-1} \ {k}`.
- `case E.A..E.B` / `case E.A..<E.B` (with optional constant `.step(s)`) expands to the exact finite set of ordinals stepped from `ordinal(A)` to `ordinal(B)` (if empty, e.g., `case Priority.HIGH..Priority.LOW` with default step `+1` or `case Priority.LOW..<Priority.LOW`, it is statically empty → `Impossible pattern`).
- Both reduce cleanly to `Pat.Or` of their covered `Pat.BabbleEnumConst` ordinals during matrix analysis, automatically giving exact reachability, witnesses, and nested record exhaustiveness for free!

---

## 8. Cross-Module, REPL & `TypedTree` Representation (`BIP056-D11`)

### 8.1 `ClassShape`, `TypeDescriptor` & `TypedModuleSummary`

- **`ClassShape.Kind.ENUM`** is added to `org.babblelang.common.ClassShape.Kind` (alongside `CLASS`, `VALUE_CLASS`, `OBJECT`, `INTERFACE`).
- **`TypeDescriptor`** (in AST-free `org.babblelang.analysis.model`) records enum metadata:
  - `List<EnumConstant> enumConstants` — ordered list of the `N` canonical constants `(String name, int ordinal, Object constScalarValue, PrimitiveKind constScalarKind)`.
  - `Map<String, Integer> enumAliases` — ordered map of declared alias names (`"REVIEWING"` → canonical ordinal `1`).
  - `Type enumValueType` — backing type `T` (or `null` for symbolic enums).
  - `ValueOrder enumValueOrder` — `NONE`, `STRICTLY_INCREASING`, `STRICTLY_DECREASING`, or `DISTINCT_UNORDERED`.
- **`TypedModuleSummary`** publishes `TypeDescriptor` (already AST-free per `BIP053-I2`) plus `enumValueType`, `enumConstants`, and `enumAliases` so:
  - Importers (`def m = import("states"); match s case m.state.CANCELLED ...`) get full `match` exhaustiveness, alias resolution, `.value` typing, relational & discrete range pattern analysis, and `-O1`/`-O2` constant folding across module boundaries.
  - Multi-input REPL sessions (`BIP004`) preserve full enum metadata across committed inputs.

### 8.2 AST-free `TypedTree` (`BIP053-I1`–`I2`) & target-neutral `HIR`

Following `BIP053-I1`–`I2` (all post-typing analyzers and `HirBuilder` are strictly AST-free):

- **`org.babblelang.analysis.typed`**:
  - `TypedTypeDecl.EnumDecl` carries `TypeDescriptor`, `enumValueType`, `ValueOrder`, ordered canonical `List<TypedEnumConstant>` (name, ordinal, optional `TypedExpr` value initializer), `Map<String, Integer> aliases`, `implementedTypes`, instance methods (`List<TypedCallable>`), and optional `staticBlock`.
  - `TypedExpr.BabbleEnumConstRef(TypeDescriptor enumDescriptor, String constantName, int ordinal, ...)` represents static reads of `E.CANCELLED` (and aliases, already resolved to their canonical `constantName` and `ordinal`) unambiguously without re-inspecting ANTLR selectors.
  - `TypedPattern.BabbleEnumConst(TypeDescriptor enumDescriptor, String constantName, int ordinal, ...)` represents `case E.CANCELLED` (and alias) patterns using the canonical `constantName` and `ordinal`.
- **`org.babblelang.ir.hir`**:
  - `HirClass` (with `shape.kind() == ClassShape.Kind.ENUM`) gains an optional `HirEnumInfo` descriptor (`List<HirEnumConstant>` holding canonical name, ordinal, optional `HirExpr` initializer, optional compile-time scalar literal; `Map<String, Integer> aliases`; `PrimitiveKind valueKind`; `ValueOrder valueOrder`; `boolean hasValue`; `boolean needsRuntimeDuplicateCheck`) — keeping `HirModule` uniform across `class`, `record`, `object`, and `enum` while reusing existing method, interface, static-block, and AOT plumbing!
  - `HirPattern.BabbleEnumConst(String typeId, String enumName, String constantName, int ordinal, int line)` is added to the sealed `HirPattern` hierarchy — 100% target-neutral with zero `Class<?>` dependency (unlike Java `HirPattern.Const` enum references), ready for JVM, WebAssembly 3.0, and future native backends (`BIP050`).
  - `HirCanonicalPrinter` renders enum constants as `(enum-const state.CANCELLED#0)` and enum patterns as `(babble-enum state.CANCELLED#0)` for stable `.batest.md` HIR goldens (`BIP029`).
  - `HirVerifier` validates that every `HirPattern.BabbleEnumConst` references a valid `typeId` and in-range `ordinal` (`0 <= ordinal < N`), and that enum classes declare no mutable fields.

---

## 9. Backend Lowering: Interpreter, JVM & WebAssembly 3.0 (`BIP056-D12`)

### 9.1 `Interpreter` (Reference Implementation)

- Evaluating `enumExpression` creates (and caches per `TypeDescriptor` id, so local enums declared inside a function body preserve call-independent singleton identity across invocations, matching JVM and Wasm) a `BabbleEnumType` (subclass/variant of `BabbleType` holding `ClassShape`, ordered canonical `InterpretedEnumConstant[]`, `Map<String, InterpretedEnumConstant>` containing both canonical and alias names for `valueOf` and member lookup, and cached `List.of(...)` of **only the `N` canonical constants** for `values()`). If any backing initializer is not statically verified distinct, `BabbleEnumType` validates pairwise distinctness via Babble `==` during initialization and throws `BabbleException("Duplicate enum value: ...")` on collision.
- Each canonical constant is an immutable `InterpretedEnumConstant` storing `(BabbleEnumType type, String name, int ordinal, Object value, boolean hasValue)` with reference identity `equals`/`hashCode`, declaration-order `compareTo` (implementing `Comparable<InterpretedEnumConstant>`), and default `toString() -> name` (dispatching to an overridden Babble `toString` method if defined). Reading an alias (`Workflow.REVIEWING`) returns the exact same `InterpretedEnumConstant` reference.
- `E.A..E.B` and `E.A..<E.B` produce `org.babblelang.runtime.jvm.EnumRange` instances backed by `BabbleEnumType`'s canonical array and ordinal arithmetic.
- `Interpreter.visitMatchExpression` / `matchPattern` matches `BabbleEnumConst` by reference/ordinal equality (`val instanceof InterpretedEnumConstant ec && ec.type().id().equals(typeId) && ec.ordinal() == ordinal`), and supports discrete `EnumRange` patterns, guaranteeing 100% behavioral parity with compiled modes.

### 9.2 JVM Bytecode Backend (`-O0`, `-O1`, `-O2` & `babblec` AOT)

`EnumClassGen` (a dedicated collaborator invoked by `ClassGen` to keep file sizes below the 2,000-LOC hard limit) compiles every Babble `enum` `E` to a **real JVM `enum` class**:

```
public final enum babble/<module>$<E> extends java.lang.Enum<E> implements <interfaces...>
```

- **Class flags:** `ACC_PUBLIC | ACC_FINAL | ACC_SUPER | ACC_ENUM`.
- **Canonical constant fields:** For each canonical constant `i`, `public static final E <NAME>` (`ACC_PUBLIC | ACC_STATIC | ACC_FINAL | ACC_ENUM`).
- **Alias fields:** For each alias `def ALIAS = TARGET`, `public static final E <ALIAS>` (`ACC_PUBLIC | ACC_STATIC | ACC_FINAL` — intentionally **without** `ACC_ENUM` and **excluded** from `$VALUES` and `$VALUES_LIST`!), initialized in `<clinit>` directly from its canonical constant (`GETSTATIC E.<CANONICAL>; PUTSTATIC E.<ALIAS>`). Even Java reflection (`Class.getEnumConstants()`) and Java's `E.values()` automatically exclude aliases while Java callers can still reference `E.ALIAS == E.CANONICAL`!
- **Backing value field (when `of T`):** `private final <T_desc> f$value` (`ACC_PRIVATE | ACC_FINAL`), unboxed (`I`, `J`, `D`, `F`, `Z`, `C`, `B`, `S`) when `T` is a single primitive scalar, `Ljava/lang/String;` when `T` is `string`, or `Ljava/lang/Object;` / concrete class descriptor for unions like `int | string` and `record`s.
- **Private constructor:** `private <init>(String name, int ordinal [, <T_desc> value])` invoking `super(name, ordinal)` and storing `f$value`.
- **`<clinit>`:** Instantiates each canonical constant in declaration order (`0..N-1`), evaluates each pure value initializer in order (verifying distinctness at runtime only when `needsRuntimeDuplicateCheck` is true), assigns each alias field to its canonical singleton, stores `private static final E[] $VALUES` (length `N`, canonical only), caches `private static final java.util.List $VALUES_LIST = List.of($VALUES)`, and initializes any `static (...)` block members.
- **Built-in accessors & methods:**
  - `e.name` → `INVOKEVIRTUAL java/lang/Enum.name ()Ljava/lang/String;`
  - `e.ordinal` → `INVOKEVIRTUAL java/lang/Enum.ordinal ()I`
  - `e.value` → `GETFIELD E.f$value <T_desc>`
  - `a == b` → `IF_ACMPEQ` (reference identity on singletons — zero boxing, zero `Objects.equals`!)
  - `a < b` (and `<=`, `>`, `>=`) → `INVOKEVIRTUAL java/lang/Enum.ordinal ()I` + `IF_ICMPLT` (or raw-value comparison when unboxed/delegated per §5.3!)
  - `a.compareTo(b)` → inherited `java.lang.Enum.compareTo(Enum)` (already `this.ordinal - other.ordinal`, `final` in the JDK!)
  - `e.toString()` → inherited `java.lang.Enum.toString()` (returns `name`), overridden if the user defined `def toString`.
  - **Java interop + Babble statics without collision:**
    - Standard JVM methods `public static E[] values()` and `public static E valueOf(String)` are emitted so Java callers treat `E` as a native Java `enum`.
    - Babble's static methods are emitted under Babble's normal `m$` method namespace:
      - `m$values(): List` → returns cached `$VALUES_LIST` (`shared list of E` / `const shared`, canonical constants only — excludes aliases).
      - `m$valueOf(String): E` → returns matching canonical constant for both canonical **and alias** names, or `null` on miss (string hash-switch for `>= 4` total names, direct `equals` chain for `<= 3` — zero allocation, zero exception throw on miss!).
      - `m$fromValue(<T_desc>): E` → returns the unique canonical constant matching `v`, or `null`:
        - `int`/`byte`/`short`/`char` compile-time literals → `TABLESWITCH` / `LOOKUPSWITCH`!
        - `string` literals → string hash-switch (`BIP038` pattern)!
        - Unions (`int | string`), `record`s, or runtime pure expressions → unrolled / indexed scan over `$VALUES` using Babble `==` (`Operators.equals`).
- **`MatchEmitter` lowering (`TABLESWITCH`):**
  - Consecutive pure runs of `HirPattern.BabbleEnumConst` arms on an `E` scrutinee lower directly to:

    ```
    ALOAD scrutinee
    INVOKEVIRTUAL java/lang/Enum.ordinal ()I
    TABLESWITCH 0 .. N-1 -> [L_arm_0, L_arm_1, ..., L_arm_{N-1}] default L_default
    ```
  - Unlike external Java enums (which need `MatchSupport.constantEnumSwitchMap` `condy` indirection for binary compatibility against recompiled third-party JARs), same-program Babble enums have statically fixed ordinals `0..N-1`, so `MatchEmitter` emits a **direct O(1) `TABLESWITCH`** with zero switch-map array allocation!
  - On an exhaustive match without `else`, `L_default` jumps to the standard unreachable `MatchSupport.noMatchingCase(scrutinee)` trap (preserving verifier dominance and future separate-compilation defense-in-depth).
- **`babblec` AOT (`RuntimeShaker`):** Zero external runtime dependencies — `java.lang.Enum` and `java.util.List` live in `java.base`, and `org.babblelang.runtime.jvm.EnumRange` lives in `babble-runtime` alongside `IntRange`/`CharRange` (shaken in only when an enum range is used).
- **Interface field bridges:** When an enum implements a Babble interface declaring a read-only `def` field matching `.name`, `.ordinal`, or `.value`, `EnumClassGen` emits the matching interface getter bridge alongside normal method bridges.

### 9.3 WebAssembly 3.0 Backend (`BIP025`, `-O1` & `-O2`)

Babble `enum`s are **100% portable** across `wasm-js` and `wasm-bare` (zero host imports required):

- **WasmGC struct layout (`WasmObjectSystem`):**
  - Each `enum` `E` emits a concrete WasmGC struct subtype of `$obj` (and any implemented Babble interfaces):

    ```wat
    ;; Symbolic enum:
    (type $E (sub $obj (struct
        (field $vtable (ref $E_vtable))
        (field $ordinal i32)
        (field $name (ref $string))
    )))

    ;; Value-backed enum (e.g., enum of int | string -> eqref; enum of int -> i32):
    (type $state (sub $obj (struct
        (field $vtable (ref $state_vtable))
        (field $ordinal i32)
        (field $name (ref $string))
        (field $value eqref)   ;; unboxed i32/i64/f32/f64 when T is a single primitive!
    )))
    ```
  - All fields are **immutable** WasmGC struct fields (no `(mut ...)`).
- **Singleton globals:** Each canonical constant `E.CANCELLED` is stored in an immutable module global `(global $enum_E_CANCELLED (ref $E) ...)` initialized once at module start (constant expression in global init for symbolic/scalar-literal enums; in the module init function `$start` when a constant initializer calls a pure function or builds a `record`, running runtime duplicate-value validation when `needsRuntimeDuplicateCheck` is true). Aliases require **zero** extra structs or globals — `Workflow.REVIEWING` compiles directly to `(global.get $enum_Workflow_IN_REVIEW)`.
- **Built-in ops:**
  - `e.ordinal` → `(struct.get $E $ordinal (local.get $e))`
  - `e.name` → `(struct.get $E $name (local.get $e))`
  - `e.value` → `(struct.get $E $value (local.get $e))`
  - `a == b` → `(ref.eq (local.get $a) (local.get $b))` (single WasmGC instruction!)
  - `a < b` → `(i32.lt_s (struct.get $E $ordinal $a) (struct.get $E $ordinal $b))` (or raw-value compare when scalar-delegated per §5.3!)
  - `E.values()` → returns a pre-allocated cached `$list` global containing only the `N` canonical singletons (excludes aliases).
  - `E.valueOf(s)` → static Wasm function matching both canonical and alias names (returning the canonical singleton or `null`); `E.fromValue(v)` → static Wasm function matching the `N` canonical backing values (using `br_table` for dense `i32` backing values).
- **`WasmMatchEmitter` & `WasmRangeGen` lowering (`br_table` & portable `EnumRange`):**
  - Consecutive `HirPattern.BabbleEnumConst` arms lower directly to `struct.get $E $ordinal` + **`br_table`** (`O(1)` dense jump table, reusing `WasmMatchEmitter`'s existing dense integer `br_table` machinery!).
  - On exhaustive matches without `else`, the default branch emits `unreachable` (whole-program closed world in Wasm).
  - Discrete enum ranges (`E.A..E.B`, `E.A..<E.B`, `.step(k)`, `.reversed()`, `for p in r`, `e in r`, and `case E.A..E.B`) lower to an immutable WasmGC `$enum_range` struct `(startOrd: i32, endOrd: i32, step: i32, inclusive: i32, values: (ref $list))` in `WasmEnumSystem` / `WasmRangeGen` on both `wasm-js` and `wasm-bare`.

### 9.4 `babblebabble` Pure-Babble Interpreter Parity (`BIP035`)

Because `babblebabble` (`examples/babblebabble/src/main/babble/babblebabble/`, `BIP035-I1`–`I5`, relocated in `BIP055-I4`) runs portable `.batest.md` specs under `-Pbabblebabble` (`Mode.BABBLEBABBLE`) and compiles to WebAssembly 3.0 (`BabbleBabbleWasmTestCase`), `BIP056` includes first-class `enum` and `EnumRange` support in `babblebabble`:

- **`token.ba` / `lexer.ba`:** add `TK_ENUM` keyword (`"enum"`), include `TK_ENUM` in `isMemberName`.
- **`ast.ba` / `parser.ba`:** add `EnumExpr` AST node (`valueType: TypeAst?`, `implementsTypes: list of TypeAst`, `body: BlockExpr`, `staticBlock: BlockExpr?`, `span: Span`) matching `Babble.g4`'s `# enumExpression`.
- **`values.ba` / `class_eval.ba` / `ranges_strings.ba`:** add `EnumTypeVal` (canonical `EnumConstVal[]`, alias map, `values()`/`valueOf()`/`fromValue()`), `EnumConstVal` (`.name`, `.ordinal`, `.value`, default `toString()`, declaration-order `compareTo`), discrete `EnumRangeVal` (`..`, `..<`, `.step`, `.reversed()`, iteration, membership), and runtime duplicate-value checking during enum initialization.
- **`operators.ba` / `match_eval.ba` / `eval.ba`:** add reference/ordinal `==`/`!=` and declaration-order `<`/`<=`/`>`/`>=` on `EnumConstVal`, member dispatch for `.name`/`.ordinal`/`.value` and static `E.values()`/`E.valueOf()`/`E.fromValue()`, and `match` pattern matching on `EnumConstVal` (including relational patterns `case < E.K` and discrete range patterns `case E.A..E.B`), keeping `-Pbabblebabble` at 0-divergence parity across all portable `enum` specs.

---

## 10. Optimizer Integration (`-O1` & `-O2`) (`BIP056-D13`)

### 10.1 `-O1` Nanopass optimizations

1. **`HirConstFolder`:**
   - `E.A == E.B` → constant `true` if `ordinal(A) == ordinal(B)`, else `false` (and `!=` inverted).
   - `E.A < E.B` (and `<=`, `>`, `>=`, `compareTo`) → constant `bool`/`int` from `ordinal(A)` vs `ordinal(B)`.
   - `E.A.ordinal` → constant `int` (`ordinal(A)`).
   - `E.A.name` → constant `string` (`"A"`).
   - `E.A.value` → constant scalar literal when `A`'s backing value is a compile-time literal (e.g., `state.CANCELLED.value` folds to `1`, `state.SUCCESS.value` folds to `"Yes!"`).
   - `match E.A ...` → constant-folds directly to the winning arm body, eliminating dead arms and the `TABLESWITCH`/`br_table` completely!
   - `E.valueOf("CANCELLED")` → `E.CANCELLED`; `Workflow.valueOf("REVIEWING")` → `Workflow.IN_REVIEW`; `E.valueOf("NOPE")` → `null`.
   - `E.fromValue(1)` (when constant literals) → `E.CANCELLED`; `E.fromValue(99)` → `null`.
2. **`HirLicmPass` / `HirDcePass` / `HirAeGraphPass`:**
   - Reading `E.A` (or an alias), `e.ordinal`, `e.name`, `e.value`, and calling `E.values()` are `IrEffect.PURE` (zero allocation, `nothrow`), so they freely CSE, hoist out of loops, and DCE when unused.

### 10.2 `-O2` SCCP, Scalar Bounds (`BIP047`) & E-Graph (`BIP042`)

1. **`HirSccpPass` / `HirSccpBounds`:**
   - Tracks known Babble enum constant values in its constant lattice across assignments and branch narrowing (`if s == state.CANCELLED then (...)` narrows `s` to `BabbleEnumConst(state, 0)` inside the `then` branch, folding downstream `s.value`, `s.name`, `s.ordinal`, `s.isTerminal()`, and nested `match s`!).
   - Derives exact `IntBounds` **`[0, N - 1]`** for `e.ordinal` on any value `e: E`! Indexing a lookup `array` of length `N` by `e.ordinal` (`labels.get(s.ordinal)`) automatically proves `0 <= s.ordinal < N`, eliminating bounds checks on WebAssembly 3.0 (`BIP047-I3` BCE) and proving `nothrow` for LICM!
   - On `enum of int` (or `long`/`byte`/`short`/`char`) with compile-time integer constant values `{v_0, ..., v_{N-1}}`, derives exact disjoint-interval `IntBounds` (up to `BIP047-I5`'s 16-interval cap, or `[min(v), max(v)]` hull) for `e.value` — proving non-negativity, non-zero division safety (`100 / status.value`), and array bounds automatically!
2. **`HirEGraphSimplifyPass` (`BIP042`):**
   - Uses universal `.value` injectivity (`BIP056-D4`) and `ValueOrder` (§5.3) to emit sound algebraic simplifications (`a.value == b.value` ↔ `a == b` and `E.fromValue(e.value)` → `e` for every `enum of T`; `a.value < b.value` ↔ `a < b` for `STRICTLY_INCREASING`; `a.value < b.value` ↔ `a > b` for `STRICTLY_DECREASING`).

---

## 11. Real-World Adoption: `std/`, `babblebabble`, and `examples/raytracer/` (`BIP056-D14`)

### 11.1 Standard library (`std/`) migration

`BIP051-D15` intentionally designed `std`'s four structured error kinds as closed enum-pattern `record`s with a private `_Seal` so they would have a 100% source-compatible upgrade path when native Babble `enum`s landed. `BIP056` completes that migration:

|                                  Module                                  |      Type      |                   Before (`BIP051-I5`/`I6`)                    |                           After (`BIP056-P5`)                            |
|--------------------------------------------------------------------------|----------------|----------------------------------------------------------------|--------------------------------------------------------------------------|
| `babble-core/src/main/resources/org/babblelang/std/internal/io_core.ba`  | `IoErrorKind`  | `_IoSeal` + `record` + 10 static constants + manual `toString` | `export def IoErrorKind = enum ( def NOT_FOUND ... def OTHER )`          |
| `babble-core/src/main/resources/org/babblelang/std/internal/net_core.ba` | `NetErrorKind` | `_NetSeal` + `record` + static constants + manual `toString`   | `export def NetErrorKind = enum ( ... )`                                 |
| `babble-core/src/main/resources/org/babblelang/std/internal/sys_core.ba` | `SysErrorKind` | `_SysSeal` + `record` + static constants + manual `toString`   | `export def SysErrorKind = enum ( ... )`                                 |
| `babble-core/src/main/resources/org/babblelang/std/ffi.ba`               | `FfiErrorKind` | `_FfiSeal` + `record` + 7 static constants + manual `toString` | `export def FfiErrorKind = enum ( def LIBRARY_NOT_FOUND ... def OTHER )` |

Every existing caller (`io.IoErrorKind.NOT_FOUND`, `e.kind.toString()`, `e.kind == io.IoErrorKind.NOT_FOUND`) continues to compile unchanged, while callers now gain:
- Exhaustive `match e.kind` without defensive `else` branches.
- `IoErrorKind.values()` and `IoErrorKind.valueOf(name)`.
- Real JVM `enum` classes and WasmGC `br_table` lowering.
- Removal of all four `_Seal` helper records and ~80 lines of boilerplate across `std/`.

*(Note: `SEEK_SET`/`SEEK_CUR`/`SEEK_END` in `std/io` remain `int` constants matching `Seeker.seek(offset: long, whence: int)` unless explicitly migrated in a follow-up.)*

### 11.2 Codebase audit: `babblebabble` (`examples/babblebabble/src/main/babble/babblebabble/`)

Auditing `babblebabble` (`BIP035`, ~10,000 lines of pure portable Babble) reveals **11 distinct hand-rolled `int`-tag and `string`-tag enum families** — making `babblebabble` the single strongest real-world validation of `BIP056`'s design:

|          File           |                  Current workaround                  |                               Proposed `BIP056` `enum`                               |                                                                                                                                                                       Concrete benefit                                                                                                                                                                        |
|-------------------------|------------------------------------------------------|--------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `token.ba`              | ~120 sparse `export def TK_* = 0..190`               | `export def TokenKind = enum ( def EOF; ... )` + methods                             | Eliminates manual numbering (`0, 1, 10..20, 30..73, 100..190`); `isCoreScalarKeyword()` / `isCoreCollectionKeyword()` use portable discrete `EnumRange` checks (`k in TokenKind.BYTE..TokenKind.STRING_KW`) via `BIP056-D6`/`D15`; classifier helpers become methods on `TokenKind`; `Token.kind: TokenKind` prevents confusing token tags with line numbers. |
| `values.ba`             | 32 `export def VK_* = 0..31`                         | `export def ValKind = enum ( def NULL; ... def ADAPTED )`                            | `Val.kind(): ValKind` gives type-safe, exhaustive dispatch in `operators.ba` and `eval.ba`, compiling to O(1) `TABLESWITCH` / `br_table`.                                                                                                                                                                                                                     |
| `values.ba`             | 5 `export def SIG_* = 0..4`                          | `export def FlowSignal = enum ( def NONE; ... def TAIL )`                            | Exhaustive `match` on control-flow signals (`RETURN`, `BREAK`, `CONTINUE`, `TAIL`) across loops and call boundaries in `eval.ba`.                                                                                                                                                                                                                             |
| `operators.ba`          | Magic `targetRank: int` (`0..5`)                     | `NumericRank = enum ( def BYTE; ... def DOUBLE )`                                    | Replaces `match targetRank case 1..5 else (v)` with an exhaustive `match` and declaration-order widening (`r < targetRank`).                                                                                                                                                                                                                                  |
| `ast.ba`                | `VIS_LOCAL..VIS_PRIVATE` (`0..2`)                    | `export def Visibility = enum ( def LOCAL; def EXPORT; def PRIVATE )`                | Replaces untyped `DefExpr.visibility: int` with closed exhaustive variants.                                                                                                                                                                                                                                                                                   |
| `ast.ba`                | `NULL_NONE..NULL_NONNULL` (`0..2`)                   | `export def NullMod = enum ( def NONE; def NULLABLE; def NONNULL )`                  | Replaces untyped `SimpleTypeAst.nullMod: int` / `ParenTypeAst.nullMod: int`.                                                                                                                                                                                                                                                                                  |
| `ast.ba`                | `REST_NONE..REST_OPTIONAL_VARIADIC` (`0..2`)         | `export def RestKind = enum ( def NONE; def VARIADIC; def OPTIONAL_VARIADIC )`       | Replaces untyped `FnTypeParamAst.restKind: int`.                                                                                                                                                                                                                                                                                                              |
| `session.ba` & `api.ba` | `INPUT_EMPTY..INPUT_INCOMPLETE` (`0..2`)             | `export def InputStatus = enum ( def EMPTY; def COMPLETE; def INCOMPLETE )`          | `classify(source): InputStatus` prevents REPL callers from forgetting `INCOMPLETE` or passing arbitrary `int`s.                                                                                                                                                                                                                                               |
| `ranges_strings.ba`     | `IK_INT..IK_SHORT` (`0..5`)                          | `def IterKind = enum ( def INT; def LONG; def CHAR; def LIST; def BYTE; def SHORT )` | Exhaustive `match` in internal iterator `hasNext()` / `next()` dispatch.                                                                                                                                                                                                                                                                                      |
| `collections.ba`        | Stringly-typed `kind: string` (`"list"`..`"array"`)  | `CoreCollectionKind = enum of string ( def LIST = "list"; ... )`                     | Parsed once via `CoreCollectionKind.fromValue(name)` at `CoreCollectionRef`; turns 4 separate `match kind ... else (runtimeError("Unknown core collection"))` blocks into statically exhaustive matches while preserving `kind.value` for error messages.                                                                                                     |
| `collections.ba`        | Stringly-typed `elemTag: string` (`"byte"`..`"any"`) | `ArrayElemTag = enum of string ( def BYTE = "byte"; ... def ANY = "any" )`           | Exhaustive `defaultArrayElem`, `isPrimitiveTag`, and `coerceArrayElem` with zero silent typo fallthroughs to `else`.                                                                                                                                                                                                                                          |

**Key observations from `babblebabble`:**
1. **`token.ba` validates declaration-order comparison (`BIP056-D6`):** `isCoreScalarKeyword` (`k >= TK_BYTE and k <= TK_STRING_KW`) and `isCoreCollectionKeyword` (`k >= TK_LIST and k <= TK_ARRAY`) already rely on contiguous declaration order; `BIP056-D6` preserves that idiom cleanly without forcing manual integer codes.
2. **`collections.ba` validates `enum of string` + `fromValue` (`BIP056-D4`, `BIP056-D5`):** String-backed enums replace repeated string-equality `match`es and unreachable `else (runtimeError("Unknown ..."))` branches with one boundary `fromValue()` parse and exhaustive downstream matching.
3. **Self-hosting boot order:** `babblebabble` must first implement `enum` execution (§9.4, `BIP056-P3`) before migrating `babblebabble`'s own source files to `enum`s (`BIP056-P5`), so Level-2 meta-circular self-hosting (`BabbleBabbleSelfHostTestCase`) stays green throughout.

### 11.3 Codebase audit: `examples/raytracer/`

Auditing `examples/raytracer/` (~35 `.ba` files) yields two clean, high-clarity `enum` candidates **and** an equally instructive boundary showing where open interfaces remain superior:

|                  File                  |                           Current workaround                            |                                                                                                  Proposed `BIP056` `enum`                                                                                                  |                                                                                                                                              Concrete benefit                                                                                                                                               |
|----------------------------------------|-------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `core/aabb.ba`, `core/geometry/bvh.ba` | Magic `axis: int` (`0`, `1`, `2`) in `longestAxis()` / `centroid(axis)` | `export def Axis = enum ( def X; def Y; def Z )`                                                                                                                                                                           | Replaces `match axis case 0 ... case 1 ... else (...)` (which silently maps any invalid `int` to Z) with an exhaustive 3-arm `match` over `Axis.X` / `Axis.Y` / `Axis.Z`. Called only during BVH construction (not per-ray traversal), so render speed and byte-identical `assets/scene.ppm` are untouched. |
| `scenes/registry.ba`                   | Stringly-typed `match name` over 5 scenes + hand-synced error string    | `export def SceneId = enum of string ( def COVER = "cover"; def THREE_SPHERES = "three-spheres"; def TRICERATOPS = "triceratops"; def CORNELL_BOX = "cornell-box"; def SDF_CUBE = "sdf-cube" ) static ( def parse = ... )` | Exhaustive `match sceneId` in `buildScene`; `SceneId.values()` generates the `"expected cover, three-spheres, ..."` message automatically so it can never drift from the registry.                                                                                                                          |

**Key observations from `examples/raytracer/`:**
1. **Constant-identifier aliases vs. external CLI synonyms:** `scenes/registry.ba` accepts CLI shortcuts (`"weekend"` → `"cover"`, `"cornell"` → `"cornell-box"`, `"cube"` → `"sdf-cube"`). Notice that `"cornell"` and `"cornell-box"` are *two different external input strings* rather than an identifier rename of a constant. Keeping `BIP056` constant aliases (`def ALIAS = TARGET`) scoped strictly to constant identifiers preserves `.value` injectivity (`SceneId.fromValue(s.value) == s`), while external CLI synonyms live cleanly in a 5-line `static ( def parse = fn (name: string): SceneId? -> (...) )` method on `SceneId` — validating both `BIP056-D4` (distinct backing values) and `BIP056-D2` (optional `static` helper blocks on enums).
2. **Where NOT to use `enum` (open polymorphic hierarchies):** `core/interfaces.ba` defines `Hittable.kind(): string`, `Material.kind(): string`, and `Sdf.kind(): string` (implemented across ~25 geometry, SDF, and material classes solely for `describe()` debug output like `"<sphere>"`, `"<lambertian>"`, `"<sdf_twist>"`). Those hierarchies are **intentionally open** — user-submitted hermetic client scenes in `RenderServer` may implement custom `Hittable`, `Material`, or `Sdf` classes. Replacing `kind(): string` with a closed `enum` would break extensibility. Rule of thumb: **use `enum` for closed finite domains (`Axis`, `SceneId`, `TokenKind`, `ValKind`, `IoErrorKind`), and keep `interface` for open extensible hierarchies (`Hittable`, `Material`, `Sdf`).**

---

## 12. Diagnostics Table

All diagnostics follow Babble's punctuation convention (no space before `:` or `;`) and report identical messages across `interpret` and `compile` modes:

|                                                                  Condition                                                                   | Severity |                                                                  Message format                                                                   |
|----------------------------------------------------------------------------------------------------------------------------------------------|----------|---------------------------------------------------------------------------------------------------------------------------------------------------|
| Generic type parameters on enum binding (`def E of T = enum ...`)                                                                            | Error    | `Enum declarations cannot have type parameters: <E>`                                                                                              |
| Empty enum body (`enum ()`)                                                                                                                  | Error    | `Enum must declare at least one constant`                                                                                                         |
| Duplicate constant or alias name in enum                                                                                                     | Error    | `Duplicate enum constant: <NAME>`                                                                                                                 |
| Constant or alias name collides with built-in member (`name`, `ordinal`, `value`, `values`, `valueOf`, `fromValue`, `toString`, `compareTo`) | Error    | `Enum constant cannot use reserved member name: <NAME>`                                                                                           |
| Constant in symbolic `enum (...)` given a non-function, non-alias initializer                                                                | Error    | `Symbolic enum constant cannot have a value: <NAME>. Add 'of <type>' to the enum declaration or refer to an existing constant to define an alias` |
| Constant in `enum of T (...)` missing `= expr`                                                                                               | Error    | `Enum constant <NAME> must specify a value of type <T>`                                                                                           |
| Type annotation on enum constant (`def NAME: U = expr` or `def NAME: U`)                                                                     | Error    | `Enum constant cannot have a type annotation: <NAME>`                                                                                             |
| Duplicate compile-time backing value in `enum of T`                                                                                          | Error    | `Duplicate enum value: <val> (already used by <EXISTING>). To define an alias, write 'def <NAME> = <EXISTING>'`                                   |
| Duplicate runtime backing value in `enum of T` (pure non-literal initializers)                                                               | Runtime  | `BabbleException("Duplicate enum value: <val>")`                                                                                                  |
| `private` on enum constant or alias                                                                                                          | Error    | `Enum constant cannot be private: <NAME>`                                                                                                         |
| `var` field inside enum body                                                                                                                 | Error    | `Enum cannot declare mutable fields: <name>`                                                                                                      |
| `init` constructor inside enum body                                                                                                          | Error    | `Enum cannot declare init constructors`                                                                                                           |
| `float` or `double` (or union containing them) as `enum of T` backing type                                                                   | Error    | `Enum backing type cannot be float or double: <T>`                                                                                                |
| Explicit `mut`/`borrowed`/`unique` capability on `enum of T` (or nested `mut` type arg)                                                      | Error    | `Enum backing type must be const shared: <T>`                                                                                                     |
| Self-referential, `any`/`void`/`nothing`, or function backing type `of T`                                                                    | Error    | `Enum backing type must be deeply immutable: <T>`                                                                                                 |
| Impure constant initializer                                                                                                                  | Error    | `Enum constant initializer must be pure: <NAME>`                                                                                                  |
| Forward or cyclic reference to constant/alias in initializer or alias                                                                        | Error    | `Cannot reference enum constant before its declaration: <NAME>`                                                                                   |
| Enum capturing enclosing local variable                                                                                                      | Error    | `Enum cannot capture enclosing variable: <name>`                                                                                                  |
| `fn mut` method inside enum body                                                                                                             | Error    | `Enum method cannot be mut: <m>`                                                                                                                  |
| Overriding `equals`, `hashCode`, or `compareTo` on enum                                                                                      | Error    | `Cannot override built-in enum method: <m>`                                                                                                       |
| Calling enum as a constructor (`state(1)`)                                                                                                   | Error    | `Cannot instantiate enum: <state>. Use enum constants or <state>.fromValue(...)`                                                                  |
| Reading `.value` or calling `.fromValue(...)` on symbolic enum                                                                               | Error    | `No such member: value on <Color>` / `No such member: fromValue on <Color>`                                                                       |
| Comparing two different enum types (`E1 < E2`)                                                                                               | Error    | `Cannot compare <E1> and <E2>`                                                                                                                    |
| Missing enum case in `match` without `else`                                                                                                  | Error    | `Non-exhaustive match: missing <state.SUCCESS>`                                                                                                   |
| Raw value or wrong enum constant in `match` arm                                                                                              | Error    | `Impossible pattern: <state> cannot match <1>`                                                                                                    |
| Empty relational or discrete range pattern on enum (`case < Priority.LOW`, `case Priority.HIGH..Priority.LOW`)                               | Error    | `Impossible pattern: <Priority> cannot match <pattern>`                                                                                           |
| Duplicate / shadowed enum case                                                                                                               | Error    | `Unreachable case: already matched by earlier case`                                                                                               |
| `else` after exhaustive enum cases                                                                                                           | Warning  | `Redundant else: match is already exhaustive`                                                                                                     |

---

## 13. Decisions Summary

|        ID        |                       Topic                       |                                                                                                                                                                                                                                                                                                                              Decision                                                                                                                                                                                                                                                                                                                              |
|------------------|---------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP056-D1`**  | Grammar & syntax                                  | Reserved `ENUM: 'enum'` (allowed in `memberName`), pure-`SLL` `ENUM (OF NL* valueType=type)? (IMPLEMENTS typeList)? NL* enumBlock=block (NL* STATIC NL* staticBlock=block)?`, bound via `def`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP056-D2`**  | Body declarations                                 | At least one canonical constant required; constants are `def NAME` (symbolic) or non-function `def NAME = expr` (value-backed) with **no `: type` annotation**; explicit aliases are `def ALIAS = TARGET` referencing an earlier constant/alias (uniform across symbolic & value-backed enums); `[private] def m = fn ...` / `overload (...)` declare methods; built-in `.name`/`.ordinal`/`.value` satisfy matching read-only `def` fields of implemented interfaces; optional `static (...)` block; `var`, `init`, `private` constants/aliases, and generic `def E of T = enum ...` are forbidden.                                                               |
| **`BIP056-D3`**  | Nominal type isolation                            | `E` is a distinct nominal type (`ClassShape.Kind.ENUM`), **not** `<: T`; arbitrary `T` cannot forge `E`, and distinct enums never collide.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **`BIP056-D4`**  | Backing type `of T`, distinctness & aliases       | `of T` follows `BIP053-I3` `const shared` stored-position rules (matching `record` `def` fields: exact-equality scalars, `null`, unions, `record`s, `const shared` collections/classes, other `enum`s, immutable Java types; **rejecting `float`/`double`**, explicit `mut`/`borrowed`/`unique`, `any`/`void`/`nothing`, `E` itself, and `fn`/`overload`); initializers must be pure; canonical backing values must be **distinct** under Babble `==` (compile error on literals suggesting `def B = A`, runtime check on non-literal pure expressions); explicit aliases (`def ALIAS = TARGET`) share the canonical singleton, `.ordinal`, `.name`, and `.value`. |
| **`BIP056-D5`**  | Built-in members                                  | Instance: `.name: string` (canonical), `.ordinal: int` (canonical `0..N-1`), `.value: shared T` (`const shared`, if `of T`), overridable `toString(): string` (default `this.name`), non-overridable `==`/`!=`/`compareTo`. Static: `E.<CONST>` (canonical & aliases), `E.values(): shared list of E` (`const shared`; **canonical constants only, excludes aliases**), `E.valueOf(name: string): E?` (accepts canonical **and alias** names), `E.fromValue(v: T): E?` (`const borrowed` `T`, unique match).                                                                                                                                                       |
| **`BIP056-D6`**  | Declaration-order total ordering                  | Every enum `E` implements `Comparable of E` with `<`, `<=`, `>`, `>=`, and `compareTo` strictly following canonical declaration order (`ordinal`, aliases sharing their canonical target's rank), enabling schema evolution without renumbering persisted values.                                                                                                                                                                                                                                                                                                                                                                                                  |
| **`BIP056-D7`**  | Smart comparator & monotonicity                   | Compile-time `ValueOrder` analysis (`STRICTLY_INCREASING`, `STRICTLY_DECREASING`, `DISTINCT_UNORDERED`, `NONE`) delegates ordering to raw values when monotone, optimizes `fromValue`, and unlocks universal `injective` plus `monotone`/`antitone` E-graph rewrites while falling back to declaration `ordinal` when non-monotonic.                                                                                                                                                                                                                                                                                                                               |
| **`BIP056-D8`**  | Zero-capture & deep immutability                  | Enums cannot capture enclosing locals; `ModalKindTable.isDeeplyImmutable` and `hasValueIdentity` are `ModalKind.ALWAYS` (mode-crossing across all 6 cells of `BIP053-I3`); `fn mut` methods are forbidden; built-in reads/comparisons/lookups are `pure nothrow @TERMINATING`.                                                                                                                                                                                                                                                                                                                                                                                     |
| **`BIP056-D9`**  | Qualified-only `match` patterns                   | Only qualified enum constants (`case state.CANCELLED`, `case mod.state.CANCELLED`) match (`BIP038-D1`); raw backing literals and cross-enum constants are `Impossible pattern`.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **`BIP056-D10`** | Exhaustiveness, relational/range arms & narrowing | `Pat.BabbleEnumConst` in `MatchExhaustiveness` (canonicalizing aliases to their target ordinal so duplicate constant+alias arms are `Unreachable case`) covers top-level enums, `E?`, unions, nested `record`/`list`/`array` patterns, constant-RHS relational arms (`case < E.K`), and constant-endpoint discrete range arms (`case E.A..E.B`), with canonical witnesses, unreachable-arm errors, redundant-`else` warnings, and union/nullable narrowing.                                                                                                                                                                                                        |
| **`BIP056-D11`** | Cross-module, REPL & `TypedTree`                  | `ClassShape.Kind.ENUM`, AST-free `TypeDescriptor` enum constants + alias map published via `TypedModuleSummary`, `TypedTypeDecl.EnumDecl` / `TypedExpr.BabbleEnumConstRef` / `TypedPattern.BabbleEnumConst`, and target-neutral `HirPattern.BabbleEnumConst`.                                                                                                                                                                                                                                                                                                                                                                                                      |
| **`BIP056-D12`** | Interpreter, JVM, Wasm & `babblebabble` lowering  | `Interpreter` caches `BabbleEnumType` per declaration with immutable `InterpretedEnumConstant` singletons; JVM (`EnumClassGen`) emits real `java.lang.Enum<E>` classes (with non-`ACC_ENUM` `public static final` alias fields excluded from `$VALUES`) and O(1) `ordinal() + TABLESWITCH`; WebAssembly 3.0 (`WasmEnumSystem`) emits immutable WasmGC struct globals (zero extra globals for aliases) with O(1) `struct.get $ordinal + br_table` on both `wasm-js` and `wasm-bare`; `babblebabble` (`BIP035`) supports full portable `enum` + `EnumRange` execution at 0-divergence parity.                                                                        |
| **`BIP056-D13`** | `-O1` / `-O2` optimizer integration               | `-O1` `HirConstFolder` folds constant enum & alias reads, comparisons, lookups (`valueOf`/`fromValue`), and `match`es; `-O2` `HirSccpPass` propagates enum constants across branches and derives `IntBounds [0, N-1]` on `.ordinal` and disjoint-interval bounds on integer `.value`; `HirEGraphSimplifyPass` applies universal `injective` and `ValueOrder` algebraic laws.                                                                                                                                                                                                                                                                                       |
| **`BIP056-D14`** | `std/`, `babblebabble` & raytracer adoption       | Migrate `std` `*ErrorKind` (`IoErrorKind`, `NetErrorKind`, `SysErrorKind`, `FfiErrorKind`, `BIP051-D15`), all 11 `babblebabble` hand-rolled tag families (`TokenKind`, `ValKind`, `FlowSignal`, `CoreCollectionKind`, etc., after §9.4 self-hosting support), and `examples/raytracer/`'s `Axis` & `SceneId` to native `enum`s while keeping open polymorphic interfaces (`Hittable`, `Material`, `Sdf`) open.                                                                                                                                                                                                                                                     |
| **`BIP056-D15`** | Portable discrete `EnumRange` (`BIP031`)          | `ClassShape.Kind.ENUM` is a first-class discrete range element (`E.A..E.B`, `E.A..<E.B`, `.step(k)`, `.reversed()`, `for`, `in`, `match` range arms) backed by canonical ordinals `0..N-1` across `Interpreter`, JVM (`org.babblelang.runtime.jvm.EnumRange`), WebAssembly 3.0 (`$enum_range` on `wasm-js` & `wasm-bare`), and `babblebabble`.                                                                                                                                                                                                                                                                                                                     |

---

## 14. Phased Implementation Plan (`BIP056-P1`–`BIP056-P5`)

Delivered in **two sequential PRs**: **PR 1 (`BIP056-P1`–`BIP056-P4`)** lands the complete `enum` + `EnumRange` language feature, all backends (`Interpreter`, `babblebabble` parity, JVM, WebAssembly 3.0), `-O1`/`-O2` optimizations, and full positive + adversarial `.batest.md` specs; **PR 2 (`BIP056-P5`)** executes full §11 dogfooding across `std/`, `examples/babblebabble/`, and `examples/raytracer/`, updates reference docs, and promotes `BIP056` to `04-implemented/`.

New enum logic lives in dedicated collaborator classes (`EnumChecker`, `EnumClassGen`, `WasmEnumSystem`, `BabbleEnumType`/`InterpretedEnumConstant`, `EnumRange`) with thin dispatch hooks in existing classes so no file approaches the 2,000-LOC hard limit (`ArchitectureBoundaryTestCase`).

Each phase adheres to the repo's verification discipline: `-crib` (`BIP041`) positive `.batest.md` coverage hill-climbing to `>= 90%` line and branch coverage on modified/new code, preemptive `BIP032` adversarial soundness trials (`0` escapes), `ParserGrammarTestCase` pure-`SLL` check, `FormatterTestCase` idempotence, `ArchitectureBoundaryTestCase` (AST-free analyzers, `<= 2,000` LOC hard limit), and `./src/tools/ci_gate.sh`.

### `BIP056-P1`: Grammar, Formatter, Front-End Typing, Effects & `TypedTree` (PR 1)

- `Babble.g4`: add `ENUM` token, `memberName`, and `# enumExpression` (`BIP056-D1`).
- `Babblefmt`: format symbolic, value-backed, `implements`, and `static` enums idempotently.
- `ClassShape`: add `Kind.ENUM`, enum constant metadata serialization, and `TypedModuleSummary` publication (`BIP056-D11`).
- `BlockScopes`, `Resolver`, `TypeDescriptor`, `TypeNode`, `EnumChecker`, `TypeChecker`, `MemberTypes`, `OperatorTypes`, `Type.isDiscreteRangeElement`:
  - Body validation (`BIP056-D2`: no `: type` on constants, interface field satisfaction for `.name`/`.ordinal`/`.value`), nominal `Type.Instance` isolation (`BIP056-D3`), `BIP053-I3` `const shared` `of T` validation (disallowing `float`/`double`) & pure initializer checking (`BIP056-D4`), built-in instance/static members (`BIP056-D5`: `E.values(): shared list of E`, `e.value: shared T`, `E.fromValue(v: T)`), declaration-order `<`/`<=`/`>`/`>=`/`compareTo` & `Comparable of E` (`BIP056-D6`), discrete `EnumRange` typing (`BIP056-D15`), `ValueOrder` monotonicity classifier (`BIP056-D7`), zero-capture check & `ModalKindTable` `ALWAYS` (`BIP056-D8`).
- `CoreEffectAnalyzer` / `CapabilityVerifier` / `BabbleCallContracts` / `TypedTreeEmitter`: AST-free `TypedTypeDecl.EnumDecl`, `TypedExpr.BabbleEnumConstRef`, stored `const shared` capability transfers on constant initializers, and pure `nothrow` contracts.
- Unit tests: `ParserGrammarTestCase`, `FormatterTestCase`, `TypeCheckerTestCase` (`line:column` diagnostic goldens), `TypeAlgebraTestCase` (nominal isolation, `Comparable`, `ModalKindTable`).

### `BIP056-P2`: `BIP038` Pattern Matching & Exhaustiveness Integration (PR 1)

- `MatchTyper`: resolve qualified Babble enum constants (`state.CANCELLED`, `mod.state.CANCELLED`, value aliases `S.CANCELLED`) and constant-endpoint discrete enum ranges (`Priority.LOW..Priority.HIGH`) into `LoweringTargets.PatternConst` / `TypedPattern.BabbleEnumConst`; reject raw backing literals and cross-enum constants (`BIP056-D9`).
- `MatchExhaustiveness`: add `Pat.BabbleEnumConst`, decompose `ClassShape.Kind.ENUM` across top-level, `E?`, unions, nested `record`s, `list`/`array`, constant-RHS relational patterns (`case < E.K`), and constant-endpoint discrete enum range patterns (`case E.A..E.B`), with counterexample witnesses, unreachable-arm errors, redundant-`else` warnings, and narrowing (`BIP056-D10`, `BIP056-D15`).
- `MatchEffectAnalyzer`: recognize enum constant reads, `.name`/`.ordinal`/`.value`, comparisons, and enum ranges as pure inside patterns and guards.
- Direct Java unit tests in `MatchExhaustivenessTestCase` covering Babble enum matrices, nested records, relational & range decomposition, and witnesses.

### `BIP056-P3`: `Interpreter`, `babblebabble` Parity, Target-Neutral `HIR` & JVM Backend (PR 1)

- `babble-runtime`: add `org.babblelang.runtime.jvm.EnumRange` (mirroring `IntRange`/`CharRange` over canonical ordinals) and `Ranges.ofEnum(...)` (`BIP056-D15`).
- `Interpreter`: `BabbleEnumType` (cached per declaration id for call-independent local enum identity), `InterpretedEnumConstant`, built-in fields/methods/operators, `values()`/`valueOf()`/`fromValue()`, `EnumRange`, and `matchPattern` parity (`BIP056-D12`, `BIP056-D15`).
- `examples/babblebabble` (`BIP035`): add `TK_ENUM`, `EnumExpr`, `EnumTypeVal`/`EnumConstVal`, `EnumRangeVal`, built-in members/comparisons, and `match_eval.ba` support (§9.4), verified via `mvn -B -f examples/babblebabble/pom.xml package` (`BabbleBabbleParityTestCase`, `BabbleBabbleWasmTestCase`).
- `HIR`: `HirEnumInfo` on `HirClass`, `HirPattern.BabbleEnumConst`, discrete enum range lowering, `HirBuilder` / `HirDeclLowerer` / `HirMatchLowerer`, `HirCanonicalPrinter`, and `HirVerifier` (`BIP056-D11`).
- JVM backend:
  - `EnumClassGen`: emit real `ACC_ENUM` `extends java.lang.Enum<E>` classes with unboxed primitive `f$value`, `<clinit>`, interface field getters, Java-interop `values()`/`valueOf(String)`, and Babble `m$values`/`m$valueOf`/`m$fromValue` (with `ValueOrder`-aware switch lowering for `fromValue`).
  - `AssignAndMemberEmitter` / `ControlAndOpEmitter` / `MatchEmitter`: lower `.name`/`.ordinal`/`.value`, `IF_ACMPEQ`, declaration-order comparison, `EnumRange`, and direct O(1) `ordinal() + TABLESWITCH` for consecutive Babble enum arms.
  - `JvmAotCompiler` & `BabblecTestCase`: verify standalone AOT JARs and Java interop (`Class.isEnum() == true`, `getEnumConstants()`).

### `BIP056-P4`: `-O1` / `-O2` Optimizer, WebAssembly 3.0 Backend & Core Test Suites (PR 1)

- Optimizer (`BIP056-D13`):
  - `HirConstFolder` (`-O1`): fold constant enum equality, ordering, `.ordinal`, `.name`, literal `.value`, `valueOf`, `fromValue`, and `match E.C`.
  - `HirSccpPass` / `HirSccpBounds` (`-O2`): branch-sensitive enum constant propagation, `IntBounds [0, N-1]` for `e.ordinal`, and disjoint-interval bounds for integer `e.value`.
  - `HirEGraphSimplifyPass`: `ValueOrder`-gated `injective` and `monotone` rewrites (`a.value == b.value`, `a.value < b.value`, `E.fromValue(e.value)`).
- WebAssembly 3.0 (`BIP056-D12`, `BIP056-D15`):
  - `WasmEnumSystem` / `WasmMemberEmitter` / `WasmControlAndTypeEmitter` / `WasmRangeGen`: immutable WasmGC struct types, singleton globals, `ref.eq`, `i32.lt_s`, `values()`/`valueOf()`/`fromValue()`, interface field bridges, portable `$enum_range`, and `WasmPortabilityChecker` approval.
  - `WasmMatchEmitter`: direct O(1) `struct.get $ordinal` + `br_table` lowering on both `wasm-js` and `wasm-bare`.
- Comprehensive `.batest.md` specs under `src/test/batest/types/enums.batest.md`, `src/test/batest/control/match_enums.batest.md`, `src/test/batest/compiler/enum_lowering.batest.md` (`hir` and `wat` goldens), and `src/test/batest/soundness/enum_soundness.batest.md` (preemptive `BIP032` adversarial trials: capture escapes, `mut`/`borrowed`/`unique` and `float`/`double` backing-type rejection, self-referential backing types, compile-time and runtime duplicate-value rejection including cross-integral `1 == 1L`, explicit alias identity/`values()` exclusion/`valueOf()` resolution/`match` duplicate-arm rejection, non-monotonic comparison order, `EnumRange` edge cases, cross-module exhaustiveness, `any`/`as` runtime checks, `mut` method rejection, and 4-mode + Wasm + `babblebabble` parity).

### `BIP056-P5`: `std/`, `babblebabble` & Raytracer Adoption & Final Documentation (PR 2)

- Migrate `IoErrorKind`, `NetErrorKind`, `SysErrorKind`, and `FfiErrorKind` to native symbolic `enum`s (§11.1, `BIP056-D14`), removing all `_Seal` records and verifying `StdContractTestCase` and `ExamplesTestCase`.
- Dogfood `enum`s and `EnumRange` across all 11 tag families in `examples/babblebabble/src/main/babble/babblebabble/` (§11.2: `TokenKind`, `ValKind`, `FlowSignal`, `NumericRank`, `Visibility`, `NullMod`, `RestKind`, `InputStatus`, `IterKind`, `CoreCollectionKind`, `ArrayElemTag`, verifying `BabbleBabbleSelfHostTestCase` Level-2 meta-circularity and `BabbleBabbleWasmTestCase`) and `examples/raytracer/` (§11.3: `Axis` in `aabb.ba`/`bvh.ba`, `SceneId` in `scenes/registry.ba`, verifying byte-identical `examples/raytracer/assets/scene.ppm`).
- Update `README.md`, `docs/ARCHITECTURE.md`, `docs/design/05-reference/bip044_babble-hierarchies.md`, `docs/design/05-reference/bip045_the-optimization-zoo.md`, and `docs/design/README.md` (`mark_bip_implemented.py` and `move_bip.py 056 04-implemented`).
