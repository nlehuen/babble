# BIP069: Grammar consistency and human-readability refresh

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
|----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 069                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Date**       | 2026-12-14                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Status**     | Decided (`BIP069-D1`–`D11` settled; `BIP069-P1`–`P5` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Depends on** | Predicate-free single-bracket `()` grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md), `RM006`), iterators & `for` loops ([bip013_iterators.md](../04-implemented/bip013_iterators.md), `RM009`), structured axioms & `T!` ([bip019_refactoring-axioms.md](../04-implemented/bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), optional/variadic/overloaded arguments & variadic type packs ([bip021_optional-variadic-overloaded-arguments.md](../04-implemented/bip021_optional-variadic-overloaded-arguments.md), [bip059_tuples-and-variadic-type-packs.md](../04-implemented/bip059_tuples-and-variadic-type-packs.md)), intersection types ([bip022_intersection-types.md](../04-implemented/bip022_intersection-types.md)), multiline & raw strings ([bip026_multiline-strings-and-string-templates.md](../03-in-progress/bip026_multiline-strings-and-string-templates.md)), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` v2 & thirteen-engine matrix ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md), [bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)), ranges, floored modulo & `//` ([bip031_ranges.md](../04-implemented/bip031_ranges.md)), `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), `init` constructors ([bip040_constructors.md](../04-implemented/bip040_constructors.md)), three-axis hierarchies & 2×3 capabilities ([bip044_babble-hierarchies.md](../05-reference/bip044_babble-hierarchies.md), [bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), Lean 4 Babble Core ([bip046_formal-verification-strategies.md](../03-in-progress/bip046_formal-verification-strategies.md)), bounded scalar types ([bip047_scalar-bounds.md](../04-implemented/bip047_scalar-bounds.md)), standard library & bitwise operators ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), unified diagnostics ([bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)), and static bug & hygiene checks ([bip066_static-bug-and-hygiene-checks.md](../04-implemented/bip066_static-bug-and-hygiene-checks.md)) |
| **Amends**     | Object model & bodyless `record`/`class` syntax ([bip002_object-model.md](../04-implemented/bip002_object-model.md)), nullable generic `of` syntax ([bip008_static-typing.md](../04-implemented/bip008_static-typing.md), [bip011_core-types.md](../04-implemented/bip011_core-types.md), [bip030_axiom-nullability-and-inferred-effects.md](../04-implemented/bip030_axiom-nullability-and-inferred-effects.md)), `while`/`for` `do` blocks ([bip013_iterators.md](../04-implemented/bip013_iterators.md)), `catch` block headers ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), `.batest.md` `# babble` / `# skip` directive comments ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md), [bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)), range precedence & `%`/`%=` floored modulo ([bip031_ranges.md](../04-implemented/bip031_ranges.md) `BIP031-D1`, `BIP031-D7`), `match` `or` patterns & `else def` ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), bitwise operator precedence ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md) `BIP051-D21`), and `W0012` operator-precedence checks ([bip066_static-bug-and-hygiene-checks.md](../04-implemented/bip066_static-bug-and-hygiene-checks.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Scope**      | Holistic pure-`SLL`, single-bracket `()` grammar and lexical refresh across all three Babble front ends (`Babble.g4`, `examples/babblebabble`, and `formal/BabbleFormal/Core`), front-end analyzers, `Formatter` (`babblefmt`), `BabbleSession.classify`, `SyntaxDiagnostics`, `Type` / `AxiomDumper` formatting, `BatestV2Parser`, and an AST-driven one-shot monorepo migration tool rewriting all `.ba`, `axioms/`, and `.batest.md` sources with zero compatibility flags (`BIP053` §1.2)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |

---

## 1. Summary & Motivation

### 1.1 Preserving Babble's two syntactic pillars

Since `RM006` (`BIP012`), [`Babble.g4`](../../../babble-core/src/main/antlr4/org/babblelang/parser/Babble.g4) has maintained a crisp structural baseline: **zero `@parser::members`, zero `@lexer::members`, zero semantic predicates, and 100% pure `PredictionMode.SLL` parsing**. Across sixty-plus proposals, two surface-design pillars have given Babble a coherent, distinctive identity:

1. **Single bracket pair `()`**: Babble never introduces `{}`, `[]`, or `<>`, relying on English keywords (`of`, `then`, `do`, `fn`) and a single-stack indentation model in `Formatter`.
2. **Uniform `def Name = <expr>` declaration spine**: functions, classes, `record`s, `enum`s, `interface`s, `object`s, `overload` sets, and `type` aliases are all first-class expressions bound with `def`.

`BIP069` keeps both pillars intact while fixing **eleven grammar, precedence, and lexical inconsistencies** accumulated as pattern matching (`BIP038`), constructors (`BIP040`), bitwise operators & `std/` (`BIP051`), 2×3 capabilities (`BIP053`), bounded scalars (`BIP047`), and systems/codec workloads (`BIP060` `babble-zstd`) grew around `Babble.g4`.

### 1.2 Audit of current grammar friction & active traps

1. **Silent `case is int | long` misparse in `match` (`std/internal/col_list.ba:62`)**:
   `PIPE` (`|`) is three-way overloaded across union types (`int | long`), bitwise OR (`a | b`), and `match` OR-patterns (`case 0 | 1`). To keep `SLL` deterministic, `Babble.g4` forbade `|` inside `case is <patternType>` while allowing `|` inside `x is <type>` and `case def x: <type>`. In `std/internal/col_list.ba:62`, `case is int | long | double | float | short | byte | char then (false)` parsed `is int` as a type test and `long`..`char` as **`valuePattern` equality checks against built-in conversion function objects** (`b == builtins.long`).
2. **Live ANTLR4-vs-`babblebabble` comment lexer bug & `[` crash (`Babble.g4:450–451`)**:
   `COMMENT: ';;' (~[(\r\n] ~[\r\n]*)?` contains a literal `[` inside `~[...]`, causing `;;[TODO]` to lex `;;` as an empty comment and fail on `[`. Worse, because `Babble.g4` lacks an `UNTERMINATED_MULTILINECOMMENT` rule (unlike `babblebabble/lexer.ba:274`), an unclosed `;;(` such as `;;(1) step one` falls back to `COMMENT` (`;;`) in ANTLR4 and **executes `(1)` as live Babble code**.
3. **Asymmetric `?` / `!` attachment across `of` and double-parenthesis generics (`Babble.g4:245–252`)**:
   `list of int?` attaches `?` to the inner argument (`list of (int?)`), whereas `map of (string, int)?` and `array of (Box of T)?` jump `?` backwards onto the outer container (`(map of (string, int))?` and `(array of (Box of T))?`), forcing double parentheses `mut array of ((Box of T)?) = (array of ((Box of T)?))(4)` in `std/internal/col_list.ba:76` and `(list of T)!` across `axioms/`. Meanwhile, `bareType` flattens `('|' | '&')` and delegates `&` > `|` precedence to Java code in `TypeAnnotations`.
4. **Decimal-only numeric literals in bitwise/codec code (`Babble.g4:276–282`)**:
   Without `0x`, `0b`, `0o`, hex floats, or `_` digit separators, `babble-zstd/src/main/babble/zstd/common.ba:12–20` and `std/internal/fdlibm_*.ba` must write signed decimal expansions like `ZSTD_MAGIC: int = -47205080`, `SKIPPABLE_MAGIC_MASK: int = -16`, `134217728`, and `4294967295L` with manual hex comments.
5. **Split boolean/bitwise precedence, C's `&`-below-`==` tax, tight `..`, `mod` without `op=`, and dead `<>`**:
   - Hoisting `|` out of `nonOrExpr` (`BIP051-D21`) left `not` sandwiched *between* `^` and `|` (`not a ^ b` is `not (a ^ b)`, while `not a | b` is `(not a) | b`).
   - Following C's 1972 precedence puts `&`, `^`, `|` below `==`/`!=`, forcing `(b0 & 224) == 192` throughout `std/text.ba` and `fdlibm`.
   - Binding `..` / `..<` above `+` / `-` (`BIP031-D1`) makes `off..<off + len` parse as `(off..<off) + len` (always a type error).
   - Relational comparisons (`a == b == flag`, `a < b < c`) and ranges (`1..2..3`) parse left-associatively instead of being non-associative.
   - `mod` is the sole arithmetic/bitwise operator without compound assignment, and `NEQ: '<>' | '!='` retains unused `<>`.
6. **Overloaded `then` on loops & `catch`, and `else def ... then`**:
   `while cond then (...)` and `for x in xs then (...)` read unnaturally in English compared to `do`; `try (...) catch e: Ex then (...) finally (...)` requires `then` on `catch` alone even though `type` is already self-delimiting before `(`; and `else def d then (...)` requires `then` where `else (...)` does not.
7. **Vestigial trailing `()` on data `record`s & dual `of T` placement**:
   Pure data records require an empty body `record (first: A, second: B) ()`; `defExpression` syntactically permits `var x of T`; and named generic functions split between `def f of T = fn ...` and `def f = fn of T ...`.
8. **Unordered `effectPrefix` bag, `: null` vs. `: void` procedural split, and mandatory `return null`**:
   `effectPrefix` accepts 16 modifiers in any order across three separate `BIP044` axes; `.ba` procedures write `): null` (317 sites) and `return null` on early exits while `void` sits reserved in `Babble.g4` and `axioms/` mixes `: void` and `: null`.
9. **Ad-hoc contextual identifier lists (`ident` vs. `def` names vs. `memberName`)**:
   Five rules manually inline `(ID | IO)`; `defExpression` hardcodes a 7-word list allowing unreadable local `def and = 1` while forbidding class methods like `def match` or `def is`; and `memberName` omits ~20 keywords after `.` / `?.` / `arg:`, blocking Java fluent APIs like `.is(...)` and `.then(...)`.
10. **No trailing commas in `(...)` lists and BMP-only `\uXXXX` string/char escapes**:
    Multi-line `record`, `fn`, `overload`, and call lists forbid trailing commas, and strings lack `\xHH` and `\u{1..10FFFF}` scalar escapes.

### 1.3 End-to-end Before vs. After

#### Before (`Babble.g4` today)

```babble
;;(
    Packet ring buffer & header validator.
;;)
export def MAGIC: int = -332356553                    ;; 0xEC30A437
export def MAX_WINDOW: int = 134217728                ;; 128 MiB

export def Packet = record (
    tag: int,
    payload: array of byte
) ()

export def Ring of T = class (cap: int = 8) (
    private var slots: mut array of ((Packet)?) = (array of ((Packet)?))(cap)
    private var head: int = 0

    export def reset = fn threadsafe mut (): null -> (
        if this.head == 0 then (return null)
        for i in 0..<(this.slots.size() - 1) then (
            this.slots.set(i, null)
        )
        this.head = 0
    )

    def push = fn mut (pkt: Packet): null -> (
        this.slots.set(this.head, pkt)
        this.head = (this.head + 1) mod this.slots.size()
    )
)

export def describe = fn of T (v: any?, fallback: (list of T)?): string -> (
    try (
        match v
            case 0 | 1 then ("bit")
            case is (int | long | double) then ("num")
            else def other then ("\u001B[33m" + other + "\u001B[0m")
    ) catch e: exception then (
        if (MAGIC & 255) <> 55 then ("bad") else ("err: " + e.message)
    )
)
```

#### After (`BIP069-D1`–`D11`)

```babble
#!/usr/bin/env babble
#(
    Packet ring buffer & header validator.
#)
export def MAGIC: int = 0xEC30_A437
export def MAX_WINDOW: int = 134_217_728

export def Packet = record (
    tag: int,
    payload: array of byte,
)

export def Ring of T = class (cap: int = 8) (
    private var slots: mut array of Packet? = array of Packet? (cap)
    private var head: int = 0

    export def reset = fn mut threadsafe (): void -> (
        if this.head == 0 then (return)
        for i in 0..<this.slots.size() - 1 do (
            this.slots.set(i, null)
        )
        this.head = 0
    )

    def push = fn mut (pkt: Packet): void -> (
        this.slots.set(this.head, pkt)
        this.head = (this.head + 1) % this.slots.size()
    )
)

export def describe of T = fn (v: any?, fallback: list? of T): string -> (
    try (
        match v
            case 0 or 1 then ("bit")
            case is int | long | double then ("num")
            else def other ("\x1B[33m" + other + "\x1B[0m")
    ) catch e: exception (
        if MAGIC & 0xFF != 0x37 then ("bad") else ("err: " + e.message)
    )
)
```

---

## 2. Settled Design Decisions (`BIP069-D1`–`D11`)

|        ID        |                         Decision                         |                                                                                          Summary                                                                                          |
|------------------|----------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP069-D1`**  | **Single-bracket `()` & pure-`SLL` invariant**           | Keep `()` as Babble's only bracket pair, zero `@parser::members` / `@lexer::members`, zero semantic predicates, and 100% `PredictionMode.SLL` parsing across all valid sources.           |
| **`BIP069-D2`**  | **Refined `def Name = <expr>` spine**                    | Make empty body `()` optional on bodyless `record`/`class` (and `axiom` `class`), disallow `var x of T`, and canonicalize generic type parameters onto `def` for named declarations.      |
| **`BIP069-D3`**  | **Natural block-introducer keywords**                    | Use `do` for `while` and `for` loops, keep `then` for `if`, `case`, and `parallel` join, and drop `then` from `catch` (`try (...) catch e: Ex (...) finally (...)`).                      |
| **`BIP069-D4`**  | **`match` disjunction (`or`) & `else def`**              | Use `or` for pattern alternatives (`case 0 or 1`, `Pair(1 or 2, _)`), allow full union `type` after `case is` (`case is int \| long`), and drop `then` from `else def x (...)`.           |
| **`BIP069-D5`**  | **Local `?`/`!` on `of` & grammar `&` > `\|`**           | Attach `?`/`!` directly to the type word it touches (`list? of int`, `array of Box? of T`, `map? of (K, V)`), remove trailing `?`/`!` on `of (...)`, and factor `unionType` in `.g4`.     |
| **`BIP069-D6`**  | **Canonical `BIP044` `fn` headers, `: void` & `return`** | Enforce fixed `BIP044` modifier order on `fn`/`init`, standardize on `: void` for procedural returns across `.ba` and `axioms/`, and allow bare `return` (`RETURN expression?`).          |
| **`BIP069-D7`**  | **Modern operator precedence, `%`/`%=` & `!=`**          | Bind `&` > `^` > `\|` above non-associative `..`/`..<` above non-associative comparisons/`is`/`in` above `not` > `and` > `or`; replace `mod` with `%`/`%=`; retire `<>` in favor of `!=`. |
| **`BIP069-D8`**  | **Rich numeric literals**                                | Add two's-complement bit-pattern `0x` hex & `0b` binary (`<= 32` bits → `int`, `L` → `long`), explicit `0o` octal, IEEE `0x1.0p-1022` hex floats, and `_` digit separators.               |
| **`BIP069-D9`**  | **`#` and `#( ... #)` comments**                         | Replace `;;` and `;;( ... ;;)` with `# ...` and `#( ... #)` (with deterministic `UNTERMINATED_MULTILINECOMMENT` lexical errors and native `#!...` line-1 shebangs).                       |
| **`BIP069-D10`** | **Principled `ident` & full-keyword `memberName`**       | Use `ident` on all local/parameter bindings, expand `memberName` to all keywords after `.`/`?.`/`arg:` and on member/exported `def`s, and reject keyword local variables.                 |
| **`BIP069-D11`** | **Trailing commas & `\xHH` / `\u{...}` escapes**         | Allow optional trailing `,` in comma-separated `(...)` lists (`babblefmt` strips on single-line, preserves on multi-line), and add `\xHH` and `\u{1..10FFFF}` escapes.                    |

---

### 2.1 `BIP069-D1` & `BIP069-D2` — Single-Bracket `()` Spine, Bodyless `record`/`class`, and Canonical `def ... of T`

1. **Optional body on `record` and `class` (`classBlock=block?`)**:

   ```antlr
   | (CLASS | RECORD) classParameters (IMPLEMENTS NL* typeList)? classBlock=block?
         (NL* STATIC NL* staticBlock=block)?                                   # classExpression
   ```

   - `classBlock` has **no preceding `NL*`**, matching `callParameters` (`nonOrExpr callParameters`) and `Formatter`'s existing rule that joins a block's opening `(` onto the end of its header line (`record (x: int) (` or `implements Shape (`).
   - Consequently, a bodyless record or header-field class followed by a newline (`def Point = record (x: double, y: double)\n(1 + 2)`) never swallows a parenthesized expression on the next line, and `def Point = record (x: double, y: double) static (...)` needs no dummy `()` before `static`.
   - `Formatter` omits an empty `()` body on `record` and `class` expressions when `classParameters` is non-empty (or when `static (...)` is present on `record ()` / `class ()`), while `class () ()` with an empty header and no `static` block formats as `class ()`.
   - `axiomType` similarly allows omitting an empty `'(' axiomMembers ')'` when `static (...)` follows (`axiom java.util.ArrayList of E: class static (def new: fn shared)`).
2. **Splitting `def` and `var` in `defExpression` & canonical `of T` placement**:

   ```antlr
   | (EXPORT | PRIVATE)? DEF name=memberName (OF typeParameters)? (':' type)?
         ('=' NL* value=expression)?                                           # defExpression
   | (EXPORT | PRIVATE)? VAR name=memberName (':' type)?
         ('=' NL* value=expression)?                                           # varExpression
   ```

   *(Or a single `# defExpression` with `( DEF (OF typeParameters)? | VAR )` to preserve downstream CST shapes while syntactically rejecting `var x of T`.)*
   - Named generic functions place type parameters on `def` (`def map of (T, U) = fn (...) -> (...)`), aligning with `def Box of T = class ...`, `def Pair of (A, B) = record ...`, `def Iterator of T = interface ...`, and `def Pair of (A, B) = type ...`.
   - Anonymous generic lambdas (`list.map(fn of T (x: T): T -> (x))`), first-class polymorphic function types (`f: fn of T (T): T`), and `axiom` member types (`def copyOf: fn of T ...`) retain `FN (OF typeParameters)?`. When a named `def` has no `of` of its own and its direct initializer is a `functionLiteral` carrying `of`, `Formatter` (and `W0001` under `--deny-warnings`) hoists/diagnoses `of` onto `def` unless the `def` carries an explicit polymorphic `: fn of T ...` type annotation.

### 2.2 `BIP069-D3` — Control-Flow Block Keywords (`do` for Loops, `then` for Branches, Bare `catch`)

```antlr
| WHILE test=expression DO NL* whileBlock=block                               # whileExpression
| FOR name=ident (':' type)? IN NL* iterable=expression DO NL* forBlock=block # forExpression
...
catchClause: CATCH (NL* name=ident)? (':' type)? NL* catchBlock=block;
```

- `DO: 'do'` becomes a reserved keyword (exempted in `memberName`).
- **Pure-`SLL` proof for `catch` without `then`**:
  - `catch (body)`: `'('` immediately follows `CATCH`, selecting `catchBlock` in `LL(1)`.
  - `catch e (body)`: `ident` is followed by `'('` (`!= ':'`), selecting `catchBlock` in `LL(1)`.
  - `catch [e]: Type (body)`: in `Babble.g4`, `type` never consumes a trailing `'('` except immediately after `OF`, `FN`, `OVERLOAD`, `coreScalarKeyword` (`scalarBounds`), or at the start of `nullableType` (`parenType`). Once `type` completes, the mandatory `NL* catchBlock=block` consumes `(body)` deterministically in `PredictionMode.SLL` with zero ambiguity.
- `BabbleSession.classify` treats trailing `do` (after `while ...` or `for ... in ...`) and trailing `catch`, `catch e`, or `catch [e]: Type` with no `(` yet as `INCOMPLETE`.

### 2.3 `BIP069-D4` — Pattern Disjunction (`or`), Union `case is`, and `else def`

```antlr
caseClause: CASE NL* pattern (NL* IF NL* guard=expression)? NL* THEN NL* armBlock=block;

elseClause: ELSE (NL* DEF name=ident)? NL* elseBlock=block;

pattern: atomicPattern (OR NL* atomicPattern)*;

atomicPattern
    : DEF name=ident (':' type patternArgs?)?                                 # bindingPattern
    | IS NL* type patternArgs?                                                # typeOrDestructurePattern
    | op=('<' | '<=' | '>' | '>=' | '==' | NEQ) NL* rhs=nonOrExpr             # relationalPattern
    | IN NL* container=nonOrExpr                                              # membershipPattern
    | expr=nonOrExpr                                                          # valuePattern
    ;
```

- `patternType` and `patternBindingType` are retired: both `case def x: T` and `case is T` parse full `type`, so `case is int | long | double then (false)` tests the union type `int | long | double` identically to `if v is int | long | double` and `case def _: int | long | double`.
- `nonOrExpr` now means **"an expression without an unparenthesized top-level boolean `or`"** (rather than excluding bitwise `|`). Bitwise `|` (`case FLAG_A | FLAG_B then (...)`) is therefore a normal bitmask value expression inside `nonOrExpr`, while `case FLAG_A or FLAG_B then (...)` matches either flag.
- `else def other (body)` drops `then`, matching `else (body)` and `catch e (body)`.

### 2.4 `BIP069-D5` — Local `?` / `!` Attachment on `of` and Explicit `unionType` > `intersectionType`

```antlr
type: capPrefix? unionType;

unionType: intersectionType ('|' NL* intersectionType)*;

intersectionType: capPrefix? nullableType ('&' NL* capPrefix? nullableType)*;

nullableType: nonParenNullableType                                            # nonParenType
            | '(' NL* type NL* ')' nullMod=('?' | '!')?                       # parenType
            ;

nonParenNullableType
    : simpleType                                                              # nonParenSimple
    | FN (OF typeParameters)? effectPrefix? fnTypeParameters (':' type)?      # functionType
    | OVERLOAD '(' NL* type (NL* ',' NL* type)* (NL* ',')? NL* ')'            # overloadType
    | NULL                                                                    # nullType
    ;

simpleType
    : scalar=coreScalarKeyword scalarBounds? nullMod=('?' | '!')? (OF typeArguments)?
    | typeName nullMod=('?' | '!')? (OF typeArguments)?
    ;
```

- **Local reading rule**: `?` and `!` modify the exact `coreScalarKeyword`, `typeName`, or `(...)` `parenType` they immediately touch — never jumping backwards across `of`:
  - `list of int?` → non-null `list` of `int?`
  - `list? of int` → nullable `list` of non-null `int` (equivalent to `(list of int)?`)
  - `list? of int?` → nullable `list` of `int?`
  - `map? of (string, int)` → nullable `map` of `string` to `int`
  - `array of Box? of T` → non-null `array` of nullable `Box? of T` (eliminating `array of ((Box of T)?)`)
  - `int(0..<100)?` → nullable bounded `int(0..<100)`
  - `list! of T` → non-null `java.util.List` / Babble `list` of `T` in `axioms/` (eliminating `(list of T)!`)
- In expression `# typeApply` (`nonOrExpr OF typeArguments`), `array of Box? of T (4)` constructs a 4-element array of `(Box of T)?` with zero redundant parentheses.
- `Type` surface formatting and `AxiomDumper` (`-axioms`) emit `G? of ...` and `G! of ...` natively without outer parentheses.

### 2.5 `BIP069-D6` — Canonical `BIP044` Function Headers, `: void`, and Bare `return`

1. **Ordered `effectPrefix` on `fn` and `init`**:

   ```antlr
   receiverCap: (CONST | MUT) (BORROWED | SHARED)?
              | BORROWED
              | SHARED
              ;

   purityMod: PURE | VOLATILE | IO;

   algebraicMod: IDEMPOTENT | COMMUTATIVE | ASSOCIATIVE | MONOTONE | INJECTIVE;

   effectPrefix
       : AXIOM receiverCap? purityMod? NOTHROW? THREADSAFE? algebraicMod* callingClause?
       | receiverCap purityMod? NOTHROW? THREADSAFE? algebraicMod* callingClause?
       | purityMod NOTHROW? THREADSAFE? algebraicMod* callingClause?
       | NOTHROW THREADSAFE? algebraicMod* callingClause?
       | THREADSAFE algebraicMod* callingClause?
       | algebraicMod+ callingClause?
       | callingClause
       ;
   ```

   - Every slot starts with a disjoint keyword set, so `effectPrefix` remains 100% pure-`SLL` (`LL(1)`) without allowing empty matches.
   - Duplicate `algebraicMod` tokens (e.g. `associative associative`) continue to be diagnosed by `EffectModifiers` (`W0001`).
   - `SyntaxDiagnostics` recognizes out-of-order effect words (e.g. `fn threadsafe mut`) and emits a targeted help message showing the canonical `BIP044` order (`fn mut threadsafe`).
   - `axiomEffectPrefix` in `axiomType` continues to accept curated Java interop modifiers (`unique`, `...`, `foldable`, `fresh`, `shallow`, `view`, `unordered`, `aliasesElements`).
2. **`: void` procedural return convention**:
   - `: void` remains mapped to `Type.NULL` in Babble expression typing (so every procedural call still evaluates uniformly to `null` as an expression and requires no dummy `null` tail statement) and to JVM `"V"` in `AxiomData` overload resolution.
   - Across `std/`, `examples/`, `babble-zstd/`, `builtins.ba`, and `void`-returning methods in `axioms/`, procedural signatures standardize on `: void`, reserving `: null` for explicit null-value types (such as `T | null` or tests specifically exercising `null` singleton typing).
3. **Bare `return` (`RETURN expression?`)**:
   - `RETURN expression?` (with **no `NL*`** before `expression?`, identical to `BREAK expression?`) parses an omitted operand when followed by `NL`, `;`, or `)` and evaluates to `null` (`Type.NULL`), type-checked identically to `return null`.

### 2.6 `BIP069-D7` — Operator Precedence, Non-Associative Ranges & Predicates, `%` / `%=`, and `!=`

```mermaid
flowchart TB
    L1["1. Primary atoms, blocks, control & nominal expressions"]
    L2["2. Postfix: .m  ?.m  !  of TypeArgs  (args)"]
    L3["3. Prefix unary: -x  ~x"]
    L4["4. Type cast: x as T"]
    L5["5. Multiplicative: *  /  //  %"]
    L6["6. Additive: +  -"]
    L7["7. Bitwise shifts: <<  >>  >>>"]
    L8["8. Bitwise AND: &"]
    L9["9. Bitwise XOR: ^"]
    L10["10. Bitwise OR: |"]
    L11["11. Ranges (non-associative): lo..hi  lo..<hi"]
    L12["12. Predicates (non-associative): <  <=  ==  !=  >=  >  is  in  not in"]
    L13["13. Logical NOT: not x"]
    L14["14. Logical AND: a and b"]
    L15["15. Logical OR: a or b (outside nonOrExpr for match 'or')"]
    L16["16. Right-associative assignment: =  +=  -=  *=  /=  //=  %=  &=  |=  ^=  <<=  >>=  >>>="]
    L17["17. Control transfer: return [e]  break [e]  continue  throw e"]
    L1 --> L2 --> L3 --> L4 --> L5 --> L6 --> L7 --> L8 --> L9 --> L10 --> L11 --> L12 --> L13 --> L14 --> L15 --> L16 --> L17
```

Key rules:
1. **Bitwise `&` > `^` > `|` above ranges and predicates**: `b0 & 0xE0 == 0xC0` parses as `(b0 & 0xE0) == 0xC0`, and `not a | b` parses as `not (a | b)` (uniform with `not (a & b)` and `not (a ^ b)`).
2. **Ranges `..` / `..<` below arithmetic & bitwise**: `off..<off + len` and `0..<n - 1` parse as `off..<(off + len)` and `0..<(n - 1)`. Stepping a range remains `(0..<10).step(2)`.
3. **Non-associative ranges and predicates without CST wrapper bloat**:
- To avoid allocating 6 nested `ParserRuleContext` wrappers on every literal expression in ANTLR4, `nonOrExpr` stays a single flat left-recursive rule while `SyntaxDiagnostics` / front-end parse validation (mirrored in `babblebabble/parser.ba` and `formal/BabbleFormal/Core/Parser.lean`) immediately rejects unparenthesized direct chaining at level 11 (`a..b..c`, `a..<b..c`) and level 12 (`a < b < c`, `a == b == flag`, `x is int == true`, `x in xs == true`) with parse error `E0006` (`Operators '...' and '...' cannot be chained without parentheses`).
- This also makes accidental boolean `&` / `|` mixed with comparisons fail fast at parse time: `x < 10 & y < 20` groups as `x < (10 & y) < 20`, immediately hitting `E0006` rather than silently misparsing.
4. **Floored modulo `%` and `%=` (retiring `MOD`)**:
- `REM: '%'` and `REM_ASSIGN: '%='` replace keyword `MOD: 'mod'` (`mod` becomes an ordinary `ID`).
- Semantics remain `BIP031`'s exact floored modulo (`Math.floorMod`, satisfying `a == b * (a // b) + a % b` on integral scalars `byte`/`short`/`int` → `int`, `long` → `long`), and `x %= k` is compound floored modulo (`x = x % k` with single receiver evaluation).
- On custom Babble class/record instances, `a % b` and `a %= b` continue to dispatch method `.mod(b)` (preserving compatibility with `java.math.BigInteger.mod` and mathematical naming alongside `.plus`, `.minus`, `.times`, `.div`, `.floorDiv`).
5. **Single inequality spelling `!=` (retiring `<>`)**:
- `NEQ: '!=';` is the sole inequality token across expressions, `match` relational patterns, `scalarConstraint` (`int(!= 0)`), and canonical HIR printing (`HirExpr.BinaryOp.NEQ` prints `"!="`).
6. **`BIP066` `W0012` (`OperatorPrecedence`) alignment**:
- Keeps warnings on unparenthesized mixed `and`/`or`, mixed `&`/`^`/`|`, and mixed shift/additive (`a + b << 1`), while retiring the obsolete C-precedence warning on `x & mask == k` (since `&` > `==` now parses as intended).

### 2.7 `BIP069-D8` — Numeric Literals (`0x`, `0b`, `0o`, Hex Floats, and `_` Separators)

```antlr
fragment DEC_DIGITS: [0-9] ([0-9_]* [0-9])?;
fragment HEX_DIGITS: [0-9a-fA-F] ([0-9a-fA-F_]* [0-9a-fA-F])?;
fragment BIN_DIGITS: [01] ([01_]* [01])?;
fragment OCT_DIGITS: [0-7] ([0-7_]* [0-7])?;
fragment DEC_EXP: [eE] [+-]? DEC_DIGITS;
fragment BIN_EXP: [pP] [+-]? DEC_DIGITS;

LONG_LIT
    : ( '0' [xX] HEX_DIGITS
      | '0' [bB] BIN_DIGITS
      | '0' [oO] OCT_DIGITS
      | DEC_DIGITS
      ) 'L'
    ;

FLOAT_LIT
    : ( DEC_DIGITS '.' DEC_DIGITS DEC_EXP?
      | DEC_DIGITS DEC_EXP?
      | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP
      ) [fF]
    ;

DOUBLE_LIT
    : DEC_DIGITS '.' DEC_DIGITS DEC_EXP? [dD]?
    | DEC_DIGITS DEC_EXP [dD]?
    | DEC_DIGITS [dD]
    | '0' [xX] HEX_DIGITS ('.' HEX_DIGITS)? BIN_EXP [dD]?
    ;

INT
    : '0' [xX] HEX_DIGITS
    | '0' [bB] BIN_DIGITS
    | '0' [oO] OCT_DIGITS
    | DEC_DIGITS
    ;
```

- **Digit separators (`_`)**: Permitted strictly *between* digits in any radix, exponent, or fractional part (`134_217_728`, `0xFD2F_B528`, `0b1100_0000`, `1_000.500_1`). Leading, trailing, or prefix/suffix-adjacent underscores (`_100`, `100_`, `0x_FF`, `100_L`, `1_.0`) do not match valid literal fragments and produce a clean lexical/syntax diagnostic.
- **Two's-complement bit-pattern typing for non-decimal integers (`0x`, `0b`, `0o`)**:
  - Unsuffixed `0x`/`0b`/`0o` literals denote 32-bit `int` values in unsigned range `0 .. 0xFFFF_FFFF` (`Integer.parseUnsignedInt(digits, radix)`), so `0xFD2F_B528` (`-47205080`), `0x8000_0000` (`Integer.MIN_VALUE`), and `0xFFFF_FFF0` (`-16`) type directly as `int`; values `> 0xFFFF_FFFF` fail with `E0238` suggesting an `L` suffix.
  - `L`-suffixed `0x`/`0b`/`0o` literals denote 64-bit `long` values in unsigned range `0 .. 0xFFFF_FFFF_FFFF_FFFFL` (`Long.parseUnsignedLong(digits, radix)`), so `0xFFFF_FFFFL == 4_294_967_295L` and `0x8000_0000_0000_0000L == Long.MIN_VALUE`.
  - Decimal literals keep signed magnitude bounds (`-2_147_483_648 .. 2_147_483_647` for `int`, `-9_223_372_036_854_775_808L .. 9_223_372_036_854_775_807L` for `long`), and multi-digit leading-zero decimal literals (`0755`, `00`) are rejected with `E0007` (`Leading zeros are not allowed on decimal literals; use 0o755 for octal or 755 for decimal`).
  - `1..10` and `0x00..0xFF` remain 100% unambiguous under maximal munch because `DOUBLE_LIT` / hex floats require a digit after `.` (`HEX_DIGITS '.' HEX_DIGITS BIN_EXP`).

### 2.8 `BIP069-D9` — `#` and `#( ... #)` Comments & Native Shebangs

```antlr
MULTILINECOMMENT
    : '#(' .*? '#)' -> channel(HIDDEN)
    ;

UNTERMINATED_MULTILINECOMMENT
    : '#(' ( ~[#] | '#' ~[)] )* '#'?
    ;

COMMENT
    : '#' ( ~[\r\n(] ~[\r\n]* )? -> channel(HIDDEN)
    ;
```

- **Maximal-munch soundness**:
  - `# text`, `#[TODO]`, `#!/usr/bin/env babble`, and bare `#` match `COMMENT` (since the character after `#`, if any, is not `'('`).
  - Closed `#( ... #)` (single-line `#( inline #) def x = 1` or multi-line) matches `MULTILINECOMMENT` (longer than `UNTERMINATED_MULTILINECOMMENT`, which stops before `#)`), leaving trailing code on the same line intact.
  - Unclosed `#( ...` (with no `#)` before `EOF`) fails `MULTILINECOMMENT` and matches `UNTERMINATED_MULTILINECOMMENT` to `EOF` (strictly longer than 1-char `COMMENT` `#`), producing deterministic `E0002` (`Unterminated multiline comment`) in `SyntaxDiagnostics`, `BabbleSession.classify` (`INCOMPLETE`), `babblebabble`, and Lean Babble Core — never executing commented text as live code.
- **`.batest.md` directive alignment (`BatestV2Parser`)**:
  - `.batest.md` first-line block directives and skip headers update to `# babble preamble`, `# babble module=<path>`, `# babble session`, `# babble equivalent`, and `# skip <engine> reason="..."`.

### 2.9 `BIP069-D10` — Principled `ident` & Full-Keyword `memberName`

- `ident: ID | IO;` replaces all five inlined `(ID | IO)` occurrences (`forExpression`, `catchClause`, `elseClause`, `bindingPattern`, `restPattern`).
- `memberName` accepts `ID` or **any Babble keyword token** (all core scalar/collection/type keywords, all effect/capability keywords, and all control/declaration/operator keywords `if`, `then`, `else`, `do`, `while`, `for`, `in`, `match`, `case`, `try`, `catch`, `finally`, `throw`, `return`, `break`, `continue`, `forever`, `literally`, `parallel`, `def`, `var`, `fn`, `init`, `class`, `record`, `enum`, `interface`, `object`, `implements`, `extends`, `static`, `private`, `export`, `type`, `overload`, `of`, `calling`, `axiom`, `is`, `as`, `and`, `or`, `not`, `null`, `true`/`false`, `this`, `super`, `recurse`).
- **Pure-`SLL` (`LL(2)`) proof**:
  - After `.` or `?.` (`selector`) or `.` in `typeName`/`axiomTarget`: `LL(1)` — any single token in `memberName` is unambiguously a member selector.
  - In `callParameter` (`(memberName ':')? spread=ELLIPSIS? expression`) and `patternArg` (`(memberName ':')? pattern`): no valid `expression` or `pattern` has `':'` as its *second* token (`def x: T` has `':'` at token 3; `catch: T` only appears inside `tryExpression`). Thus `LA(1) in memberName && LA(2) == ':'` is 100% disjoint from `expression` and `pattern` in `PredictionMode.SLL`.
- **Local vs. member/exported `def`/`var` hygiene**:
  - `defExpression` parses `name=memberName` so class/record/interface/object/static bodies and `export def` declarations can define any member name (`def set`, `def map`, `def any`, `def match`, `def is`, `def and`, `def or`).
  - `BlockScopes` rejects non-`ident` keyword names on non-exported local/script `def` and `var` bindings (`E0126`: `Keyword '<kw>' cannot be used as a local variable name`).

### 2.10 `BIP069-D11` — Optional Trailing Commas & `\xHH` / `\u{...}` Escapes

1. **Trailing commas in comma-separated `(...)` lists**:
   - Allowed before `NL* ')'` in `classParameters`, `fnParameters`, `fnTypeParameters`, `callParameters`, `patternArgs`, `typeParameters`, `typeArguments`, `scalarBounds`, `callingClause`, `overloadExpression`, and `overloadType` (not directly after a bare keyword-only separator `...` with zero keyword parameters, so `(a: int, ...,)` is rejected while `(a: int, ..., k: int,)` is valid).
   - `Formatter` (`babblefmt`) strips trailing commas when the closing `)` sits on the same line as the opening `(` (`f(a, b,)` → `f(a, b)`), and preserves trailing commas when the list spans multiple lines.
2. **`\xHH` and `\u{...}` string/character escapes**:

   ```antlr
   fragment ESC_SEQ
       : '\\' ( [btnfr"'\\0]
              | 'x' [0-9a-fA-F] [0-9a-fA-F]
              | 'u' [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F] [0-9a-fA-F]
              | 'u{' [0-9a-fA-F]+ '}'
              )
       ;
   ```

   - `\xHH` decodes the exact Unicode scalar / code unit `0x00..0xFF` (`\x1B` for ESC, `\x00` for NUL, `\x7F` for DEL), valid in `CHAR_LIT`, `STRING`, and `MULTILINE_STRING`.
   - `\u{H...}` accepts 1 to 6 hex digits denoting a valid Unicode scalar value (`0x0..0xD7FF` or `0xE000..0x10FFFF`; values `> 0x10FFFF` or lone surrogates `0xD800..0xDFFF` fail compile-time literal decoding with `E0008`). In `STRING` and `MULTILINE_STRING`, supplementary code points (`> 0xFFFF`, such as `\u{1F680}`) expand to their UTF-16 code units (`Character.toChars(cp)`); in 16-bit `CHAR_LIT`, code points `> 0xFFFF` fail with `E0008` (`Character literal code point exceeds 16-bit char range: \u{...}`).

---

## 3. Consolidated Target Grammar (`Babble.g4` Core Rules)

```antlr
grammar Babble;

// Zero @parser::members. Zero @lexer::members. Zero semantic predicates. Single bracket type: ().

file: sep? expression (sep expression)* sep? EOF;

sep: (';' | NL)+;

coreCollectionKeyword: LIST | SET | SORTEDSET | MAP | SORTEDMAP | ENTRY | ARRAY | TUPLE;
coreScalarKeyword: BYTE | SHORT | INT_KW | LONG_KW | FLOAT_KW | DOUBLE_KW | BOOL_KW | CHAR_KW | STRING_KW;
coreTypeKeyword: coreScalarKeyword | coreCollectionKeyword | RANGE_KW | EXCEPTION | ANY | VOID;

ident: ID | IO;

receiverCap: (CONST | MUT) (BORROWED | SHARED)? | BORROWED | SHARED;
purityMod: PURE | VOLATILE | IO;
algebraicMod: IDEMPOTENT | COMMUTATIVE | ASSOCIATIVE | MONOTONE | INJECTIVE;

effectModifier: PURE | VOLATILE | IO | CONST | MUT | BORROWED | SHARED | NOTHROW | THREADSAFE
              | algebraicMod;

effectPrefix
    : AXIOM receiverCap? purityMod? NOTHROW? THREADSAFE? algebraicMod* callingClause?
    | receiverCap purityMod? NOTHROW? THREADSAFE? algebraicMod* callingClause?
    | purityMod NOTHROW? THREADSAFE? algebraicMod* callingClause?
    | NOTHROW THREADSAFE? algebraicMod* callingClause?
    | THREADSAFE algebraicMod* callingClause?
    | algebraicMod+ callingClause?
    | callingClause
    ;

callingClause: CALLING (ident | '(' NL* ident (NL* ',' NL* ident)* (NL* ',')? NL* ')');

expression
    : (EXPORT | PRIVATE)? (DEF (OF typeParameters)? | VAR) name=memberName (':' type)?
          ('=' NL* value=expression)?                                         # defExpression
    | PRIVATE? INIT effectPrefix? (fnParameters '->')? NL* initBlock=block    # initExpression
    | EXPORT? AXIOM target=axiomTarget (OF typeParameters)? ':' axiomType     # axiomExpression
    | TYPE NL* aliased=type                                                   # typeAliasExpression
    | nonOrExpr                                                               # valueExpression
    | left=expression op=OR NL* right=expression                              # booleanOrOp
    | <assoc=right> lhs=expression op=('=' | '+=' | '-=' | '*=' | '/='
          | FLOOR_DIV_ASSIGN | REM_ASSIGN | AMP_ASSIGN | PIPE_ASSIGN | CARET_ASSIGN
          | SHL_ASSIGN | SHR_ASSIGN | USHR_ASSIGN) NL* value=expression       # assignExpression
    | RETURN expression?                                                      # returnExpression
    | BREAK expression?                                                       # breakExpression
    | CONTINUE                                                                # continueExpression
    | THROW expression                                                        # throwExpression
    ;

nonOrExpr
    : ifExpr                                                                  # ifExpression
    | MATCH NL* scrutinee=expression (NL* caseClause)+ (NL* elseClause)?      # matchExpression
    | WHILE test=expression DO NL* whileBlock=block                           # whileExpression
    | FOR name=ident (':' type)? IN NL* iterable=expression DO NL* forBlock=block # forExpression
    | FOREVER NL* block                                                       # foreverExpression
    | LITERALLY NL* block                                                     # literallyExpression
    | PARALLEL NL* parallelBlock=block (NL* THEN NL* joinBlock=block)?        # parallelExpression
    | TRY NL* tryBlock=block
          ( (NL* catchClause)+ (NL* FINALLY NL* finallyBlock=block)?
          | NL* FINALLY NL* finallyBlock=block )                              # tryExpression
    | (CLASS | RECORD) classParameters (IMPLEMENTS NL* typeList)? classBlock=block?
          (NL* STATIC NL* staticBlock=block)?                                 # classExpression
    | INTERFACE (EXTENDS NL* typeList)? NL* interfaceBlock=block
          (NL* STATIC NL* staticBlock=block)?                                 # interfaceExpression
    | OBJECT (IMPLEMENTS NL* typeList)? NL* createBlock=block                 # objectExpression
    | ENUM (OF NL* valueType=type)? (IMPLEMENTS NL* typeList)? NL* enumBlock=block
          (NL* STATIC NL* staticBlock=block)?                                 # enumExpression
    | FN (OF typeParameters)? effectPrefix? fnParameters (':' type)? '->' NL* functionBlock=block # functionLiteral
    | OVERLOAD '(' NL* expression (NL* ',' NL* expression)* (NL* ',')? NL* ')' # overloadExpression
    | THIS                                                                    # thisExpression
    | SUPER ('(' NL* qualifier=type NL* ')')?                                 # superExpression
    | nonOrExpr NL* ('.' | safe='?.') memberName                              # selector
    | ident                                                                   # selector
    | nonOrExpr '!'                                                           # nonNullAssertion
    | coreCollectionKeyword                                                   # coreCollection
    | coreScalarKeyword                                                       # coreScalarRef
    | EXCEPTION                                                               # coreExceptionRef
    | nonOrExpr OF typeArguments                                              # typeApply
    | nonOrExpr callParameters                                                # call
    | block                                                                   # blockExpression
    | '-' operand=nonOrExpr                                                   # negate
    | '~' operand=nonOrExpr                                                   # bitNot
    | left=nonOrExpr AS NL* right=type                                        # asExpression
    | left=nonOrExpr op=('*' | '/' | FLOOR_DIV | '%') NL* right=nonOrExpr     # binaryOp
    | left=nonOrExpr op=('+' | '-') NL* right=nonOrExpr                       # binaryOp
    | left=nonOrExpr op=(SHL | SHR | USHR) NL* right=nonOrExpr                # binaryOp
    | left=nonOrExpr op='&' NL* right=nonOrExpr                               # binaryOp
    | left=nonOrExpr op='^' NL* right=nonOrExpr                               # binaryOp
    | left=nonOrExpr op='|' NL* right=nonOrExpr                               # binaryOp
    | left=nonOrExpr op=(RANGE | RANGE_EXCL) NL* right=nonOrExpr              # rangeExpression
    | left=nonOrExpr IS NL* right=type                                        # isExpression
    | left=nonOrExpr negated=NOT? IN NL* right=nonOrExpr                      # inExpression
    | left=nonOrExpr op=('<' | '<=' | '==' | NEQ | '>=' | '>') NL* right=nonOrExpr # binaryOp
    | NOT nonOrExpr                                                           # booleanNot
    | left=nonOrExpr op=AND NL* right=nonOrExpr                               # booleanAndOp
    | NULL                                                                    # null
    | BOOLEAN                                                                 # boolean
    | RECURSE                                                                 # recurse
    | LONG_LIT                                                                # longLiteral
    | INT                                                                     # integer
    | FLOAT_LIT                                                               # floatLiteral
    | DOUBLE_LIT                                                              # double
    | CHAR_LIT                                                                # charLiteral
    | (STRING | MULTILINE_STRING | RAW_STRING | RAW_MULTILINE_STRING)         # string
    ;
```

---

## 4. Architecture, One-Shot Monorepo Migration & 13-Engine Parity

### 4.1 AST-driven monorepo migration (`BIP053` §1.2)

Per `BIP053` §1.2, Babble never carries dual syntax or deprecation flags. Because every Babble source file lives in this monorepo (`babble-core/src/main/resources/org/babblelang/std/`, `babble-core/src/main/java/org/babblelang/axioms/`, `examples/raytracer/`, `examples/babblebabble/`, `examples/esp32/`, `babble-zstd/`, `babble-core/src/main/resources/org/babblelang/diagnostics/explain/`, and `babble-tests/src/test/batest/`), `BIP069-P2` uses a temporary AST + token-stream rewriter driven by the **pre-cutover ANTLR4 parse tree** to rewrite every file atomically before flipping `Babble.g4`:

1. **Comments (`D9`)**: Rewrites `COMMENT` (`;;` → `#`) and `MULTILINECOMMENT` (`;;(` ... `;;)` → `#(` ... `#)`), leaving string literals (`";;"`) untouched because rewrites operate exclusively on `HIDDEN`-channel comment tokens; updates `.batest.md` fence headers (`# babble`, `# skip`).
2. **Keywords & blocks (`D2`, `D3`, `D4`, `D6`)**:
   - `WHILE` / `FOR` `THEN` token → `do`; `catchClause` `THEN` token deleted; `elseClause` `THEN` token deleted; `pattern` `'|'` token → `or`.
   - Empty `classBlock` `()` on `classExpression` deleted when `classParameters` is non-empty or `staticBlock` is present.
   - Named `def Name = fn of TypeParams ...` hoists `of TypeParams` onto `def Name of TypeParams = fn ...`.
   - `effectPrefix` tokens sorted into canonical `BIP044` order.
   - Procedural `: null` return annotations on `functionLiteral` / `functionType` / `axiomType` rewritten to `: void`, and `return null` inside `: void` functions rewritten to `return`.
3. **Types & operators (`D5`, `D7`)**:
   - `simpleType` `G of (A, B)?` → `G? of (A, B)`; single-simple-type `parenType` `(G of Args)?` / `(G of Args)!` → `G? of Args` / `G! of Args`; double-parenthesized `of ((G of Args)?)` → `of G? of Args`.
   - `MOD` operator token → `%`; `NEQ` `'<>'` token → `'!='`.
   - Parenthesizes any expression in `.ba` or `.batest.md` whose AST grouping would change under `D7`'s new precedence ladder (specifically unparenthesized `a == 1 & b == 2` boolean bitwise-comparison mixes), and strips now-redundant `(x & mask) == k` / `off..<(off + len)` parentheses in dogfood code (`BIP069-P3`).

### 4.2 Three-parser & 13-engine synchronization (`BIP067`)

All three parsers in the repository update together so all 13 `BatestEngine`s stay in lockstep:

|           Front End            |                                                      Files Updated                                                      |                                                  Engines Served                                                   |
|--------------------------------|-------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------|
| **Java ANTLR4 + Front End**    | `Babble.g4`, `SyntaxDiagnostics`, `BabbleSession`, `Formatter`, `BlockScopes`, `TypeAnnotations`, `OperatorTypes`, etc. | `interpreter-java-jvm`, `compiler-jvm-o0`/`-o1`/`-o2`, `compiler-wasm-o0`/`-o1`/`-o2`, `compiler-native-o1`/`-o2` |
| **Pure-Babble `babblebabble`** | `examples/babblebabble/src/main/babble/babblebabble/{token,lexer,strings,parser,parser_types,operators,diagnostic}.ba`  | `interpreter-babble-jvm-o2`, `interpreter-babble-wasm-o2` (including Level-2 self-hosting)                        |
| **Lean 4 Babble Core**         | `formal/BabbleFormal/Core/{Lexer,Num,Syntax,Parser,Eval}.lean`                                                          | `interpreter-lean`, `verifier-lean` (`./formal/verify.sh` zero-`sorry` kernel audit)                              |

---

## 5. Implementation Plan (`BIP069-P1`–`BIP069-P5`)

- **`BIP069-P1` — Additive Lexical, Escape, Trailing-Comma & Bare-`return` Groundwork (`D6`, `D8`, `D10`, `D11`)**:
  - Land purely additive, non-breaking extensions across `Babble.g4`, `Formatter`, `BabbleSession`, `SyntaxDiagnostics`, `Interpreter`, `HirBuilder`, `babblebabble`, and Lean `BabbleFormal/Core`: `0x`/`0b`/`0o`/hex-float/`_` numeric literals (with `E0007` leading-zero check), `\xHH` and `\u{1..10FFFF}` escapes (`E0008`), optional trailing commas in `(...)` lists, bare `RETURN expression?`, `ident` rule deduplication, and full-keyword `memberName` + `E0126` local-keyword check.
- **`BIP069-P2` — AST-Driven Monorepo Migration & Atomic Grammar Cutover (`D1`–`D7`, `D9`)**:
  - Run the AST + token-stream migrator across all `.ba`, `axioms/`, `diagnostics/explain/*.md`, and `.batest.md` files and atomically switch `Babble.g4`, `BatestV2Parser`, `Formatter`, `BabbleSession`, front-end analyzers, `Type` / `AxiomDumper` / `HirExpr` printers, `BIP066` `W0012`, `babblebabble`, and Lean `BabbleFormal/Core` to `#` / `#( ... #)` comments (`UNTERMINATED_MULTILINECOMMENT` `E0002`), `do` loops, bare `catch` & `else def`, `match` `or` + union `case is`, `list? of T` + grammar `unionType`/`intersectionType`, optional bodyless `record`/`class`, canonical `def ... of T` & `BIP044` `effectPrefix`, `: void`, `%`/`%=` & `!=`, and `D7` operator precedence + `E0006` non-associativity checks; delete the one-off migrator once the tree is green and `-format -check` clean.
- **`BIP069-P3` — Idiomatic Dogfood Polish (`std/`, `babble-zstd/`, `examples/`, `axioms/`)**:
  - Fix `std/internal/col_list.ba:62` (`case is int | long | double | float | short | byte | char`) and `col_list.ba:76` (`mut array of Box? of T`), rewrite `babble-zstd` magic numbers and bitmasks in `0x...` / `0b...` / `_` form, adopt hex floats in `std/internal/fdlibm_*.ba` where clearer, drop redundant `(b & mask) == k` and `off..<(off + len)` parens, and verify `babblefmt` idempotence across all modules.
- **`BIP069-P4` — Positive & Adversarial (`BIP032`) Verification & `-crib` Coverage Sweep**:
  - Extend `ParserGrammarTestCase` (pure-`SLL` verification across the entire migrated corpus, precedence & non-associativity laws, `memberName` exhaustiveness, comment maximal-munch edge cases) and add `.batest.md` positive + `BIP032` adversarial specs (`>= 90%` line/branch coverage verified via `-crib` probes) plus `--explain` doctests for `E0002`, `E0006`, `E0007`, `E0008`, and `E0126`.
- **`BIP069-P5` — Documentation & 13-Engine CI Gate**:
  - Update `README.md`, `AGENTS.md`, `babble-tests/src/test/batest/AGENTS.md`, `docs/ARCHITECTURE.md`, `BIP044`, and `BIP045`; verify `./formal/verify.sh`, plugin ITs, standalone `examples/raytracer`, `examples/babblebabble`, `babble-zstd`, byte-identical `examples/raytracer/assets/scene.ppm`, and all 13 `BatestEngine`s + 7 JaCoCo scopes, then promote `BIP069` to `04-implemented/`.
