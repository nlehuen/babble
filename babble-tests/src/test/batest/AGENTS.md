# Authoring and reviewing `.batest.md` files

This guide applies to all `.batest.md` specification files under `babble-tests/src/test/batest/` (defined in [BIP009](../../../../docs/design/06-archived/bip009_test-coverage.md) and redesigned in [BIP029](../../../../docs/design/04-implemented/bip029_batest-v2-and-ir-goldens.md), executed by [`BatestTestCase`](../java/org/babblelang/tests/batest/BatestTestCase.java) and [`WasmBatestTestCase`](../java/org/babblelang/tests/batest/WasmBatestTestCase.java)). For overall test-suite policy (when to write `.batest.md` vs Java JUnit tests, legacy-suite rules, and test layout), see [`../AGENTS.md`](../AGENTS.md).

## Why small, readable cases matter: multi-backend oracle plus manual review

Every `.batest.md` case is checked automatically by a **multi-backend execution oracle** — `interpret`, `compile -O0`, `compile -O1`, `compile -O2` (under `-PO2` and `-Pbatest`, with `HirVerifier` and `java.lang.classfile` `ClassFile.verify`, plus any `hir` IR golden blocks matching the active optimization level), and **WebAssembly 3.0** (`WasmBatestTestCase`, `wasm-js -O1` and `-O2`, plus `wat` blocks for portable cases) — matched against its expected `stdout`, `stderr`, `error`, `diagnostic`, and `stacktrace` blocks, and checked for pure-`SLL` parsing (`ParserGrammarTestCase`) and idempotent formatting (`FormatterTestCase`).

That automated oracle catches regressions and disagreements *between* backends, **not** shared bugs where the interpreter and compiler make the same mistake, or tests whose expectations were silently wrong from the start. We therefore require a **4th level of verification: manual validation by a human or an LLM reviewer**.

A `.batest.md` file succeeds only when a reviewer can read the preamble once, glance at any single `##` case, and verify by reasoning — without mental gymnastics — that the code should produce the expected result.

## Specs reach the implementation through Babble source

A spec's Babble code (cases, preambles and virtual modules) may not reach Babble's own Java classes through Java interop (`import("org.babblelang.opt")`, `org.babblelang.engine.…`), except the fixtures of `org.babblelang.tests` (`JavaClassDemo`, `ProbeFixture`, …): calling an internal method directly would earn coverage-gate credit for a "spec" that pins a Java API instead of language behaviour (`BIP041-D19`). Put a Java helper a spec needs in `org.babblelang.tests`. [`BatestInteropPolicyTestCase`](../java/org/babblelang/tests/batest/BatestInteropPolicyTestCase.java) enforces it; prose and expected-output blocks may name internal classes freely.

## Size budgets

All three readability budgets are **enforced automatically by [`BatestParser`](../../../../babble-crib/src/main/java/org/babblelang/batest/BatestParser.java)**:

- **Whole file**: at most **1,000 lines** (`BatestParser.MAX_FILE_LINES`, hard limit — no override). When a file exceeds 1,000 lines, split it into logically grouped chunks `< 1,000` lines each and give every chunk a descriptive feature name (not `foo_1.batest.md`, `foo_2.batest.md`, etc.).
- **Preamble** (`# babble preamble`) and each **virtual module** (`# babble module=<path>`): strictly **< 800 characters** of Babble code (comments excluded).
- **Each test case** (combined `babble` / `# babble session` code inside a `##` section): strictly **< 400 characters** of Babble code (comments excluded).

**Markdown prose outside fences, non-Babble blocks (`stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`, `hir`, `wat`, `jvm`), and Babble comments (`# ...` and `#( ... #)`) do not count toward the character budgets**. All lines in the file count toward the 1,000-line file limit **except** ```` ```diagnostic ```` block bodies (between the opening and closing fences), `skip` blocks, and `# skip` lines.

