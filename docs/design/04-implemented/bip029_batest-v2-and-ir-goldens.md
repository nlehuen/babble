# BIP029: `.batest.md` v2 format and unified HIR/MIR golden testing

|                |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
|----------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**        | 029                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Date**       | 2026-11-23                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| **Status**     | Implemented (`BIP029-Q1`–`Q13` → `BIP029-D1`–`D13` settled; `BIP029-I1`–`I7` implemented; `IrTier.MIR` / `MirCanonicalPrinter` subsequently retired by [BIP039](../06-archived/bip039_mir-deorbitation.md), which unified compiler IR goldens on `hir -O0`/`-O1`/`-O2` and `wat`; `IrTier.JVM` `jvm` names blocks added for [BIP065](bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md), §3.8)                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Depends on** | Systematic `.batest` harness ([bip009_test-coverage.md](../06-archived/bip009_test-coverage.md)), typed `HIR`, `HirPrinter`, `-O0`/`-O1` Nanopass pipeline (`BIP014-I1`–`I2`, `BIP014-I4`, `BIP014-D9`), and planned Tier 2 SSA `MIR` ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md), `BIP014-I3`, `BIP014-I5`), unified E-graph pass ([bip027_tackling-complexity-in-the-compiler.md](../06-archived/bip027_tackling-complexity-in-the-compiler.md), `BIP027-I2`), `HirTryNormalize` ([bip028_exception-handling.md](bip028_exception-handling.md))                                                                                                                                                                                                                                                                                   |
| **Scope**      | Redesigned, readable, extensible `.batest.md` v2 specification format (named `##` cases, prose documentation, explicit `stdout`/`stderr`/`error` blocks with uniform `DOTALL` `regex` flag, case-scoped virtual modules, `babble session` inputs, extensible IR/artifact blocks); unified compiler IR dumping & observation architecture (`IrTier`, `IrTarget`, `IrDumpable`, `IrSnapshot`, `IrObserver`) spanning `HIR` (`-O0`/`-O1`/`-O2`) and upcoming `BIP014-I3` SSA `MIR` (`-O2`, `before`/`after:<Pass>`/`final`); canonical preamble- and ID-independent printers (`HirCanonicalPrinter` and the `MirCanonicalPrinter` contract); 3-JVM/4-JVM Surefire and `-Pbatest` `BatestCoverageReporter` integration; guarded IR-only update mode (`-Dbatest.updateIr=true`); and lossless migration of all 103 existing `.batest` files (`2,060` cases) to `.batest.md` |

---

## 1. Summary & Motivation

### 1.1 Why `.batest` v1 (`BIP009`) has reached its limit

`BIP009` established Babble's data-driven `.batest` corpus — now **`103` files / `2,060` cases** verified by a 3-way execution oracle (`interpret`, `compile -O0`, `compile -O1` with `HirVerifier` + ASM `CheckClassAdapter`) and 5-scope JaCoCo reporting (`mvn -q verify -Pbatest`).

As Babble's compiler has evolved (`BIP014-I1`–`I2` `HIR`, `BIP014-I4` `ScalarReplacePass` & `FbipReusePass`, `BIP027-I2` E-graph simplification, `BIP028` `HirTryNormalize`) and prepares for **`BIP014-I3`** (per-function SSA `MIR` under `-O2`), **`BIP014-I5`** (SSA `aegraph`), and **`BIP025`** (WebAssembly backend), six structural limitations of the v1 `.batest` format have become clear:

1. **Cryptic punctuation delimiters don't scale.** v1 relies on ad-hoc ASCII art markers: `========== foo.ba ==========`, `{{{{{`, `----------`, `}}}}}`, and `~~ `. Adding IR golden blocks, per-pass snapshots, MIR dumps, or case metadata by bolting on more punctuation degrades readability and makes specs harder for humans and LLMs to author and audit.
2. **Unnamed test cases.** Cases have no real names — only fragile `#index` and `:line` coordinates (`case #4 (line 66)`). Reviewers have to read comments inside the code block to understand intent, JUnit trees show anonymous numbers, and `-Dbatest.filter` cannot select a case by name.
3. **Conflated behavioral outcomes.** Everything after `}}}}}` is a single raw string matched against *either* stdout, warnings, *or* a normalized error message. A buggy test that prints `"Type error: expected int, got string"` satisfies a case meant to assert a compile-time error, and you cannot put explanatory comments after `}}}}}` without turning them into expected stdout.
4. **No way to assert compiler IR transformations — silent optimization regressions pass 100% of `.batest`.** Today, `.batest` checks only behavioral equivalence (`interpret == -O0 == -O1`). If an optimization in `HirEGraphSimplifyPass`, `InlinePass`, `HirDcePass`, or `HirLicmPass` silently stops firing, every `.batest` test still passes. Only scattered Java string tests in [`OptimizerTestCase.java`](../../../babble-tests/src/test/java/org/babblelang/tests/OptimizerTestCase.java) inspect `HirPrinter.print(...)`, using brittle `contains(...)` / `indexOf(...)` checks.
5. **Upcoming `BIP014-I3` SSA `MIR` needs first-class dumping & golden testing from day one.** `BIP014-I3` introduces Tier 2 per-function SSA `MIR` (basic blocks with block parameters, `SccpPass`, `GvnCsePass`, general `LicmPass`, `AliasRlePass`, `MirDcePass`, `PredicateReorderPass`, and later `BIP014-I5` `aegraph`). Debugging and testing `HIR → MIR → optimized MIR` demands **one unified IR dumping & canonicalization architecture** supporting both `HIR` and `MIR`, per-optimization-level (`-O0`, `-O1`, `-O2`), and pre-/post-pass snapshots (`before`, `after:<Pass>`, `final`).
6. **File-only virtual modules and rigid metadata.** Virtual modules (`========== mod.ba ==========`) can only be declared globally in the file preamble, never scoped to a single case, and directives like `;; LARGE: <reason>` are smuggled inside Babble comments rather than structured block metadata.

### 1.2 What `BIP029` introduces

`BIP029` replaces v1's punctuation markers with a **clean, constrained Markdown-fenced `.batest.md` specification format** (`BIP029-D1`–`D4`) backed by a **unified multi-tier IR observation and canonical printing pipeline** (`HIR` now, `MIR` in `BIP014-I3`, `BIP029-D5`–`D8`):

````markdown
# Algebraic simplification & constant folding

References: `BIP014-I2`, `BIP027-I2`, `HirEGraphSimplifyPass`.

```babble
;; babble preamble
def clamp = fn axiom pure nothrow idempotent (x: int): int -> (
    def r = if x < 0 then (0) else (x)
    return r
    r
)
```

## Idempotent collapse across Babble and JDK calls

```babble
def norm = fn (x: int): int -> (
    clamp(clamp(java.lang.Math.abs(java.lang.Math.abs(x))))
)
assert(norm(-5) == 5)
assert(norm(3) == 3)
```

```hir
;; hir -O0 fn=norm
fn norm (x:int) -> int {pure nothrow}
  (call-fn clamp (call-fn clamp (jcall Math.abs (jcall Math.abs var(x)))))
```

```hir
;; hir -O1 fn=norm
fn norm (x:int) -> int {pure nothrow}
  (call-fn clamp (jcall Math.abs var(x)))
```

## IEEE-754 double reassociation is forbidden

`(x + 1.0) + 2.0` must stay un-reassociated at both `-O0` and `-O1`.

```babble
def add3 = fn (x: double): double -> ( (x + 1.0) + 2.0 )
assert(add3(1.0) == 4.0)
```

```hir
;; hir -O0,-O1 fn=add3
fn add3 (x:double) -> double {pure nothrow}
  (+:double (+:double var(x) 1.0:double) 2.0:double)
```

## Printing output and warnings

```babble
println("hello")
```

```stdout
hello
```

## Type mismatch fails at compile time

```babble
def bad: int = "not an int"
```

```error
Type error: expected int, got string
```
````

And once `BIP014-I3` lands SSA `MIR` under `-O2`, the **exact same format** naturally expresses `MIR` goldens alongside `HIR` and execution parity:

