# Authoring and reviewing `.batest.md` files

This guide applies to all `.batest.md` specification files under `babble-tests/src/test/batest/` (`BIP029`, executed by [`BatestTestCase`](../java/org/babblelang/tests/batest/BatestTestCase.java) and [`WasmBatestTestCase`](../java/org/babblelang/tests/batest/WasmBatestTestCase.java)). For overall test-suite policy (`.batest.md` vs Java JUnit, 7-scope JaCoCo, 11-engine matrix, and layout), see [`../AGENTS.md`](../AGENTS.md).

## Multi-backend oracle plus 4th-level manual review

Every `.batest.md` case is checked automatically across JVM (`interpret`, `-O0`, `-O1`, `-O2` with `HirVerifier` and `ClassFile.verify`, plus `hir`/`jvm` blocks), WebAssembly 3.0 (`wasm-js -O0`/`-O1`/`-O2`, plus `wat` blocks), `babblebabble`, and Lean (`BIP067`), matched against `stdout`/`stderr`/`error`/`diagnostic`/`stacktrace` blocks, and checked for clean parsing (`ParserGrammarTestCase`) and idempotent formatting (`FormatterTestCase`).

Automated parity catches disagreements *between* backends, **not** shared bugs or silently wrong expectations. We therefore require a **4th level of verification: manual review** — a reviewer must be able to read the preamble once, glance at any `##` case, and verify the expected result without mental gymnastics.

## Specs reach the implementation through Babble source

A spec's Babble code (cases, preambles, virtual modules) may not reach Babble's own Java classes through interop (`import("org.babblelang.opt")`, `org.babblelang.engine.…`), except `org.babblelang.tests` fixtures (`JavaClassDemo`, `ProbeFixture`, …) (`BIP041-D19`, enforced by [`BatestInteropPolicyTestCase`](../java/org/babblelang/tests/batest/BatestInteropPolicyTestCase.java)). Put any Java helper a spec needs in `org.babblelang.tests`.

## Size budgets

Enforced automatically by [`BatestParser`](../../../../babble-crib/src/main/java/org/babblelang/batest/BatestParser.java):

- **Whole file**: `<= 1,000` counted lines (`BatestParser.MAX_FILE_LINES`, hard limit — no override). All lines count **except** ```` ```diagnostic ```` bodies, `skip` blocks, and `# skip` lines. Split oversized files into descriptively named feature files (never `foo_1.batest.md`).
- **Preamble** (`# babble preamble`) and each **virtual module** (`# babble module=<path>`): strictly `< 800` Babble code characters (comments excluded).
- **Each test case** (combined `babble` / `# babble session` code in a `##` section): strictly `< 400` Babble code characters (comments excluded).

Markdown prose, non-Babble blocks (`stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`, `hir`, `wat`, `jvm`), and Babble comments (`# ...`, `#( ... #)`) do not count toward character budgets. When a preamble, virtual module, or case *genuinely* cannot fit (e.g., > 200-parameter arity or > 20,000-char string chunking), add a non-empty `large="<reason>"` in the first-line `# babble` directive:

````markdown
```babble
# babble large="intentional high-arity stress test"
...
```
````

## Organization: coherent directories and focused files

Each `.batest.md` file tests **one coherent language aspect** under its matching topic directory in `babble-tests/src/test/batest/`:

- `syntax/`: Lexing, parsing, contextual keywords, literals, significant newlines, continuations
- `primitives/`: Scalars (`byte`..`double`, `float16`/`bfloat16`, `bool`, `char`, `string`), arithmetic, bitwise, conversions
- `control/`: Blocks, scoping, `if`/`else`, `while`, `for`, `match`, `ranges`, `parallel`, `break`/`continue`, `return`, `try`/`catch`/`finally`
- `functions/`: Calls, arity, named/default params, overloads, varargs, closures, cells, recursion, tail calls
- `objects/`: Classes, records, interfaces, `super`, constructors, operator methods, compound assignment
- `types/`: Inference, widening, unions, nullables, narrowing, `?.`, `otherwise`, generics, arrays, tuples, enums, intersections, aliases, casts
- `tensors/`: Immutable dimensionally-safe `tensor of (DType, ...)`, views, ownership, algebra, broadcasting, contractions, einsum, diagnostics
- `effects/`: Purity, 2×3 capabilities, `Send`/`Sync`/`threadsafe`, `calling` HOF forwarding, axioms
- `modules/`: `export`/`import`, virtual modules, cycles, cross-module types and effects
- `sessions/`: Multi-input `BabbleSession` (`# babble session`), shadowing, cross-input caches
- `java/`: Java interop, overloads, bridges, SAM adapters, linker, nullability, concurrent axioms (omit `java_` prefix)
- `std/`: Standard library (`std/*`) contracts, portable overlays, parity (`std/jvm/` for JVM-only; omit `std_` prefix)
- `diagnostics/`: Rich diagnostic rendering, syntax hints, scalar bound errors, `BIP066` static warnings
- `debug/`: Runtime error code goldens (`E0601`–`E0611`), local variable tables, logical/inlined stack-trace parity
- `runtime/`: Shared runtime helpers, inline caches, dynamic binding, proxies, host `MappedFile`, backend divergences (omit `runtime_` prefix)
- `compiler/`: JVM interface lowering, Java bridges, HIR optimizer passes & IR goldens, `wat`/`jvm` goldens, bytecode lowering
- `zoo/`: `BIP045` Optimization Zoo exhibits (one file per enclosure; `babble equivalent` After blocks; `<a id="<id>"></a>` anchors & prev/BIP045/next links checked by `OptimizationZooTestCase`)
- `soundness/`: Permanent CI regressions promoted from `BIP032` adversarial soundness campaigns
- `jailbreaks/`: Quarantined unfixed `BIP032` jailbreaks — excluded from normal CI; reproduce only in isolated `-crib` (`BIP041`)