When you hit a limit:
- **File > 1,000 lines**: split the file into cohesive, descriptively named feature files (each `< 1,000` lines).
- **Case >= 400 code chars**: split it into smaller `##` cases (one property, branch, or error per case), or extract shared setup/assertions into `# babble preamble`.
- **Preamble >= 800 code chars**: drop unused declarations, simplify shared types, or split the file into two focused `.batest.md` files.
- **Virtual modules** (`# babble module=<path>`): keep each virtual module compact and focused on the single cross-module interaction under test.

### Overriding the character budget (`large="<reason>"`)

When a preamble, virtual module, or case *genuinely* cannot fit under its character budget (for example, `functions/high_arity.batest.md` testing > 200 parameters or `objects/lowering_and_compound.batest.md` testing > 20,000-char string chunking and method splitting), put `large="<reason>"` in the first-line `# babble` directive:

````markdown
```babble
# babble large="intentional high-arity stress test"
...
```
````

A non-empty `<reason>` is required — bare `large` or `large=""` is rejected by `BatestParser`.

## Organization: coherent directories and focused files

Each `.batest.md` file should test **one coherent aspect of the language** and live in the matching topic directory under `babble-tests/src/test/batest/`:

- `syntax/`: Lexing, parsing, contextual keywords, numeric literals, significant newlines, continuations
- `primitives/`: Scalars (`byte`..`double`, `float16`/`bfloat16`, `bool`, `char`, `string`), arithmetic, bitwise operators, conversions
- `control/`: Blocks, scoping, `if`/`else`, `while`, `for`, `match`, `ranges`, `parallel`, `break`/`continue`, `return`, `try`/`catch`/`finally`
- `functions/`: Calls, arity, named/default parameters, overloads, varargs, closures, cells, recursion, tail calls
- `objects/`: Classes, records, objects, interfaces, `super`, constructors, operator methods, compound assignment
- `types/`: Inference, widening, unions, nullables, narrowing, `?.`, `otherwise`, generics, arrays, tuples, enums, intersections, aliases, casts
- `tensors/`: Immutable dimensionally-safe `tensor of (DType, ...)` types, views, ownership, algebra, broadcasting, contractions, einsum, and diagnostics
- `effects/`: Purity, 2×3 capabilities (`io`/`volatile`/`mut`/`borrow`/`unique`/`frozen`), `Send`/`Sync`/`threadsafe`, `calling` HOF forwarding, axioms
- `modules/`: `export`/`import`, virtual modules, cycles, cross-module types and effects
- `sessions/`: Multi-input `BabbleSession` (`# babble session`), shadowing, cross-input caches
- `java/`: Java packages, classes, overloads, bridges, SAM adapters, linker, nullability, concurrent axioms (omit redundant `java_` filename prefix)
- `std/`: Standard library (`std/*`) behavioral contracts, portable overlays, and parity specs (`std/jvm/` for JVM-only overlays; omit redundant `std_` filename prefix)
- `diagnostics/`: Rich diagnostic rendering, syntax hints, scalar bound errors, and `BIP066` static bug/hygiene warnings
- `debug/`: Runtime error code goldens (`E0601`–`E0610`), local variable tables, and logical/inlined stack-trace parity
- `runtime/`: Shared runtime helpers, inline caches, dynamic argument binding, proxies, host `MappedFile`, and backend divergences (omit redundant `runtime_` filename prefix)
- `compiler/`: JVM interface lowering, Java bridges, HIR optimizer passes & IR goldens, `wat`/`jvm` goldens, bytecode lowering
- `zoo/`: The exhibits of the `BIP045` Optimization Zoo, one file per enclosure: Before as the case, After as its `babble equivalent` block (`BIP045-I1`); each case is anchored `<a id="<id>"></a>` and links back to its exhibit, which `docs/design/05-reference/bip045_the-optimization-zoo.md` describes and links to instead of copying the code; each file opens and closes with a link to the previous enclosure, BIP045 and the next one (`OptimizationZooTestCase` checks the links)
- `soundness/`: Permanent CI regressions promoted from `BIP032` adversarial soundness campaigns
- `jailbreaks/`: **Quarantined** unfixed `BIP032` jailbreaks — explicitly excluded from normal CI (`BatestTestCase`, `WasmBatestTestCase`, `FormatterTestCase`, `ParserGrammarTestCase`); reproduce & verify only inside isolated `-crib` (`BIP041`)