````markdown
## Loop-invariant hoisting and GVN in SSA MIR

```babble
def newton = fn (x: double): double -> (
    def g = 0.5
    def i = 0
    while i < 12 then (
        g = 0.5 * (g + x / g)
        i += 1
    )
    g
)
assert(java.lang.Math.abs(newton(4.0) - 2.0) < 1.0e-9)
```

```mir
;; mir -O2 fn=newton
fn newton (p0: double) -> double:
  bb0(p0: double):
    v0 = const.double 0.5
    br bb1(v0, 0)
  bb1(g: double, i: int):
    v1 = cmp.lt.int i, 12
    br_if v1, bb2(), bb3()
  bb2():
    v2 = div.double p0, g
    v3 = add.double g, v2
    v4 = mul.double v0, v3
    v5 = add.int i, 1
    br bb1(v4, v5)
  bb3():
    ret g
```
````

---

## 2. Prior Art & Format Evaluation

|                                        Format / Tool                                         |                     Representative                      |                                                                                                                                                                                                                                                                                                          Strengths (`+`)                                                                                                                                                                                                                                                                                                          |                                                     Weaknesses / Lessons for Babble (`-`)                                                      |
|----------------------------------------------------------------------------------------------|---------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------|
| **Constrained Markdown Fenced Specs (`.batest.md`)** *(Selected — `BIP029-D1`, `BIP029-D2`)* | Rustdoc, Zig/Dart spec tests, CommonMark literate tests | `+` Renders natively on GitHub, VS Code, IntelliJ, and LLM UIs with syntax highlighting.<br>`+` One uniform extensible block grammar (```` ```<kind> [attrs...] ````) handles Babble code, modules, sessions, `stdout`, `stderr`, `error`, `hir`, `mir`, future `bytecode`/`wat`.<br>`+` Built-in escaping via fence length (```` ```` ````) — zero delimiter collisions with *any* output or code.<br>`+` Named `##` cases and free prose documentation outside fences. | `-` Adds a closing ```` ``` ```` line per block.<br>`-` Requires a one-shot mechanical migration of the 103 existing v1 `.batest` files (`BIP029-I3`). |
| **Line-Headed Section Format (`===` / `---`)**                                               | Go `txtar`, Tree-sitter corpus, Cranelift `.clif`       | `+` Slightly fewer closing delimiter lines.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | `-` No built-in escaping if stdout or multiline strings contain `---`/`===`; plain text in GitHub/editors; prose needs `;;` prefixes.          |
| **LLVM `FileCheck` + `update_test_checks.py`**                                               | LLVM `opt` tests                                        | `+` Function-scoped checks + automated bless tool; supports targeted negative checks (`CHECK-NOT`).                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               | `-` Embedding `; CHECK:` inside Babble source pollutes source code; adopted instead as an opt-in `check` block flag (`BIP029-D4`).             |
| **Sidecar Golden Files (`.mir` / `.hir`)**                                                   | rustc `tests/mir-opt/`                                  | `+` Separates source and IR dumps.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                | `-` Fragments one logical test across multiple files, hurting `.batest`'s single-file auditability (`babble-tests/src/test/batest/AGENTS.md`). |

---

## 3. The `.batest.md` v2 Specification

### 3.1 File Structure (`BIP029-D1`, `BIP029-D2`)

Test files live under `babble-tests/src/test/batest/` with the extension **`.batest.md`** (UTF-8, `\r\n` normalized to `\n`). Each file consists of:

1. **File header (before the first `## ` heading):**
   - Optional `# <File Title>` heading and free Markdown prose (description, `BIP###` references, notes). Ignored by the runner and excluded from code-character budgets.
   - Zero or more file-level fenced blocks:
     - `babble preamble [large="..."]` — shared Babble code prepended to each case (`BIP009-D2`). At most one `babble preamble` block per file.
     - `babble module=<path> [large="..."]` — shared virtual module visible to all cases in the file (`LogicalPaths.normalize(<path>)`; duplicates rejected).
2. **One or more test cases**, each started by a level-2 heading outside any fence:

   ```markdown
   ## <Case Name>
   ```

   followed by optional prose documentation and a sequence of fenced blocks describing the case's input(s), optional case-scoped modules, expected behavioral outcomes (`stdout`/`stderr`/`error`), and optional IR assertions (`hir`/`mir`).

Level-1 (`# `) and level-3+ (`### `) headings outside fences are documentation prose. Only `## ` outside fences opens a new test case.

### 3.2 Fence & First-Line Option Directive Grammar

A fenced block opens with a line matching `` ^(`{3,})\s*(\S+)\s*$ `` (at most 3 leading spaces; **only the block kind** on the opening fence line) and closes with the first subsequent line matching `` ^`{N,}\s*$ `` where $N$ is at least the opening backtick count. Unclosed fences and options placed on the opening fence line fail fast at parse time with file and line number.

Because Markdown renderers (GitHub, Antigravity) hide text after the language name on an opening fence line, **block options are placed on the first line inside the block** as a comment directive: `<comment> <kind> <options>`:
- `;; <kind> <options>` for Babble-family blocks (`babble`, `hir`, `mir`)
- `# <kind> <options>` for output/error blocks (`stdout`, `stderr`, `error`)

Options are space-separated **tokens** (bare flags such as `preamble`, `session`, `regex`, `-O1`, `key=value` / `key="quoted value"` pairs, or the `backend:jvm` / `backend:wasm` selector of outcome blocks, §3.4). Blocks that need no options omit the directive line completely.

|              Scope               |                            Block kind + first-line directive                            |                                                                                                                                                          Purpose                                                                                                                                                           |
|----------------------------------|-----------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **File header**                  | `babble` + `;; babble preamble [large="..."]`                                           | Shared preamble prepended to every case (`< 800` code chars unless `large="..."`).                                                                                                                                                                                                                                         |
| **File header / Case**           | `babble` + `;; babble module=<path> [large="..."]`                                      | Virtual module `<path>` (`.ba`). Inside a case, scoped to that case only (overrides a file-level module of the same path).                                                                                                                                                                                                 |
| **Case**                         | `babble` (optional `;; babble large="..."`)                                             | Single-compilation-unit Babble test snippet (`< 400` code chars unless `large="..."`).                                                                                                                                                                                                                                     |
| **Case**                         | `babble` + `;; babble session [large="..."]`                                            | Sequential `BabbleSession` input. Multiple session blocks in one case execute in order on the same session (replacing v1's `----------`). Cannot mix plain `babble` and `;; babble session` in the same case.                                                                                                              |
| **Case**                         | `babble` + `;; babble equivalent [-O<levels>] [<target>...] [large="..."]`              | Babble program that must compile to the same canonical `HIR` as the case after the optimizations of each listed level (default `-O2`), on each listed target (default `module`), up to the renaming of locals, and behave like the case in every JVM mode (§3.7, `BIP029-D12`). Any number per case; not on session cases. |
| **Case**                         | `stdout` (optional `# stdout [regex] [backend:<jvm\|wasm>]`)                            | Expected normalized stdout (`context.getWriter()`). When omitted, asserts **nothing** is printed to stdout (`""`).                                                                                                                                                                                                         |
| **Case**                         | `stderr` (optional `# stderr [regex] [backend:<jvm\|wasm>]`)                            | Expected normalized non-fatal stderr (`context.getErrorWriter()`, e.g., `Warning: ...`). When omitted, asserts **nothing** is printed to stderr (`""`).                                                                                                                                                                    |
| **Case**                         | `error` (optional `# error [regex] [backend:<jvm\|wasm>]`, e.g. `# error backend:wasm`) | Expected fatal compile-time or runtime failure (`Kind.USER_ERROR`, normalized exception message). When omitted, asserts the case **succeeded** (`Kind.OK`).                                                                                                                                                                |
| **Case**                         | `hir` + `;; hir <opt-levels> <target> [stage=...] [in=<mod>]`                           | Canonical `HIR` assertion verified at `<opt-levels>` (`-O0`, `-O1`, `-O0,-O1`, `-O2`).                                                                                                                                                                                                                                     |
| **Case** *(retired by `BIP039`)* | `mir` + `;; mir <opt-levels> <target> [stage=...] [in=<mod>] [regex\|check]`            | Former canonical SSA `MIR` assertion (`BIP014-I3`); retired by [BIP039](../06-archived/bip039_mir-deorbitation.md) when `-O2` unified on `hir`.                                                                                                                                                                            |
| **Case**                         | `wat` + `;; wat <opt-levels> <target> [in=<mod>]`                                       | WebAssembly text assertion (`BIP025-I5`, verified at `-O1` and `-O2`). `bytecode` remains reserved for future bytecode allocation checks.                                                                                                                                                                                  |

Unknown block kinds, options on the opening fence line, wrong comment tokens on directive lines, duplicate behavioral blocks (e.g., two `stdout` blocks in one case, or two blocks of one kind that apply to the same backend), unknown backends (`backend:js`, `backend:-wasm`, `backend:jvm,wasm`), identical `backend:jvm` and `backend:wasm` blocks of one kind, duplicate IR targets for the same `(tier, optLevel, stage, module, target)`, or unknown flags/keys fail fast at parse time in `BatestParser` with file and line number.

### 3.3 Case Names, Slugs, and Filtering (`BatestFilter`)

- Every `## <Case Name>` heading must be non-empty; duplicate case names within the same file are rejected by `BatestParser`.
- JUnit 5 `DynamicTest` display name: `<Case Name> (line <L>)`.
- [`BatestFilter`](../../../babble-crib/src/main/java/org/babblelang/batest/BatestFilter.java) supports:
  - File substrings and globs: `algebraic_simplify`, `compiler/*.batest.md` (bare `algebraic_simplify` continues matching seamlessly!),
  - Index and line suffixes: `algebraic_simplify.batest.md#4`, `algebraic_simplify.batest.md:42`,
  - New case-name suffix: `algebraic_simplify.batest.md@idempotent` (or `algebraic_simplify@idempotent`, case-insensitive substring match against the case name).

### 3.4 Explicit Behavioral Outcome Semantics (`BIP029-D3`, `BIP029-D4`)

Every case independently checks **three** behavioral channels — `stdout`, `stderr`, and `error` — with empty/success as the zero-boilerplate default:

|        Blocks present in case        |             Expected `stdout`             |          Expected `stderr` (non-fatal)           |   Expected `Kind` / `error`   |
|--------------------------------------|-------------------------------------------|--------------------------------------------------|-------------------------------|
| *(none — silent `assert(...)` case)* | `""`                                      | `""`                                             | `OK`                          |
| `stdout`                             | Matches `stdout`                          | `""`                                             | `OK`                          |
| `stderr`                             | `""`                                      | Matches `stderr`                                 | `OK`                          |
| `stdout` + `stderr`                  | Matches `stdout`                          | Matches `stderr`                                 | `OK`                          |
| `error`                              | `""`                                      | `""`                                             | `USER_ERROR`, matches `error` |
| `stdout` + `error`                   | Matches `stdout` (printed before failing) | `""`                                             | `USER_ERROR`, matches `error` |
| `stderr` + `error`                   | `""`                                      | Matches `stderr` (e.g., warnings before failing) | `USER_ERROR`, matches `error` |
| `stdout` + `stderr` + `error`        | Matches `stdout`                          | Matches `stderr`                                 | `USER_ERROR`, matches `error` |

**Important detail on `stderr` vs. `error` for `TypeCheckException`:**
When `TypeChecker` fails, [`BabbleScriptEngine.report`](../../../babble-core/src/main/java/org/babblelang/engine/BabbleScriptEngine.java#L566-L582) writes `Warning: ...` lines and `Error: ...` lines to `context.getErrorWriter()` and throws `TypeCheckException` for the first error. To avoid forcing every compile-error test to duplicate its error message in both `stderr` and `error`, `BatestRunner` extracts non-fatal stderr lines (normalized `Warning: ...` lines and any other non-`Error: ` lines written to `errorWriter`) into `stderr`, while the fatal normalized diagnostic is checked against `error`.

**`INTERNAL_CRASH`** (`VerifyError`, uncaught JVM `NullPointerException`/`IllegalStateException` inside Babble) always fails unconditionally regardless of blocks (`BIP009`).

**Uniform `regex` matching (`BIP029-D4`):**
- v1's `~~ ` line prefix is retired.
- Any `stdout`, `stderr`, or `error` block carrying the `regex` flag (`# stdout regex`, `# stderr regex`, `# error regex`) compiles its trimmed body with `Pattern.compile(expected, Pattern.MULTILINE | Pattern.DOTALL)` and checks `matcher(actual).matches()` — so `.*` naturally spans multiple lines by default (and invalid patterns fail at parse time in `BatestParser` naming file and line).
- Blocks *without* `regex` perform exact normalized string equality (`expected.equals(actual)`). IR blocks (`hir`, `wat`, `jvm`) always do (`BIP029-D13`).

### 3.4.1 Backend-scoped outcome blocks (`BIP029-D11`)

A case runs on two **backends**: the **JVM** (`interpret`, `compile -O0`, `-O1`, `-O2`, in `BatestTestCase` and the `-crib` JVM modes) and **WebAssembly 3.0** (`wasm-O1`, `wasm-O2`, in `WasmBatestTestCase` and the `-crib` Wasm modes). Where the two are known to behave differently, a case says so where it lives, with an outcome block per backend instead of one shared block:

````markdown
## Builtin conversion called through a variable names its operand only on the JVM

```babble
def conv = byte
def f = fn (b: byte): byte -> (conv(b + 1))
println(f(byte(127)))
```

```error
# error backend:jvm
Out of the byte range: b+1 = 128
```

```error
# error backend:wasm
Out of the byte range: byte = 128
```
````

* **Selector:** `backend:jvm` or `backend:wasm` on a `stdout`, `stderr` or `error` block (combinable with `regex`). A block without it applies to both backends — the implicit `backend:jvm,wasm`, which is not spelled out. With two backends, negations (`backend:-wasm`) and lists add nothing, so they are rejected ; they can come with a third backend.
* **One block per backend and kind:** an unscoped block and a scoped one of the same kind overlap, and so do two `backend:wasm` blocks of one kind ; both are parse errors, as are identical `backend:jvm` and `backend:wasm` blocks (write one unscoped block).
* **Uncovered backend:** a backend no block of a kind covers gets that kind's default (§3.4 table) — `# error backend:wasm` alone means "fails on Wasm, succeeds on the JVM".
* **Each runner applies its own blocks** (`BatestFile.BatestCase.forBackend`, `BatestRunner.evaluateBehavioral(case, outcome, backend)`).
* **No stale divergence:** a Wasm run whose outcome also satisfies the JVM's blocks fails with `Backend-specific expectations no longer differ: merge the backend: blocks into one`, so fixing a backend forces the declaration to go.
* **Portability:** a case declaring `backend:wasm` blocks that the Wasm backend cannot compile fails, as one declaring `wat` blocks does.
* **`-crib` parity (`BIP041-D2`):** modes of one backend must still agree on every channel ; JVM-vs-Wasm agreement is checked on the channels without backend-scoped blocks only, so an undeclared divergence is still reported.

`babble-tests/src/test/batest/runtime/backend_divergences.batest.md` collects the known divergences ; `grep -rn 'backend:wasm' babble-tests/src/test/batest` lists every one.

### 3.5 Readability Budgets & `large="..."`

Readability budgets (`babble-tests/src/test/batest/AGENTS.md`) are enforced automatically by `BatestParser`:
- **Whole file (`MAX_FILE_LINES`):** at most **1,000 lines** (hard limit, no override). Exceeding 1,000 lines fails with splitting guidance asking for logically grouped, descriptively named chunks `< 1,000` lines each (not `foo_1.batest.md`, `foo_2.batest.md`, etc.).
- **Preamble & virtual modules (`MAX_PREAMBLE_CODE_CHARS`):** strictly **< 800 code characters** (Babble comments excluded), unless the first-line directive carries `large="<non-empty reason>"`.
- **Cases (`MAX_CASE_CODE_CHARS`):** combined `babble` / `;; babble session` code in a case: strictly **< 400 code characters** (Babble comments excluded), unless a `babble` block in the case carries `;; babble ... large="<non-empty reason>"`.
- Prose outside fences and all non-Babble blocks (`stdout`, `stderr`, `error`, `hir`, `mir`) do **not** count toward the Babble code-character budgets.

### 3.6 IR Block Syntax (`hir`, `mir`, `stage=`)

````markdown
```<tier>
;; <tier> <opt-levels> <target> [stage=<stage>] [in=<module-path>]
...
```
````

- **`<tier>`:** `hir` or `mir`.
- **`<opt-levels>`:** One or more comma-separated levels: `-O0`, `-O1`, `-O2`, `-O0,-O1`, `-O1,-O2`.
- **`<target>`:**
  - `fn=<name>` — top-level or local named function `<name>`
  - `fn=<Type>.<method>` — method `<method>` of class/record/object/interface `<Type>`
  - `class=<name>` / `record=<name>` / `interface=<name>` — type declaration header, body/init statements, and directly owned methods in declaration order (`BIP029-D7`)
  - `top-level` — script top-level statements
  - `module` — entire normalized module
- **`stage=<stage>` *(optional, default `final`, `BIP029-D6`)*:**
  - `stage=final` *(default)* — final IR handed to the emitter (`HirEmitter` for `hir` post-`HirTryNormalize`, `MirEmitter` for `mir` post-`MirPassManager`).
  - `stage=before` — IR right after lowering (`HirBuilder` for `hir`, `MirLowerer` for `mir`), before optimization passes run.
  - `stage=after:<PassName>` (e.g., `stage=after:HirEGraphSimplify`, `stage=after:Inline`, `stage=after:Sccp`, `stage=after:GvnCse`, `stage=after:Licm`, `stage=after:AeGraph`) — IR immediately after a specific named pass.
- **`in=<module-path>` *(optional)*:** Inspects a virtual module's compiled IR (e.g., `in=lib/math.ba`) instead of the main script.
- **Body *(`BIP029-D13`)*:** the full canonical IR of the target, compared as exact normalized text. There is no partial or `regex` mode: a reviewer reads everything a block asserts, and `-Dbatest.updateIr=true` (§5.3) can always bless it. A block whose IR differs between its levels is split into one block per level.
- **Session cases (`;; babble session`):** IR blocks are disallowed on multi-input session cases in `BIP029-I2` (parse error) to avoid ambiguity over which session input's module is captured.

Example pinning the lowered `HIR` (`stage=before`) and the optimized `HIR` of one function:

````markdown
## Constant fold and algebraic identity

```babble
def f = fn (x: int): int -> ( (x + 0) * 1 + (x - x) )
assert(f(7) == 7)
```

```stderr
Warning: Identical operands on '-' ('x')
```

```hir
;; hir -O1 fn=f stage=before
fn f (x:int) -> int {nothrow idempotent unique}
  (+:int (*:int (+:int var(x) 0:int) 1:int) (-:int var(x) var(x)))
```

```hir
;; hir -O1 fn=f
fn f (x:int) -> int {nothrow idempotent unique}
  var(x)
```
````

### 3.7 `babble equivalent` blocks (`BIP029-D12`)

An exact `hir` golden pins an optimization's output as IR text, which a reviewer must read as IR. A **`babble equivalent`** block states the same fact in Babble: the case and the block's program compile to the same canonical `HIR` after the optimizations of the listed levels.

````markdown
## Constant folding of an arithmetic chain

```babble
def foo = fn (): int -> (1 + 2 + 3)
assert(foo() == 6)
```

```babble
;; babble equivalent
def foo = fn (): int -> (6)
assert(foo() == 6)
```
````

The directive is `;; babble equivalent [-O<levels>] [<target>...] [large="..."]`:

- **`-O<levels>`** *(default `-O2`)* — the levels where the `HIR` must agree, with the syntax of `hir` blocks (`-O1`, `-O1,-O2`, `-O0,-O1,-O2`). At `-O0` the block states a lowering equivalence; at `-O1` and `-O2`, an optimization.
- **`<target>...`** *(default `module`)* — one or more targets with the syntax of `hir` blocks (`fn=total`, `fn=Vec.sum`, `record=Vec`, `top-level`, …), to compare only the functions a rewrite concerns when the case's test code (asserts, prints) differs from the block's. `module` excludes every other target.
- **`large="<reason>"`** — lifts the block's own `< 400` code-character budget, which it does not share with the case.

**What is compared.** At each listed level, in compiled mode, `BatestRunner` compiles the block's program with the case's preamble and virtual modules in a fresh engine, captures the final `HIR` of both main scripts, and prints each target with `HirCanonicalPrinter.printAlphaNormalized`, which differs from the golden printer (§4.2) only where a hand-written program cannot match the optimizer's output:

1. **Locals are renamed by first occurrence** (`$v0`, `$v1`, …): compiler temps (`$licm0`, `$cse0`, `$sr_p_0`) and hand-written names (`m`, `cse0`) compare equal, while parameters, fields, functions and types keep their names. Script top-level bindings are names, not locals, so they keep theirs; the module's export lists are compared too.
2. **Groupings the emitter ignores are dissolved:** nested statement blocks are spliced into the enclosing sequence (`HIR` locals are function-scoped), unless the block opens a namespace scope, or is empty or widens its value where that value is used; a single-statement block gives way to its statement; and a `box` whose value is discarded (a non-final statement, a loop or `finally` body, a branch of such an `if`) gives way to its operand.
3. **Function headers omit their effects:** the effect checker infers them from the source before any optimization (a call the optimizer removes still makes the function `pure` rather than `nothrow`), so they say nothing about the optimized code, whose own calls are compared.

Everything else — operators and their types, constants, conversions, control flow, calls and their targets — must match exactly.

**Behaviour.** In every JVM mode (interpret, `-O0`, `-O1`, `-O2`), the block's program also runs, and must print the same standard output and end with the same error (or none) as the case; warnings may differ, since an optimization often removes the very code a warning is about. The interpreter thereby checks every equivalence's behaviour independently of the compiler.

**Restrictions.** Equivalences compare the main script's JVM `HIR` (not a virtual module's, not WebAssembly's, and `WasmBatestTestCase` ignores them); they are rejected on session cases; and under `babble-tests/src/test/batest/compiler/` a block counts as the `hir` assertion of each of its levels, so a case may pin `-O0` with a golden and `-O1,-O2` with an equivalence. A mismatch is reported like an IR mismatch (`"irError"` in `outcomes-<mode>.jsonl`, `-crib` `irErrors` with `ir=true`), with both alpha-normalized dumps; `-Dbatest.updateIr=true` never rewrites an equivalent program.

`babble-tests/src/test/batest/compiler/babble_equivalent_blocks.batest.md` specifies the feature; [`BatestEquivalenceTestCase`](../../../babble-tests/src/test/java/org/babblelang/tests/batest/BatestEquivalenceTestCase.java) covers rejected directives and detected mismatches; and every HIR-level Before/After exhibit of [BIP045](../05-reference/bip045_the-optimization-zoo.md) is a case of `babble-tests/src/test/batest/zoo/` whose After is its `babble equivalent` block (`BIP045-I1`).

---

### 3.8 `jvm` names blocks (`BIP065-D7`)

A third IR tier, `IrTier.JVM`, lists what the JVM backend named a module: its Java package, its nest, and each generated class with its fields and method signatures, `javap`-style and without bytecode. `JvmCompiler` publishes it to the case's `IrObserver` as a `final` snapshot (`JvmNamesListing`) only when a `jvm` block asks for it, so the block reuses the `hir` block grammar of §3.6 (opt levels, `in=<module.ba>`, full-text comparison, and `-Dbatest.updateIr=true` blessing) with the targets `module`, `top-level`, and `class=<JVM simple name>`. The interpreter and Wasm runs skip it. [`compiler/jvm_naming.batest.md`](../../../babble-tests/src/test/batest/compiler/jvm_naming.batest.md) uses it to specify how modules, types, functions, and members are named on the JVM.

## 4. Unified Compiler IR Dumping & Observation Architecture (`HIR` + `MIR`)

A core requirement of `BIP029` is ensuring that **both** `HIR` (`BIP014-I1`–`I2`) and upcoming **`MIR`** (`BIP014-I3`) share **one** IR observation, dumping, and canonical-printing architecture.

### 4.1 Package & Interface Architecture (`org.babblelang.ir`)

All shared IR dumping interfaces live in a tiny, AST-decoupled package **`org.babblelang.ir`** (strictly outside `org.babblelang.runtime`, enforced by `RuntimeBoundaryTestCase` and `ArchitectureBoundaryTestCase`):

```mermaid
flowchart TB
    subgraph IR["org.babblelang.ir (AST-decoupled, runtime-isolated)"]
        Tier["IrTier\n(HIR, MIR)"]
        Target["IrTarget\n(Fn, Method, Type, TopLevel, Module)"]
        Dumpable["IrDumpable\n(printCanonical(IrTarget), printRaw())"]
        Snapshot["IrSnapshot\n(tier, moduleKey, optLevel, stage, IrDumpable)"]
        Observer["IrObserver\n(wants(tier, optLevel, stage), onSnapshot(IrSnapshot))"]
    end

    subgraph HIR["org.babblelang.ir.hir"]
        HirMod["HirModule implements IrDumpable"]
        HirCan["HirCanonicalPrinter"]
        HirMod --> HirCan
    end

    subgraph MIR["org.babblelang.ir.mir (BIP014-I3)"]
        MirMod["MirModule implements IrDumpable"]
        MirCan["MirCanonicalPrinter"]
        MirMod --> MirCan
    end

    subgraph Drivers["Compiler & Pass Drivers"]
        Comp["BabbleCompiler\n(per-engine IR_OBSERVER)"]
        HirPM["PassManager (HIR)\n(before, after:Pass, final)"]
        MirPM["MirPassManager (BIP014-I3)\n(before, after:Pass, final)"]
        Comp --> HirPM
        Comp --> MirPM
    end

    subgraph Consumers["Consumers (same pipeline)"]
        CLI["-Dbabble.dumpIr=...\n(StderrIrObserver)"]
        Batest["BatestRunner\n(CapturingIrObserver)"]
    end

    HirPM -->|"if observer.wants(...)"| Observer
    MirPM -->|"if observer.wants(...)"| Observer
    Observer --> CLI
    Observer --> Batest
    HirMod -.-> Dumpable
    MirMod -.-> Dumpable
```

Key design properties:

1. **Lazy `wants(IrTier, int optLevel, String stage)` gating:**
   - When no `IrObserver` is attached (`null`), `BabbleCompiler` and `PassManager` do a single null check with zero allocation or printing cost.
   - When an observer is attached (e.g., a `.batest.md` case only checking `hir -O1 fn=f` at `stage=final`), `wants(...)` returns `false` for `before` and intermediate passes so nothing is printed or retained for unneeded stages.
   - When a case or `-Dbabble.dumpIr` requests `stage=after:GvnCse`, `wants(...)` returns `true` for that exact pass and captures the immutable `IrDumpable` snapshot immediately after `GvnCsePass` completes.
2. **CLI `-Dbabble.dumpIr` and `.batest.md` share one pipeline:**
   - Today's `-Dbabble.dumpIr=hir|all|true` in [`BabbleCompiler.java`](../../../babble-core/src/main/java/org/babblelang/compiler/BabbleCompiler.java#L148-L179) becomes a `StderrIrObserver` registered via `IrObserver`, naturally gaining `-Dbabble.dumpIr=mir`, `-Dbabble.dumpIr=hir:canonical`, `-Dbabble.dumpIr=mir:after:GvnCse`, etc. when `BIP014-I3` arrives.
3. **100% parallel JUnit 5 safe:**
   - [`BatestRunner`](../../../babble-crib/src/main/java/org/babblelang/batest/BatestRunner.java) registers a fresh per-case `CapturingIrObserver` via `engine.put(BabbleCompiler.IR_OBSERVER, observer)` on its fresh `BabbleScriptEngine`.
   - Zero `System.setProperty`, zero `System.err` redirection, zero `@ResourceLock(Resources.GLOBAL)`.

### 4.2 `HirCanonicalPrinter` Normalization Rules (`BIP029-D5`, `BIP029-D7`)

Existing [`HirPrinter.print(HirModule)`](../../../babble-core/src/main/java/org/babblelang/ir/hir/HirPrinter.java) remains intact for raw debug dumps. **`HirCanonicalPrinter`** renders any `IrTarget` from a `HirModule` into deterministic, preamble-independent, human-readable text:

|                            Raw `HirPrinter` artifact                             |                                                                                                    `HirCanonicalPrinter` output                                                                                                     |                                                    Why                                                    |
|----------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------|
| `module babble/Script$42 (<unknown>)`                                            | Omitted for scoped targets (`fn`, `class`, `record`, `interface`, `top-level`); `module <main>` or `module <path>` for `module` target                                                                                              | Eliminates parallel-order `Script$N` counter nondeterminism.                                              |
| `fn #4 norm [fn$4$norm] (x:int) -> int`                                          | `fn norm (x:int) -> int`                                                                                                                                                                                                            | Global function IDs shift on preamble edits; `[fn$4$norm]` is JVM-mangling noise.                         |
| `var(x#17)`, `(def r#18 ...)`, `(set i#15 += ...)`                               | `var(x)`, `(def r ...)`, `(set i += ...)` when unique in target; `var(x#1)`, `var(x#2)` on shadowed names; synthetic temps (`$licm`, `$inl`, `$try`, `$for`) renumbered locally from `0` (`$licm0`, `$licm1`, …) in traversal order | Zero preamble sensitivity; readable diffs; exact alpha-equivalence on shadowed locals and compiler temps. |
| `(call-fn #1 ...)`, `(tail-call #4 ...)`, `(self-recurse #4 ...)`, `(fn-ref #5)` | `(call-fn clamp ...)`, `(tail-call loop ...)`, `(self-recurse fact ...)`, `(fn-ref <anon#0>)`                                                                                                                                       | Symbolic target names are stable across preamble edits and immediately understandable to reviewers.       |
| `(call-this.dot #7 ...)`                                                         | `(call-this.dot ...)`                                                                                                                                                                                                               | Method name already identifies the call.                                                                  |
| `(class-ref #2)`, `(iface-ref #3)`                                               | `(class-ref Vec3)`, `(iface-ref Drawable)`                                                                                                                                                                                          | Symbolic class/interface names.                                                                           |
| `Script$42$Vec3`, `babble/Script$42$Vec3` in `Is`/`As`/`HirCatch`                | `Vec3`                                                                                                                                                                                                                              | Strips generated script class prefixes.                                                                   |
| Single long line for nested `block`/`if`/`while`/`for`/`try`                     | Deterministic 2-space indented multi-line layout for structured control flow; compact single-line for leaf/arithmetic expressions                                                                                                   | Clean line-by-line diffs between `-O0` and `-O1`.                                                         |

### 4.3 `MirCanonicalPrinter` Design Contract (for `BIP014-I3`, `BIP029-D5`)

When `BIP014-I3` implements `org.babblelang.ir.mir` (`MirModule`, `MirFunction`, `BasicBlock`, `BlockParam`, `MirInst`), implementing `IrDumpable` via `MirCanonicalPrinter` plugs straight into `BIP029` with zero `.batest.md` harness changes:

1. **Native per-function unit:** `fn=<name>` and `fn=<Type>.<method>` map 1-to-1 to a single `MirFunction`.
2. **Deterministic RPO basic-block numbering (`bb0`, `bb1`, …):** Emitted in Reverse Post-Order from the entry block, renumbered sequentially `bb0, bb1, …` regardless of internal block allocation IDs or deleted unreachable blocks.
3. **Deterministic SSA value renumbering (`p0..pK`, `v0..vN`):** Function parameters print as `p0, p1, …` (or `<name>` when unambiguous), block parameters keep their semantic source name (disambiguated locally if shadowed), and SSA instruction results are renumbered `v0, v1, …` sequentially in RPO instruction order — eliminating gaps left by DCE or GVN.
4. **Symbolic call & type targets:** Calls print as `call clamp(v0)` / `jcall Math.cos(p0)` and types strip `Script$N$` prefixes (`Vec3`, not `Script$42$Vec3`).
5. **Stable effect/alias annotations:** `BIP014` §6.4's `EffectKind` / `AliasClass` tags (`{pure}`, `{read:frozen}`, `{write:unique#0}`) print in a deterministic canonical order where non-trivial.
6. **Per-pass hooks in `MirPassManager`:** Emitting `before`, `after:<PassName>` (`Sccp`, `GvnCse`, `Licm`, `AliasRle`, `MirDce`, `PredicateReorder`, and later `AeGraph` in `BIP014-I5`), and `final` through `IrObserver` lets `.batest.md` tests inspect either final `-O2` MIR or individual pass deltas.

---

## 5. Harness, Multi-Mode Execution, `-Pbatest`, and Migration

### 5.1 Multi-Mode Execution Matrix (`BIP029-D8`)

| Surefire execution / JVM |  Active mode  | Behavioral (`stdout`/`stderr`/`error`) |  `hir -O0`  |  `hir -O1`  | Future `hir -O2` / `mir -O2` |
|--------------------------|---------------|----------------------------------------|-------------|-------------|------------------------------|
| `default-test`           | `interpret`   | **Checked**                            | Skipped     | Skipped     | Skipped                      |
| `compiled-tests-O0`      | `compile -O0` | **Checked**                            | **Checked** | Skipped     | Skipped                      |
| `compiled-tests`         | `compile -O1` | **Checked**                            | Skipped     | **Checked** | Skipped                      |
| *(future `BIP014-I3`)*   | `compile -O2` | **Checked**                            | Skipped     | Skipped     | **Checked**                  |

Behavioral checks use the blocks that apply to the run's backend (§3.4.1): the JVM executions above evaluate `backend:jvm` and unscoped blocks, `WasmBatestTestCase` (`wasm-O1`, `wasm-O2`) `backend:wasm` and unscoped blocks.

If a case expects a compile-time error (`error` block) and *also* specifies an IR block that requires compilation to succeed, the IR assertion fails cleanly (`No HIR snapshot captured for target 'fn=f' (compilation failed)`).

### 5.2 `-Pbatest` & `BatestCoverageReporter` Parity Isolation

[`BatestCoverageReporter`](../../../babble-tests/src/test/java/org/babblelang/tests/batest/BatestCoverageReporter.java) compares behavioral outcomes across `outcomes-interpret.jsonl`, `outcomes-compile.jsonl`, and `outcomes-compile-O0.jsonl` to report 3-way behavioral parity (`0 divergences`).

- `CaseOutcome` stays strictly behavioral (`kind`, `stdout`, `stderr`, `error`).
- IR check failures are recorded separately: when an IR assertion fails in a compiled run, `passed` is `false` and an `"irError": "..."` field is written to `outcomes-<mode>.jsonl`.
- `BatestCoverageReporter` reports IR mismatches distinctly from behavioral divergences and displays each case's `## <Case Name>` alongside its file and line number.

### 5.3 Guarded IR-Only Bless Mode (`-Dbatest.updateIr=true`, `BIP029-D9`)

When intentionally refining `HirCanonicalPrinter` / `MirCanonicalPrinter` formatting or landing an optimizer improvement that updates multiple IR goldens:

```bash
mvn -q test -Dtest=BatestTestCase -Dbatest.filter=compiler/ -Dbatest.updateIr=true
```

Safety guardrails (preserving `BIP009` §2.2's prohibition against blind behavioral snapshot blessing):

1. **IR blocks only:** Only `hir`, `wat`, and `jvm` block bodies (never `babble`, `stdout`, `stderr`, `error`, or prose) are rewritten; `BatestTestCase` blesses `hir` and `jvm` blocks and `WasmBatestTestCase` blesses `wat` blocks.
2. **Behavioral & verifier gate:** A block is updated *only* if the case's behavioral expectations (`stdout`/`stderr`/`error`) passed and both `HirVerifier`/`MirVerifier` and ASM `CheckClassAdapter` passed.
3. **Always fails loudly after writing:** After writing updates, `BatestTestCase` fails with `Updated N IR golden block(s) in M file(s): inspect git diff and re-run without -Dbatest.updateIr=true`, so CI can never turn green with auto-blessing enabled.
4. **Parallel-safe file rewriting:** Updates are buffered per file and written once cleanly under a per-file lock, preserving original line endings, headings, and prose verbatim.

### 5.4 Coexistence & Lossless Migration of All 103 Existing `.batest` Files (`BIP029-D10`)

To guarantee zero regressions while introducing `.batest.md`, v1 (`.batest`) and v2 (`.batest.md`) **explicitly coexist during `BIP029-I2` and `BIP029-I3`** (strangler-fig rollout):

1. **Coexistence in `BIP029-I2`:** `BatestTestCase` discovers both `*.batest` (parsed by the existing v1 parser, completely untouched) and `*.batest.md` (parsed by the new v2 parser) into a unified `BatestFile` / `BatestCase` model. All 103 existing `.batest` files (`2,060` cases) continue running unchanged alongside new `.batest.md` tests and `BatestHarnessTestCase` suites, proving the v2 infrastructure breaks nothing before a single legacy test is touched.
2. **Lossless migration in `BIP029-I3`:** A deterministic migrator converts all 103 v1 `.batest` files (`2,060` cases) to `.batest.md` (verifiable directory-by-directory under coexistence):
   - **Header & preamble:** Leading file `;;` comments become `# <Title>` + prose; remaining preamble Babble code becomes ` ```babble preamble ` (preserving `large="..."` from `;; LARGE: <reason>`).
   - **Virtual modules:** Each `========== path.ba ==========` block becomes ` ```babble module=path.ba `.
   - **Case headings:** Each case's leading `;;` description comment becomes `## <Case Name>` (disambiguated cleanly if repeated within a file); cases without a leading comment receive a concise descriptive heading.
   - **Sessions:** Cases split by `----------` become sequential ` ```babble session ` blocks.
   - **Exact `stdout` / `stderr` / `error` classification:** The migrator classifies every case using actual 3-way execution (`CaseOutcome.Kind.OK` vs. `USER_ERROR`, stdout, and normalized warnings), upgrading all `2,060` cases to explicit `stdout` / `stderr` / `error` blocks with 100% verified parity (`0` divergences, unchanged 5-scope `-Pbatest` coverage).
3. **v1 retirement after verification:** Only after all 103 files are migrated to `.batest.md` and full `mvn -B package` + `mvn -q verify -Pbatest` pass with zero regressions is the legacy v1 parser removed.

---

## 6. Settled Design Decisions (`BIP029-D1`–`D13`)

All thirteen design questions (`BIP029-Q1`–`Q13`) have been settled:

- **`BIP029-D1` (resolves `BIP029-Q1`) — Constrained Markdown-fenced syntax:** Use `#`/`## <Case Name>` headings, free prose outside fences, and fenced ```` ```<kind> [flags / key=value ...] ```` blocks (zero delimiter collisions with `Babble.g4` or Git conflict markers; lossless escaping via fence length ```` ```` ````).
- **`BIP029-D2` (resolves `BIP029-Q2`) — `.batest.md` file extension:** Rename test specification files to `.batest.md` so GitHub, VS Code, and IntelliJ render them natively as Markdown with syntax highlighting.
- **`BIP029-D3` (resolves `BIP029-Q3`) — Explicit `stdout`, `stderr`, and `error` blocks:** Separate expected stdout (`stdout`), expected non-fatal stderr such as `Warning: ...` (`stderr`, excluding duplicated fatal `Error: ...` lines already reported in `error`), and expected fatal compile/runtime failures (`error`). Omitting `stdout` asserts empty stdout; omitting `stderr` asserts empty stderr; omitting `error` asserts `Kind.OK`.
- **`BIP029-D4` (resolves `BIP029-Q4`) — Uniform `DOTALL` `regex` flag + `check` predicate mode:** Retire v1's `~~ ` line prefix in favor of a uniform `regex` block flag (`Pattern.MULTILINE | Pattern.DOTALL`, full-block `matches()`) on `stdout`, `stderr`, `error`, `hir`, and `mir`. *(Revised by `BIP029-D13`: IR blocks no longer take `regex`, and the FileCheck-style `check` mode this decision also introduced on `hir` and `mir` blocks is removed.)*
- **`BIP029-D5` (resolves `BIP029-Q5`) — Canonical IR identifier normalization:** In `HirCanonicalPrinter`, omit `#id` when a user variable name is unique in the target (`var(x)`), append `#1`/`#2` on shadows, locally renumber synthetic temps (`$licm0`, `$inl0`, `$try0`), resolve internal `#id` calls/classes/interfaces to symbolic names, strip `Script$N$` prefixes and JVM-global `|T<N>` type IDs from `babble|<Name>|T<N>` descriptors, and 2-space pretty-print nested control flow. In `BIP014-I3`'s `MirCanonicalPrinter`, use deterministic RPO `bb0..bbN` block numbering, sequential SSA `v0..vN` numbering, and symbolic call/type names.
- **`BIP029-D6` (resolves `BIP029-Q6`) — Default `stage=final` + per-pass `before`/`after:<Pass>` hooks:** Default `hir` and `mir` blocks to `stage=final` (post-`PassManager` and post-`HirTryNormalize` for `HIR`; post-`MirPassManager` for `MIR`), with explicit `stage=before` and `stage=after:<PassName>` lazily gated via `IrObserver.wants(...)`, unifying `-Dbabble.dumpIr` onto the same `IrObserver` pipeline.
- **`BIP029-D7` (resolves `BIP029-Q7`) — `class=` / `record=` target includes owned methods:** `class=Foo` / `record=Foo` prints the type header, body/init statements, and directly owned methods in declaration order; `fn=Foo.bar` targets a single method.
- **`BIP029-D8` (resolves `BIP029-Q8`) — Skip unmatched optimization levels:** IR blocks whose `<opt-levels>` do not include the active run are skipped (so a case may specify only `-O1`, both `-O0` and `-O1`, `-O0,-O1`, or future `-O2` `mir`).
- **`BIP029-D9` (resolves `BIP029-Q9`) — Guarded `-Dbatest.updateIr=true` fails loudly after writing:** Rewrite only exact-golden `hir`/`mir` blocks on behaviorally-passing verified cases, then fail the test run with a summary of modified files/blocks so CI can never pass silently with auto-blessing enabled.
- **`BIP029-D10` (resolves `BIP029-Q10`) — Coexistence, full migration to `.batest.md`, v1 retirement, and `OptimizerTestCase` cleanup:** Coexist v1 `.batest` and v2 `.batest.md` parsers in `BIP029-I2` so all 103 existing `.batest` files stay untouched while v2 is proven end-to-end; migrate all 103 `.batest` files (`2,060` cases) to `.batest.md` in `BIP029-I3` and retire the v1 parser once verified; then add compiler HIR goldens and clean up redundant HIR substring checks in [`OptimizerTestCase`](../../../babble-tests/src/test/java/org/babblelang/tests/OptimizerTestCase.java) in `BIP029-I4` (keeping API/AOT/bytecode tests in `OptimizerTestCase`).
- **`BIP029-D11` (resolves `BIP029-Q11`) — Backend-scoped outcome blocks:** A known JVM / WebAssembly 3.0 divergence is declared in the case itself, with `# <kind> backend:jvm` and `# <kind> backend:wasm` outcome blocks (§3.4.1), rather than by skipping the case on Wasm or loosening its expectation with `regex`. A declaration never hides an undeclared divergence (other channels, and the modes of one backend, are still compared) and never outlives its fix (a Wasm outcome satisfying the JVM's blocks fails the case). Only positive selectors exist while there are two backends; fixing the backend remains the goal.
- **`BIP029-D12` (resolves `BIP029-Q12`) — `babble equivalent` blocks compare optimized `HIR` with hand-written Babble:** A case may state an optimization's result as a Babble program (§3.7) instead of, or besides, an IR golden: at each listed level (default `-O2`), on each listed target (default `module`), the final canonical `HIR` of the case and of the program must agree up to alpha-renaming of locals, the dissolution of groupings the emitter ignores (statement blocks, discarded `box`es) and the source-level effect annotations of function headers, with the same exports; in every JVM mode the program must also print and fail like the case. The normalization lives in `HirCanonicalPrinter.printAlphaNormalized`, works on `HIR` nodes rather than text, and is the notion of equivalence of the Before/After pairs of `BIP045` too.
- **`BIP029-D13` (resolves `BIP029-Q13`, revises `BIP029-D4`) — IR blocks compare the full canonical text:** `check` predicates (`contains`, `!contains`, `count N`, `regex <pattern>`) and whole-block `regex` let a spec assert a fragment of an IR dump that a reviewer cannot judge without the dump. `hir`, `wat`, and `jvm` blocks therefore only compare their target's full canonical text, and `-Dbatest.updateIr=true` blesses all of them, `wat` included. To keep that text reviewable, `wat` targets print less: `class=`/`record=`/`interface=` print only the type definitions, `module` prints an outline of what the program adds to the shared runtime (types, globals, exports and one signature line per function, without bodies), and anonymous types (`$t<N>`) and string globals (`$S_<N>`) are renumbered in order of first appearance so runtime changes do not move goldens. Outcome blocks (`stdout`, `stderr`, `error`) keep `regex` for text that varies with the JDK.

---

## 7. Phased Implementation Plan

### `BIP029-I1` — Unified IR Observation Pipeline (`HIR` + `MIR`-Ready) & `HirCanonicalPrinter`

- Create `org.babblelang.ir` core abstractions: `IrTier` (`HIR`, `MIR`), `IrTarget`, `IrDumpable`, `IrSnapshot`, `IrObserver` (strictly separated from the parsed AST and `org.babblelang.runtime`).
- Implement `org.babblelang.ir.hir.HirCanonicalPrinter` (`HirModule implements IrDumpable`) with target resolution (`fn=`, `fn=Type.m`, `class=`/`record=`/`interface=`, `top-level`, `module`), local variable/temp renumbering, symbolic call/type names, `Script$N$` stripping, and structured 2-space indentation (`BIP029-D5`, `BIP029-D7`).
- Wire per-engine `BabbleCompiler.IR_OBSERVER` into `BabbleCompiler` and `PassManager` (`before`, `after:<PassName>`, `final`), gated lazily by `observer.wants(...)`, and unify `-Dbabble.dumpIr` onto the same `IrObserver` mechanism (`BIP029-D6`).
- Add `HirCanonicalPrinterTestCase` verifying preamble-independence, shadowed locals, synthetic temp renumbering, `after:<Pass>` hooks, and `ArchitectureBoundaryTestCase` / `RuntimeBoundaryTestCase` compliance.

### `BIP029-I2` — `.batest.md` v2 Parser & Harness Coexisting with v1 `.batest`

- Add the `.batest.md` v2 parser alongside the existing v1 `.batest` parser (`BatestParser` dispatches by extension `.batest` vs. `.batest.md`, and `BatestTestCase` discovers both `*.batest` and `*.batest.md` files).
- Support `#`/`##` headings, prose outside fences, fenced blocks (`babble`, `babble preamble`, `babble module=`, `babble session`, `stdout`, `stderr`, `error`, `hir`, `mir`), `regex` (`MULTILINE | DOTALL`), `large="..."` budget overrides, case-scoped virtual modules, and strict parse-time validation (`BIP029-D1`–`D4`).
- Extend `BatestFilter` with case-name matching (`file@name`) alongside `#index` and `:line`.
- Extend `BatestRunner` and `BatestTestCase` to enforce explicit `stdout`/`stderr`/`error` separation on v2 cases (preserving legacy v1 matching untouched), attach `CapturingIrObserver` in compiled modes, verify matching `hir`/`mir` blocks (`BIP029-D8`), and emit `"irError"` separately in `outcomes-<mode>.jsonl`.
- Update `BatestCoverageReporter` to display case names and report IR mismatches distinctly from behavioral divergences.
- Implement guarded `-Dbatest.updateIr=true` bless mode (`BIP029-D9`), comprehensive v2 unit tests in `BatestHarnessTestCase`, and initial `.batest.md` smoke/IR-golden files while proving all 103 untouched v1 `.batest` files pass with 100% parity and coverage.

### `BIP029-I3` — Automated Lossless Migration of All 103 `.batest` Files to `.batest.md` & v1 Retirement

- Run the automated migrator across all 103 v1 `.batest` files (`2,060` cases), classifying `stdout` / `stderr` / `error` directly from the 3-way oracle and promoting leading `;;` descriptions to `## <Case Name>` headings (`BIP029-D10`).
- Verify 100% pass rate, `0` divergences, and unchanged `>= 75%` 5-scope branch coverage in `mvn -q verify -Pbatest` with all files on `.batest.md`.
- Once verified, retire the v1 `.batest` parser cleanly and update `babble-tests/src/test/batest/AGENTS.md` to document `.batest.md` authoring guidelines.

### `BIP029-I4` — Compiler HIR Goldens, `OptimizerTestCase` Cleanup & Docs

- Add `-O0` vs. `-O1` and `-O0,-O1` canonical HIR golden blocks across `babble-tests/src/test/batest/compiler/*.batest.md` (`const_fold`, `algebraic_simplify`, `inlining_and_dce`, `licm_and_purity`, `record_and_ownership_opt`, `try` dead-catch elimination), including `stage=after:<Pass>` examples.
- Clean up redundant HIR substring checks in `OptimizerTestCase` while preserving API (`PassManager`, `-Dbabble.dumpIr`), `babblec` `AOT_CROSS_MODULE`, and ASM bytecode tests (`BIP029-D10`).
- Update `AGENTS.md`, `docs/ARCHITECTURE.md`, and `docs/design/README.md`, and cross-link `BIP014-I3` to implement `MirModule implements IrDumpable` + `MirCanonicalPrinter` against `BIP029`'s `IrObserver` contract.

### `BIP029-I5` — Backend-scoped outcome blocks

- `BatestV2Parser` accepts `backend:jvm` / `backend:wasm` on `stdout`, `stderr` and `error` blocks (`OutcomeOptions`) and rejects unknown backends, overlapping blocks of one kind and identical per-backend blocks; `BatestFile` adds `Backend`, `BackendExpectations`, `BatestCase.jvmOnly`/`wasmOnly`, `forBackend` and `backendScopedChannels` (`BIP029-D11`).
- `BatestRunner.evaluateBehavioral(case, outcome, backend)` evaluates a backend's blocks and fails a stale Wasm divergence; `WasmBatestTestCase` and the `-crib` Wasm modes pass `Backend.WASM` and reject `backend:wasm` blocks on non-portable cases; `CribEvaluator.computeParityDiff` skips the declared channels across backends only.
- `BatestV2HarnessTestCase` covers parsing, per-backend selection, the uncovered-backend default and the stale check; `CribServerTestCase` covers parity; `babble-tests/src/test/batest/runtime/backend_divergences.batest.md` declares the first divergences (builtin conversions and `assert` called through a variable).

### `BIP029-I6` — `babble equivalent` blocks

- `BatestV2Parser` parses `;; babble equivalent [-O<levels>] [<target>...] [large="..."]` blocks into `BatestFile.Equivalence` (`BatestCase.equivalences`), rejecting unknown or duplicate tokens, `module` beside another target, empty blocks and session cases, and counts them as `hir` assertions of their levels under `compiler/` (`BIP029-D12`).
- `BatestRunner.runWithIr` runs each equivalent program in the case's mode (`BatestCase.withCode`), capturing both final `HIR`s where it applies (`RunResult.equivalentRuns`); `HirEquivalenceChecker` compares outcomes, alpha-normalized targets (`HirCanonicalPrinter.printAlphaNormalized`) and exports, for `BatestTestCase` and `CribEvaluator`; `ParserGrammarTestCase` and `FormatterTestCase` also check the programs.
- `OptimizationZooTestCase` compares the Before/After pairs of `BIP045` with `printAlphaNormalized`, replacing its own text-level normalizer (since `BIP045-I1`, the pairs are `babble-tests/src/test/batest/zoo/` specs, which the document links to, and the test checks the links); `compiler/babble_equivalent_blocks.batest.md` and `BatestEquivalenceTestCase` specify the feature.

### `BIP029-I7` — Full-text IR blocks

- `BatestV2Parser` rejects `regex` and `check` on IR blocks as unknown tokens; `BatestFile.IrExpectation` loses its match mode and `IrAssertionChecker` compares the full canonical text, without the `batest.minDumpSizeForUsingPartialChecks` threshold (`BIP029-D13`).
- `WasmBatestTestCase` blesses `wat` blocks with `-Dbatest.updateIr=true`. `WasmModule.markRuntimeStart()`/`markProgramStart()` record where the shared runtime prelude ends, so `WatPrinter`'s canonical `module` target prints the program's outline; its type targets print only type definitions, and its canonical dumps renumber `$t<N>` and `$S_<N>` labels.
- Every `check` block of the suite became a full-text golden: `fn=` goldens where one function shows the property (thunk names included), `class=`/`record=` struct lines for field types, and `module` outlines for itable getters, thunk absence, module guards and host exports. The specs that outgrew the 1,000-line budget were split (`compiler/wasm_lowering`, `wasm_itable_exact_methods`, `wasm_itable_boxing_thunks`, `wasm_itable_companions`, `wasm_linking`; `compiler/bounds` and `array_bounds_check_elimination`).

---

## 8. Acceptance Criteria

1. **Preamble & order independence:** Adding or reordering definitions in a `babble preamble` or other cases in the same `.batest.md` file never changes any case's canonical `HIR` (or future `MIR`) golden output.
2. **Real regression detection:** Temporarily disabling any `-O1` pass (`HirEGraphSimplifyPass`, `InlinePass`, `HirDcePass`, `HirLicmPass`) causes the corresponding `.batest.md` IR golden tests to fail loudly with a readable line diff — even though behavioral execution remains green.
3. **Explicit outcome soundness:** A case expecting `error` fails if the snippet merely prints that string to stdout and exits normally; a case omitting `stdout` and `stderr` fails if anything is printed to either stream.
4. **Zero-friction `BIP014-I3` `MIR` readiness:** `org.babblelang.ir` (`IrTier.MIR`, `IrTarget`, `IrDumpable`, `IrSnapshot`, `IrObserver`) and `.batest.md`'s `mir` (`;; mir -O2 ...`) parser/matcher/blesser are ready in place so `BIP014-I3` only has to implement `MirCanonicalPrinter` and emit snapshots from `MirPassManager`.
5. **Boundaries & full CI parity:** `RuntimeBoundaryTestCase` and `ArchitectureBoundaryTestCase` pass (`org.babblelang.runtime` stays IR-free; `org.babblelang.ir` stays decoupled from the parsed AST); full `mvn -B package` (all 3 Surefire runs) and `mvn -q verify -Pbatest` (all 5 scopes `>= 75%` branch coverage, `0` divergences) pass cleanly under parallel JUnit execution.
6. **Declared backend divergences:** A `backend:jvm` / `backend:wasm` pair passes in every JVM and Wasm mode and in `-crib` parity, fails once the backends agree again, and an undeclared JVM / Wasm difference still fails `WasmBatestTestCase` and `-crib` parity (`BIP029-D11`).
7. **Equivalences:** a `babble equivalent` block passes in every JVM mode exactly when its program behaves like the case and, at each of its levels, compiles to the same alpha-normalized `HIR` (`BIP029-D12`); changing a constant, an operator, a parameter name or an export of the program fails the case with both dumps.