Name files after features (`types/type_aliases.batest.md`), never BIP/RM/phase IDs (`bip069_*.batest.md`, `*_p1.batest.md`), grab-bags (`*_edges.batest.md`, `*_extra.batest.md`, `*_coverage.batest.md`), numbered chunks (`*_1.batest.md`), or redundant directory prefixes (`std/std_*.batest.md`). Enforced by `BatestV2HarnessTestCase.testBatestCorpusDirectoryAndFileNamingHygiene`.

## Anatomy of a proper `.batest.md` file

1. **File header (before the first `##`)**: `# <Title>`, concise prose citing relevant `BIP###` or target classes/methods, optional shared virtual modules (`# babble module=<path>`), and at most one preamble (`# babble preamble`, `< 800` code chars).
2. **Test cases (`## <Unique Case Name>`)**: `babble` block (or sequential `# babble session` blocks), optional case-scoped `# babble module=<path>`, optional outcome blocks (`stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`), and optional IR blocks (`hir`, `wat`, `jvm`).
3. **Prefer silent `assert(...)` on happy paths**: assert invariants inline and omit `stdout`/`stderr`/`error`/`diagnostic` — omitting them asserts empty stdout, empty runtime stderr, zero compiler warnings, and `Kind.OK`.
   - `assert` requires a strict `bool` (`assert(x != null)`, not `assert(x)`), is **pure** and **throwing** (`fn (c: bool, message: any? = ...): bool`).
   - `==` is value equality on primitives, strings, `record`s, and `array of T` (IEEE-754 on scalar `float`/`double`: `-0.0 == 0.0` is `true`, `NaN == NaN` is `false`; use `java.lang.Double.isNaN(x)` / `Float.isNaN(x)`). `same(a, b)` checks reference identity with total-order value equality on primitives, strings, ranges, and records (same total order as `==` on records/lists and `match` patterns, `BIP061-D4`).

### Example

````markdown
# Generic Box container: construction, transformation, equality, and type errors

References: `BIP008` (generics), `BIP012` (`of` type application).

```babble
# babble preamble
def Box of T = record (value: T) (
    def transform of U = fn (f: fn (T): U): Box of U -> ( Box(f(this.value)) )
)

def expectEq of T = fn io (actual: T, expected: T) -> (
    assert(actual == expected, "expected " + expected + ", got " + actual)
)
```

## Chained generic transform

```babble
def doubled = Box(21).transform(fn (n: int): int -> ( n * 2 ))
def labelled = doubled.transform(fn (n: int): string -> ( "n=" + n ))
expectEq(doubled.value, 42)
expectEq(labelled.value, "n=42")
```

## Box of int does not widen to Box of double

```babble
def bi: Box of int = Box(1)
def bd: Box of double = bi
```

```diagnostic
error[E0201]: Type error: expected Box(double), got Box(int)
  --> <input>:11:25
   |
11 | def bd: Box of double = bi
   |                         ^^
```
````

## Format and harness mechanics (quick reference)

- **Fences & first-line directives** ([`BatestV2Parser`](../../../../babble-crib/src/main/java/org/babblelang/batest/BatestV2Parser.java)):
  - Open with 3+ backticks and **only the block kind** (```` ```<kind> ````; use 4+ backticks if body contains ```` ``` ````). Options on the opening fence line are rejected; place them on **line 1 inside the block**: `# <kind> <opts>` for `babble`/`stdout`/`stderr`/`error`/`diagnostic`/`stacktrace`, and `;; <kind> <opts>` for `hir`/`wat`/`jvm`.
  - Input directives: `# babble preamble [large="..."]` (header only, at most one), `# babble module=<path> [large="..."]` (header or case override), `# babble session [large="..."]` (sequential `BabbleSession` inputs; `SourceLookup` tracks the active input).
