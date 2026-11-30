# BIP035: `babblebabble` — A Babble Interpreter Written in Babble

| | |
|---|---|
| **BIP** | 035 |
| **Date** | 2026-11-25 (refreshed 2026-11-30) |
| **Status** | Draft (`BIP035-Q1`–`BIP035-Q12` open; `BIP035-P1`–`BIP035-P6` planned) |
| **Depends on** | Object model ([bip002_object-model.md](bip002_object-model.md)), interactive sessions ([bip004_repl.md](bip004_repl.md)), modules ([bip005_modules.md](bip005_modules.md)), module sources & runtime boundary ([bip006_module-sources-and-aot.md](bip006_module-sources-and-aot.md)), static typing & core types ([bip008_static-typing.md](bip008_static-typing.md), [bip011_core-types.md](bip011_core-types.md)), `.batest.md` differential harness & test hygiene ([bip009_test-coverage.md](bip009_test-coverage.md), [bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md), [bip037_babble-test-hygiene.md](bip037_babble-test-hygiene.md)), predicate-free LL(1)/LL(2) grammar ([bip012_grammar-improvements.md](bip012_grammar-improvements.md)), iterators & loop control ([bip013_iterators.md](bip013_iterators.md)), unified `HIR` `-O1`/`-O2` optimizer & E-graph rewrites ([bip014_optimization-passes.md](bip014_optimization-passes.md), [bip039_mir-deorbitation.md](bip039_mir-deorbitation.md), [bip042_egraph-pipeline-rewrites.md](bip042_egraph-pipeline-rewrites.md), [bip045_the-optimization-zoo.md](bip045_the-optimization-zoo.md)), front-end options analysis ([bip015_down-with-the-ants.md](bip015_down-with-the-ants.md)), pure-by-default effects, HOF forwarding & hierarchies ([bip016_consolidating-effect-annotations.md](bip016_consolidating-effect-annotations.md), [bip017_higher-order-function-effects.md](bip017_higher-order-function-effects.md), [bip044_babble-hierarchies.md](bip044_babble-hierarchies.md)), arrays, optional/variadic/overloaded arguments, intersections, type aliases & self tail calls ([bip020_array-types.md](bip020_array-types.md), [bip021_optional-variadic-overloaded-arguments.md](bip021_optional-variadic-overloaded-arguments.md), [bip022_intersection-types.md](bip022_intersection-types.md), [bip023_type-aliases.md](bip023_type-aliases.md), [bip024_tail-calls.md](bip024_tail-calls.md)), WebAssembly 3.0 Portable Core ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), multiline & raw strings ([bip026_multiline-strings-and-string-templates.md](bip026_multiline-strings-and-string-templates.md)), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)), ranges (`mod`, `//`, `//=`; [bip031_ranges.md](bip031_ranges.md)), adversarial soundness & `-crib` ([bip032_the-great-escape.md](bip032_the-great-escape.md), [bip041_crib-server.md](bip041_crib-server.md)), immutable `def` / mutable `var` bindings ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)), LOC ceilings ([bip036_compiler-simplification-and-god-class-splits.md](bip036_compiler-simplification-and-god-class-splits.md)), pattern matching & `in`/`not in` ([bip038_pattern-matching.md](bip038_pattern-matching.md)), `init` constructors ([bip040_constructors.md](bip040_constructors.md)), and scalar bounds ([bip047_scalar-bounds.md](bip047_scalar-bounds.md); plus upcoming [bip048_literally-optimization-guard.md](bip048_literally-optimization-guard.md)) |
| **Scope** | A first-class Babble interpreter written in **100% portable pure Babble** under `src/main/babble/babblebabble/`, featuring a hand-written lexer, JEP 378 string decoder, LL(1)/LL(2) recursive-descent + Pratt parser, static scope/placement/constructor/tail-call pre-pass, and tree-walking evaluator implementing Babble's full pure-Babble runtime semantics (`BIP002`–`BIP040`, plus `BIP048` if landed) while erasing static type and effect annotations at parse time (with an optional later phase `BIP035-P6` for a self-hosted Hierarchy 1 static type checker); wired into `BabbleScriptEngine` (`babble.mode=babblebabble`), `DifferentialTestCase`, `BatestTestCase`, and optionally `-crib` (`BIP041`) through a thin JVM host adapter in `org.babblelang.engine.impl` without touching `babble-runtime.jar`; culminating in byte-identical `examples/raytracer/assets/scene.ppm` (via `examples/raytracer/raytracer_ppm.ba`), meta-circular "`babblebabblebabble`" self-hosting, and zero-modification `BIP025` WebAssembly 3.0 playground compilation served via `-dev-server` |

---

## 1. Summary

Today, Babble executes scripts through three Java-hosted backends:

1. The reference tree-walking [`Interpreter`](../../src/main/java/org/babblelang/engine/impl/Interpreter.java) (1,905 lines) walking ANTLR4 parse trees (`babble.mode=interpret`).
2. The unified `HIR` JVM bytecode compiler (`babble.mode=compile`, `-O0`/`-O1`/`-O2`, and `babblec` AOT jars; `BIP039` retired the separate SSA `MIR` tier, `BIP042`/`RM015` added E-graph algebraic & pipeline rewrites, and `BIP047-I1`–`I5` added disjoint-interval `IntBounds` CVRP).
3. The WebAssembly 3.0 (`WasmGC`) AOT backend (`babblec -target wasm-js` / `wasm-bare`, `-O1` and `-O2`, `BIP025-I0`–`I5`, `RM018`, `BIP039`, `BIP047-I1`–`I5` Wasm BCE & inline `div_u`/`rem_u`), paired with `axiom wasm.<mod>.<name>` host imports and `Main -dev-server` (`org.babblelang.devserver`).

This proposal introduces **`babblebabble`** — a **first-class Babble interpreter backend written in Babble itself**, living under `src/main/babble/babblebabble/`:

* **100% portable pure-Babble core:** Zero `java.*` or `javax.*` imports anywhere in the core modules. `babblebabble` is built exclusively from Babble's Portable Core (`byte`..`string`, `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `range`, `record`, `class`, `interface`, `object`, `exception`, closures, `for`/`while`, `match`/`case`, `in`/`not in`, `//`/`//=`/`mod`, `try`/`catch`/`finally`/`throw`, `recurse`, `def`/`var`, `init`, modules, and pluggable `OutputSink` / `ModuleLoader` interfaces) — verified directly by `BIP025`'s `WasmPortabilityChecker`.
* **Full self-hosted pure-Babble pipeline:** Hand-written scanner + `BIP026-I1` string decoder, hand-written LL(1)/LL(2) recursive-descent + Pratt parser (zero ANTLR4), pre-evaluation scope / `def`-vs-`var` / `BIP040` declarative-body & `init` / `BIP038` `match` / `BIP024` self-tail-call pass, and tree-walking evaluator covering Babble's full pure-Babble runtime semantics (`BIP002`–`BIP040`, plus `BIP048` `literally (...)` / `forever (...)` once landed), erasing static type and effect annotations at parse time in `BIP035-P1`–`BIP035-P5` (with an optional self-hosted Hierarchy 1 static type checker in `BIP035-P6`).
* **First-class engine & test integration:** Loaded via [`ClassPathModuleSource`](../../src/main/java/org/babblelang/engine/ClassPathModuleSource.java) (or build-time AOT compilation, `BIP035-Q2`), bridged by a thin host adapter in `org.babblelang.engine.impl` (keeping `babble-runtime.jar` and [`RuntimeBoundaryTestCase`](../../src/test/java/org/babblelang/tests/RuntimeBoundaryTestCase.java) completely untouched), selectable via `-Dbabble.mode=babblebabble`, and differential-tested against `interpret`, `-O0`, `-O1`, `-O2`, `wasm-js -O1`, and `wasm-js -O2` in [`DifferentialTestCase`](../../src/test/java/org/babblelang/tests/DifferentialTestCase.java), [`BatestTestCase`](../../src/test/java/org/babblelang/tests/batest/BatestTestCase.java), and optionally `-crib` (`BIP041`, `BIP035-Q12`).
* **Three concrete self-hosting milestones:**
  1. **Portable corpus parity** across Babble's pure-Babble `.ba` examples (`examples/raytracer/`, 39 `.ba` files) and `.batest.md` specification suite (`223` files / `4,220` cases across `15` categories, excluding quarantined `jailbreaks/`, including `zoo/` from `BIP045-I1` and 12 `soundness/` suites from 15 `BIP032` red-team rounds).
  2. **Real-world program parity:** `babblebabble` (compiled at `-O2` on the JVM) interprets [`examples/raytracer/selftest.ba`](../../examples/raytracer/selftest.ba) and [`examples/raytracer/raytracer_ppm.ba`](../../examples/raytracer/raytracer_ppm.ba) (along with all pure-Babble `core/`, `core/geometry/`, `scenes/`, and `io/` modules) and renders byte-identical [`examples/raytracer/assets/scene.ppm`](../../examples/raytracer/assets/scene.ppm) (`1,021,368` bytes).
  3. **Meta-circular tower ("`babblebabblebabble`") & Wasm playground:** Compiled `babblebabble` interprets `babblebabble`'s own source code, which in turn interprets Babble programs and produces identical results — and the same unmodified core compiles via `babblec -target wasm-js` (`BIP025-I0`–`I5`, `-O1` and `-O2`) with a thin `axiom wasm.playground.*` adapter into a zero-backend browser/Node.js Babble REPL served locally by `Main -dev-server` (mirroring [`examples/raytracer/wasm_canvas.html`](../../examples/raytracer/wasm_canvas.html)).

---

## 2. Motivation & Strategic Synergies

Babble's flagship application ([`examples/raytracer/`](../../examples/raytracer/), which unified the earlier Argon and Fable ray tracers into a 39-module pure-Babble renderer with 5 scenes and JVM/PPM/Wasm adapters) is a numeric, tight-loop geometry and SDF-raymarching program. While it drove major language and compiler breakthroughs (`RM001`, `RM008`, `RM009`, `RM010`, `RM013`, `RM018`, `RM019`, `RM024`), it barely touches symbolic, allocation-rich, polymorphic workloads. Writing a Babble interpreter in Babble delivers five high-leverage benefits simultaneously:

1. **A symbolic systems stress test for Babble and its `-O1`/`-O2` & Wasm compilers:**
   An interpreter is the canonical *non-numeric* workload: recursive AST `type`-union / `interface` + `record` hierarchies, megamorphic `BIP038` `match` type-dispatch and jump tables (`TABLESWITCH`/`LOOKUPSWITCH`/Wasm `br_table`), `BIP040` `init` constructors (`ACC_FINAL` & WasmGC immutable fields), character-by-character scanning and `string` slicing (`BIP047-I1`–`I5` `IntBounds` CVRP & WebAssembly 3.0 array bounds-check elimination), `map`-heavy lexical environments, closures, `try`/`catch`/`finally` unwinding, dynamic overload resolution, `BIP042` E-graph pipeline rewrites, and multi-module graphs. Compiling `babblebabble` itself (~4,500–6,500 LOC across ~16 modules, each kept under `ArchitectureBoundaryTestCase`'s LOC ceiling) with `HirVerifier`, `CheckClassAdapter`, and `WasmVerifier` stress-tests Babble's entire compiler stack on real-world object-oriented and functional code.
2. **An independent executable specification and differential oracle:**
   Today, Babble's JVM and Wasm compilers are differential-tested against the Java `Interpreter` (including 15 `BIP032` adversarial red-team rounds and millisecond `-crib` trials), but all modes share ANTLR4, `StringLiterals`, `BlockScopes`, and `TypeChecker`. An independent interpreter written from scratch in Babble exposes hidden coupling to ANTLR4 CST quirks, implicit runtime coercions, and underspecified edge cases across `DifferentialTestCase`, `BatestTestCase`, and optionally `-crib`.
3. **Live pathfinder for `BIP015` (*Down with the ants*):**
   Following `BIP012` (`RM006`), `BIP031` (`RM019`), `BIP034`, `BIP038` (`RM024` + `in`/`not in`), and `BIP040`, [`Babble.g4`](../../src/main/antlr4/org/babblelang/parser/Babble.g4) is a 382-line, zero-predicate LL(1)/LL(2) grammar parsed in pure `PredictionMode.SLL`. Implementing a hand-written lexer + recursive-descent + Pratt parser in `babblebabble` directly exercises `BIP015` Option 6 against every `.ba` and `.batest.md` file in the repository, validating exact newline rules, LL(2) lookahead points, and REPL `classify` behavior before committing the Java front end to a migration.
4. **An immediate zero-backend browser Babble REPL via `BIP025` (`RM018`) & `-dev-server`:**
   `BIP025-I0`–`I5` (`RM018`) and `Main -dev-server` (`org.babblelang.devserver`) have already proven the full browser pipeline in [`examples/raytracer/io/wasm/canvas.ba`](../../examples/raytracer/io/wasm/canvas.ba) + [`examples/raytracer/wasm_canvas.html`](../../examples/raytracer/wasm_canvas.html). Because `babblebabble`'s core obeys `BIP025-D6` and `BIP025-D12`'s strict Portable Core boundary (zero `java.*` imports, pluggable `OutputSink` and `ModuleLoader`), compiling `src/main/babble/babblebabble/` with `babblec -target wasm-js` (plus a ~25-line `wasm_playground.ba` declaring `axiom wasm.playground.*`) immediately produces an interactive in-browser Babble interpreter and teaching playground with zero JVM and zero backend server — directly serving Babble's founding teaching objective ([`README.md`](../../README.md)).
5. **Language ergonomics dogfooding:**
   Just as writing the ray tracer produced the *lessons from the ray tracer* checklist (and directly motivated `BIP013`, `BIP016`, `BIP017`, `BIP034`, and `BIP040`), building and maintaining `babblebabble` inside the main repository dogfoods Babble's newest ergonomic features daily — `BIP038` exhaustive `match` over union `type` ADTs and `record` destructuring, `BIP040` `init` constructors with local temporaries, `BIP031` ranges, `BIP034` `def`/`var` hygiene, `BIP016`/`BIP017` effects, and collection/string APIs.

---

## 3. High-Level Architecture & Module Layout

### 3.1 Layered Pipeline

`babblebabble` enforces a strict separation between its **100% portable pure-Babble core** (`src/main/babble/babblebabble/`) and thin **host adapters** (JVM `BabbleScriptEngine` bridge, JVM CLI runner, and `BIP025` Wasm-JS browser/Node.js host):

```mermaid
flowchart TD
    subgraph Host["Host Integration Layer (Thin Adapters)"]
        JVM["org.babblelang.engine.impl: BabbleBabbleHost / BabbleBabbleScript (Mode.BABBLEBABBLE + optional -crib)"]
        CLI["src/main/babble/babblebabble/jvm_cli.ba (file I/O + args + STDOUT)"]
        WASM["src/main/babble/babblebabble/wasm_playground.ba (axiom wasm.playground.* -> babblec -target wasm-js + -dev-server)"]
    end

    subgraph Core["Portable Pure-Babble Core: src/main/babble/babblebabble/ (ZERO java.* imports)"]
        API["api.ba: Engine, Session, OutputSink, ModuleLoader, EvalResult"]
        LEX["lexer.ba + strings.ba + token.ba: Scanner & JEP 378 String Decoder"]
        PARSE["parser.ba + ast.ba: LL(1)/LL(2) Recursive-Descent + Pratt Parser (incl. match, in, range, init)"]
        SCOPE["scopes.ba: Hoisted Defs/Vars, Declarative Bodies & init/this(...), Match Scopes, Self-Tail-Call Marks"]
        EVAL["eval.ba + session.ba: Tree-Walking Evaluator, Match Engine, Tail-Call Loop, Try/Finally, Modules"]
        RT["values.ba + env.ba + operators.ba + objects.ba + collections.ba + builtins.ba"]
    end

    JVM --> API
    CLI --> API
    WASM --> API
    API --> LEX
    LEX --> PARSE
    PARSE --> SCOPE
    SCOPE --> EVAL
    EVAL --> RT
```

### 3.2 Module Inventory (`src/main/babble/babblebabble/`)

Every module is a focused, pure-by-default (`BIP016`), `def`/`var`-hygienic (`BIP034`), `init`-clean (`BIP040`) Babble module kept well below the `1,250`-line soft limit (`ArchitectureBoundaryTestCase` enforces a `2,000`-line hard limit on `*.ba` under `src/main`, planned `<= 1,500` in `BIP036-P9`) and formatted under `FormatterTestCase`:

| Module | Role | Key Exported Abstractions | Portable Core Only? |
|---|---|---|---|
| `token.ba` | Lexer token kinds & source locations | `TokenKind` integer constants, `Span(line, col, start, end)`, `Token(kind, text, line, col, start, end)` | Yes (`WASM_BARE`-clean) |
| `strings.ba` | Exact port of [`StringLiterals.java`](../../src/main/java/org/babblelang/parser/StringLiterals.java) (`BIP026-I1`) | `decodeString`, `decodeRaw`, `decodeMultiline`, `decodeChar`, `validateUnterminated`, `StringBuf` | Yes (`WASM_BARE`-clean) |
| `lexer.ba` | Hand-written scanner for all [`Babble.g4`](../../src/main/antlr4/org/babblelang/parser/Babble.g4) tokens | `Lexer`, `lex(source)`, `LexError`, significant `NL`, `;;` / `;;( ... ;;)` comments, REPL `classify` token probe | Yes (`WASM_BARE`-clean) |
| `ast.ba` | Immutable AST node hierarchy | `Expr`, `PatternAst`, `CaseClauseAst`, `ElseClauseAst`, `InitClauseAst`, `TypeAst`, `ParamAst`, `ClassParamAst`, `CatchAst`, `CallArgAst`, ~48 `record` node variants | Yes (`WASM_BARE`-clean) |
| `parser.ba` | Hand-written LL(1)/LL(2) recursive-descent + Pratt parser | `Parser`, `parseFile(source)`, `ParseError(message, line, col, atEnd)` | Yes (`WASM_BARE`-clean) |
| `scopes.ba` | Pre-evaluation structural, `def`/`var`, `init`, `match` & tail-call analysis | `ScopeInfo`, `ClassMeta`, `InitMeta`, `InterfaceMeta`, hoisted per-block `def`/`var` decls, declarative class/record/object body & `this(...)` delegation validation, `match` binding & OR-pattern checks, `BIP024` self-tail-call sites | Yes (`WASM_BARE`-clean) |
| `values.ba` | Guest runtime value model | `Val` ADT (`type` union or `interface`, `BIP035-Q4`) + `record`/`class` variants for all 9 scalars, `null`, closures, classes, interfaces, instances, arrays, ranges (`RangeVal`), collections, modules, exceptions | Yes (`WASM_BARE`-clean) |
| `env.ba` | Lexical environments & TDZ slots | `Slot(name, value, isSet, isFinal)`, `Env` lexical chain (`declare`, `set`, `assign`, `lookup`, `child`) | Yes (`WASM_BARE`-clean) |
| `operators.ba` | Exact operator, equality, truthiness, membership & conversion semantics | 6-tier JLS numeric promotion, `/` float/double, floored `//`/`//=`/`mod`, `lo..hi`/`lo..<hi`, `in`/`not in`, cross-numeric `==` & `hashVal`, `Truth`, `same`, `classof`, `byte`..`string` conversions, dynamic `is`/`as`, null-safe relational/range pattern matching | Yes (`WASM_BARE`-clean) |
| `objects.ba` | Guest object model, `init` constructors, destructuring & overload dispatch | `ClassVal`, `InterfaceVal`, `InstanceVal`, `BoundMethodVal`, `OverloadVal`, `BIP040` `init` overload & `this(...)` delegation engine, `super(I)` resolution, `record` equality/`toString`/destructuring, `BIP021` argument binder | Yes (`WASM_BARE`-clean) |
| `collections.ba` | Guest arrays, ranges, core collections, `string` methods & iterators | `ArrayVal` (reified `set` check, deep equality/format, rest-slicing), `RangeVal` (`int`/`long`/`char`/`double`/comparable, `.step`, `.reversed`, `.contains`), `list`/`set`/`sortedset`/`map`/`sortedmap`/`entry` factories (`from:`, `capacity:`, `comparator:`, `.of(...)`, rest-slicing), portable `string` methods, `for` iteration protocol | Yes (`WASM_BARE`-clean) |
| `builtins.ba` | Guest implicit bindings & prelude functions | `print`/`println`/`affiche`/`afficherc` (`to:`), `assert`/`suppose`, `same`, `classof`, `move`/`freeze`/`discard`, `import`/`importe`, `STDOUT`, `exception`, conversions | Yes (`WASM_BARE`-clean) |
| `eval.ba` | Tree-walking evaluator, `match`, control flow & modules | `Evaluator`, `BIP038` `match` engine, self-tail-call trampoline, `try`/`catch`/`finally`/`throw` unwinding, cyclic-safe module loader, error line tracking | Yes (`WASM_BARE`-clean) |
| `session.ba` | Nested REPL sessions & input classification (`BIP004`) | `Session` (`eval(source, name)`), `classify(source)` -> `EMPTY` / `INCOMPLETE` / `COMPLETE` | Yes (`WASM_BARE`-clean) |
| `api.ba` | Public portable facade (single entry point for hosts & meta-circular runs) | `OutputSink`, `BufferSink`, `ModuleLoader`, `MapModuleLoader`, `EvalResult`, `Engine`, `run(...)` | Yes (`WASM_BARE`-clean) |
| `jvm_cli.ba` | Thin JVM command-line file runner (not imported by `api.ba`) | Reads files via `java.nio.file.Files`, wires `STDOUT` + `args`, runs scripts via `api.Engine` | Thin JVM wrapper |
| `wasm_playground.ba` | Thin Wasm-JS browser/Node.js adapter (not imported by `api.ba`) | Declares `axiom wasm.playground.*` (mirroring `examples/raytracer/io/wasm/canvas.ba`), bridges JS editor/console to `api.Session` | Thin Wasm-JS wrapper |

### 3.3 Architectural & Repository Boundaries

* **Zero `java.*` core invariant (`WASM_BARE`-clean):** Verified both statically (zero `java.` / `javax.` references outside `jvm_cli.ba` and zero `axiom wasm.*` outside `wasm_playground.ba`) and directly via `BIP025`'s `WasmPortabilityChecker` (`CompilationTarget.WASM_BARE` on `api.ba` and every module it imports; `CompilationTarget.WASM_JS` on `wasm_playground.ba`, `BIP035-Q10`).
* **Grammar, formatter & size-ceiling enforcement:** [`ParserGrammarTestCase`](../../src/test/java/org/babblelang/tests/ParserGrammarTestCase.java) and [`FormatterTestCase`](../../src/test/java/org/babblelang/tests/FormatterTestCase.java) are extended to scan `src/main/babble/` alongside `examples/` and `src/test/batest/`, ensuring every `babblebabble` module parses in pure `PredictionMode.SLL` and stays formatter-clean (`-format -check`). [`ArchitectureBoundaryTestCase`](../../src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) already includes `.ba` in `SOURCE_EXTENSIONS` with `GRANDFATHERED_CEILINGS = Map.of()`, so every module under `src/main/babble/` is automatically subject to the repository-wide physical LOC ceiling (`2,000` hard / `1,250` soft, planned `<= 1,500` in `BIP036-P9`).
* **Runtime boundary untouched:** `babble-runtime.jar` (`org.babblelang.runtime/**` and `org.babblelang.engine.impl.natives/**`) never depends on `babblebabble` or its host adapter; [`RuntimeBoundaryTestCase`](../../src/test/java/org/babblelang/tests/RuntimeBoundaryTestCase.java) and [`ArchitectureBoundaryTestCase`](../../src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) remain 100% green.

---

## 4. Hand-Written Lexer, String Decoder & LL(1)/LL(2) Pratt Parser

### 4.1 Lexer & `BIP026-I1` String Decoder (`token.ba`, `strings.ba`, `lexer.ba`)

`Babble.g4` (382 lines) has **zero `@lexer::members`** and **zero lexer modes**, making a hand-written scanner direct and small (~450–550 lines):

* **Comments & whitespace:** `[ \t]+` skipped; `\r?\n` emitted as `NL`; `;;` line comments skipped to end of line (`COMMENT: ';;' (~[(\r\n] ~[\r\n]*)?`); `;;( ... ;;)` multiline comments skipped with the exact non-greedy `.*?` rule from `Babble.g4` line 379.
* **Numbers:** Distinguishes `INT`, `LONG_LIT` (`[0-9]+[lL]`), `FLOAT_LIT` (`...f`/`F`), and `DOUBLE_LIT` (`[0-9]+.[0-9]+`, exponents `[eE][+-]?[0-9]+`, or `[dD]` suffix), requiring a leading digit before `.` so `.foo` on a new line lexes as `DOT` + `ID` and `1..10` lexes as `INT`, `RANGE`, `INT` (never `1.` + `.10`).
* **Operators & multi-character punctuation:** Longest-match scanning covering `//=`, `//`, `/=`, `/`, `?...` (`Q_ELLIPSIS`), `...` (`ELLIPSIS`), `..<` (`RANGE_EXCL`), `..` (`RANGE`), `?.` (`SAFE_DOT`), `.`, `->`, `!=`, `<>`, `==`, `<=`, `>=`, `+=`, `-=`, `*=`, `=`, `|`, `&`, `?`, `!`, `:`, `;`, `,`, `(`, `)`.
* **Strings & chars (`strings.ba`):** Mirrors [`StringLiterals.java`](../../src/main/java/org/babblelang/parser/StringLiterals.java) (447 lines) line-for-line in pure Babble:
  * Single-line `"..."` (`\b`, `\t`, `\n`, `\f`, `\r`, `\"`, `\'`, `\\`, `\0`, `\uXXXX`, rejecting raw newlines).
  * Raw single-line `r"..."` (literal backslashes, no newlines; `r` followed by anything other than `"` or `"""` lexes as `ID`).
  * JEP 378 `"""..."""` and `r"""..."""`: mandatory `[ \t]*\r?\n` after opening delimiter, common-prefix dedenting anchored on the closing `"""`, mixed leading tab/space rejection (`mixed tabs and spaces in multiline string indentation`), uniform trailing horizontal whitespace stripping, `\s`, and `\<newline>` line continuation.
  * Unterminated multiline string validation producing `atEnd = true` when the prefix typed so far is valid — feeding `session.ba`'s `classify(source)` directly (`BIP026-D3`).
* **Keywords:** Single static `map of (string, int)` matching `Babble.g4` lines 299–376 verbatim: `if`, `match`, `case`, `then`, `else`, `def`, `var`, `return`, `forever`, `break`, `continue`, `try`, `catch`, `finally`, `throw`, `while`, `for`, `in`, `mod`, `and`, `or`, `null`, `not`, `true`, `false`, `recurse`, `object`, `class`, `record`, `init`, `type`, `interface`, `implements`, `extends`, `is`, `as`, `this`, `super`, `private`, `static`, `export`, `fn`, `overload`, `of`, `calling`, `axiom`, `pure`, `volatile`, `io`, `mut`, `shared`, `unique`, `frozen`, `nothrow`, `idempotent`, `commutative`, `associative`, `monotone`, `injective`, and all core type keywords (`byte`, `short`, `int`, `long`, `float`, `double`, `bool`, `char`, `string`, `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`, `array`, `range`, `exception`, `any`, `void`) — plus `literally` once `BIP048` lands. Notice `Babble.g4`'s contextual rules: `memberName` permits `match`, `case`, `mod`, `init`, `var`, `in`, `range`, core type keywords, effect modifiers, etc. after `.` / `?.` and in named arguments, and `defExpression` explicitly permits `name=(ID | MOD)`.
* **Portable scanning speed (`BIP025` + `BIP047-I1`–`I5`):** `WasmPortabilityChecker.PORTABLE_STRING_METHODS` supports `charAt`, `substring`, `indexOf`, `lastIndexOf`, `startsWith`, `endsWith`, `toCharArray`, `repeat`, `split`, etc. Scanning via `source.toCharArray()` (an `array of char`) or `source.charAt(i)` with bounded index checks directly triggers `BIP047-I1`–`I5`'s WebAssembly 3.0 bounds-check elimination at `-O2`!

### 4.2 AST Representation (`ast.ba`)

Now that **`BIP038` pattern matching (`RM024`)** and **`BIP040` `init` constructors** have landed, `babblebabble` no longer has to rely on ad-hoc integer `tag()` switches or cascading `if ... is ...` chains. AST nodes (`Expr`, `PatternAst`, `TypeAst`) can be modeled directly as **immutable `record`s grouped into union `type` ADTs** (or implementing a lightweight `interface Expr` when shared `line()`/`col()`/`start()`/`end()` accessors are desired — see `BIP035-Q4`), dispatched with **`BIP038` `match` and positional/named `record` destructuring**:

```babble
export def Span = record (line: int, col: int, start: int, end: int) ()

export def IntLit = record (value: int, span: Span) ()
export def BinaryExpr = record (op: string, left: Expr, right: Expr, span: Span) ()
export def InExpr = record (left: Expr, right: Expr, negated: bool, span: Span) ()
export def RangeExpr = record (lo: Expr, hi: Expr, inclusive: bool, span: Span) ()
export def MatchExpr = record (
    scrutinee: Expr,
    cases: list of CaseClauseAst,
    elseName: string?,
    elseBlock: BlockExpr?,
    span: Span
) ()
export def InitClauseAst = record (
    isPrivate: bool,
    params: (list of ParamAst)?,
    body: BlockExpr,
    span: Span
) ()

;; Closed union ADT (BIP023 + BIP038): every `match` over Expr gets compile-time
;; Maranget exhaustiveness checking with zero boilerplate `else` arms!
export def Expr = type IntLit | BinaryExpr | InExpr | RangeExpr | MatchExpr | ...
```

Key design wins:
* **Zero-allocation error slicing:** Storing `Span(line, col, start, end)` on AST nodes lets `babblebabble` slice exact source texts (`source.substring(span.start, span.end)`) only on error paths (`Not a number: x`, `CallSite` argument texts) with **zero allocation on the happy path**.
* **Exhaustive AST passes via `BIP038`:** When `Expr`, `PatternAst`, and `TypeAst` are union `type` ADTs, adding a new language construct (for example `LiterallyExpr` when `BIP048` lands) causes Babble's compiler to flag every unhandled `match` across `scopes.ba`, `eval.ba`, and future `typechecker.ba` at compile time.
* **Structured `PatternAst` (`BIP038`):** Captures `BindingPattern`, `TypeOrDestructurePattern` (with positional/named `PatternArgAst` and optional trailing `RestPatternAst`), `RelationalPattern`, `MembershipPattern`, `ValuePattern`, and `OrPattern`.
* **Structured `TypeAst`:** Captures `SimpleTypeAst`, `NullableTypeAst`, `NonNullTypeAst`, `UnionTypeAst`, `IntersectionTypeAst`, `FnTypeAst`, `OverloadTypeAst`, `NullTypeAst`, `FrozenTypeAst` (and leaves a clean hook for `BIP047-P6` bounded scalar refinements like `int(> 0, != 5)` if Layer 2 lands) so that:
  1. Runtime `is T`, `as T`, `match` `is T(...)` / `def x: T(...)`, `catch e: A | B`, `(array of T)(n)`, and `class ... implements I` / `interface extends I` have exact structured type descriptors.
  2. Annotation-directed numeric widening (e.g., `def x: double = 1`, `BIP035-Q7`) has access to declared scalar annotations.
  3. Optional Phase `BIP035-P6` (self-hosted Hierarchy 1 static type checker) consumes the exact same `ast.ba` without re-parsing.
* **Clean stateful internals via `BIP040`:** `Lexer`, `Parser`, `Evaluator`, and `Session` use `BIP040` `init` clauses so construction-time temporaries stay local and all immutable fields earn JVM `ACC_FINAL` and WasmGC immutable `(field T)`.

### 4.3 LL(1)/LL(2) Recursive-Descent & Pratt Parser (`parser.ba`)

Because `Babble.g4` is predicate-free LL(1)/LL(2), the parser is a textbook recursive-descent parser for declarations/control flow/patterns paired with a 14-level Pratt loop matching `Babble.g4` lines 80–127 exactly:

| Precedence (low → high) | Operators / Forms | Associativity | Newline Rule |
|---|---|---|---|
| 1 (prefix) | `return e`, `forever e` *(moves to primary `forever (...)` block when `BIP048-D10` lands)*, `break [e]`, `continue`, `throw e` | Prefix | `NL` terminates bare `break` |
| 2 | `=`, `+=`, `-=`, `*=`, `/=`, `//=` (`BIP031`) | Right | `NL*` allowed after operator |
| 3 | `or` | Left | `NL*` allowed after `or` |
| 4 | `and` | Left | `NL*` allowed after `and` |
| 5 (prefix) | `not e` | Prefix | No `NL` before operand required |
| 6 | `<`, `<=`, `==`, `!=`, `<>`, `>=`, `>` | Left | `NL*` allowed after operator |
| 7 | `e in c`, `e not in c` (`BIP038`) | Left | `NL*` allowed after `in` |
| 8 | `e is Type` | Postfix/Type | `NL*` allowed after `is` |
| 9 | `+`, `-` | Left | `NL*` allowed after operator |
| 10 | `*`, `/`, `//`, `mod` (`BIP031`) | Left | `NL*` allowed after operator |
| 11 | `lo..hi`, `lo..<hi` (`BIP031`) | Left | `NL*` allowed after `..`/`..<` |
| 12 | `e as Type` | Postfix/Type | `NL*` allowed after `as` |
| 13 (prefix) | `-e` (unary minus; folds `-2147483648` to `int` literal) | Prefix | **Never** crosses a preceding `NL` from a previous expr |
| 14 (postfix) | `.m`, `?.m`, `!`, `of TypeArgs`, `(CallArgs)` | Left | `NL*` allowed **before** `.`/`?.`; **never** before `(` |

Primary block/control-flow forms parsed in prefix position include `if ... then (...) [else ...]`, `match <expr> (case ...)+ [else [def x then] (...)]`, `while ... then (...)`, `for x [: T] in ... then (...)`, `try (...) (catch ...)* [finally (...)]`, `class`/`record`/`interface`/`object`, `init`, `fn`, `overload (...)`, `axiom`, `type`, and (when `BIP048` lands) `literally (...)` and `forever (...)`.

The LL(2) lookahead sites in `Babble.g4` are small and explicit:
1. Named call arguments: `isMemberName(peek(0)) and peek(1) == COLON` (before `...` spread or expression).
2. Named record destructuring pattern arguments (`BIP038`): `isMemberName(peek(0)) and peek(1) == COLON` inside `patternArgs`.
3. Infix `not in` (`BIP038`): `peek(0) == NOT and peek(1) == IN` in infix position (distinct from prefix `not e`).
4. Optional parameter names in function types: `peek(0) == ID and peek(1) == COLON`.
5. `if ... then (...) else if ...` vs. `else (...)`, and `match ... else def name then (...)` vs. `else (...)` (after skipping `NL*`).
6. Declaration prefixes: `export` / `private` followed by `def` / `var` / `init` / `axiom`.
7. `init [effects] (fnParameters) -> (...)` vs. `init [effects] (...)` (`BIP040`; disambiguated cleanly by `->` after the parenthesized group when checking parameterless vs. parameterized `init`, or by peeking for `fnParam` vs. statement).
8. `super(Qualifier)` vs. bare `super`.

---

## 5. Pre-Evaluation Static Pass (`scopes.ba`)

Before evaluating a file or REPL input, `scopes.ba` runs a single fast AST walk mirroring the runtime-relevant parts of Java's `BlockScopes`, `TypeChecks`, `FieldInitAnalysis`, and `TailCalls` (without full static type/effect inference):

1. **Per-block hoisted `def` / `var` declarations (`BIP034`) & `match` scopes (`BIP038`):**
   * Collects every `def` (`isFinal = true`) and `var` (`isFinal = false`) declared directly inside each file, function, `init` clause, `if` branch, `match` arm/else block, `while`/`for` body, `try`/`catch`/`finally` block, and block expression. At runtime, entering a block pre-declares those slots as *unset*, reproducing Babble's exact TDZ error (`Name used before definition: <name>`) and immutability diagnostics (`Cannot assign to def: <name>`, `Cannot assign to parameter: <name>`, `Cannot assign to def member: <name>`).
   * Collects pattern-bound `def` names per `match` `case` arm (in scope across the arm's optional `if` guard and body, always immutable) and `else def x then (...)` bindings.
2. **Placement, `def`/`var`, `BIP038` pattern & `BIP040` constructor structural validation:**
   * `return` outside a function (and `return <expr>` inside `init`), `break`/`continue` outside `while`/`for`, `this`/`super` outside class/object/interface, `export` outside file top level.
   * `return`/`break`/`continue` escaping a `finally` block (`BIP028-D6`).
   * `BIP034` rules: mandatory `= expr` on block/top-level `def`/`var` (`Declaration requires an initializer: <name>`), no `export var` (`Cannot export a var: <name>`), `def`-only interfaces (`Interface members cannot be var: <name>`), `private var`-only statics (`Public static members cannot be var: <name>`), `var` forbidden in `record`s (`Value class members cannot be var: <name>`), `var f = fn ...` as a mutable field rather than a method, and local-only `fn (var ...)` parameters.
   * **`BIP040` declarative bodies & `init` rules:** `class`, `record`, and `object` bodies are declarative — only field declarations (which *may* omit `= expr` when assigned in `init`), method `def`s, and `init` clauses are permitted (stray statements outside `init` are rejected); `init` is forbidden outside `class`/`record`/`object` (e.g., in `interface`, `static`, or top-level); at most one parameterless `init (...)`; parameterized `init (params) -> (...)` is forbidden on `object`; secondary `init` clauses on a `record` must delegate to `this(...)`; `this(...)` delegation must occur on all paths or none, never cycle, never appear in a primary `init (...)`, and pre-delegation statements may not reference `this`.
   * **`BIP038` pattern rules:** no `def` bindings inside OR-patterns (`p1 | p2`), no duplicate binding names in a single pattern, `...` / `...def rest` allowed only as the final element of `is list(...)` or `is array(...)`.
   * `private` only inside class/object/static bodies; duplicate parameter/member names.
3. **Class, constructor & interface shapes:** Builds `ClassMeta` / `InterfaceMeta` tables (primary header parameters & `keywordOnlyStart`, header `def`/`var` fields, declarative body fields with `hasInlineInit`/`private`/`mutable` flags, methods vs. fields, `constructors: list of InitMeta` for primary + overloaded `init` clauses with `private` and delegation flags, static members, `isRecord`, `isObject`).
4. **Self-tail-call detection (`BIP024`):** Identifies tail-position calls within each `FnExpr` — including `if`/`else` and `BIP038` `match` arm/`else` tails — targeting `recurse(...)`, the function's own `def`, or `this.m(...)` inside method `m` (never inside `try`/`finally` where cleanup must run), marking those `CallExpr` nodes so `eval.ba` executes them via a constant-stack `while` trampoline.

---

## 6. Runtime Value Model, Semantics & Evaluator

### 6.1 Guest Value Model (`values.ba`)

Under the recommended tagged representation (`BIP035-Q4`), every guest value belongs to the `Val` hierarchy (either a closed `BIP038` union `type Val = type ...` or `interface Val` with `record` variants):

| Guest Category | Babble Representation | Notes |
|---|---|---|
| Scalars (`byte`..`char`, `string`) | `ByteVal(v: byte)`, `ShortVal(v: short)`, `IntVal(v: int)`, `LongVal(v: long)`, `FloatVal(v: float)`, `DoubleVal(v: double)`, `BoolVal(v: bool)`, `CharVal(v: char)`, `StrVal(v: string)` | Exact 9-scalar fidelity (`byte(1)` vs `int(1)` vs `long(1)` vs `float(1)` vs `double(1)`); singleton `TRUE_VAL`, `FALSE_VAL` |
| `null` | Singleton `NULL_VAL` | Avoids conflating guest `null` with host `Val?` sentinel (`UNSET` / `MISSING`) |
| Functions & Overloads | `FnVal(ast, closureEnv, ownerClass, selfName)`, `BoundMethodVal(receiver, fn)`, `OverloadVal(alts)`, `NativeVal(name, handler)` | Captures lexical `Env` by reference; supports `recurse` binding and `BIP024` tail trampoline |
| Object Model (`BIP002`, `BIP040`) | `ClassVal(meta, closureEnv, interfaces, constructors, staticSlots)`, `InterfaceVal(meta, supers, defaults, staticSlots)`, `InstanceVal(cls, slots, definedFlags)` | `record` equality/hashing/`toString`/destructuring in `objects.ba`; `BIP040` `init` overloads & `this(...)` delegation; `Member used before definition` and single-assignment `def` checks via `definedFlags` |
| Arrays, Ranges & Collections (`BIP011`, `BIP020`, `BIP031`) | `ArrayVal(elemType, items: list of Val)`, `RangeVal` (`IntRangeVal`, `LongRangeVal`, `CharRangeVal`, `DoubleRangeVal`, `ComparableRangeVal`), `ListVal`, `SetVal`, `SortedSetVal`, `MapVal`, `SortedMapVal`, `EntryVal` | Backed directly by host Portable Core types; reified element checks on `ArrayVal.set`; deep content equality and `[a, b]` formatting; full `BIP031` range progression & `.contains()` semantics |
| Modules & Exceptions | `ModuleVal(key, exports: map of (string, Slot))`, `ExceptionVal(message, suppressed: list of Val)`, `OutputSinkVal(sink)` | `ModuleVal` is read-only (`Cannot assign to an export: ...`); guest `throw` accepts either `ExceptionVal` or any nominal `InstanceVal` (`BIP028-D2`) |

### 6.2 Operators, Equality, Ranges, Membership & Dynamic Type Checks (`operators.ba`)

`operators.ba` reproduces Babble's exact runtime contracts from [`Operators.java`](../../src/main/java/org/babblelang/runtime/Operators.java), [`Truth.java`](../../src/main/java/org/babblelang/runtime/Truth.java), [`Values.java`](../../src/main/java/org/babblelang/runtime/Values.java), [`Range.java`](../../src/main/java/org/babblelang/runtime/Range.java), [`MatchSupport.java`](../../src/main/java/org/babblelang/runtime/MatchSupport.java), and [`ConvertFunction.java`](../../src/main/java/org/babblelang/engine/impl/natives/ConvertFunction.java):

* **Operator methods first:** If the left operand of `+`, `-`, `*`, `/`, `//`, `mod` (or operand of unary `-`) is an `InstanceVal`, dispatch to its public `plus`/`minus`/`times`/`div`/`floorDiv`/`mod`/`neg` method (failing with `No such member: <method>` if absent).
* **String concatenation:** `StrVal + x` concatenates `formatVal(x)` (calling guest `toString()` on `InstanceVal`, `[...]` on `ArrayVal`, `"null"` on `NULL_VAL`).
* **6-tier JLS numeric promotion:**
  * `+`, `-`, `*`: `{byte, short, int} × {byte, short, int} -> int` (32-bit wrap-around); else with `long -> long` (64-bit wrap-around); else with `float -> float`; else `double`.
  * `/`: `float` if at least one operand is `float` and neither is `double` or `long`; otherwise `double` (IEEE-754 infinity / `NaN`, never divide-by-zero error).
  * `//` & `mod` (`BIP031`): integral-only floored division and floored remainder (`{byte, short, int} -> int`, with `long -> long`; rejects floating-point/non-integer operands; throws on division by zero).
  * Unary `-`: sub-`int` -> `int`, `long` -> `long`, `float` -> `float`, `double` -> `double`.
* **Ranges (`lo..hi`, `lo..<hi`, `BIP031`):** Rejects null bounds (`Range bound cannot be null`), builds `IntRangeVal` / `LongRangeVal` / `CharRangeVal` / `DoubleRangeVal` / `ComparableRangeVal`, validates `.step(k)` strictly positive (`Range step must be positive: <k>`), and implements `.start()`, `.end()`, `.inclusive()`, `.isEmpty()`, `.contains(x)` (covariant: returns `false` for mismatched types), `.reversed()`, overflow-safe `lastIntElement`/stepped iteration, and structural equality/`toString`.
* **Membership (`x in c` / `x not in c`, `BIP038`):** Mirrors `MatchSupport.inContainer` — `RangeVal` (`.contains`), `ListVal`/`SetVal`/`SortedSetVal` (`.contains`), `MapVal`/`SortedMapVal` (`.containsKey`), `ArrayVal` (element equality), `NULL_VAL` container returns `false`, and any other container throws `Cannot test membership with 'in' on <type>`.
* **Equality & hashing:** Cross-numeric equality (`1 == 1.0`, `1L == 1.0`, `-0.0 == 0.0`, `NaN != NaN`), `char` strictly non-numeric (`'a' != 97`), structural equality for `record`s, `range`s, and `array`s, reference identity for regular `class`/`object` instances (unless custom `equals`), and consistent `hashVal` so `record`s and numeric keys work in guest `set`/`map`.
* **Compound assignment (`+=`, `-=`, `*=`, `/=`, `//=`):** Evaluates target receiver exactly once, reads current value before evaluating RHS, applies the operator, and stores back.
* **Dynamic `is` & `as`:** Evaluates `TypeAst` against `Val` — covering all 9 scalars, `null`, `any`, `list`..`entry`, `array of T` (reified element type), `range of T` (covariant element check), `exception`, nominal `ClassVal` / `InterfaceVal` (transitively over `implements`/`extends`), unions `A | B`, intersections `A & B`, and nullables `T?` (plus a clean extension point for `BIP047-P6` bounded scalar types `int(> 0, != 5)` when Layer 2 lands).
* **Conversions (`byte(x)`..`string(x)`):** Exact range checking, truncation toward zero on `double`/`float` -> integral, string parsing with whitespace stripping, and `Out of the <T> range: ...` / `Not a <T>: ...` diagnostics.

### 6.3 Evaluator, Pattern Matching, Constructors, Tail Calls, Exceptions & Modules (`eval.ba`, `objects.ba`, `builtins.ba`, `session.ba`)

* **Lexical scoping (`env.ba`):** Every block with declarations pushes a child `Env` pre-populated with unset `Slot`s. Loops (`while`, `for`) push a fresh `Env` per iteration so closures created in different iterations capture distinct slots.
* **Argument binding & `BIP040` `init` constructors (`objects.ba`):**
  * Mirrors [`Arguments.java`](../../src/main/java/org/babblelang/runtime/Arguments.java) — positional arguments, C#-rule named arguments (`foo(b: 2, a: 1)`), keyword-only separator `...`, default parameter expressions evaluated lazily in the callee's scope, variadic rest parameters `xs: T...` packed into iterable views, and `...expr` spread arguments (`BIP021`).
  * Construction resolves across the class's closed `init` overload set (enforcing `private init` access outside the class/its static block), runs pre-delegation local statements before `this(...)` without exposing `this`, executes primary header bindings + inline body field initializers + parameterless `init (...)` in source order, enforces single-assignment on `def` fields, and verifies all fields are initialized before construction completes.
* **Pattern matching (`BIP038`, `eval.ba`):** Evaluates the scrutinee once, tests `case` arms top-to-bottom across wildcard `_`, value expressions, allocation-free bare range patterns (null-safe), null-safe relational patterns (`<`, `<=`, `>`, `>=`, `==`, `!=`), `in container` membership patterns, `is T` / `def x: T` type patterns, positional/named/partial `record` destructuring, `is list(...)` / `is array(...)` sequence destructuring with trailing `...` / `...def tail` fresh rest slices, and binding-free OR-patterns `p1 | p2`. Binds arm `def`s in a child `Env` spanning the optional `if` guard and arm body; evaluates `else [def x then] (...)` if no arm matches, or raises `No matching case: <value>` (`MatchSupport.noMatchingCase`).
* **Self-tail-call trampoline (`BIP024`):** Inside `callFunction(fn, receiver, args, names)`, the body runs inside a `while true` loop. When a marked self-tail-call executes (including inside `if`/`else` and `match` arms), it evaluates its arguments and returns a `TailCallBounce(args, names)` (without growing the host JVM/Wasm stack); the loop rebinds the parameter frame and continues in $O(1)$ stack space.
* **Exception handling (`BIP028`):** `try`/`catch`/`finally`/`throw` tracks active guest exceptions with source line numbers, runs `finally` unconditionally across normal completion, `return`, `break`, `continue`, and `throw` (appending secondary throws via suppressed exception lists), matches `catch` clauses against `TypeAst` (untyped `catch` matches any non-internal guest throw), and never allows user `catch` to intercept `return`/`break`/`continue`.
* **Optimization guard (`BIP048`, when landed):** `literally ( ... )` and `forever ( ... )` evaluate their inner block directly with zero extra runtime semantics.
* **Modules (`BIP005`) & Sessions (`BIP004`):**
  * `Engine` maintains a per-eval `map of (string, ModuleVal)` keyed by `ModuleLoader.resolve(name, fromKey)`. A module's `ModuleVal` (backed by its live root `Env` export slots) is registered **before** its body runs so circular imports work identically to the Java runtime.
  * `Session` chains nested `Env` frames per input and preserves one loaded-module cache for the lifetime of the session, exposing `classify(source)` (`EMPTY` / `INCOMPLETE` / `COMPLETE`) using `lexer.ba` + `parser.ba`.

---

## 7. First-Class Host Engine, Build & Test-Suite Integration

### 7.1 Host Adapter & Engine Wiring

A thin Java host bridge in `org.babblelang.engine.impl` connects `BabbleScriptEngine` to the pure-Babble `api.ba` facade:

```mermaid
sequenceDiagram
    participant Caller as JSR-223 / BatestRunner / DifferentialTestCase / -crib
    participant Engine as BabbleScriptEngine (Mode.BABBLEBABBLE)
    participant Host as BabbleBabbleHost (cached compiled api.ba)
    participant Core as babblebabble (src/main/babble/babblebabble/*.ba)

    Caller->>Engine: eval(source, context)
    Engine->>Host: ensureLoaded() [once per JVM via ClassPathModuleSource at -O2]
    Engine->>Host: run(source, sourceName, moduleSourceAdapter, outputWriterAdapter)
    Host->>Core: api.Engine(loader, sink).eval(source, sourceName)
    Core->>Core: lex -> parse -> scopes -> eval
    Core-->>Host: EvalResult(ok/error, Val, errorMessage, line)
    Host-->>Engine: unwrap Val to Java/Babble value or throw BabbleException/ScriptException
    Engine-->>Caller: result + stdout in context.getWriter()
```

Key design properties of the host bridge:
* **Compile once, reuse everywhere:** `BabbleBabbleHost` compiles `src/main/babble/babblebabble/api.ba` (and all its static imports) **once** per JVM using Babble's own unified `HIR` JVM compiler (`-O1` or `-O2`, configurable via `-Dbabble.babblebabble.hostOpt=2`, benefiting automatically from `BIP039`/`BIP042`/`BIP047-I1`–`I5`), caching the compiled `BabbleScript` / `Module` in a thread-safe static holder and respecting per-engine `babble.verify` bindings. Because compiled Babble code is thread-safe (unlike the Java `Interpreter`), `babblebabble` runs safely under JUnit Jupiter's concurrent test execution (`junit-platform.properties`)!
* **New `BabbleScriptEngine.Mode`:**
  ```java
  public enum Mode {
      INTERPRET, COMPILE, BABBLEBABBLE;
      ...
  }
  ```
  Selected with `-Dbabble.mode=babblebabble` or `engine.put(BabbleScriptEngine.MODE, "babblebabble")`.
* **Value marshaling at the boundary:** `BabbleBabbleHost` translates top-level guest `Val` return values back to Java objects (`Integer`, `Double`, `String`, `Boolean`, `null`, formatted strings for guest instances) and guest errors into `BabbleException` / `ScriptException` with matching line numbers so JSR-223 callers, `DifferentialTestCase`, `BatestRunner`, and `-crib` observe identical contracts.
* **`ModuleSource` & `Writer` bridging:** Java's `ModuleSource` (`MapModuleSource`, `FileModuleSource`, `ClassPathModuleSource`) is wrapped into a Babble `ModuleLoader` callback object, and `ScriptContext.getWriter()` into a Babble `OutputSink` callback object — zero `java.*` leakage into `babblebabble`'s core!

### 7.2 Maven Packaging (`pom.xml`)

`src/main/babble` is added to `<build><resources>` in [`pom.xml`](../../pom.xml) (just like `org/babblelang/axioms/**/*.ba`):

```xml
<resource>
    <directory>src/main/babble</directory>
    <includes>
        <include>babblebabble/**/*.ba</include>
    </includes>
</resource>
```

*(See `BIP035-Q2` for the trade-off between classpath `.ba` resources compiled lazily vs. build-time `babblec` AOT precompilation into `target/classes`.)*

### 7.3 `DifferentialTestCase`, `BatestTestCase` & `-crib` (`BIP041`) Integration

Babble's test suites currently contain (after `BIP037` retired `src/test/babble/`, `BIP045-I1` added `zoo/`, and 15 `BIP032` red-team rounds built `soundness/`):
* **`223` `.batest.md` files (`4,220` cases, excluding quarantined `jailbreaks/`) across `15` categories**, including:
  * **Portable pure-Babble runtime/syntax/control/object/collection/module/session/zoo suites** (`primitives/`, `control/`, `functions/`, `objects/`, `modules/`, `sessions/`, `syntax/`, `runtime/`, `zoo/`, plus non-Java cases of `types/`, `soundness/`, `caches/`, and `compiler/` — already classified for `WasmBatestTestCase` at `-O1` and `-O2` under `BIP025-I5`).
  * **Java interop suites** (`java/` and snippets importing `java.*`/`javax.*`).
  * **Static-only type & effect error suites** (`effects/`, compile-time type-error cases in `types/` and `soundness/`).

Integration works cleanly at three layers:
1. **`DifferentialTestCase`:** Runs portable snippets across `interpret`, `compile`, **and** `babblebabble` (comparing result, stdout, and error parity).
2. **`BatestTestCase`:** Recognizes `babble.mode=babblebabble`, skips IR/`wat` golden checks and `babble equivalent` blocks (`BIP029-I6`, just like `interpret` mode), respects `backend:jvm` outcome blocks where relevant, and reuses `BIP025`'s transparent, deterministic **portable-case classification** (skipping `java.*`-interop cases, and — until `BIP035-P6` lands unless `hostCheck=true` per `BIP035-Q3` — static-type/effect-only error cases). Zero silent passes: every skipped case is counted and reported explicitly, and every portable pure-Babble case must pass with **0 divergences**.
3. **`-crib` (`BIP041-I1`–`I5`):**
   * **During development & verification:** `-crib` gives millisecond cross-mode trials and JDWP coverage probing (`probe=Class:line`) to hill-climb the Java host adapter (`BabbleBabbleHost`, `BabbleBabbleScript`, `BabbleBabbleSession`) to `>= 90%` line/branch coverage and run preemptive `BIP032` adversarial trials (`AGENTS.md`).
   * **Optional `CribMode.BABBLEBABBLE` (`BIP035-Q12`):** Adding `babblebabble` as an opt-in `-crib` mode (`POST /crib?modes=interpret,O0,O1,O2,wasm-O1,wasm-O2,babblebabble`) lets `BIP032` adversarial campaigns and interactive debugging cross-check `babblebabble` against all 6 existing modes inside `-crib`'s warm worker JVM pool, paying `BabbleBabbleHost`'s one-time compilation cost once per worker lifetime.

---

## 8. Self-Hosting Milestones & Benchmarking

| Milestone | Description | Success Criterion |
|---|---|---|
| **M1 — Parser & Portable Suite Parity** | `babblebabble` parses every `.ba` file (`examples/raytracer/`, `src/main/babble/`) & `.batest.md` file (`223` files / `4,220` cases) in the repo and passes all portable pure-Babble `DifferentialTestCase` + `BatestTestCase` cases | 100% parse parity; 0 behavioral divergences on all portable pure-Babble cases |
| **M2 — Unified `examples/raytracer/`** | Compiled `babblebabble` (`-O2`) interprets [`examples/raytracer/selftest.ba`](../../examples/raytracer/selftest.ba) and [`examples/raytracer/raytracer_ppm.ba`](../../examples/raytracer/raytracer_ppm.ba) across all pure-Babble `core/`, `core/geometry/`, `scenes/`, and `io/` modules | `selftest.ba` / small render passes in CI; full `cover` render produces byte-identical [`examples/raytracer/assets/scene.ppm`](../../examples/raytracer/assets/scene.ppm) (`1,021,368` bytes) |
| **M3 — Meta-Circular Tower ("`babblebabblebabble`")** | Compiled `babblebabble` interprets `src/main/babble/babblebabble/*.ba` from source, which interprets a guest Babble test program exercising closures, `record`s, `interface`s, `BIP031` ranges/`//`/`mod`, `for` loops, `BIP038` `match` + `in`/`not in`, `BIP040` `init` constructors, `BIP024` tail recursion, `BIP028` `try`/`catch`/`finally`, `BIP034` `def`/`var`, and modules | Exact output & result parity between direct execution, Level-1 `babblebabble`, and Level-2 `babblebabblebabble` |
| **M4 — Symbolic Optimizer Benchmarks** | Add `babblebabble` rows to [`Benchmarks.java`](../../src/test/java/org/babblelang/bench/Benchmarks.java) (lex/parse `examples/raytracer/` modules, interpret fib/objects/collections/match under host `-O0` / `-O1` / `-O2`) | Reproducible before/after timings quantifying `-O1`/`-O2` (`BIP039`/`BIP042`/`BIP047` SROA, CVRP, and E-graph) impact on polymorphic AST workloads |
| **M5 — WebAssembly 3.0 Playground (`BIP025-I0`–`I5` + `-dev-server`)** | Compile `src/main/babble/babblebabble/api.ba` (plus thin `wasm_playground.ba` using `axiom wasm.playground.*`, mirroring `examples/raytracer/io/wasm/canvas.ba` + `wasm_canvas.html`) via `babblec -target wasm-js` at `-O1` and `-O2` | Zero source changes to `babblebabble` core; passes `WasmVerifier` at `-O1`/`-O2`, runs guest Babble snippets on Node.js (V8) via `NodeWasmRunner`, and serves cleanly in a browser via `Main -dev-server` |

---

## 9. Open Questions (`BIP035-Q1`–`BIP035-Q12`)

These twelve design questions should be settled into `BIP035-D1`–`BIP035-D12` before implementation of `BIP035-P1` begins:

* **`BIP035-Q1` — Execution engine architecture: tree-walking AST evaluator vs. bytecode VM?**
  * *Option A (Recommended):* **Tree-walking AST evaluator** over immutable `record` AST nodes dispatched with `BIP038` `match`. Directly mirrors Java's `Interpreter.java` (1,905 LOC), keeps `babblebabble` transparent and didactic, maps 1-to-1 to `BIP015` Option 6, and makes debugging/line attribution trivial.
  * *Option B:* Compile AST to compact linear bytecode and run a stack/register VM in Babble. Potentially faster for hot guest loops (like `examples/raytracer/raytracer_ppm.ba`), at the cost of significantly more code (bytecode compiler, constant pools, exception tables, line-number tables) and less direct parity with `Interpreter.java`.
  * *(Note: Option A does not preclude adding an optional bytecode tier later once the tree-walker passes 100% parity.)*

* **`BIP035-Q2` — Build & loading model for `src/main/babble/babblebabble/`?**
  * *Option A (Recommended):* Package `src/main/babble/babblebabble/*.ba` as classpath resources in `babble.jar`, lazily compiled once per JVM via `ClassPathModuleSource` at `-O1`/`-O2` and cached in `BabbleBabbleHost`. Zero Maven build-plugin bootstrap complexity (no chicken-and-egg compiling Babble with itself during `mvn compile`), trivial edit-test loop, and ~100–250 ms one-time warmup per JVM.
  * *Option B:* Precompile `src/main/babble/babblebabble/` AOT into `target/classes/babble/babblebabble/*.class` during Maven `process-classes` using `babblec`. Eliminates startup compile time (~0 ms cold start) and ships pre-verified `.class` files in `babble.jar`, at the cost of a two-stage Maven build lifecycle.

* **`BIP035-Q3` — Static analysis boundary when running under `BabbleScriptEngine.Mode.BABBLEBABBLE`?**
  * *Option A:* **Strictly standalone** — `babble.mode=babblebabble` never invokes ANTLR4 or Java's `BlockScopes`/`TypeChecker`/`EffectChecker`; `BatestTestCase` and `DifferentialTestCase` skip static-only type/effect-error cases until `BIP035-P6` lands.
  * *Option B (Recommended):* **Standalone by default, with opt-in `-Dbabble.babblebabble.hostCheck=true`.** Default `babble.mode=babblebabble` runs 100% self-hosted (zero ANTLR4/Java front end, proving true independence); setting `hostCheck=true` optionally runs Java's front-end type/effect checker first so `babblebabble` can also be validated on the full non-Java `.batest.md` suite (including static-error tests) prior to `BIP035-P6`.
  * *Option C:* Always run Java's `TypeChecker`/`EffectChecker` in `Mode.BABBLEBABBLE` and use `babblebabble` only as the runtime evaluator (weakens self-hosting because ANTLR4 remains on the critical path).

* **`BIP035-Q4` — AST & guest value representation (`ast.ba`, `values.ba`) with `BIP038` `match`?**
  * *Option A1 (Recommended):* **Tagged `record` variants grouped into closed `BIP023`/`BIP038` union `type` ADTs** (`def Expr = type IntLit | BinaryExpr | ...`, `def Val = type IntVal | DoubleVal | StrVal | NullVal | InstanceVal | RangeVal | ...`). Completely type-safe under Babble's strict static typing (`BIP008`), preserves exact 9-scalar identity (`byte(1)` vs `int(1)` vs `double(1)`), isolates guest `null`/`exception`/`InstanceVal` cleanly from host values, compiles cleanly to `BIP025` WasmGC, and gives **compile-time `BIP038` Maranget exhaustiveness checking** on every `match` across `scopes.ba`, `eval.ba`, and `operators.ba` (note: benchmark compile time of ~48-arm union types in `TypeAlgebra` early in `BIP035-P1`!).
  * *Option A2:* **Tagged `interface Expr` / `interface Val` + `record` variants**, still dispatched with `BIP038` `match` (`case is IntVal(def n) then ...`) plus a defensive `else` arm. Provides shared interface methods (`line()`, `col()`, `typeTag()`) and keeps union sizes small if a 48-member union stresses `TypeAlgebra`, at the cost of losing static exhaustiveness over AST/value cases.
  * *Option B:* **Host-native `any?` sharing** for scalars and `string` (only wrapping guest `Fn`/`Class`/`Instance`). Reduces boxing allocation on numeric guest operations, at the cost of heavier `as` casts, subtle `null`/sentinel collisions (`UNSET`, `MISSING`), and blurred host/guest `equals`/`toString` semantics.

* **`BIP035-Q5` — Control-flow unwinding (`return`, `break`, `continue`, `throw`) in `eval.ba`?**
  * *Option A:* **`BIP028` Babble `throw`/`try`/`catch` signals** (`record ReturnSignal(v: Val)`, `record BreakSignal(v: Val)`, `record ContinueSignal()`). Concise and zero-overhead on straight-line code (mirroring Java `Interpreter`'s `ControlFlowSignal`), but constructs a host JVM `ThrownException` stack trace on every guest `return`/`break`/`continue` unless `BIP028` adds stackless/lightweight throw optimization.
  * *Option B (Recommended to benchmark early):* **Explicit lightweight `EvalControl` / tagged return value** (returning `Val` directly on the happy path and checking `v is FlowSignal` only at block/loop/function boundaries — where `FlowSignal` is a private variant of `EvalOutcome`/`Val`). Zero JVM stack-trace construction on `return`/`break`/`continue`/`TailCall`, while still using `BIP028` `throw`/`try`/`catch` (or a `ThrowSignal` variant) for guest exceptions!

* **`BIP035-Q6` — CI Surefire & `ci_gate.sh` execution strategy?**
  * *Option A (Recommended):* Run dedicated `BabbleBabbleTestCase` (parser corpus parity, portability check, meta-circular tower, and core `DifferentialTestCase` parity) inside default `mvn package`, and add a full `babblebabble-tests` Surefire execution running the entire portable `BatestTestCase` suite either under an opt-in `-Pbabblebabble` profile (mirroring `-PO2` and integrated into `./src/tools/ci_gate.sh` / CI shards) or directly in default `mvn package` once runtime overhead is benchmarked (`< 15 s` target).
  * *Option B:* Add a mandatory Surefire execution (`babblebabble-tests`) to default `mvn package` from day one.

* **`BIP035-Q7` — Dynamic overload resolution & type-directed numeric widening without a static type checker (`BIP035-P1`–`BIP035-P5`)?**
  * In compiled/Java-interpreted Babble, `TypeChecker` resolves `overload (...)` and `BIP040` overloaded `init` constructors statically (inserting union splits only for union types) and records static widening sites (`def d: double = 1` widens `1` to `1.0`; `fn (x: double)` widens call argument `1` to `1.0`).
  * *Proposed approach:*
    1. For declared scalar annotations (`def x: double = e`, `var x: double = e`, `fn (x: double)`, `record (x: double)`, `init (x: double)`, `fn (): double`), `eval.ba` applies **annotation-directed widening** using the parsed `TypeAst` (`byte -> short -> int -> long -> float -> double`) when storing/passing/returning a numeric `Val`.
    2. For `overload (...)` calls and `BIP040` overloaded `init` constructors, `objects.ba` performs **dynamic specificity resolution** over runtime argument types (matching [`Overloads.java`](../../src/main/java/org/babblelang/runtime/Overloads.java): exact match > narrowest numeric widening > subtype specificity > variadic).
  * Should `babblebabble` also enforce runtime `TypeAst` checks on annotated `def`/`var` / parameter / return boundaries (catching type mismatches dynamically even before `BIP035-P6`), or keep type annotations purely for widening/`is`/`as`/`array` creation?

* **`BIP035-Q8` — Efficient string building in 100% pure portable Babble?**
  * Lexing, string unescaping, multiline dedenting, `array`/`record` formatting, and `BufferSink` build strings incrementally. Without `java.lang.StringBuilder`, naive `s = s + c` in a loop is $O(n^2)$.
  * *Option A (Recommended for `BIP035-P1`):* Implement a small pure-Babble `StringBuf` class in `strings.ba` backed by either a `list of string` (flushing chunks via binary divide-and-conquer concatenation in $O(n \log n)$) or a growable `array of char` buffer (taking advantage of `WasmPortabilityChecker`'s portable `toCharArray()`/`charAt()`/`substring()` and `BIP047-I1`–`I5` Wasm BCE), slicing contiguous unescaped runs via `source.substring(start, end)` so most tokens do **zero** per-character concatenation.
  * *Option B:* Introduce a new portable core type (e.g. `stringbuilder`) in Babble itself (extending `BIP025`'s Portable Core on both JVM and Wasm), requiring a small language/prelude addition outside `BIP035`.

* **`BIP035-Q9` — Syntax error diagnostic parity vs. ANTLR4's `BailErrorStrategy`?**
  * Runtime errors (`Name used before definition: x`, `Not a number: x`, `No such member: foo`, `Assertion failed: ...`, `Out of the int range: ...`, `Cannot assign to def: x`, `No matching case: ...`, `Range step must be positive: ...`) must match Java `Interpreter` **verbatim**.
  * Syntax errors from ANTLR4's `BailErrorStrategy` currently have the form `Syntax error: unexpected <token>` (or `Lexical error at line L:C: ...`). Should `babblebabble`'s hand-written parser match ANTLR4's exact `Syntax error: unexpected <token>` phrasing (ensuring 100% `.batest.md` syntax-error parity) or permit richer messages normalized by `BatestRunner`? *(Recommended: match `Syntax error: unexpected <token>` and `Lexical error at line L:C: ...` verbatim!)*

* **`BIP035-Q10` — WebAssembly 3.0 (`BIP025`) portability gate & browser/Node.js playground CI verification?**
  * `BIP025-I0`–`I5` (`RM018`) and `BIP045-I1` now run `WasmPortabilityChecker`, `babblec -target wasm-js`, and pooled Node.js (V8) test workers (`NodeWasmRunner`) at **both `-O1` and `-O2`** in CI, and `Main -dev-server` serves browser demos locally (`examples/raytracer/wasm_canvas.html`).
  * *Option A (Recommended):* Gate every phase (`BIP035-P1` onward) on `WasmPortabilityChecker` (`WASM_BARE` on `api.ba`, `WASM_JS` on `wasm_playground.ba`) + `babblec -target wasm-js` compilation with `WasmVerifier` at both `-O1` and `-O2`, run a Node.js (V8) Wasm smoke test of `babblebabble` in `BIP035-P4`/`BIP035-P5` CI, and ship a static HTML browser playground served via `-dev-server`.
  * *Option B:* Restrict CI to `WasmPortabilityChecker` only and keep full `wasm-js` compilation/execution manual until `BIP035-P5` finishes.

* **`BIP035-Q11` — Scope & priority of optional Phase `BIP035-P6` (self-hosted static type checker)?**
  * *Option A (Recommended):* Keep `BIP035-P6` explicitly scoped as a **follow-up phase** targeting `BIP044` **Hierarchy 1 (Data Types)** (`BIP008`, `BIP011`, `BIP020`–`BIP023`, `BIP028`, `BIP031`, `BIP034`, `BIP038`, `BIP040`, plus `BIP047-P6`–`P7` bounded scalar types if Layer 2 has landed) in `src/main/babble/babblebabble/typechecker.ba`, leaving Hierarchies 2–3 (`BIP016`/`BIP017` ownership & effect checking) and any future self-hosted compiler to a separate BIP if desired.
  * *Option B:* Make a full 3-hierarchy static type + ownership + effect checker mandatory for `BIP035` completion.

* **`BIP035-Q12` — `-crib` (`BIP041`) mode integration?**
  * *Option A (Recommended):* Add `babblebabble` as an **opt-in** `CribMode` (`POST /crib?modes=interpret,O0,O1,O2,wasm-O1,wasm-O2,babblebabble`), excluded from `-crib`'s default mode list so standard trials keep zero extra startup overhead while `BIP032` adversarial campaigns and interactive parity debugging can cross-check `babblebabble` inside `-crib`'s warm worker JVM pool (amortizing `BabbleBabbleHost`'s one-time compilation across hundreds of trials).
  * *Option B:* Keep `babblebabble` out of `-crib` and invoke it only via `BabbleScriptEngine`, JUnit, and CLI.

---

## 10. Phased Implementation Plan (`BIP035-P1`–`BIP035-P6`)

Each phase keeps `mvn -B package -PO2` green across all existing modes (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-js -O1`/`-O2`), passes `ParserGrammarTestCase`, `FormatterTestCase`, `RuntimeBoundaryTestCase`, `ArchitectureBoundaryTestCase` (including physical LOC limits on `src/main/babble/**/*.ba`), and `BabbleBabblePortabilityTestCase`, and verifies any new/modified Java host/engine code through `-crib` (`>= 90%` line/branch coverage + preemptive `BIP032` adversarial trials).

### `BIP035-P1` — Hand-Written Lexer, String Decoder, AST & LL(1)/LL(2) Pratt Parser
* Add `src/main/babble/babblebabble/` modules: `token.ba`, `strings.ba` (`StringBuf` + full `BIP026-I1` `StringLiterals` port), `lexer.ba`, `ast.ba`, and `parser.ba` (covering the full 382-line `Babble.g4` grammar including `BIP031` ranges/`//`/`//=`/`mod`, `BIP034` `def`/`var`, `BIP038` `match` + `x in c` / `x not in c`, `BIP040` `init`, and `BIP048` `literally (...)` / `forever (...)` if landed).
* Wire `src/main/babble` as a Maven resource in `pom.xml`; extend `ParserGrammarTestCase` and `FormatterTestCase` to include `src/main/babble/`.
* Add `BabbleBabblePortabilityTestCase` (verifying zero `java.*`/`javax.*` imports and passing `BIP025`'s `WasmPortabilityChecker` under `CompilationTarget.WASM_BARE` across all core modules).
* Add `BabbleBabbleParserTestCase`: runs `babblebabble`'s lexer & parser over every `.ba` file in `examples/`, `src/main/babble/`, and every valid `babble` block across all `223` `.batest.md` files (plus syntax/lexical error cases and `BIP026-I1` multiline edge cases), verifying **100% parse parity** with ANTLR4.

### `BIP035-P2` — Core Evaluator, Scopes, Scalars, Closures, Pattern Matching, Control Flow, Tail Calls & Exceptions
* Implement `scopes.ba`, `values.ba`, `env.ba`, `operators.ba`, `builtins.ba`, and `eval.ba` covering:
  * All 9 scalars, 6-tier JLS promotion, `/`, floored `//`/`//=` and `mod` (`BIP031`), unary `-`, comparisons, `x in c` / `x not in c` (`BIP038`), cross-numeric `==` & hashing, `Truth`, `same`, `classof`, `byte`..`string` conversions, string concatenation, and compound assignment.
  * Block scoping, hoisted `def`/`var` TDZ (`Name used before definition`), `BIP034` `def` immutability (`Cannot assign to def`, `Cannot assign to parameter`, mandatory block/top-level initializers), closures, recursion (`recurse`), `BIP024` self-tail-call trampoline, `forever` (and `BIP048` `literally (...)` if landed).
  * `if`/`else if`/`else`, `BIP038` `match` (value/wildcard/OR/relational/range/`in`/type/`if`-guard/`else def` patterns and `No matching case: ...`), `while`, `break [expr]`, `continue`, `return`, `BIP028` `try`/`catch`/`finally`/`throw` (including suppressed exceptions and `ControlFlowSignal` isolation).
  * Core built-ins (`print`/`println`/`affiche`/`afficherc` with `to:`, `assert`/`suppose`, `move`/`freeze`/`discard`, `STDOUT`, `exception`).
* Add `BabbleBabbleCoreTestCase` verifying parity against Java `Interpreter` across all expression, closure, `match`, tail-call, and exception cases.

### `BIP035-P3` — Object Model, `init` Constructors, Collections, Ranges, Iterators & Overloads
* Implement `objects.ba` and `collections.ba`:
  * `class`, `record` (auto `equals`/`hashCode`/`toString`, read-only members, positional/named/partial `BIP038` destructuring), `object`, `interface` (`extends`, default methods, `super.m()`/`super(I).m()`, `def`-only bodies), **`BIP040` declarative bodies & `init` constructors** (uninitialized `def`/`var` fields, parameterless `init (...)`, closed overloaded `init (params) -> (...)`, `private init`, `this(...)` delegation with pre-delegation locals, single-assignment & definite-init checks), `private` and `def`/`var` member enforcement (`private var`-only statics, `var f = fn ...` as mutable field), `static` blocks, `Member used before definition`, operator methods (`plus`/`minus`/`times`/`div`/`floorDiv`/`mod`/`neg`), safe navigation `?.`, non-null `!`, and dynamic `is`/`as` (scalars, unions `|`, intersections `&`, nullables `?`, nominal types, arrays, ranges, `exception`).
  * `BIP021` argument binding (positional, named, keyword-only `...`, optional defaults, variadic `xs: T...`, spread `...e`) and dynamic `overload (...)` / `init` dispatch.
  * `BIP020` `array of T` (size, `.of(...)`, `from:`, `size`/`get`/`set`, reified store checks, deep equality/formatting, `match` rest-slicing), `BIP031` `range of T` (`lo..hi`, `lo..<hi`, `int`/`long`/`char`/`double`/comparable, `.start`/`.end`/`.inclusive`/`.isEmpty`/`.contains`/`.step`/`.reversed`), `BIP011` `list`/`set`/`sortedset`/`map`/`sortedmap`/`entry` (`match` rest-slicing) + portable `string` methods, and `BIP013` `for` loops across arrays, ranges, core collections, and custom guest iterables/iterators.

### `BIP035-P4` — Modules, Sessions, Portable API & First-Class Engine / Test / `-crib` Integration
* Implement `session.ba` (`Session` nested scopes + `classify`), `api.ba` (`Engine`, `OutputSink`, `BufferSink`, `ModuleLoader`, `MapModuleLoader`, `EvalResult`), thin `jvm_cli.ba`, and thin `wasm_playground.ba`.
* Add `BabbleScriptEngine.Mode.BABBLEBABBLE` and the thin JVM host adapter (`org.babblelang.engine.impl.BabbleBabbleHost`, `BabbleBabbleScript`, `BabbleBabbleSession`) compiling and caching `api.ba` once per JVM (verified to `>= 90%` line/branch coverage with `-crib` JDWP probes and preemptive `BIP032` adversarial trials).
* Wire `babblebabble` into `DifferentialTestCase` (portable snippets), `BatestTestCase` / `BatestRunner` (all portable pure-Babble `.batest.md` cases), `Main` CLI `-Dbabble.mode=babblebabble`, and optionally `-crib` (`CribMode.BABBLEBABBLE`, `BIP035-Q12`).

### `BIP035-P5` — Self-Hosting Milestones, Wasm Playground & Benchmarks
* Verify **M2 (unified `examples/raytracer/`)**: run `examples/raytracer/selftest.ba` (and a small render) in automated tests, and run `examples/raytracer/raytracer_ppm.ba` by hand confirming byte-identical [`examples/raytracer/assets/scene.ppm`](../../examples/raytracer/assets/scene.ppm) (`1,021,368` bytes).
* Verify **M3 (Meta-circular "`babblebabblebabble`")**: add a dedicated test loading `src/main/babble/babblebabble/*.ba` into a `MapModuleLoader`, executing `babblebabble` inside compiled `babblebabble`, and running a comprehensive guest Babble program at nesting level 2.
* Verify **M5 (`BIP025` WebAssembly 3.0 playground + `-dev-server`)**: compile `src/main/babble/babblebabble/api.ba` and `wasm_playground.ba` via `babblec -target wasm-js` at both `-O1` and `-O2`, verify with `WasmVerifier`, run guest Babble snippets through the compiled `.wasm` via `NodeWasmRunner`, and verify the browser HTML playground served via `Main -dev-server`.
* Add `babblebabble` benchmark rows to `Benchmarks.java` across host `-O0` / `-O1` / `-O2`, profile hotspots, and record actionable language/compiler lessons in [`README.md`](../../README.md) and this BIP.

### `BIP035-P6` (Optional Follow-Up) — Self-Hosted Static Type Checker
* Add `typechecker.ba` implementing bidirectional `BIP044` Hierarchy 1 static type checking (`BIP008`, `BIP011`, `BIP020`–`BIP023`, `BIP028`, `BIP031`, `BIP034`, `BIP038`, `BIP040`, plus `BIP047-P6`–`P7` bounded scalar types if Layer 2 has landed) over `ast.ba` and `scopes.ba`.
* Enable standalone `babble.mode=babblebabble` to pass static type-error `.batest.md` cases with zero Java `TypeChecker` involvement.

---

## 11. Verification & Parity Criteria

1. **Portability & repository invariants:**
   * `BabbleBabblePortabilityTestCase`: 0 `java.*` / `javax.*` references across every core module in `src/main/babble/babblebabble/`, passing `BIP025`'s `WasmPortabilityChecker` (`WASM_BARE` on `api.ba`, `WASM_JS` on `wasm_playground.ba`).
   * `ParserGrammarTestCase`: every `.ba` file in `src/main/babble/` parses in pure `PredictionMode.SLL`.
   * `FormatterTestCase`: `-format -check src/main/babble examples src/main/java/org/babblelang/axioms` passes clean.
   * `RuntimeBoundaryTestCase` & `ArchitectureBoundaryTestCase`: 0 boundary or physical-LOC-ceiling regressions (including all `src/main/babble/**/*.ba` files); `babble-runtime.jar` stays untouched.
2. **Differential, coverage & specification parity:**
   * `mvn -B package -PO2` (and `./src/tools/ci_gate.sh`) green across all existing modes (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-js -O1`/`-O2` with `HirVerifier`, `CheckClassAdapter`, and `WasmVerifier`) plus `babblebabble` tests.
   * Java host adapter (`org.babblelang.engine.impl.BabbleBabble*`) verified via `-crib` (`BIP041-I5` coverage probes + `-Pbatest`) to `>= 90%` line and branch coverage and `0` adversarial escapes.
   * 100% parse parity on all `.ba` files and `.batest.md` cases.
   * 0 behavioral divergences on all portable pure-Babble `DifferentialTestCase` and `BatestTestCase` cases (`stdout`, `stderr`, result, and normalized user errors).
3. **Self-hosting proof points:**
   * `examples/raytracer/selftest.ba` passes via `babblebabble`, and `examples/raytracer/raytracer_ppm.ba` executed by `babblebabble` renders byte-identical [`examples/raytracer/assets/scene.ppm`](../../examples/raytracer/assets/scene.ppm) (`1,021,368` bytes).
   * Meta-circular "`babblebabblebabble`" test (Level-2 self-interpretation) passes deterministically in CI.
   * `babblec -target wasm-js` compiles `babblebabble` cleanly at `-O1` and `-O2`, executes guest Babble scripts on Node.js (V8), and runs as a browser REPL via `Main -dev-server`.
   * `Benchmarks` reports reproducible `-O0` / `-O1` / `-O2` host speedups running `babblebabble`.