Name new files after the language feature (`types/type_aliases.batest.md`, `control/for_loops.batest.md`), not after implementation phases or BIP/RM IDs (`bip069_*.batest.md`, `*_p1.batest.md`), grab-bag buckets (`*_edges.batest.md`, `*_edge_cases.batest.md`, `*_extra.batest.md`, `*_coverage.batest.md`), numbered chunks (`*_1.batest.md`, `*_2.batest.md`), or redundant directory prefixes (`std/std_*.batest.md`, `java/java_*.batest.md`, `tensors/tensors_*.batest.md`). `BatestV2HarnessTestCase.testBatestCorpusDirectoryAndFileNamingHygiene` enforces this automatically.

## Anatomy of a proper `.batest.md` file

1. **File header (before the first `##` heading)**:
   - Open with `# <Title>` and concise prose referencing relevant `BIP###` sections or target Java classes/methods.
   - Optionally define shared virtual modules (`# babble module=<path>`) and at most one preamble (`# babble preamble`, < 800 code chars).
2. **Test cases (`## <Unique Case Name>`)**:
   - Every `##` heading outside a code fence starts a named case (duplicate names in the same file are rejected).
   - Provide a `babble` block (or sequential `# babble session` blocks), optional case-scoped `# babble module=<path>` overrides, optional behavioral outcome blocks (`stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`), and optional IR blocks (`hir`, `wat`, `jvm`).
   - For happy-path cases, **verify behavior with `assert(...)` and omit `stdout`, `stderr`, `error`, and `diagnostic`** — omitting them asserts empty stdout, empty runtime stderr, no compiler warnings, and `Kind.OK` success!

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

def checkIdentity of T = fn io (v: T) -> (
    def b = Box(v)
    expectEq(b.value, v)
    expectEq(b.transform(fn (x: T): T -> ( x )), b)
)
```

## Identity transform across primitive and reference types

```babble
checkIdentity of int(42)
checkIdentity of double(1.5)
checkIdentity of string("babble")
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

## Prefer silent `assert(...)` over `stdout` golden blobs

Instead of printing colon-delimited strings and pinning a `stdout` block, assert each invariant inline with `assert(...)` and omit `stdout`/`stderr`/`error`/`diagnostic` completely. Silence is the signal that everything succeeded; non-empty outcome blocks stand out immediately as explicit `stdout` tests, `diagnostic` blocks (compiler warnings or compile-time errors), or runtime `error` expectations.

### Babble `assert` notes

- `assert` requires a strict `bool` (write `assert(x != null)`, not `assert(x)`).
- `assert` has signature `fn (c: bool, message: any? = ...): bool` — it is **pure** and **throwing** (never triggers the unused-pure check).
- `==` checks value equality on primitives, strings, `record`s, and `array of T`. `same(a, b)` checks reference identity (short-circuiting to `true` on equal references), with value-based semantics on primitives, strings, `range`s, and `record`s (recursively comparing record fields with `same`). Use `java.lang.Double.isNaN(x)` / `java.lang.Float.isNaN(x)` for `NaN`.

## Format and harness mechanics (quick reference)