- **Behavioral outcome blocks**:
  - `stdout` (optional `# stdout regex`) — expected normalized stdout (default `""`).
  - `stderr` (optional `# stderr regex`) — **runtime** stderr only (default `""`). Compiler warnings must use `diagnostic`; unpinned warnings fail the harness.
  - `error` (optional `# error regex`) — **runtime** exceptions only (`Kind.USER_ERROR`). Never use `error` for compile-time failures (doing so fails the harness).
  - `error-any` (optional `# error-any regex`) — in place of `error`, at least two distinct runtime errors, one per line, any of which the case may fail with (`BIP096-D7`). Use it only when several pure operands of one expression throw, since `-O2` may raise either exception (`BIP096-D4`). A case about the order itself uses `error` and pins the expression with `literally (...)`.
  - `diagnostic` (exact-only, **no options or `regex`**) — **mandatory** for all compile-time errors and compiler warnings (and explicit runtime `E06xx` checks), rendered with `DiagnosticRenderer.Options.RICH_PLAIN` (codes, spans, carets, `= help:`/`= note:`, no ANSI, no `--explain` footer, raw `<input>` line numbers). Warnings + compile errors share one `diagnostic` block; warnings + runtime error pair `diagnostic` (warnings) with `error` (runtime exception); a case cannot combine `error` with an error `diagnostic`. Write expected diagnostics upfront (or bless with `-Dbatest.updateDiagnostics=true`), inspect every rendered code/span, and never leave `placeholder` blocks behind.
  - `stacktrace` (optional `# stacktrace <opt-levels>`) — demangled logical stack trace for runtime errors (e.g., `# stacktrace -O1,-O2` for `[inlined]` frames).
  - `backend:jvm` / `backend:wasm` on `stdout`/`stderr`/`error` (`BIP029-D11`, combinable with `regex`): scopes a block to one backend to document a known divergence (in `runtime/backend_divergences.batest.md` or next to the feature). A Wasm run that satisfies the JVM block fails (divergence fixed: merge the blocks).
  - `regex` compiles with `Pattern.MULTILINE | Pattern.DOTALL` matching the entire channel; use only for JDK-version-dependent text, never to loosen Babble messages.
