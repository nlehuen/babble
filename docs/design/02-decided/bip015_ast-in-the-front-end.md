# BIP015: Keeping the AST in the front end

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 015                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| **Date**          | 2026-11-19 (decided 2026-12-25)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Status**        | Decided (`BIP015-D1`–`BIP015-D8` settled; `BIP015-Q1`–`BIP015-Q8` resolved; `BIP015-P1`–`BIP015-P5` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                      |
| **Depends on**    | Bytecode compiler ([bip001_bytecode-compiler.md](../06-archived/bip001_bytecode-compiler.md)), interactive mode ([bip004_repl.md](../04-implemented/bip004_repl.md)), module sources & AOT runtime boundary ([bip006_module-sources-and-aot.md](../04-implemented/bip006_module-sources-and-aot.md)), `.batest.md` differential & coverage harness ([bip009_test-coverage.md](../06-archived/bip009_test-coverage.md), [bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md), [bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)), modular type-checker architecture ([bip010_type-checker-simplification.md](../06-archived/bip010_type-checker-simplification.md)), predicate-free LL(1)/LL(2) grammar ([bip012_grammar-improvements.md](../06-archived/bip012_grammar-improvements.md), [bip069_grammar-consistency-and-readability.md](../04-implemented/bip069_grammar-consistency-and-readability.md)), `babblebabble` ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), canonical `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), `AxiomParser` split ([bip054_java-interop-on-a-sound-core.md](../03-in-progress/bip054_java-interop-on-a-sound-core.md)), unified syntax/span diagnostics ([bip062_diagnostics-stack-traces-and-debug-info.md](../04-implemented/bip062_diagnostics-stack-traces-and-debug-info.md)), JDK 25 LTS baseline ([bip074_upgrading-minimum-jdk-to-25.md](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md)), `babble-syntax` & `babble-lsp` ([bip084_formatter-directives.md](../04-implemented/bip084_formatter-directives.md), [bip086_babble-lsp-and-wasm.md](../04-implemented/bip086_babble-lsp-and-wasm.md)), and orthogonal core `HIR` ([bip091_orthogonal-core-hir-and-pass-unification.md](../04-implemented/bip091_orthogonal-core-hir-and-pass-unification.md)) |
| **Amends**        | `.batest.md` v2 & `-Pbatest` coverage gate ([bip029_batest-v2-and-ir-goldens.md](../04-implemented/bip029_batest-v2-and-ir-goldens.md): includes `org.babblelang.parser.*` and `org.babblelang.ast.*` in `CoverageScopes.Scope.FRONT_END` once ANTLR4 codegen is retired) and string templates ([bip026_multiline-strings-and-string-templates.md](../03-in-progress/bip026_multiline-strings-and-string-templates.md): replaces the ANTLR4 `BabbleLexer.g4`/`BabbleParser.g4` split-grammar lexer-mode requirement in `BIP026-P2` with direct balanced-`()` delimiter-stack lexing)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Scope**         | Confining the syntax tree strictly to the front end behind `TypedTree` and `AxiomData` (§1.1); comparative evaluation of six parser and AST architectures (§2–§7); and the settled **Option 6** design (`BIP015-D1`–`BIP015-D8`, §8–§10): porting `babble-syntax`'s proven hand-written lexer and LL(1)/LL(2) recursive-descent + 18-level Pratt parser to pure Java 25 inside `babble-core`, introducing a compact Java 25 sealed-record `org.babblelang.ast` carrying `SourceSpan` and dense sequential `int id`s (`0..<nodeCount`) for O(1) array-indexed side tables (`AstTable`), pairing the CST-to-AST cutover across `91` front-end/interpreter Java files with consolidating the post-`BIP091` front-end ceiling-hugging cluster (`1,947`–`1,997` LOC), retiring `antlr4-runtime` and `antlr4-maven-plugin` so `babble-core` has zero third-party dependencies, gating `org.babblelang.parser.*` and `org.babblelang.ast.*` in `-Pbatest` `FRONT_END` JaCoCo coverage, and publishing an authoritative `docs/GRAMMAR.md` EBNF specification                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Compatibility** | Purely internal front-end parser and AST replacement. Zero changes to Babble language syntax, semantics, `BIP062` diagnostic wording or spans, `BabbleSession.classify` outcomes, `TypedTree`, `HIR`, JVM bytecode, or WebAssembly 3.0 output; 100% of `.batest.md` behavioral assertions and `hir`/`wat`/`jvm`/`diagnostic`/`stacktrace` goldens remain unchanged across all eleven `BIP067` engines.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |

---

## 1. Purpose, Layering & Executive Summary

This BIP establishes two linked architectural commitments for Babble's front end:

1. **Strict front-end AST confinement (§1.1, `BIP015-D2` — *already achieved*):** The syntax tree is strictly a front-end representation. Everything past the front-end typing/scope passes and `AxiomParser` operates on AST-free representations (`TypedTree`, `Type`, `AxiomData`, `HIR`, JVM class files, and the Wasm module).
2. **Zero-dependency Java 25 Pratt parser & sealed-record `org.babblelang.ast` (§8–§10, `BIP015-D1`–`BIP015-D8` — *decided*):** Within that isolated front end, `babble-core` adopts **Option 6** — porting [`babble-syntax`](../../../babble-syntax/src/main/babble/babble/syntax/)'s battle-tested hand-written lexer and LL(1)/LL(2) recursive-descent + 18-level Pratt parser to pure Java 25, replacing ANTLR4's generated `BabbleParser.*Context` CST and `60+` `IdentityHashMap`/`ParseTreeProperty` side tables with a compact sealed-record `org.babblelang.ast` indexed by dense `0`-based `int id`s, consolidating the front-end ceiling-hugging files (`1,947`–`1,997` LOC), and retiring `antlr4-runtime` and `antlr4-maven-plugin` completely.

### 1.1 The Layering Invariant: The AST Stays in the Front End

```mermaid
flowchart LR
    SRC["Babble source"] --> PARSE["Pure-Java Lexer +\nLL(1)/LL(2) RD & Pratt Parser\n(BIP015-D1)"]
    subgraph FE["babble-core Front End (sole AST consumer)"]
        PARSE --> AST["org.babblelang.ast\n(sealed records + dense int id)"]
        AST --> AN["BlockScopes, TypeChecks,\nResolver, TypeChecker,\nTypedTreeEmitter, AxiomParser"]
        AST --> REPL["Single-pass REPL classify\n(BIP015-D7)"]
        AST --> INT["Interpreter\n(exhaustive switch + O(1) site arrays,\nBIP015-D5, BIP015-D6)"]
    end
    AN --> TT["TypedTree & AxiomData\n(100% AST-free, BIP053-I1, BIP054-I1)"]
    TT --> FA["Effect, capability, init, parallel,\nalgebraic, termination & bug analyzers"]
    TT --> HIR["Orthogonal Core HIR + optimizer\n(BIP091)"]
    HIR --> JVM["JVM bytecode\n(java.lang.classfile, BIP018-I2a)"]
    HIR --> WASM["WebAssembly 3.0\n(BIP025, BIP089)"]

    subgraph SYN["babble-syntax & babble-lsp (pure Babble, JVM + WasmGC)"]
        SRC -.-> BSYN["babble/syntax/ (parseStrict + parseResilient)\n& babble/format/ (single formatter, BIP084/086)"]
    end