- **Fenced blocks and first-line option directives** ([`BatestV2Parser`](../../../../babble-crib/src/main/java/org/babblelang/batest/BatestV2Parser.java)):
  - Open with 3+ backticks and **only the block kind** (```` ```<kind> ````) and close with at least the same number of backticks. Use 4+ backticks if a block body contains ```` ``` ````.
  - Because Markdown renderers (GitHub, Antigravity) hide text after the language name on the opening fence line, **block options are placed on the first line inside the block** as `<comment> <kind> <options>` (options on the opening fence line are rejected):
    - `# <kind> <options>` for Babble source blocks (`babble`) and output/error blocks (`stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`).
    - `;; <kind> <options>` for S-expression / WAT / JVM listing blocks (`hir`, `wat`, `jvm`).
  - `babble` with `# babble preamble [large="..."]` (file header only, at most one).
  - `babble` with `# babble module=<path> [large="..."]` (file header or case-scoped; overrides file-level module of the same path).
  - `babble` (with optional `# babble large="..."`) for a single compilation unit, or multiple `babble` blocks starting with `# babble session [large="..."]` for sequential `BabbleSession` inputs (`BatestRunner` updates `SourceLookup` per evaluated input so diagnostics in later inputs display source lines from that failing input rather than input #1).
  - `stdout` (optional `# stdout regex`) — expected normalized stdout (default `""`).
  - `stderr` (optional `# stderr regex`) — strictly reserved for expected normalized **runtime** stderr (default `""`). Compiler warnings must use `diagnostic`, never `stderr`; emitting compiler warnings without a `diagnostic` block fails the harness.
  - `error` (optional `# error regex`) — strictly reserved for expected **runtime** errors (`Kind.USER_ERROR`; omitting `error` asserts `Kind.OK` unless an error `diagnostic` or `stacktrace` block is present). Failing at compile time when an `error` block is declared fails the harness.
  - `diagnostic` (exact-only, **no options or `# diagnostic regex` allowed**) — expected diagnostics rendered with `DiagnosticRenderer.Options.RICH_PLAIN` (codes, primary and secondary spans, carets, `= help:` / `= note:`, no ANSI escapes, omitting `--explain` footer, raw concatenated `<input>` line numbers). Used for all compile-time errors and compiler warnings (plus explicit runtime `E06xx` diagnostic checks):
    - When a case emits both compiler warnings and compile-time errors, both are rendered together in the single `diagnostic` block (warnings before errors, plus any `suppressedSummary`).
    - When a case emits both compiler warnings and a runtime error, `diagnostic` pins the front-end warnings and `error` pins the runtime exception.
    - A case cannot declare both an `error` block and a non-warning `diagnostic` block.
  - `stacktrace` (optional `# stacktrace <opt-levels>`) — expected demangled logical stack trace for runtime errors (e.g., `# stacktrace -O1,-O2` for `[inlined]` variants).
  - `backend:jvm` / `backend:wasm` on `stdout`, `stderr`, or `error` (`# error backend:wasm`, combinable with `regex`, `BIP029-D11`) scopes the block to one backend: the JVM modes (interpret, `-O0`, `-O1`, `-O2`) or WebAssembly (`wasm-O1`, `wasm-O2`). Unscoped blocks apply to both. At most one block of a kind may apply to each backend, a backend no block of a kind covers gets that kind's default, and a Wasm run that also satisfies the JVM's blocks fails (the divergence is gone: merge the blocks). Use it only to declare a known divergence, in `runtime/backend_divergences.batest.md` or next to the feature; `-crib` then skips that channel when comparing the backends.
  - `skip` (`BIP067-D2`) declares that an execution engine does not judge a file's cases: one `<engine-or-group>[, ...]: <reason>` line per reason, such as `wasm: not portable: java.util.LinkedList`. Engines are `interpreter-java-jvm`, `interpreter-babble-jvm-o2`, `interpreter-babble-wasm-o2`, `interpreter-lean`, `verifier-lean`, `compiler-jvm-o0`/`-o1`/`-o2` and `compiler-wasm-o0`/`-o1`/`-o2`; groups are `wasm`, `babblebabble` and `lean`; a skip of `interpreter-lean` implies one of `verifier-lean`. A case declares its skips in `# skip <engines>: <reason>` lines at the top of its first input `babble` block (after a `# babble ...` directive line); a `skip` fenced block before the first `##` heading applies to every case of the file. Declarations are not program text: parsers drop them before running the case, so they never shift reported line numbers, and neither they nor the header block count toward the 1,000-line file budget. Engines still run declared-skip cases: a skip an engine no longer needs (it passes the case) fails as stale, and a skip nobody declared fails as undeclared. Bless declarations from recorded outcomes with `-Dbatest.updateSkips=true` on the runners and then on `BatestEngineGate` (`exec:java@batest-engine-gate -Dbatest.engines=<ids>`), and review the diff. Blessing never declares a failure: declare one by hand, with a reason a reviewer can judge (`babblebabble: subList is a copy, not a live view`), and only where the engine is known to differ (`babblebabble`, the Lean fragment); a failure of the JVM or Wasm compilers is a `BIP032` jailbreak to fix. Prefer `backend:` blocks for a case Wasm runs but answers differently.
  - The `regex` flag compiles the block body with `Pattern.MULTILINE | Pattern.DOTALL` and matches the whole channel (`matcher(actual).matches()`), so `.*` spans multiple lines automatically. Use `regex` only for text that varies with JDK version, never to loosen a Babble message.
- **IR golden blocks (`BIP029`, `BIP039`)**:
  - Open with ```` ```hir ```` or ```` ```wat ```` (directive `;; <hir|wat> ...`), and put the directive on line 1: `;; <hir|wat> <opt-levels> <target> [stage=<before|final|before,final|after:PassName>] [in=<module.ba>]`.
  - `<opt-levels>`: `-O0`, `-O1`, `-O2`, or comma-separated combinations (`-O0,-O1`, `-O1,-O2`, `-O0,-O1,-O2`). Blocks whose opt-levels do not match the active run are skipped.
  - `<target>`: `fn=<name>`, `fn=<Type>.<method>`, `class=<name>`, `record=<name>`, `interface=<name>`, `top-level`, or `module`.
  - The block body is the full canonical IR of its target (`HirCanonicalPrinter` / `WatPrinter`, locally renumbered so preamble edits do not shift names or ids), compared as exact text: there is no partial (`contains`, `count`) or `regex` mode, so a reviewer reads everything the block asserts. Choose the narrowest target that shows the property, and split a block that differs between levels into one block per level rather than loosening it. `top-level` covers every top-level statement of the compiled unit, the `# babble preamble` included (on `wat` blocks, the `M0_init` function).
  - On `wat` blocks, `class=`/`record=`/`interface=` print only the type definitions (reach a method's body with `fn=<name>` or `fn=<Type>.<method>`), `fn=<name>` prints every function whose name ends in `_<name>`, including its itable thunks and dispatchers but not its generic bound-method adapter (`$C<n>_bm_<name>`), and `module` prints the outline of what the program adds to the shared runtime: its types, globals, exports, and one signature line per function, without bodies or `(type ...)` clauses. Scoped targets print from column 0. Anonymous types and string globals are renumbered `$t1`, `$S_1`, ... in order of first appearance, so runtime changes do not move goldens, and locals sharing a name in one function are numbered (`$$stTmp0`, `$$stTmp1`) so every dump is valid WebAssembly text.
  - Every non-error, non-session case under `babble-tests/src/test/batest/compiler/` must include at least one `hir` expectation applicable to `-O0`, at least one `hir` applicable to `-O1`, and at least one `hir` applicable to `-O2` (enforced by `BatestV2Parser` and `BatestV2HarnessTestCase`; combined headers such as `hir -O0,-O1` or `hir -O1,-O2` are allowed when canonical HIR is identical across levels).
  - Update stale IR blocks safely after intentional optimizer/printer changes with `-Dbatest.updateIr=true` on the compiled runs (`BatestTestCase` blesses `hir` and `jvm` blocks, `WasmBatestTestCase` blesses `wat` blocks): it rewrites only IR block bodies below their directive on behaviorally-passing verified cases and fails loudly afterward so CI can never pass with blessing enabled. To write a new block, put a placeholder body under the directive, bless, and review the diff.
- **JVM names blocks (`jvm`, `BIP065-D7`)**: ```` ```jvm ```` with `;; jvm <opt-levels> <target> [in=<module.ba>]` lists the Java package, classes, fields, and method signatures the JVM backend generated for the module, `javap`-style and without bytecode (`JvmNamesListing`), so a spec can pin how Babble entities are named on the JVM ([`compiler/jvm_naming.batest.md`](compiler/jvm_naming.batest.md)).
  - Targets: `module` (everything), `top-level` (the package, its nest, and one header line per class), and `class=<JVM simple name>` (`class=GeoBa`, `class=Square$0`).
  - The listing omits the runtime's own `$babble$*` hooks and marker interfaces, writes types of the listed package, `java.lang`, and the Babble runtime by their simple names, and writes an anonymous script's numbered package as `script_N`.
  - Only the compiled JVM modes check `jvm` blocks (interpret and Wasm skip them); like `hir` blocks they are blessed with `-Dbatest.updateIr=true`, and under `compiler/` a `jvm` block counts as the IR assertion of each level it applies to.
- **`babble equivalent` blocks (`BIP029-D12`)**: a `babble` block whose first line is `# babble equivalent [-O<levels>] [<target>...] [large="..."]` holds a program that must compile to the same canonical HIR as the case at each listed level (default `-O2`), on each listed target (default `module`), and print and fail like it in every JVM mode. Prefer one to an exact `hir` golden when the optimized code is easier to review as Babble (`def foo = fn (): int -> (6)` rather than `6:int` under a header):
  - The comparison renames locals by first occurrence (write `def m = k * k` where the compiler makes `$licm0`), dissolves statement blocks and discarded `box`es, and ignores the effects of function headers; parameters, fields, constants, operators, conversions and calls must match exactly, and so must exports.
  - The program is compiled with the case's preamble and modules; narrow the targets (`fn=total`) when the case's asserts differ from the program's, or repeat the asserts so `module` compares everything.
  - Under `compiler/` an equivalence counts as the `hir` assertion of each of its levels; each block has its own `< 400` code-character budget; session cases cannot have one; Wasm ignores them.
- **Error normalization and `Kind`** ([`BatestRunner`](../../../../babble-crib/src/main/java/org/babblelang/batest/BatestRunner.java)):
  - Wrapper prefixes (`BabbleException:`, `ScriptException:`), trailing `in <src> at line number N`, embedded line coordinates, dynamic type IDs (`expected T#, got T#`), OS-locale `FileNotFoundException` reasons (`(<OS error>)`), JDK 22+ reflective receiver wording, and `InvocationTargetException` wrappers are normalized; `StackOverflowError` becomes `Stack overflow`.
  - `INTERNAL_CRASH` (`VerifyError`, uncaught internal NPE/ISE) fails unconditionally.
- **SLL grammar & formatter checks**: `ParserGrammarTestCase` parses every valid `.batest.md` snippet with pure `PredictionMode.SLL`, and `FormatterTestCase` verifies idempotent formatting across every valid `.batest.md` snippet.
- **Determinism**: never rely on default `ClassName@<identityHash>`, timestamps, unordered `HashMap`/`HashSet` iteration order, host paths, or multiple threads.
- **Watch `-O1` constant folding**: if a case aims to test runtime execution rather than constant folding, feed inputs through a function parameter or mutable variable.
- **Repo conventions**: follow English punctuation in messages and prose, with no space before a colon (`Feature: detail`), and never mention unimplemented `RM###` identifiers in prose or filenames (use `BIP###` instead).

## Reviewing `.batest.md` files

- [ ] **4th-level manual check**: verify by reasoning that every case's expected pass, `stdout`, `stderr`, `error`, `diagnostic`, `stacktrace`, IR golden, and `babble equivalent` program follows from Babble's specification (an equivalent program should be what a reader expects the optimization to produce, not a copy of the case).
- [ ] **Flag `# QUESTIONABLE` behavior**: annotate doubtful passing behavior or unexpected compiler diagnostics with `<!-- # QUESTIONABLE: <reason> -->` outside the ```` ```babble ```` fence (e.g., immediately above ```` ```diagnostic ```` so line numbers do not shift) and report it explicitly.
- [ ] **Size budgets**: file <= 1,000 counted lines (`diagnostic` bodies, `skip` blocks, and `# skip` lines excluded); preamble & virtual modules < 800 code chars; cases < 400 code chars; every `large="..."` override is justified.
- [ ] **Silent `assert(...)`**: happy-path cases omit `stdout`/`stderr`/`error`/`diagnostic` unless directly testing output, warnings, or errors.
- [ ] **Backend divergences**: every `backend:` block pair documents a real, explained JVM / WebAssembly difference (fixing the backend is preferred), and no case loosens an expectation with `regex` to paper over one.
- [ ] **Negative-case & soundness precision**: every `diagnostic` / `error` case fails for the intended reason and cannot pass by printing text to `stdout`. For guard-elision / soundness tests, never wrap an already-throwing dereference in a blanket `try (s!.length()) catch e (true)` (it passes even if `!` is elided); use a guard-distinguishing sink (e.g., `"" + s!`) or assert the exact error type/message, and verify every tested branch is actually reached (note that `==` on `float` and `double` is IEEE-754, even through `any` or `double?`: `-0.0 == 0.0` is `true` and `NaN == NaN` is `false`; `==` on records and lists, `same()` and `match` patterns compare floating-point components by total order instead, so `-0.0` differs from `0.0` and `NaN` equals `NaN`, `BIP061-D4`).
- [ ] **Determinism & SLL hygiene**: passes `ParserGrammarTestCase` pure SLL and has no unimplemented `RM###` references.

## Commands

Find all cases currently tagged `# QUESTIONABLE` or `large=`:

```bash
rg -n '# QUESTIONABLE' babble-tests/src/test/batest/
rg -n 'large=' babble-tests/src/test/batest/
```

Run a single file, glob, `#N` / `:line`, or `@caseName` (fast inner loop, no JaCoCo):

```bash
./src/tools/ci_gate.sh --mode interpret --batest-filter types/type_aliases.batest.md --skip-spotless
mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=types/type_aliases.batest.md
mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=algebraic_simplify@idempotent
```

Bless stale exact-golden IR blocks on behaviorally-passing cases (inspect `git diff` and re-run without the flag):

```bash
mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=compiler/ -Dbatest.updateIr=true
```

Verify pure `PredictionMode.SLL` parsing across all `.batest.md` files:

```bash
mvn -q -pl babble-tests test -Dtest=ParserGrammarTestCase
```

Run the full 4-JVM 7-scope JaCoCo coverage gate (`>= 80%` line and `>= 80%` branch coverage per scope from `.batest.md` alone, `>= 90%` combined with the Java unit-test coverage shard, or the scope's own target or branch floor in `babble-tests/src/test/coverage-gate.properties`, `98%` for the Interpreter):

```bash
mvn -q verify -Pbatest
```

Re-render the report or inspect classes from existing JaCoCo XMLs without re-running tests:

```bash
./src/tools/ci_gate.sh --report-only --inspect HirEmitter,ClassGen
mvn -q -pl babble-tests exec:java@batest-report -Pbatest -Dbatest.inspect=HirEmitter,ClassGen -Dbatest.minLinePct=0 -Dbatest.minBranchPct=0 -Dbatest.minCombinedLinePct=0 -Dbatest.minCombinedBranchPct=0
```