- **Engine skips (`skip`, `BIP067-D2`)**: declare engines that cannot judge a file (header ```` ```skip ```` block) or case (`# skip <engines>: <reason>` at top of first `babble` block after any `# babble ...` directive). Engines: `interpreter-java-jvm`, `interpreter-babble-jvm-o2`, `interpreter-babble-wasm-o2`, `interpreter-lean`, `verifier-lean`, `compiler-jvm-o0`/`-o1`/`-o2`, `compiler-wasm-o0`/`-o1`/`-o2`; groups: `wasm`, `babblebabble`, `lean` (`interpreter-lean` implies `verifier-lean`). Skip lines are stripped before execution (no line-number shift, excluded from the 1,000-line cap). Engines still run skipped cases: stale skips, undeclared skips, and `babblebabble` skips whose reason is not the cause the engine reports (`<cause>` or `<cause>: <detail>`, e.g. `accepts an invalid program`; causes in `BIP067` §4.1) fail `BatestEngineGate`. Bless skips from recorded outcomes with `-Dbatest.updateSkips=true` and review the diff; declare known engine failures (`babblebabble`, Lean) by hand with a clear reason (never skip a JVM/Wasm compiler bug — fix the `BIP032` jailbreak). Prefer portable prelude types (`Iterator`, `Iterable`, `Comparable`, `Comparator`) over `java.util.*` unless testing Java interop; when a case intentionally references `java.*`/`javax.*`, pair `# skip wasm: ...` with `# skip babblebabble: uses Java classes` and verify locally via `./src/tools/ci_gate.sh --skip-build --babblebabble-engines --engine-gate --batest-filter <file>`.
- **IR golden blocks (`hir`, `wat`, `BIP029`, `BIP039`)**:
  - Directive on line 1: `;; <hir|wat> <opt-levels> <target> [stage=<before|final|before,final|after:PassName>] [in=<module.ba>]`.
  - `<opt-levels>`: `-O0`, `-O1`, `-O2`, or comma-separated (`-O0,-O1`, etc.); `<target>`: `fn=<name>`, `fn=<Type>.<method>`, `class=<name>`, `record=<name>`, `interface=<name>`, `top-level`, or `module`.
  - Exact canonical text (`HirCanonicalPrinter` / `WatPrinter`, locally renumbered so preamble/runtime edits do not shift goldens; no `contains`/`regex`). Choose the narrowest target that demonstrates the property. On `wat`, `class=`/`record=`/`interface=` print type definitions only, `fn=` prints matching functions + itable thunks/dispatchers (excluding `$C<n>_bm_<name>`), and `module` prints added types/globals/exports/signatures without bodies.
  - Every non-error, non-session case under `compiler/` must have at least one `hir` (or `jvm` / `babble equivalent`) assertion covering each of `-O0`, `-O1`, and `-O2`.
  - Bless stale goldens after intentional changes with `-Dbatest.updateIr=true` (`BatestTestCase` for `hir`/`jvm`, `WasmBatestTestCase` for `wat`), inspect `git diff`, and re-run without the flag.
- **JVM names blocks (`jvm`, `BIP065-D7`)**: `;; jvm <opt-levels> <target> [in=<module.ba>]` (`module`, `top-level`, `class=<SimpleName>`) pins `javap`-style generated package, class, field, and method names (`JvmNamesListing`, compiled JVM modes only; counts as IR assertion under `compiler/`).
- **`babble equivalent` blocks (`BIP029-D12`)**: a `babble` block starting with `# babble equivalent [-O<levels>] [<target>...] [large="..."]` (default `-O2`, `module`, own `< 400` code-char budget, JVM modes only, counts as `hir` assertion under `compiler/`). Compiles with the case's preamble/modules and asserts identical alpha-normalized canonical HIR (renaming locals by first occurrence, dissolving blocks/discarded `box`es, ignoring function-header effects) and identical JVM behavior. Prefer over raw `hir` goldens when optimized output reads more clearly as Babble.
- **Error normalization, determinism & `-O1` folding**: `BatestRunner` normalizes wrapper prefixes (`BabbleException:`, `ScriptException:`), trailing locations, dynamic `T#` IDs, OS `FileNotFoundException` locale text, JDK reflective wording, and `StackOverflowError` → `Stack overflow`; `INTERNAL_CRASH` fails unconditionally. Never rely on `ClassName@hash`, timestamps, unordered map/set iteration, host paths, or thread races. To test runtime execution rather than `-O1` constant folding, pass inputs via parameters, `var`, or `literally (...)`.
- **Repo conventions**: English punctuation (no space before `:`); never mention unimplemented `RM###` IDs (use `BIP###`).

## Reviewing `.batest.md` files

- [ ] **4th-level manual check**: verify by reasoning that every pass, `stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`, IR golden, and `babble equivalent` block follows from Babble's specification (an equivalent program should be the expected optimized form, not a copy of the case).
- [ ] **Flag `# QUESTIONABLE` behavior**: place `<!-- # QUESTIONABLE: <reason> -->` outside the ```` ```babble ```` fence (e.g., right above ```` ```diagnostic ```` so line numbers do not shift) and report it explicitly.
- [ ] **Size budgets**: `<= 1,000` counted lines; preamble & virtual modules `< 800` code chars; cases `< 400` code chars; every `large="..."` override is justified.
- [ ] **Silent `assert(...)`**: happy-path cases omit `stdout`/`stderr`/`error`/`diagnostic` unless directly testing output, warnings, or errors.
- [ ] **Strict `diagnostic` vs `error`**: compile-time errors and warnings use exact `diagnostic` blocks (never `error`, never `placeholder` leftovers); `error` is runtime-only.
- [ ] **Backend divergences**: every `backend:` pair documents a real, explained JVM/Wasm difference (fixing the backend is preferred); never loosen expectations with `regex` to hide one.
- [ ] **Negative-case & soundness precision**: every `diagnostic`/`error` case fails for the intended reason and cannot pass via `stdout`. For guard-elision tests, never wrap an already-throwing dereference in a blanket `try (s!.length()) catch e (true)` (passes even if `!` is elided); use a guard-distinguishing sink (`"" + s!`) or pin the exact error, and verify every branch is reached.
- [ ] **Determinism & grammar hygiene**: passes `ParserGrammarTestCase` and `FormatterTestCase`; no unimplemented `RM###` references.

## Commands

```bash
# Find # QUESTIONABLE or large= overrides
rg -n '# QUESTIONABLE|large=' babble-tests/src/test/batest/

# Fast single-file / @case inner loop (no JaCoCo)
./src/tools/ci_gate.sh --mode interpret --batest-filter types/type_aliases.batest.md --skip-spotless
mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=algebraic_simplify@idempotent

# Bless stale IR or diagnostic goldens on passing cases (inspect git diff, then re-run without flag)
mvn -q -pl babble-tests test -PO2 -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=compiler/ -Dbatest.updateIr=true
mvn -q -pl babble-tests surefire:test@compiled-tests -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=diagnostics/ -Dbatest.updateDiagnostics=true

# Grammar check & full 7-scope JaCoCo gate (see ../AGENTS.md for --coverage-scope and -crib probes)
mvn -q -pl babble-tests test -Dtest=ParserGrammarTestCase
mvn -q verify -Pbatest
./src/tools/ci_gate.sh --report-only --inspect HirEmitter,ClassGen
```