```

* **What is front end in `babble-core`:** the lexer, parser, and `SyntaxDiagnostics` (`BIP062-I2`), `BlockScopes`, `TypeChecks`, `Resolver`, `TypeChecker` and its typing collaborators, `TypedTreeEmitter`, `AxiomParser` (`BIP054-I1`), `BabbleSession.classify`, and the thread-safe `Interpreter` (`BIP043-I1`), which walks `org.babblelang.ast` on purpose so that it remains an independent reference oracle for `HirBuilder` and the compiler (§6.1, `BIP015-D5`).
* **What is past it:** `TypedTree` (`org.babblelang.analysis.typed`) and every analyzer that walks it (`EffectChecker`, `CapabilityVerifier`, `FieldInitAnalysis`, `TailCalls`, `AlgebraicVerifier`, `SizeChangeTermination`, `MatchExhaustiveness`, `TypedBugPatternAnalyzer`), `org.babblelang.analysis.model.Type` (`BIP053-I2`), `AxiomData` (`BIP054-I1`), orthogonal `HIR` (`org.babblelang.ir.hir`, `BIP091`) and `org.babblelang.opt.*`, and the JVM and Wasm backends. None of them imports the AST (`ArchitectureBoundaryTestCase`).
* **Where the codebase stands on `HEAD` (2026-12-25):**
  1. **AST isolation is complete:** `BIP039`, `BIP053-I1`–`I2`, and `BIP054-I1` confined ANTLR4 strictly to `91` production Java files (`+ 15` test files) in `babble-core`/`babble-tests` (removing Option 2's rationale).
  2. **Pure-Babble syntax & formatting are decoupled:** `BIP086` and `cf9ea62` extracted [`babble-syntax`](../../../babble-syntax/) (the 10th Maven reactor module) hosting the shared `WASM_BARE`-clean Pratt parser (`parseStrict` + `parseResilient`, `6,030` LOC) and the **single authoritative Babble formatter** (`babble/format/`, deleting `Formatter.java` from `babble-core`), powering `babble -format`, `babble-lsp` (JVM & WasmGC), `babble -mcp`, and `examples/babblebabble` (alongside Lean 4 `formal/BabbleFormal/Core/{Lexer,Parser}.lean` under `BIP067`).
  3. **`antlr4-runtime` is `babble-core`'s last external dependency:** `BIP074` raised the sole baseline to JDK 25 LTS and `BIP018-I2a` removed `org.ow2.asm` across the entire reactor, leaving `org.antlr:antlr4-runtime:4.13.2` (with no upstream release since August 2024) as the **only** third-party dependency of `babble-core`.
  4. **Front-end ceiling concentration post-`BIP091`:** [`BIP091`](../04-implemented/bip091_orthogonal-core-hir-and-pass-unification.md) compressed `HirExpr` (`75 → 43` variants) and cleared every IR, optimizer, and backend file well below `1,940` LOC — leaving **all 10 of the top 10 largest production files (`1,947`–`1,997` LOC)** inside `babble-core`'s front end and `Interpreter`, where verbose `BabbleParser.*Context` CST unwrapping, repeated literal/operator token re-parsing, `BabbleBaseVisitor` boilerplate, and `IdentityHashMap`/`ParseTreeProperty` side tables carry significant structural weight.

> *Historical baseline note:* Sections §2–§7 preserve the comparative SOTA audit originally authored when `Babble.g4` was 242 lines (`Babble.g4` is now `583` pure-`SLL` lines after `BIP033`, `BIP043`, `BIP047`, `BIP056`, `BIP059`, `BIP069`, `BIP078`, `BIP079`, and `BIP081`). Sections §8–§10 record the settled decisions (`BIP015-D1`–`BIP015-D8`), resolved questions (`BIP015-Q1`–`BIP015-Q8`), and 5-phase strangler-fig execution plan (`BIP015-P1`–`BIP015-P5`).

---

## 2. Current State: ANTLR4's Footprint in Babble

### 2.1 Build & Dependency Footprint

In [`pom.xml`](../../../pom.xml):

* **Runtime/compiler dependency:** `org.antlr:antlr4-runtime:4.13.2` is one of Babble's only two non-JDK runtime dependencies (alongside `org.ow2.asm:asm:9.11`).
* **Build plugin:** `org.antlr:antlr4-maven-plugin:4.13.2` generates `BabbleLexer`, `BabbleParser`, `BabbleVisitor`, and `BabbleBaseVisitor` (`<visitor>true</visitor>`, `<listener>false</listener>`) from the 242-line [`Babble.g4`](../../../babble-core/src/main/antlr4/org/babblelang/parser/Babble.g4).
* **AOT runtime boundary (`babble-runtime.jar`):** Already **100% free of ANTLR4** (and ASM). `RuntimeBoundaryTestCase` (`BIP006` §3) verifies that compiled AOT programs depend only on `java.base`.
* **Coverage exclusion:** Under `-Pbatest` (`BIP009`), JaCoCo excludes `org.babblelang.parser.*` because the parser is generated code.

### 2.2 Codebase Coupling Inventory

A static scan of `src/main/java` and `src/test/java` in the original pre-`BIP014`/pre-`BIP055` baseline found ANTLR4 and generated `org.babblelang.parser.*` types referenced across **41 Java files** (now **`77` `babble-*/src/main/java` + `16` `babble-*/src/test/java` files** across the split 8-module reactor, documented in `BIP015-Q1` below):

|                                     Subsystem                                     |                                                                                                                                    Key Files                                                                                                                                     |                                                                                                                                                   Nature of ANTLR4 Coupling                                                                                                                                                    |
|-----------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Engine & REPL**                                                                 | [`BabbleScriptEngine.java`](../../../babble-core/src/main/java/org/babblelang/engine/BabbleScriptEngine.java) (788 lines), [`BabbleSession.java`](../../../babble-core/src/main/java/org/babblelang/engine/BabbleSession.java) (117 lines)                                       | Two-stage `PredictionMode.SLL` → `LL` parsing with `BailErrorStrategy`, `CommonTokenStream`, `CharStreams`. `BabbleSession.classify` detects incomplete REPL inputs via `ParseFailure.atEnd()` plus a second `BabbleLexer` pass filtering `HIDDEN`-channel comments, `NL`, and `;`.                                            |
| **Formatter** *(historical; moved to [`babble-syntax`](../../../babble-syntax/))* | `Formatter.java` (472 lines, retired in `cf9ea62`)                                                                                                                                                                                                                               | Consumed the full token list including `HIDDEN`-channel `COMMENT` and `MULTILINECOMMENT` tokens; walked `BabbleParser.FileContext` to classify every `NL`, `;`, `(`, and unary `-`; re-parsed formatted output to verify parse-tree equivalence.                                                                               |
| **Static Analysis (`BIP010`)**                                                    | `BlockScopes`, `Resolver`, `TypeChecker`, `EffectChecker`, `CallSolver`, `LoweringAnalyzer`, `TypeAnnotations`, `MemberTypes`, `OperatorTypes`, `Narrowing`, `SlotInference`, `StaticRefs`, `ScopeAnalysis`, `TypedProgram`, `TypedModuleSummary`, `AnalysisSession` (~16 files) | Walks `BabbleParser.*Context` directly. Stores over 25 side tables (`IdentityHashMap<ParserRuleContext, ...>` and `ParseTreeProperty<...>`) keyed on ANTLR4 CST node identity. *(Note: `BIP010-I4` already removed the ANTLR visitor pattern from `TypeChecker` in favor of explicit `typeOf(ctx, expected, role)` dispatch.)* |
| **Interpreter**                                                                   | [`Interpreter.java`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) (827 lines), `BabbleCompiledScript`, `Function`                                                                                                                             | Extends `BabbleBaseVisitor<Object>`. Evaluates scripts by **walking ANTLR4 CST nodes at runtime**, caching `OpSite` / `CallSite` / `String[]` in `ParseTreeProperty<...>` and tracking `last` (`ParserRuleContext`) for runtime error line reporting.                                                                          |
| **Compiler (pre-`BIP014`)**                                                       | `CodeGenerator.java` (5,996 lines), `BabbleCompiler`                                                                                                                                                                                                                             | Walks `BabbleParser.*Context` **once** at compile time to emit ASM bytecode. Emitted `.class` files retain zero ANTLR4 or parse-tree references. *(Post-`BIP014-I1`, this coupling shrinks to `HirBuilder` alone.)*                                                                                                            |
| **Tests**                                                                         | `ParserGrammarTestCase`, `ResolverTestCase`, `TypeCheckerTestCase`, `EffectsTestCase`, `ScriptTestCase`, `InterpreterNamespaceTest`, `Rm003P1AnalysisTestCase`, `BatestCoverageReporter`                                                                                         | Direct SLL/predicate grammar invariants and AST/scope unit tests.                                                                                                                                                                                                                                                              |

### 2.3 Grammar Simplicity After `BIP012` (`RM006`)

Before `BIP012`, `Babble.g4` relied on 172 lines of `@parser::members` Java lookahead and 10 semantic predicates. Today:

* **Zero predicates, zero `@parser::members`.**
* **Strictly LL(1)/LL(2):** The only 2-token lookahead points are named call arguments (`(memberName ':')? expression`), optional parameter names in function types (`(ID ':')? type`), and `effectTarget` (`ID '(' STRING ')'` vs. `memberName`).
* **Textbook operator precedence** (`-` unary > `as` > `*`/`/` > `+`/`-` > `is` > comparisons > `not` > `and` > `or` > right-associative `=`/`+=`/`-=`/`*=`/`/=`, plus `return` prefix at lowest precedence).
* **Localized significant newlines (`NL`):** `sep` separates expressions; `NL*` is permitted only after continuation tokens and before `.`/`?.`/`else`/`static`, never between an expression and `(` or unary `-`.

---

## 3. ANTLR4 Version & Ecosystem Audit (`4.13.2` vs. Newer Versions & Forks)

A natural first question before replacing ANTLR4 is whether a newer release of ANTLR4 (or ANTLR 5) already addresses its runtime, memory, or maintenance trade-offs.

|                          Distribution                           |              Latest Release              |                                                                                       Status (as of Nov 2026)                                                                                        |                                                                                                                                 Comparison vs. Babble's `4.13.2`                                                                                                                                  |
|-----------------------------------------------------------------|------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Upstream `org.antlr:antlr4` / `antlr4-runtime`** (`[ANTLR4]`) | **4.13.2** (August 3, 2024)              | **Babble is already on the latest official release.** No `4.14.0` or `5.0` release has shipped in over two years.                                                                                    | Nothing newer to upgrade to upstream. Minor releases also break runtime/generated-code binary compatibility (`4.x` → `4.y` requires regeneration).                                                                                                                                                |
| **Upstream Security & Maintenance Signal** (`[GHSA-ANTLR]`)     | Affects `<= 4.13.2` (unpatched upstream) | `CVE-2026-13503` / `GHSA-w346-wxvq-p3xr` (June 2026, unreviewed): path traversal in `TokenVocabParser.getImportedVocabFile` inside the **build-time tool** (`tool/`), with no vendor response noted. | **Does not affect `antlr4-runtime` or Babble at runtime** (and Babble does not use `tokenVocab` with untrusted grammars), but it is a concrete data point on upstream `antlr/antlr4` maintenance velocity.                                                                                        |
| **`tunnelvisionlabs/antlr4`** ("Optimized Fork", `[TVL]`)       | Diverged Java fork (Sam Harwell)         | Separate repository and release cadence; not published under `org.antlr` coordinates.                                                                                                                | Features a fully-reduced `PredictionContextCache` (dramatically lower DFA memory on large ambiguous grammars, `[ANTLR4-Mem]`) and concurrent parsing improvements (`[ANTLR4-Conc]`). Less impactful for Babble's already-small pure-`SLL` grammar, and introduces a non-standard dependency fork. |
| **`antlr-ng`** (`mike-lischke/antlr-ng`, `[ANTLR-NG]`)          | Active TypeScript port (launched 2025)   | Rewrite of the ANTLR4 tool and ecosystem (`antlr4ng`, `antlr4-c3`) in TypeScript/Node.js.                                                                                                            | Confirms community concern about upstream `antlr/antlr4` stagnation, but requires a Node.js/npm toolchain rather than a drop-in Maven plugin for a pure-Java JDK 21 build.                                                                                                                        |

**Takeaway:** Babble cannot solve ANTLR4's structural trade-offs by upgrading to a newer upstream ANTLR release, because **4.13.2 is already the newest official release** and upstream release cadence has slowed markedly since August 2024.

---

## 4. Detailed Pros & Cons of All Six Options

### Option 1 — Status Quo: Keep ANTLR4 4.13.2 (Direct CST)

Keep `Babble.g4`, `antlr4-maven-plugin:4.13.2`, and `antlr4-runtime:4.13.2`, continuing to have `analysis`, `Formatter`, `Interpreter`, and `CodeGenerator` (or `HirBuilder` post-`BIP014-I1`) consume `BabbleParser.*Context` directly.

* **Pros:**
  * **Zero migration cost** (~41 files untouched); preserves full engineering velocity for `BIP013`, `BIP014`, and upcoming syntax ergonomics.
  * **Declarative single-file grammar** (`Babble.g4`, 242 lines) doubles as human-readable syntax documentation and has mature IDE support (`vscode-antlr4`, IntelliJ plugin).
  * **Proven `ALL(*)` foundation (`[PHF14]`):** Won the 2024 ACM SIGPLAN Most Influential OOPSLA Paper Award; handles future grammar ambiguities gracefully via two-stage `SLL` → `LL` (`[ANTLR4-SLL]`).
  * **Zero AOT runtime penalty:** `babble-runtime.jar` already excludes ANTLR4 (`BIP006` §3).
* **Cons:**
  * **External runtime & build dependency:** Retains `antlr4-runtime` in `babble.jar` / `target/lib` and `antlr4-maven-plugin` in `pom.xml`, tied to an upstream project with no release since August 2024.
  * **Heavy CST & no static exhaustiveness:** Every pass navigates CST noise (`ctx.expression(0)`, `ctx.NL()`, `ParserRuleContext` casts) and risks silent `BabbleBaseVisitor.visitChildren` fall-through when new rules are added.
  * **Dynamic ATN/DFA cache overhead:** Cold-start ATN deserialization, lazily growing `PredictionContextCache` / DFA tables in long-lived processes (`[ANTLR4-Mem]`), and potential lock contention under concurrent parsing (`[ANTLR4-Conc]`).
  * **Generic fail-fast diagnostics:** Under `BailErrorStrategy`, syntax errors are reduced to `"Syntax error: unexpected ..."`.

---

### Option 2 — Keep ANTLR4 Behind a Babble-Owned Java 21 Sealed-Record AST

Keep `Babble.g4` and ANTLR4 purely as an internal parsing front end, and add a thin CST → AST lowering pass (`AstBuilder`) producing an immutable Java 21 sealed-record AST (`org.babblelang.ast`, using `[JEP395]`, `[JEP409]`, `[JEP440]`, `[JEP441]`). All downstream consumers (`analysis`, `Interpreter`, `HirBuilder`/`CodeGenerator`) consume `org.babblelang.ast` and never import `org.antlr.*`.

* **Pros:**
  * **Decouples AST design from parser choice:** Once downstream passes depend only on `org.babblelang.ast`, swapping ANTLR4 out later (for Option 3, 5, or 6) becomes a localized ~1-package change instead of a ~41-file refactor.
  * **Immediate static exhaustiveness & cleaner `Interpreter` / `analysis`:** Gains pre-parsed literals, flat typed records, exhaustive `switch` dispatch (`[JEP441]`), and optional dense `int nodeId` arrays without writing a lexer or parser yet.
  * **Retains declarative `Babble.g4`** and ANTLR4 tooling during active grammar evolution (`BIP013`, destructuring, indexing).
* **Cons:**
  * **Pays the ~41-file migration cost *without* removing ANTLR4:** Still ships `antlr4-runtime`, still runs `antlr4-maven-plugin`, still pays ATN/DFA cold-start cost, and still allocates the ANTLR4 CST before immediately discarding it after lowering to AST (double tree allocation at parse time).
  * **Two-step maintenance on grammar edits:** Every syntax change touches both `Babble.g4` and `AstBuilder` (plus `org.babblelang.ast`).
  * **`Formatter` still coupled to ANTLR4 tokens** (unless `Formatter` also migrates to a custom lexer later).

---

### Option 3 — Alternative LL/LALR JVM Parser Generator (JavaCC / CongoCC / JFlex + CUP)

Replace ANTLR4 with a zero- or minimal-runtime JVM parser generator:
* **JavaCC** (`[JavaCC]`) — classic LL(k) generator with `JJTree` (`[JJTree]`) and zero runtime dependency.
* **CongoCC** (`[CongoCC]`, successor to JavaCC 21) — modern fork generating dependency-free Java parsers with context-sensitive lexing and tree building.
* **JFlex + CUP / BYacc/J** (`[JFlex]`) — DFA lexer + LALR(1) parser generator.

* **Pros:**
  * **Zero (JavaCC/CongoCC) or tiny (CUP) runtime dependency** — eliminates `antlr4-runtime` from `babble.jar`.
  * **Static code generation:** No runtime ATN deserialization or growing DFA/prediction caches; fast cold start.
  * **Declarative grammar file** remains separate from parser boilerplate.
* **Cons:**
  * **Same ~41-file migration cost as hand-written code**, while still keeping a third-party generator in the build pipeline.
  * **Weaker tooling & ergonomics than ANTLR4:** Classic JavaCC embeds Java actions inside `.jj` files and has a dated `JJTree` AST model; CongoCC has a small community and non-standard Maven workflow; JFlex+CUP uses LALR(1), which introduces shift/reduce conflict debugging and weaker top-down error recovery / REPL incomplete-input handling.
  * **No compile-time sealed-record AST out of the box:** Unless custom Java 21 record-building actions are hand-written in the grammar, downstream code still faces generated CST/node wrappers.

---

### Option 4 — Tree-sitter (Incremental GLR C Runtime + Java FFM Bindings)

Write a Tree-sitter grammar (`grammar.js`) and invoke it from Java via [`java-tree-sitter`](https://github.com/tree-sitter/java-tree-sitter) (`[TreeSitter]`, `[JavaTreeSitter]`).

* **Pros:**
  * **Best-in-class incremental parsing & error recovery for editors/IDEs:** Sub-millisecond re-parsing on keystrokes, lossless CST, and instant syntax highlighting/folding across Neovim, Zed, Helix, VS Code, and GitHub.
  * **GLR power:** Handles complex or evolving syntax without grammar factoring constraints.
* **Cons:**
  * **Native C shared library + JDK 23+ FFM requirement (`[JavaTreeSitter]`):** Requires compiling/bundling platform-specific native binaries (`libtree-sitter`, `libtree-sitter-babble`) per OS/arch and currently targets JDK 23+ / `jextract` — directly conflicting with Babble's pure-Java JDK 21 (`<maven.compiler.release>21</maven.compiler.release>`) single-jar portability.
  * **FFI boundary overhead & generic CST:** Crossing JNI/FFM to build Java AST/analysis objects adds marshaling overhead and loses Java-native type safety.
  * **Bottom-up GLR recovery caveats for incomplete code:** As noted by `matklad` (`[Kla23]`), GLR excels at recognizing valid small fragments inside broken code, whereas top-down LL parsers more naturally recognize incomplete enclosing declarations as a developer types left-to-right.
  * *(Note: A standalone `tree-sitter-babble` grammar can still be published for editor syntax highlighting independently of Babble's compiler front end!)*

---

### Option 5 — PEG Library or Generator (Parboiled, Mouse, PetitParser, Autumn, or Custom `pegen`)

Adopt a Parsing Expression Grammar (`[For04]`) / Packrat (`[For02]`) library or generator:
* **Parboiled (`parboiled-java`, `[Parboiled]`):** Runtime ASM bytecode rewriting of Java DSL rules. **Disqualified on Java 21:** broke under Java 16+ strong encapsulation, and its author formally declared it at the end of its natural lifecycle in `[Parboiled-EOL]`.
* **Mouse (`[Mouse]`):** Pure-Java PEG-to-recursive-descent generator with optional bounded memoization and zero runtime jar; no built-in left recursion, small/niche ecosystem.
* **PetitParser (`[PetitParser]`) & Autumn (`[Autumn]`):** Java PEG parser-combinator libraries; dynamic object graphs at runtime.
* **Custom `pegen`-style generator:** Modeled on CPython's `[PEP617]` (Python 3.9, 2020), generating Java code directly from a PEG grammar.

* **Pros:**
  * **Unambiguous by definition (`[For04]`):** Ordered choice (`e1 / e2`) guarantees at most one parse tree per input.
  * **Unlimited lookahead / backtracking** without manual factoring — the exact reason CPython adopted PEG in `[PEP617]` when Python's grammar outgrew LL(1).
  * **Scannerless option:** Can unify lexing and parsing (useful for embedded DSLs or context-sensitive tokens).
* **Cons:**
  * **Architectural mismatch with `BIP012`:** CPython moved *from* LL(1) *to* PEG to lift LL(1) limits; Babble just invested `RM006` (`BIP012`) to move in the *opposite* direction (strict predicate-free LL(1)/LL(2)). Adopting PEG pays PEG's complexity for backtracking power Babble deliberately designed away.
  * **Silent prefix shadowing:** Ordered choice gives no grammar-time conflict warning if a general rule accidentally shadows a more specific alternative.
  * **Left-recursion & memory overhead:** Plain PEGs loop on left recursion; supporting it requires specialized memoization (`[WDM08]`, `[MMI14]`), and full packrat memoization consumes $O(N \times |R|)$ memory.
  * **Weak Java ecosystem & diagnostics:** Parboiled is EOL; combinator libraries (`PetitParser`, `Autumn`) keep a runtime dependency and incur object-graph dispatch overhead; backtracking obscures exact syntax error locations without explicit cut operators.

---

### Option 6 — Hand-Written Lexer + Recursive-Descent & Pratt Parser (Java 21 Sealed-Record AST)

Write a self-contained pure-Java lexer (`BabbleLexer`), recursive-descent parser for declarations/blocks/types, and Pratt / binding-power expression parser (`[Pra73]`, `[Nys11]`, `[Kla20]`) emitting a Java 21 sealed-record AST (`[JEP395]`, `[JEP409]`, `[JEP440]`, `[JEP441]`). This is the architecture used by GCC (`[GCC34]`), Clang (`[Clang]`), OpenJDK `javac` (`[Javac]`), Go (`[GoParser]`), Rust (`[Rustc]`), V8, Roslyn, TypeScript, Kotlin, and Swift.

* **Pros:**
  * **Zero third-party parser dependencies & zero codegen:** Removes `antlr4-runtime` and `antlr4-maven-plugin` completely; plain `javac` compiles the entire front end.
  * **Exact 1:1 fit for `BIP012`'s LL(1)/LL(2) grammar:** Estimated ~900–1,300 lines total across lexer, parser, and sealed-record AST; near-zero cold-start latency, no static DFA caches, minimal heap allocation.
  * **Compile-time exhaustiveness (`[JEP409]`, `[JEP441]`):** `javac` statically enforces that `BlockScopes`, `Resolver`, `TypeChecker`, `EffectChecker`, `LoweringAnalyzer`, `Interpreter`, and `CodeGenerator`/`HirBuilder` handle every AST variant.
  * **Full control over diagnostics, error recovery & REPL classification:** Context-aware error messages, optional multi-error recovery (`[Kla23]`), and single-pass `BabbleSession.classify`.
  * **Optimal for GraalVM Native Image (`BIP006` §9):** Plain static Java with zero ATN/reflection machinery.
* **Cons:**
  * **Full migration cost (~41 files pre-`BIP014`, fewer post-`BIP014-I1`).**
  * **Manual parser maintenance:** Grammar changes are code edits rather than editing a 242-line `.g4` file; precedence, `NL` rules, and LL(2) lookahead must be disciplined by unit tests (and optionally a kept-in-sync EBNF doc).
  * **Parser code enters the coverage/testing surface:** Unlike generated `BabbleParser.java` (currently excluded from `-Pbatest` JaCoCo), hand-written lexer/parser code must be owned, fuzzed, and tested for edge cases (malformed escapes, deep nesting / stack overflow, EOF handling).

---

## 5. Master Comparison Matrix

|              Criterion              |   Opt 1: ANTLR4 4.13.2 (CST)    |        Opt 2: ANTLR4 + Sealed AST         |   Opt 3: JavaCC / CongoCC / CUP    |    Opt 4: Tree-sitter (FFM)     | Opt 5: PEG (Mouse / Comb. / `pegen`) |      Opt 6: Hand-Written RD + Pratt       |
|-------------------------------------|---------------------------------|-------------------------------------------|------------------------------------|---------------------------------|--------------------------------------|-------------------------------------------|------------------|----------------------------|
| **Runtime dependency**              | `antlr4-runtime`                | `antlr4-runtime`                          | None (JavaCC/CongoCC) / tiny (CUP) | Native C libs + FFM (JDK 23+)   | None (Mouse/`pegen`) or lib jar      | **Zero** (`java.base` only)               |
| **Build-time codegen**              | `antlr4-maven-plugin`           | `antlr4-maven-plugin`                     | Plugin / custom build step         | Native C + JS build             | Plugin / custom tool                 | **None** (`javac` only)                   |
| **Fit for `BIP012` LL(1)/LL(2)**    | Overkill (`ALL(*)` unused)      | Overkill (`ALL(*)` unused)                | Good (LL(k)) / Poor (LALR)         | Overkill (GLR)                  | Mismatch (backtracking unused)       | **Exact 1:1 fit**                         |
| **Downstream tree model**           | Heavy CST (`ParserRuleContext`) | Compact sealed-record AST                 | CST / custom AST actions           | Generic FFM CST                 | Combinator result / custom AST       | **Compact sealed-record AST**             |
| **Cold-start & memory**             | ATN load + growing DFA cache    | ATN load + double tree alloc              | Fast, low memory                   | Native init + FFM marshaling    | Packrat $O(N \cdot                   | R                                         | )$ / combinators | **Fastest, lowest memory** |
| **Static exhaustiveness (`javac`)** | No (visitor fall-through)       | **Yes** (sealed records)                  | Only if custom AST written         | No                              | Only if custom AST written           | **Yes** (sealed records)                  |
| **Syntax diagnostics**              | Generic (`BailErrorStrategy`)   | Generic (`BailErrorStrategy`)             | Moderate                           | Good for IDE, weak for compiler | Weak (backtracking obscures site)    | **Full control**                          |
| **Migration blast radius**          | **Zero**                        | High (~41 files / fewer post-`BIP014-I1`) | High                               | Very high (+ native packaging)  | High                                 | High (~41 files / fewer post-`BIP014-I1`) |

---

## 6. Asymmetric Impact: Interpreter vs. Compiler (Pre-`BIP014` vs. Post-`BIP014-I1`)

Because Babble runs both a parse-tree [`Interpreter`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) (reference oracle) and a bytecode `CodeGenerator` (default execution mode), **and** because `BIP014-I1` already plans to introduce `org.babblelang.ir.hir` (`HIR`), the impact of changing the front end's parser or tree differs sharply by backend and by sequencing.

### 6.1 Impact on the Babble Interpreter

Today, [`Interpreter.java`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) (827 lines) extends `BabbleBaseVisitor<Object>` and evaluates programs by walking the ANTLR4 CST at runtime:

* Every expression evaluation incurs `visit(ctx)` → `ctx.accept(this)` → `visitXxx(ctx)` virtual double-dispatch.
* Hot loops perform repeated `ParseTreeProperty` / `IdentityHashMap` lookups (`opSites`, `callSites`, `callNames`, `scopes.*`) and navigate CST wrappers (`ctx.expression(0)`, `ctx.op.getType()`).
* Every `BabbleCompiledScript` (interpreted mode) and `BabbleSession` pins the entire ANTLR4 `FileContext` (tokens, `children` lists, `parent` pointers) in heap memory.

**Effect of the options on `Interpreter`:**

* **Options 1, 3 (CST), 4, 5 (CST):** Leave the interpreter walking a generated CST (or add FFI/combinator overhead).
* **Options 2 & 6 (Sealed-Record AST):** Deliver a **direct runtime speed and memory win** for the interpreter:
  * Pre-parsed literals and operator enums eliminate runtime token inspection.
  * `JEP 441` pattern-matching `switch (expr)` replaces visitor double-dispatch and enforces exhaustiveness.
  * Optional dense `int nodeId` fields on AST nodes allow O(1) array-indexed side tables (`opSites[expr.id()]`, `callSites[expr.id()]`) in place of `IdentityHashMap` hashing.
  * **Option 6 additionally enables a zero-dependency embedded interpreter** (no `antlr4-runtime` and no ASM required when running in `Mode.INTERPRET`).
* **Interaction with `BIP014` (`HIR`) and the Reference Oracle Invariant:**
  * `BIP014` §3.3 specifies that `Interpreter` remains deliberately simple and unoptimized as Babble's reference semantics for `BIP009` differential testing.
  * Post-`BIP014-I1`, one might ask: *could `Interpreter` simply interpret unoptimized `-O0` `HIR` instead of introducing a separate `org.babblelang.ast`?*
  * **Trade-off:** Interpreting `-O0` `HIR` avoids maintaining a second tree representation, **but weakens differential testing** — any lowering bug in `HirBuilder` (e.g., wrong `PrimitiveKind`, bad desugaring, or missed narrowing) would then affect *both* `Interpreter` and `CodeGenerator`, hiding divergences from `DifferentialTestCase` and `.batest.md`. Keeping `Interpreter` on `org.babblelang.ast` (independent of `HirBuilder`) preserves full two-path oracle independence.

### 6.2 Impact on the Babble Compiler

* **At AOT runtime (`babble-runtime.jar`):** **Zero impact across all six options.** `BIP006` (`RuntimeBoundaryTestCase`) already guarantees compiled Babble executables depend only on `java.base`. Peak throughput of compiled code (`examples/raytracer`, `babble-zstd`, `examples/babblebabble`, `Benchmarks`) is completely unaffected by the parser choice.
* **At compile time (`babblec` and JIT `Mode.COMPILE`):**
  * **Cold-start & memory:** Options 3 and 6 eliminate ANTLR4's ATN loading and static `PredictionContextCache`/DFA memory growth across long-lived `BabbleScriptEngine` instances.
  * **Packaging:** Option 6 (and 3) leaves OW2 ASM as the **sole** non-JDK dependency of `babble.jar`, simplifying distribution and future GraalVM Native Image builds of `babblec` (`BIP006` §9).
  * **Codegen & analysis ergonomics:** Strongly dependent on whether `BIP015` runs **before** or **after** `BIP014-I1` (see §6.3).

### 6.3 Side-by-Side Timeline Comparison: Pre-`BIP014` vs. Post-`BIP014-I1`

|                Dimension                 |                                 Timeline A: `BIP015` **Before** `BIP014-I1`                                 |                                                                    Timeline B: `BIP015` **After** `BIP014-I1`                                                                    |
|------------------------------------------|-------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Compiler files coupled to ANTLR4**     | **`CodeGenerator.java` (5,996 lines)** + `BabbleCompiler`                                                   | **Only `HirBuilder`** (the entire mid-end `org.babblelang.opt.*`, `HirEmitter`, `MirEmitter`, `ClassGen`, `InterfaceGen`, `ConstantPool` are already 100% detached from ANTLR4!) |
| **Total migration blast radius**         | ~41 files (including rewriting all 5,996 lines of `CodeGenerator.java` from `BabbleParser.*Context` to AST) | ~25–30 files (`Formatter`, `BabbleSession`, `analysis`, `Interpreter`, `HirBuilder`, tests) — **avoids touching `CodeGenerator` / `HirEmitter` twice**                           |
| **Impact on `BIP014-I1` (`HirBuilder`)** | `HirBuilder` is written directly against the clean sealed-record AST (no CST noise, exhaustive `switch`)    | `HirBuilder` is written first against `BabbleParser.*Context`, then migrated once to the new AST                                                                                 |
| **Value of Option 2 (ANTLR4 + AST)**     | Higher before `BIP014-I1` (protects `CodeGenerator`)                                                        | Lower after `BIP014-I1` (compiler backend is *already* isolated behind `HIR`; only `analysis` and `Interpreter` still see CST)                                                   |
| **Impact on `BIP013` / syntax velocity** | Delays `BIP014` and language features until parser/AST migration finishes                                   | Lets `BIP013` and `BIP014-I0`–`I2` land first on the working `SLL` ANTLR4 grammar, then shrinks `BIP015`'s compiler touch-points to `HirBuilder`                                 |

---

## 7. Additional Evaluation Dimensions

### 7.1 `Formatter` Trivia Preservation & Round-Trip Fidelity (`Formatter.java`)

*(Historical baseline; in `cf9ea62`, `babble-core`'s `Formatter.java` was retired in favor of [`babble-syntax`](../../../babble-syntax/)'s pure-Babble `babble/format/`, validating the Option 6 design below.)* `Formatter.java` (472 lines) relied on three parser/lexer properties:
1. A complete, ordered token list containing both code tokens and `HIDDEN`-channel comments (`COMMENT`, `MULTILINECOMMENT`).
2. Mapping parse-tree structures onto token indices (distinguishing call `(` from block `(`, unary `-` from binary `-`, separating `NL` vs. continuation `NL` vs. list `NL` vs. joined `NL`, and kept vs. dropped `;`).
3. Re-parsing the formatted output and asserting parse-tree equivalence.

* **Option 1 (ANTLR4 CST):** Works today via `CommonTokenStream` + `HIDDEN` channel; requires zero changes.
* **Option 2 (ANTLR4 + AST):** `Formatter` either stays on ANTLR4's CST/token stream or reads `SourceSpan(startToken, endToken)` on AST nodes paired with ANTLR4's token list.
* **Option 3 (JavaCC/CongoCC/CUP):** Requires configuring special-token (`SPECIAL_TOKEN`) chains (JavaCC/CongoCC) or custom trivia buffering in JFlex; round-trip CST comparison must be re-implemented.
* **Option 4 (Tree-sitter):** Lossless CST preserves all comments/whitespace natively, which is a strong fit for formatting, though FFI traversal adds boilerplate.
* **Option 5 (PEG):** Scannerless PEGs interleave whitespace/comments directly into grammar rules, making token-index-based formatting like `Formatter.java` notably more awkward unless a separate tokenizer is retained.
* **Option 6 (Hand-Written RD + Pratt):** Cleanest custom fit: `BabbleLexer` emits a flat token list with comments tagged (or on a side channel), and every AST node carries a lightweight `SourceSpan(int line, int col, int startToken, int endToken)` — preserving `Formatter`'s exact single-stack indentation and comment-alignment algorithm with round-trip AST structural equality (`record.equals`!).

### 7.2 Future IDE / LSP Support & Error-Resilient Parsing (`BIP004` §8)

`BIP004` §8 notes future interactive/editor ergonomics (completion, hover, diagnostics), which naturally extend toward a Language Server Protocol (LSP) server where input is **constantly incomplete or syntactically broken**.

* **Option 1 & 2 (ANTLR4):** ANTLR4 supports `DefaultErrorStrategy` recovery and has an external code-completion engine (`antlr4-c3`, though TypeScript-focused under `antlr-ng`). However, Babble currently uses `BailErrorStrategy` for speed; enabling resilient recovery requires switching strategies, handling null/missing children across `analysis`, and managing ANTLR4's DFA memory in a long-lived LSP daemon (`[ANTLR4-Mem]`, `[ANTLR4-Conc]`).
* **Option 3 (JavaCC/CongoCC/CUP):** Weakest LSP story; LALR(1) (CUP) in particular is notoriously difficult to make resilient on incomplete top-down edits.
* **Option 4 (Tree-sitter):** Purpose-built for incremental IDE parsing and error recovery, though GLR bottom-up recovery can struggle to assemble incomplete outer declarations compared to top-down LL (`[Kla23]`), and a separate typed AST/analyzer is still needed for Babble's `TypeChecker`/`EffectChecker`.
* **Option 5 (PEG):** Backtracking ordered choice makes partial-tree error recovery difficult without explicit recovery rules and cut operators.
* **Option 6 (Hand-Written RD + Pratt):** Industry SOTA for IDE-grade language servers (`rust-analyzer`, `javac`, `gopls`, Roslyn, TypeScript). Following `matklad`'s resilient LL + Pratt pattern (`[Kla23]`), a hand-written LL(1)/LL(2) parser can emit `ErrorExpr` / `ErrorType` sentinel nodes (similar to Go's `ast.Bad*`, `[GoParser]`), recover at synchronization tokens (`NL`, `;`, `)`), and feed partial ASTs directly into `TypeChecker` for completion and hover — and also makes `BabbleSession.classify` a clean single-pass check.

### 7.3 Future Babble Macros & Syntactic Extensibility (`BIP014-D4`)

`BIP014-D4` (§7.3) outlines Babble's direction for **Babble macros written in Babble**, compiled via `BabbleCompiler` (`-O1`) under `BIP007` `pure deterministic` sandboxing and expanding cleanly into `HIR` (or AST).

* **Option 1 (ANTLR4 CST):** Poor ergonomic fit for macros. Exposing ANTLR4's mutable `ParserRuleContext` hierarchy to Babble macro code leaks third-party internals, makes constructing synthetic syntax nodes painful, and breaks `IdentityHashMap<ParserRuleContext, ...>` side tables (`BIP014` §5).
* **Option 2 (ANTLR4 + Sealed AST) & Option 6 (Hand-Written RD + Pratt + Sealed AST):** **Strongest fit for AST-based / quasiquoted macros.** Immutable Java 21 sealed records (`org.babblelang.ast`) provide a clean, stable, Babble-owned syntax-tree API that macro functions can inspect and construct without touching parser internals. Option 6 additionally makes **token-tree macros** (Rust `macro_rules!` / proc-macro style, operating on Babble's balanced-`()` token stream!) straightforward because Babble owns the lexer and `Token` type directly.
* **Options 3, 4, 5:** Neutral to awkward; generated CSTs or FFM nodes still require a Babble-owned AST/token-tree abstraction layer before exposing a stable macro API.

---

## 8. Settled Architectural Decisions (`BIP015-D1`–`BIP015-D8`)

```mermaid
flowchart TB
    subgraph Before["Before (HEAD): ANTLR4 CST & Hash Side-Tables in babble-core"]
        direction TB
        B_G4["Babble.g4 (583 LOC)\n+ antlr4-maven-plugin + antlr4-runtime:4.13.2\n(last 3rd-party dependency in babble-core)"]
        B_CST["Generated BabbleParser.*Context CST\n• Verbose CST unwrapping & token re-parsing\n• Non-exhaustive BabbleBaseVisitor\n• 91 production + 15 test Java files"]
        B_MAP["60+ IdentityHashMap & ParseTreeProperty tables\n+ ConcurrentHashMap<ParseTree, ...> in Interpreter\n+ 2-pass BabbleSession.classify"]
        B_CEIL["Front-end ceiling-hugging cluster:\nTypeChecker (1,997), TypeAnnotations (1,985),\nInterpreter (1,980), CallSolver (1,978),\nBlockScopes (1,962), BabbleScriptEngine (1,958),\nExpressionTyper (1,947)"]
        B_G4 --> B_CST --> B_MAP --> B_CEIL
    end

    subgraph After["After (BIP015): Zero-Dependency Java 25 Pratt Parser & Sealed AST"]
        direction TB
        A_SPEC["docs/GRAMMAR.md (Canonical EBNF & 18-level Pratt table)\n+ Cross-Parser CI Parity Gate (Java <-> babble-syntax <-> Lean)"]
        A_PARSE["org.babblelang.parser (Pure Java 25, 0 external deps)\n• Hand-written Lexer (balanced-() stack ready for BIP026-P2)\n• LL(1)/LL(2) RD + 18-level Pratt Parser\n• Exact BIP062 SyntaxDiagnostics + 1-pass classify"]
        A_AST["org.babblelang.ast (Java 25 Sealed Records)\n• AstNode(int id, SourceSpan span)\n• Pre-parsed scalar/string literals & operator enums\n• Built-in forEachChild traversal hooks"]
        A_TAB["Dense O(1) AstTable<T> / IntAstTable / AtomicReferenceArray\nindexed by 0 <= node.id() < root.nodeCount()"]
        A_PASS["Consolidated Front End & Oracle Interpreter\n• Exhaustive JEP 441 switch in analysis & Interpreter\n• Front-end files comfortably below 2,000-LOC ceiling\n• FRONT_END JaCoCo gate >= 80% / >= 90%"]
        A_SPEC --> A_PARSE --> A_AST --> A_TAB --> A_PASS
    end
```

### 8.1 `BIP015-D1` (settles `BIP015-Q1`): Pure-Java 25 Lexer + LL(1)/LL(2) RD & Pratt Parser + Sealed-Record `org.babblelang.ast` (Option 6)

`babble-core` adopts **Option 6**:

1. **Direct 1-to-1 port of [`babble-syntax`](../../../babble-syntax/src/main/babble/babble/syntax/):** Implement a self-contained pure-Java 25 lexer, LL(1)/LL(2) recursive-descent parser for declarations/blocks/types/patterns/bounds, and 18-level binding-power Pratt expression parser inside `babble-core` (`org.babblelang.parser` + `org.babblelang.ast`), reusing `NumericLiterals` and `StringLiterals` so scalar and string literals are parsed **once** at AST construction time rather than re-parsed across `TypeChecker`, `TypedTreeEmitter`, and `Interpreter`.
2. **Complete removal of ANTLR4 (`Zero-Dependency Core`):** Remove `org.antlr:antlr4-runtime` and `org.antlr:antlr4-maven-plugin` from [`babble-core/pom.xml`](../../../babble-core/pom.xml) and root [`pom.xml`](../../../pom.xml). Together with `BIP074` (JDK 25 LTS baseline) and `BIP018-I2a` (zero-ASM `java.lang.classfile`), **`babble-core` and `babble-runtime` have zero third-party runtime or build dependencies** (`java.base` only).
3. **Explicit non-circular bootstrap boundary with `babble-syntax`:** `babble-syntax` precompiles its pure-Babble `babble/syntax/*.ba` and `babble/format/*.ba` modules at build time via `BabbleSyntaxBuildTool` (which invokes `babble-core` + `babble-backend-jvm`). Keeping `babble-core`'s parser in pure Java preserves a strictly acyclic Maven build with zero checked-in bootstrap binaries, while `babble-syntax` continues serving `babble -format`, `babble-lsp` (JVM & zero-JVM WasmGC), `babble -mcp`, and `examples/babblebabble`, locked in CI differential parity against `babble-core`.

### 8.2 `BIP015-D2` (settles `BIP015-Q2`): Strict Front-End AST Confinement Behind `TypedTree` and `AxiomData`

Formalizes §1.1's layering (established by `BIP014`, `BIP039`, `BIP053-I1`–`I2`, and `BIP054-I1`):

- `org.babblelang.ast` and `org.babblelang.parser` are strictly private to the front end (`BlockScopes`, `TypeChecks`, `Resolver`, `TypeAnnotations`, `TypeChecker` collaborators, `TypedTreeEmitter`, `AxiomParser`, `BabbleScriptEngine`, `BabbleSession`) and `Interpreter` (`org.babblelang.engine.impl`).
- `org.babblelang.analysis.model`, `org.babblelang.analysis.typed` (`TypedTree`), all post-typing analyzers (`EffectChecker`, `CapabilityVerifier`, `FieldInitAnalysis`, `TailCalls`, `AlgebraicVerifier`, `SizeChangeTermination`, `MatchExhaustiveness`, `TypedBugPatternAnalyzer`), `AxiomData`, `org.babblelang.ir.*`, `org.babblelang.opt.*`, and all backends remain **100% AST-free**.
- [`ArchitectureBoundaryTestCase`](../../../babble-tests/src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java) enforces both (a) zero `org/antlr/` bytecode references anywhere in production or test classes (matching `noAsmReferencesInProductionOrTestBytecode`), and (b) zero `org/babblelang/ast/` or `org/babblelang/parser/` references outside the front end and `Interpreter`.

### 8.3 `BIP015-D3` (settles `BIP015-Q3`): Sequenced Immediately After `BIP091` & Ahead of `BIP026-P2`, Paired with Front-End Consolidation

- **After `BIP091`, before `BIP026-P2`:** With [`BIP091`](../04-implemented/bip091_orthogonal-core-hir-and-pass-unification.md) having orthogonalized `HIR` (`75 → 43` variants) and cleared every middle/back-end file well below `1,940` LOC, **all 10 of the top 10 largest production files in the repository (`1,947`–`1,997` LOC)** now sit in `babble-core`'s front end and `Interpreter`. Executing `BIP015` before [`BIP026-P2`](../03-in-progress/bip026_multiline-strings-and-string-templates.md) avoids splitting `Babble.g4` into ANTLR4 lexer modes (`BabbleLexer.g4`/`BabbleParser.g4`) where every `(` and `)` in the language would push/pop modes, allowing nested `t"... $(expr) ..."` template interpolation to be written once as a ~40-line balanced-`()` lexer stack in pure Java and `babble-syntax`.
- **Front-end counterpart to `BIP091`:** Migrating the `91` ANTLR-coupled Java files from generated `BabbleParser.*Context` CST wrappers onto orthogonal sealed `org.babblelang.ast` records with pre-parsed literals, operator enums, and `forEachChild` hooks directly eliminates CST-unwrapping noise, duplicate token-parsing helpers, and `BabbleBaseVisitor` boilerplate across `TypeChecker` (`1,997`), `TypeAnnotations` (`1,985`), `Interpreter` (`1,980`), `CallSolver` (`1,978`), `BlockScopes` (`1,962`), `BabbleScriptEngine` (`1,958`), and `ExpressionTyper` (`1,947`), opening clean LOC headroom for `BIP082-I1`, `BIP054-P2`–`P4`, `BIP018-P2b`, and `BIP026-P2`–`P5`.

### 8.4 `BIP015-D4` (settles `BIP015-Q4`): Lean Typed Sealed-Record `org.babblelang.ast` in `babble-core` (Trivia & Resilient CST Decoupled to `babble-syntax`)

- `org.babblelang.ast` is a compact, immutable Java 25 `sealed interface` + `record` AST (`AstNode` carrying `int id()` and `SourceSpan span()`, partitioned into `AstFile`, `AstExpr`, `AstType`, `AstPattern`, and focused structural records `AstParam`, `AstCallArg`, `AstMatchArm`, `AstCatchArm`, `AstEnumMember`, `AstWhereClause`) — **not** a lossless green/red CST.
- Both use cases that historically argued for CST/trivia retention inside `babble-core` are now completely decoupled into [`babble-syntax`](../../../babble-syntax/) and [`babble-lsp`](../../../babble-lsp/) (`BIP084`, `BIP086`, `cf9ea62`): `babble/format/` owns trivia-preserving formatting and `#@` directives over its flat token stream, and `babble/syntax/parser_resilient.ba` owns resilient `Error*` recovery trees and doc-comment trivia for IDE/LSP features across JVM and WasmGC. `babble-core` retains only `SourceSpan` byte/line/column ranges (and `SourceTokens` slices where needed for diagnostics and future `BIP026` placeholder source text).

### 8.5 `BIP015-D5` (settles `BIP015-Q5`): `Interpreter` Evaluates `org.babblelang.ast` Directly via Exhaustive `switch`

- [`Interpreter`](../../../babble-core/src/main/java/org/babblelang/engine/impl/Interpreter.java) migrates from `BabbleBaseVisitor<Object>` over ANTLR4 CST nodes to exhaustive Java 25 pattern-matching `switch` (`JEP 441`) over `org.babblelang.ast` — **never** `-O0` `HIR`.
- Evaluating `org.babblelang.ast` directly preserves strict two-path differential-testing oracle independence from `TypedTreeEmitter`, `HirBuilder`, `HIR` optimization passes, and the JVM/Wasm backends across all eleven `BIP067` engines, while eliminating visitor virtual double-dispatch, runtime literal/operator token parsing, and full ANTLR4 CST retention in `BabbleCompiledScript` and `BabbleSession`.

### 8.6 `BIP015-D6` (settles `BIP015-Q6`): Dense Per-Tree `int id` (`0..<nodeCount`) & O(1) Array-Indexed Side Tables

- Every `AstNode` parsed within a root unit (`AstFile`, REPL snippet, or `AxiomParser` file) is assigned a dense sequential `0`-based `int id` (`0 <= id < root.nodeCount()`) monotonically during AST construction.
- Front-end per-file side tables (`ScopeAnalysis.declared`/`declaredFinals`, `FileFacts`, `LoweringMetadata`, `CallMetadata`, `HierarchyMetadata`, `EffectMetadata`, `TypingPass`, and `TypedTreeEmitter`) replace `60+` `ParseTreeProperty<T>` and `IdentityHashMap<ParserRuleContext, T>` maps with flat O(1) array-backed tables (`AstTable<T>`, `IntAstTable`, `BitSet`) sized to `root.nodeCount()`.
- Thread-safe `Interpreter` (`BIP043-I1`) replaces `ConcurrentHashMap<ParseTree, OpSite>` and `ConcurrentHashMap<ParseTree, CachedCallSite>` with lock-free `AtomicReferenceArray` caches indexed directly by `expr.id()`, eliminating hash probes and map-entry allocations on hot interpreted loops.

### 8.7 `BIP015-D7` (settles `BIP015-Q7`): Exact `BIP062` Fail-Fast Syntax Diagnostics & Single-Pass `BabbleSession.classify`

- `babble-core`'s Java lexer and Pratt parser preserve **100% byte-identical `BIP062` fail-fast syntax diagnostics** (`E0001`–`E0008`, friendly token display, expected-token hints, unclosed-delimiter secondary spans, and common-mistake help notes — matching `SyntaxDiagnostics.java`, `babble-syntax/diagnostic.ba`, and every `.batest.md` `diagnostic` golden with zero golden churn). Multi-error recovery stays strictly in `babble-syntax`'s `parseResilient` for `babble-lsp`.
- `BabbleSession.classify` becomes a single-pass classification over the Java lexer/parser (retiring the exception-driven parse + second `BabbleLexer` scan in `BabbleSession.hasTokens`), verified for 100% parity against `babble-syntax`.

### 8.8 `BIP015-D8` (settles `BIP015-Q8`): `-Pbatest` `FRONT_END` JaCoCo Gate Inclusion & Canonical `docs/GRAMMAR.md`

- Once generated ANTLR4 code is deleted in `BIP015-P5`, remove `<exclude>org.babblelang.parser.*</exclude>` from JaCoCo in [`pom.xml`](../../../pom.xml) and [`babble-core/pom.xml`](../../../babble-core/pom.xml) and route `org.babblelang.parser.*` and `org.babblelang.ast.*` into `CoverageScopes.Scope.FRONT_END` (`>= 80%` `.batest.md`-only, `>= 90%` combined line and branch coverage).
- Publish and maintain `docs/GRAMMAR.md` as Babble's authoritative human-readable lexical grammar, EBNF syntax, 18-level Pratt binding-power table, and significant-newline (`NL`) specification — serving all three hand-written parsers (`babble-core` Java, `babble-syntax` Babble, and Lean 4 `formal/BabbleFormal/Core`) and enforced by cross-parser differential parity tests in CI.

---

## 9. Settled Design Questions (`BIP015-Q1`–`BIP015-Q8`)

| Question        | Resolution                                                                                                                                                                                                                                                                                     | Settled By  |
|:----------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:------------|
| **`BIP015-Q1`** | Select **Option 6**: port `babble-syntax`'s hand-written lexer + LL(1)/LL(2) recursive-descent & 18-level Pratt parser to pure Java 25 producing a sealed-record `org.babblelang.ast`, retiring `antlr4-runtime` and `antlr4-maven-plugin` so `babble-core` has zero third-party dependencies. | `BIP015-D1` |
| **`BIP015-Q2`** | Moot / already completed by `BIP014`, `BIP039`, `BIP053-I1`–`I2`, and `BIP054-I1`; locked permanently behind `TypedTree` and `AxiomData` by `ArchitectureBoundaryTestCase`.                                                                                                                    | `BIP015-D2` |
| **`BIP015-Q3`** | Sequence immediately after landed `BIP091` and ahead of `BIP026-P2`, pairing the CST-to-AST migration with consolidating the post-`BIP091` front-end ceiling-hugging cluster (`1,947`–`1,997` LOC) so `BIP026-P2` string templates never need ANTLR4 split-grammar lexer modes.                | `BIP015-D3` |
| **`BIP015-Q4`** | Use a lean typed sealed-record AST (`org.babblelang.ast`) carrying `SourceSpan` and `int id` in `babble-core`; trivia-preserving formatting (`babble/format/`) and resilient IDE recovery trees (`parseResilient`) are owned by `babble-syntax` and `babble-lsp`.                              | `BIP015-D4` |
| **`BIP015-Q5`** | Keep `Interpreter` walking `org.babblelang.ast` directly via exhaustive Java 25 `switch` (never `-O0` `HIR`), preserving strict two-path differential-testing oracle independence from `TypedTreeEmitter` and `HirBuilder`.                                                                    | `BIP015-D5` |
| **`BIP015-Q6`** | Assign dense sequential `0`-based `int id`s (`0..<nodeCount`) on `org.babblelang.ast` nodes at parse time, replacing `ParseTreeProperty` / `IdentityHashMap` in `analysis` with O(1) `AstTable` arrays and `ConcurrentHashMap` in `Interpreter` with `AtomicReferenceArray` site caches.       | `BIP015-D6` |
| **`BIP015-Q7`** | Preserve 100% byte-identical `BIP062` fail-fast syntax diagnostics (`E0001`–`E0008`, multi-span delimiter tracking, hints) and single-pass `BabbleSession.classify` in `babble-core` (zero `.batest.md` golden churn), while `babble-syntax` owns multi-error IDE resilience.                  | `BIP015-D7` |
| **`BIP015-Q8`** | Include `org.babblelang.parser.*` and `org.babblelang.ast.*` in `-Pbatest`'s `FRONT_END` JaCoCo `>= 80%` / `>= 90%` gate once ANTLR4 codegen is removed, and publish a canonical `docs/GRAMMAR.md` EBNF & Pratt precedence specification.                                                      | `BIP015-D8` |

---

## 10. Staged Strangler-Fig Implementation Plan (`BIP015-P1`–`BIP015-P5`)

Every phase lands as a self-contained, compile-clean PR passing all eleven `BIP067` engines, `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, `AxiomsTestCase`, and the 7-scope `-Pbatest` JaCoCo gate, with **zero changes to `.batest.md` behavioral assertions or IR/WAT/diagnostic goldens**:

| Phase           | Deliverables                                                                                                                                      | Key Modules / Files                                                                                                                                                                                                                                                                | Verification & Exit Criteria                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
|:----------------|:--------------------------------------------------------------------------------------------------------------------------------------------------|:-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|:-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP015-P1`** | **`org.babblelang.ast` & Pure-Java Lexer + LL(1)/LL(2) RD/Pratt Parser + Differential Parity Oracle (`BIP015-D1`, `D4`, `D6`, `D7`)**             | `org.babblelang.ast.*` (`AstNode`, `AstFile`, `AstExpr`, `AstType`, `AstPattern`, `AstTable`, `IntAstTable`), `org.babblelang.parser.*` (Java lexer, RD/Pratt parser, `BIP062` `SyntaxDiagnostics`, single-pass `classify`, reusing `NumericLiterals` & `StringLiterals`)          | Purely additive (ANTLR4 still active). `ParserParityTestCase` verifies 100% parse, `SourceSpan`, pre-parsed literal, `classify`, and byte-identical `BIP062` diagnostic parity against both ANTLR4 and `babble-syntax` across every `.ba` file in the monorepo and every `.batest.md` case, plus deep-nesting & malformed-token fuzzing.                                                                                                                                                               |
| **`BIP015-P2`** | **Standalone Cutovers (`AxiomParser`, `BabbleSession.classify`) & `int nodeId` Side-Table Decoupling (`BIP015-D6`, `D7`)**                        | `AxiomParser`, `BabbleSession`, `ScopeAnalysis`, `FileFacts`, `LoweringMetadata`, `CallMetadata`, `HierarchyMetadata`, `EffectMetadata`, `TypingPass`                                                                                                                              | `AxiomParser` (`curated.ba` / `builtins.ba` → `AxiomData`) and `BabbleSession.classify` run 100% ANTLR-free on `org.babblelang.ast` (`AxiomsTestCase` & REPL tests green). `ScopeAnalysis` and typing metadata tables re-key onto dense `int nodeId` `AstTable`s (with a temporary CST index bridge for remaining ANTLR walkers).                                                                                                                                                                      |
| **`BIP015-P3`** | **Thread-Safe `Interpreter` Migration onto `org.babblelang.ast` (`BIP015-D5`, `D6`)**                                                             | `org.babblelang.engine.impl.*` (`Interpreter`, `EnumInterpreter`, `InterpretedClassBody`, `InterpreterArrayOps`, `InterpreterDestructure`, `InterpreterFrames`, `InterpreterState`, `InterpreterTensorOps`, `Function`, `BabbleCompiledScript`)                                    | `Interpreter` replaces `BabbleBaseVisitor<Object>` and `ConcurrentHashMap<ParseTree, ...>` with exhaustive Java 25 `switch` over `org.babblelang.ast` and lock-free `node.id()` `AtomicReferenceArray` `opSites`/`callSites` caches; `Interpreter.java` drops comfortably below its `1,980`-LOC ceiling; `INTERPRETER` JaCoCo scope stays `>= 98%`; 100% 11-engine parity + multi-threaded `raytracer` render green.                                                                                   |
| **`BIP015-P4`** | **Front-End Analysis Cutover (`BlockScopes` → `Resolver` → `TypeChecker` → `TypedTreeEmitter`) & Ceiling Consolidation (`BIP015-D1`–`D4`, `D6`)** | `BlockScopes`, `EnumScopes`, `PatternScopes`, `TypeChecks`, `Resolver`, `TypeNode`, `TypeAnnotations` (`Slice*`/`Tensor*`/`Tuple*`/`ScalarBoundParser`/`EffectModifiers`), `TypeChecker` & typing/solver collaborators, `TypedTreeEmitter`, `BabbleScriptEngine`, `BabbleCompiler` | All `91` front-end Java files cut over to `org.babblelang.ast` + direct `node.id()` `AstTable` indexing; temporary `P2`/`P3` bridge deleted; CST-unwrapping and duplicate literal/operator re-parsing consolidated so `TypeChecker` (`1,997`), `TypeAnnotations` (`1,985`), `CallSolver` (`1,978`), `BlockScopes` (`1,962`), `BabbleScriptEngine` (`1,958`), and `ExpressionTyper` (`1,947`) all gain substantial LOC headroom; byte-identical `TypedTree`, `HIR`, `.class`, `.wasm`, and `scene.ppm`. |
| **`BIP015-P5`** | **ANTLR4 Removal, Zero-Dependency Boundary Gate, `FRONT_END` JaCoCo Promotion & `docs/GRAMMAR.md` (`BIP015-D1`, `D2`, `D8`)**                     | Delete `Babble.g4`; update `pom.xml`, `babble-core/pom.xml`, `CoverageScopes`, `ArchitectureBoundaryTestCase`, `ParserGrammarTestCase`; add `docs/GRAMMAR.md`; update `README.md`, `AGENTS.md`, `docs/ARCHITECTURE.md`                                                             | Zero `org.antlr.*` dependencies or bytecode references anywhere in the reactor; `org.babblelang.parser.*` and `org.babblelang.ast.*` confined to front end/`Interpreter` and passing `-Pbatest` `FRONT_END` JaCoCo (`>= 80%` `.batest.md`-only, `>= 90%` combined); `docs/GRAMMAR.md` published; `Benchmarks` compile-time & interpreter A/B non-regressing; promote `BIP015` to `04-implemented/`.                                                                                                    |

### 10.1 Verification & Risk Controls

1. **Differential parse & diagnostic lock (`babble-core` ↔ `babble-syntax` ↔ Lean `BabbleFormal/Core`):** Every syntax and diagnostic edge case (`E0001`–`E0008`, `E0126`, `0x`/`0b`/`0o`/hex-float/`F16`/`BF16`/`_` literals, `"""..."""`/`r"..."` dedenting & escapes, significant-newline continuation rules, 2-token lookaheads for named args / function-type param names / `effectTarget`, `where` dim refinements, and `BabbleSession.classify` `EMPTY`/`INCOMPLETE`/`COMPLETE` states) is asserted identical across `babble-core` and `babble-syntax`.
2. **Recursion-depth & adversarial input safety (`BIP032`):** Guard recursive-descent and Pratt nesting depth cleanly so pathologically nested `((((...))))` or malformed inputs raise a clean `ParseFailure` / `BabbleException` rather than an uncaught `StackOverflowError` crashing long-lived `-crib` or `BabbleCoreOracle` workers.
3. **Strict oracle independence (`BIP015-D5`):** `ArchitectureBoundaryTestCase` continues to forbid any reverse dependency between `org.babblelang.engine.impl` (`Interpreter`) and `org.babblelang.ir` / `org.babblelang.opt` / `org.babblelang.compiler`, keeping `Interpreter` and `HirBuilder` completely independent past `ScopeAnalysis`.

### 10.2 Relationship to Other BIPs

- **Completes the front-end half of [BIP091](../04-implemented/bip091_orthogonal-core-hir-and-pass-unification.md):** Where `BIP091` compressed `HIR` (`75 → 43` sealed variants) and eliminated middle/back-end ceiling files, `BIP015` replaces generated ANTLR4 CST classes and hash side tables with an orthogonal sealed-record `org.babblelang.ast` + dense `int id` `AstTable`s across the remaining front-end/interpreter ceiling cluster.
- **Simplifies & unblocks [BIP026](../03-in-progress/bip026_multiline-strings-and-string-templates.md) (`BIP026-P2`–`BIP026-P5`):** Eliminates `BIP026` §5.1's ANTLR4 `BabbleLexer.g4`/`BabbleParser.g4` split-grammar lexer-mode requirement; nested `t"... $(expr) ..."` template lexing becomes a ~40-line balanced-`()` delimiter stack in `org.babblelang.parser` and `babble-syntax`.
- **Complements [BIP084](../04-implemented/bip084_formatter-directives.md) & [BIP086](../04-implemented/bip086_babble-lsp-and-wasm.md) (`babble-syntax` & `babble-lsp`):** Shares the exact LL(1)/LL(2) + 18-level Pratt grammar and `BIP062` diagnostic model already proven in `babble-syntax` while keeping `babble-core` pure Java (zero bootstrap cycle) and speeding up `BabbleCoreOracle` cold start and memory footprint in long-lived `-lsp`/`-mcp`/`-crib` daemons (zero ANTLR ATN/DFA cache growth).
- **Completes [BIP018](../03-in-progress/bip018_tracking-java-improvements.md) & [BIP074](../04-implemented/bip074_upgrading-minimum-jdk-to-25.md)'s zero-dependency compiler vision:** Alongside `BIP018-I2a` (`java.lang.classfile` replacing ASM) and `BIP025` (zero-dependency Wasm 3.0 codegen), retiring `antlr4-runtime` makes Babble's entire core compiler and runtime (`babble-runtime`, `babble-core`, `babble-backend-jvm`, `babble-backend-wasm`) 100% pure JDK 25 (`java.base` only).
- **De-risks [BIP082](../04-implemented/bip082_type-safe-unboxed-flagsets.md) (`BIP082-I1`), [BIP054](../03-in-progress/bip054_java-interop-on-a-sound-core.md) (`BIP054-P2`–`BIP054-P4`), and [BIP018](../03-in-progress/bip018_tracking-java-improvements.md) (`BIP018-P2b`):** Opens front-end LOC headroom and replaces non-exhaustive CST visitors with compiler-checked sealed-record `switch` dispatch for upcoming syntax and typing extensions.

---

## 11. Bibliography

- **`[PHF14]`** Terence Parr, Sam Harwell, and Kathleen Fisher. *"[Adaptive LL(\*) Parsing: The Power of Dynamic Analysis](https://2014.splashcon.org/details/splash2014-artifacts/15/Adaptive-LL-Parsing-The-Power-of-Dynamic-Analysis)."* In **OOPSLA '14**, October 2014 (recipient of the [2024 ACM SIGPLAN Most Influential OOPSLA Paper Award](https://www.sigplan.org/Awards/OOPSLA/)).
  - **Summary:** Introduces the `ALL(*)` parsing algorithm underlying ANTLR4, moving grammar analysis to parse-time lookahead DFAs to handle arbitrary non-left-recursive CFGs and direct left recursion with linear performance in practice.
  - **Contribution to `BIP015`:** Explains both why ANTLR4 was valuable pre-`BIP012` and why its dynamic ATN/DFA machinery is largely unneeded once `BIP012` reduced `Babble.g4` to pure `SLL` LL(1)/LL(2) (§2.3, §4 Option 1).
- **`[ANTLR4]`** ANTLR4 Official Project. *[Download ANTLR (v4.13.2)](https://www.antlr.org/download.html)* and *[GitHub Releases](https://github.com/antlr/antlr4/releases)*.
  - **Summary:** Documents ANTLR 4.13.2 (released August 3, 2024) as the latest official release, its 10 target runtimes, and its versioning policy requiring parser regeneration across minor updates.
  - **Contribution to `BIP015`:** Establishes that Babble is already on the latest upstream ANTLR4 version with no newer 4.x/5.x release available (§3).
- **`[GHSA-ANTLR]`** GitHub Advisory Database. *[GHSA-w346-wxvq-p3xr / CVE-2026-13503: Path traversal in ANTLR4 `TokenVocabParser`](https://github.com/advisories/ghsa-w346-wxvq-p3xr)*, June 28, 2026.
  - **Summary:** Unreviewed advisory reporting a path traversal in `tool/src/org/antlr/v4/parse/TokenVocabParser.java` affecting ANTLR4 up to 4.13.2, noting no upstream response or patch.
  - **Contribution to `BIP015`:** Provides a concrete, accurately scoped maintenance-velocity signal for upstream `antlr/antlr4` while clarifying that `antlr4-runtime` is unaffected (§3).
- **`[ANTLR4-SLL]`** ANTLR4 Documentation & Issue Tracker. *[Issue #192: Two-stage `SLL` → `LL` parsing](https://github.com/antlr/antlr4/issues/192)* and *[ANTLR4 General FAQ](https://github.com/antlr/antlr4/blob/master/doc/faq/general.md)*.
  - **Summary:** Describes ANTLR4's recommended two-stage `PredictionMode.SLL` → `LL` parsing strategy to avoid full `LL` prediction cost on deterministic grammars.
  - **Contribution to `BIP015`:** Contextualizes Babble's current `BabbleScriptEngine.parse` fast path and `ParserGrammarTestCase` pure-`SLL` invariant (§2.2, §4 Option 1).
- **`[ANTLR4-Mem]`** ANTLR4 Issue Tracker. *[Issue #499: Memory Leak in `PredictionContextCache`](https://github.com/antlr/antlr4/issues/499)* and *[Issue #2182: Cache keeps growing across multiple files](https://github.com/antlr/antlr4/issues/2182)*.
  - **Summary:** Documents how ANTLR4's static lookahead DFA and `PredictionContextCache` accumulate states across parses in long-lived processes unless cleared via `clearDFA()`.
  - **Contribution to `BIP015`:** Grounds the long-lived engine/LSP memory trade-off for Options 1 and 2 (§4, §6.2, §7.2).
- **`[ANTLR4-Conc]`** ANTLR4 Issue Tracker. *[Issue #4344: Concurrent Parsing Bottlenecks](https://github.com/antlr/antlr4/issues/4344)*.
  - **Summary:** Reports synchronization contention in shared `PredictionContextCache` / DFA structures during multi-threaded parsing in Java.
  - **Contribution to `BIP015`:** Highlights concurrency considerations for future multi-threaded compilation or LSP servers under ANTLR4 (§3, §4, §7.2).
- **`[TVL]`** Sam Harwell / Tunnel Vision Laboratories. *[`tunnelvisionlabs/antlr4`: Optimized Fork of ANTLR 4](https://github.com/tunnelvisionlabs/antlr4)*.
  - **Summary:** An optimized Java fork of ANTLR4 featuring fully-reduced `PredictionContextCache` graphs and multi-threaded performance improvements.
  - **Contribution to `BIP015`:** Evaluated in the ANTLR4 version/fork audit (§3) as an alternative to upstream 4.13.2.
- **`[ANTLR-NG]`** Mike Lischke. *[`antlr-ng/antlr-ng`: Next Generation ANTLR](https://github.com/mike-lischke/antlr-ng)* and *[`antlr4-c3`: Code Completion Core](https://github.com/mike-lischke/antlr4-c3)*.
  - **Summary:** A TypeScript/Node.js port and continuation of the ANTLR4 tool and ecosystem (`antlr4ng`, `antlr4-c3`), launched in 2025.
  - **Contribution to `BIP015`:** Evaluated in §3 and §7.2 as both an ecosystem maintenance signal and a reference point for ANTLR-based code completion.
- **`[JavaCC]`** / **`[JJTree]`** JavaCC Project. *[JavaCC Home](https://javacc.github.io/javacc/)*, *[GitHub](https://github.com/javacc/javacc)*, and *[JJTree Documentation](https://javacc.github.io/javacc/documentation/jjtree.html)*.
  - **Summary:** Classic LL(k) parser generator for Java producing standalone, zero-runtime-dependency parsers and optional `JJTree` parse trees.
  - **Contribution to `BIP015`:** Baseline LL(k) alternative generator evaluated in Option 3 (§4, §5).
- **`[CongoCC]`** Jonathan Revusky / Congo Community. *[`congo-cc/congo-parser-generator`](https://github.com/congo-cc/congo-parser-generator)* and *[legacy `javacc21/javacc21`](https://github.com/javacc21/javacc21)*.
  - **Summary:** Modernized fork/successor to JavaCC generating dependency-free Java parsers with context-sensitive lexing and built-in tree generation.
  - **Contribution to `BIP015`:** Modernized JavaCC alternative evaluated in Option 3 (§4, §5).
- **`[JFlex]`** JFlex Project. *[JFlex: The Fast Scanner Generator for Java](https://www.jflex.de/)*, *[GitHub](https://github.com/jflex-de/jflex)*, and *[Parser Integration (`CUP`, `BYacc/J`)](https://github.com/jflex-de/jflex/blob/master/docs/md/porting-and-parsers.md)*.
  - **Summary:** DFA-based Java lexer generator paired with LALR(1) parser generators (CUP / BYacc/J).
  - **Contribution to `BIP015`:** Represents the classic LALR(1) JVM parser-generator option evaluated in Option 3 (§4, §5, §7.2).
- **`[TreeSitter]`** / **`[JavaTreeSitter]`** Tree-sitter Project. *[Tree-sitter](https://tree-sitter.github.io/tree-sitter/)* and *[`tree-sitter/java-tree-sitter`](https://github.com/tree-sitter/java-tree-sitter)*.
  - **Summary:** Incremental GLR parser generator written in C/Rust for editors and tooling, with official Java bindings built on JDK 23+ FFM/`jextract` and native shared libraries.
  - **Contribution to `BIP015`:** Evaluated as Option 4 (§4, §5, §7.1, §7.2), clarifying the sharp distinction between editor-tooling suitability and pure-Java JDK 21 compiler-front-end portability.
- **`[For02]`** Bryan Ford. *"[Packrat Parsing: Simple, Powerful, Lazy, Linear Time](https://arxiv.org/abs/cs/0603077)."* In **ICFP '02**, October 2002.
  - **Summary:** Introduces packrat parsing — linear-time top-down backtracking via full memoization across input positions and grammar rules.
  - **Contribution to `BIP015`:** Establishes the $O(N \times |R|)$ memory trade-off of memoized PEG parsers evaluated in Option 5 (§4, §5).
- **`[For04]`** Bryan Ford. *"[Parsing Expression Grammars: A Recognition-Based Syntactic Foundation](https://bford.info/pub/lang/peg.pdf)."* In **POPL '04**, January 2004 (see also [Ford's Packrat/PEG hub](https://bford.info/packrat/)).
  - **Summary:** Formalizes PEGs with ordered choice (`/`), syntactic predicates (`&`, `!`), and unified scannerless recognition.
  - **Contribution to `BIP015`:** Grounds the ordered-choice semantics, silent prefix-shadowing risk, and scannerless formatting trade-offs of Option 5 (§4, §7.1).
- **`[WDM08]`** Alessandro Warth, James R. Douglass, and Todd Millstein. *"[Packrat Parsers Can Support Left Recursion](https://web.cs.ucla.edu/~todd/research/pepm08.pdf)."* In **PEPM '08**, January 2008.
  - **Summary:** Extends packrat memoization to support direct and indirect left recursion in PEGs.
  - **Contribution to `BIP015`:** Documents the extra algorithmic complexity required for left-recursive expressions in PEG parsers (§4 Option 5).
- **`[MMI14]`** Sérgio Medeiros, Fabio Mascarenhas, and Roberto Ierusalimschy. *"[Left Recursion in Parsing Expression Grammars](https://arxiv.org/html/1207.0443)."* **Science of Computer Programming**, 2014.
  - **Summary:** Provides a conservative formal semantics for left-recursive PEGs.
  - **Contribution to `BIP015`:** Complements `[WDM08]` on the theoretical and practical complexity of left-recursive PEGs (§4 Option 5).
- **`[PEP617]`** Guido van Rossum, Pablo Galindo Salgado, and Lysandros Nikolaou. *[PEP 617 — New PEG parser for CPython](https://peps.python.org/pep-0617/)* (2020) and *[CPython `InternalDocs/parser.md`](https://github.com/python/cpython/blob/main/InternalDocs/parser.md)*.
  - **Summary:** Details CPython 3.9's migration from its original LL(1) parser (`pgen`) to a custom PEG parser generator (`pegen`) to lift LL(1) grammar restrictions.
  - **Contribution to `BIP015`:** Serves as the key industry counter-example clarifying *when* a PEG migration makes sense (outgrowing LL(1)) vs. Babble's opposite `BIP012` trajectory (enforcing LL(1)/LL(2)) (§4 Option 5).
- **`[Parboiled]`** / **`[Parboiled-EOL]`** Mathias Doenitz (`sirthias`). *[`sirthias/parboiled`](https://github.com/sirthias/parboiled)* and *[Issue #175: Parboiled stopped working in Java 16](https://github.com/sirthias/parboiled/issues/175)* (comment of Jan 27, 2022).
  - **Summary:** Java PEG library using runtime ASM class rewriting; broke under Java 16+ strong encapsulation, with the author concluding it is at the end of its natural lifecycle.
  - **Contribution to `BIP015`:** Eliminates Parboiled as a viable Java 21 PEG option (§4 Option 5).
- **`[Mouse]`** Roman R. Redziejowski. *[Mouse PEG Parser Generator for Java](https://www.romanredz.se/Mouse/index.htm)* and *"[Mouse: From Parsing Expressions to a Practical Parser](https://www.romanredz.se/papers/CSP2009.Mouse.pdf)"* (CSP 2009).
  - **Summary:** Transcribes PEGs into standalone recursive-descent Java procedures with optional light memoization instead of full packrat tables.
  - **Contribution to `BIP015`:** Evaluated as the zero-runtime Java PEG generator in Option 5 (§4, §5).
- **`[PetitParser]`** / **`[Autumn]`** Java PEG Combinator Libraries: *[`petitparser/java-petitparser`](https://github.com/petitparser/java-petitparser)* and Nicolas Laurent, *[`norswap/autumn`](https://github.com/norswap/autumn)* (*"[Parsing Expression Grammars Made Practical](https://arxiv.org/html/1509.02439v2)"*, 2015).
  - **Summary:** Object-oriented Java parser-combinator libraries implementing PEG-based parsing with dynamic grammar composition and left-recursion support (`Autumn`).
  - **Contribution to `BIP015`:** Evaluated as Java PEG runtime libraries in Option 5 (§4, §5).
- **`[Pra73]`** Vaughan R. Pratt. *"[Top Down Operator Precedence](https://www.semanticscholar.org/paper/Top-down-operator-precedence-Pratt/d7acf96501efafae1bac9b7975d6cb8eeb86a9c6)."* In **POPL '73**, October 1973.
  - **Summary:** Introduces top-down operator precedence (Pratt parsing), handling prefix, infix, postfix, and associativity in a compact table-driven recursive loop.
  - **Contribution to `BIP015`:** Theoretical foundation for expression parsing in Option 6 (§4 Option 6).
- **`[Nys11]`** Bob Nystrom. *"[Pratt Parsers: Expression Parsing Made Easy](https://journal.stuffwithstuff.com/2011/03/19/pratt-parsers-expression-parsing-made-easy/)"* (2011) and *Crafting Interpreters*: *[Parsing Expressions](https://craftinginterpreters.com/parsing-expressions.html)* / *[Compiling Expressions](https://craftinginterpreters.com/compiling-expressions.html)*.
  - **Summary:** Accessible Java-grounded exposition of combining recursive descent with Pratt parsing for production languages and interpreters.
  - **Contribution to `BIP015`:** Practical Java implementation reference for Option 6 (§4 Option 6).
- **`[Kla20]`** / **`[Kla23]`** Aleksey Kladov (`matklad`). *"[Simple but Powerful Pratt Parsing](https://matklad.github.io/2020/04/13/simple-but-powerful-pratt-parsing.html)"* (2020) and *"[Resilient LL Parsing Tutorial](https://matklad.github.io/2023/05/21/resilient-ll-parsing-tutorial.html)"* (2023).
  - **Summary:** Formulates Pratt parsing via left/right binding-power pairs and demonstrates how hand-written top-down LL + Pratt parsers achieve IDE-grade error resilience and partial syntax trees.
  - **Contribution to `BIP015`:** Direct architectural reference for Option 6's expression loop, error recovery, and future LSP suitability (§4 Option 4 & Option 6, §7.2, `BIP015-Q4`).
- **`[GCC34]`** / **`[Clang]`** / **`[Javac]`** / **`[GoParser]`** / **`[Rustc]`** Production Hand-Written Recursive-Descent Parsers:
  *[GCC 3.4 Release Notes](https://gcc.gnu.org/gcc-3.4/changes.html)* · *[Clang Features and Goals](https://clang.llvm.org/features.html)* · *[OpenJDK `JavacParser.java`](https://github.com/openjdk/jdk/blob/master/src/jdk.compiler/share/classes/com/sun/tools/javac/parser/JavacParser.java)* · *[Go `go/parser`](https://pkg.go.dev/go/parser)* · *[Rust `rustc-dev-guide`](https://github.com/rust-lang/rustc-dev-guide/blob/main/src/overview.md?plain=1)*.
  - **Summary:** Documents why major production compilers either started with or migrated from parser generators (GCC 3.4 from Yacc/Bison) to hand-written recursive descent: diagnostics, error recovery, performance, and maintainability.
  - **Contribution to `BIP015`:** Establishes real-world compiler precedent for Option 6 and error-resilient `Bad*` AST nodes (§4 Option 6, §7.2).
- **`[JEP395]`** / **`[JEP409]`** / **`[JEP440]`** / **`[JEP441]`** OpenJDK Java 21 Algebraic Data Type JEPs:
  *[JEP 395: Records](https://openjdk.org/jeps/395)* · *[JEP 409: Sealed Classes](https://openjdk.org/jeps/409)* · *[JEP 440: Record Patterns](https://openjdk.org/jeps/440)* · *[JEP 441: Pattern Matching for `switch`](https://openjdk.org/jeps/441)*.
  - **Summary:** Finalized in Java 16–21, providing compact immutable records, closed sealed hierarchies, deconstruction patterns, and exhaustiveness-checked `switch` expressions.
  - **Contribution to `BIP015`:** Key language enabler for a Babble-owned sealed-record AST in Options 2 and 6, directly paralleling `BIP014`'s `HIR` design (§4, §6.1, §7.3).
