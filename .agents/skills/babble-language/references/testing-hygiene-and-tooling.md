# Testing, Static Hygiene, Formatter Directives & Agent Tooling

Back to [Babble Language Guide](../SKILL.md).

## 1. Testing Babble Code (`BIP029`, `BIP041`, `BIP067`, `BIP088`)

### 1.1 Pure-Babble Unit Tests (`std/test`, `BIP088`)

For standalone Babble apps and libraries (`examples/raytracer/tests/*_test.ba`, `examples/doom/tests/*_test.ba`, `babble-zstd`, `babble-llm`), write portable **`*_test.ba`** suites using `std/test` (`wasm-bare`-clean) and `std/test/host` (`tempDir`, `assertSnapshot`, `runMain`):

```babble
def test = import("std/test")
def math = import("std/math")

export def suite = test.suite("my.math", fn (s: mut test.SuiteBuilder): void -> (
    s.test("clamping", fn (t: mut test.Context): void -> (
        # Assertion helpers take (expected, actual)
        t.assertEq(3, math.clamp(5, 0, 3))
        t.assertTrue(math.clamp(-1, 0, 3) == 0)
    ))
))
```

- **DSL features:**
  - `s.test(name, fn (t: mut test.Context): void -> (...))` (add `fn io` for I/O or `std/test/host` tests).
  - `s.each(name, rows, fn (t: mut test.Context, row: R): void -> (...))` (table-driven; `rows` is `shared Iterable of R`, so pass a temporary `list(...)` or `freeze(rows)`).
  - `s.property(name, test.genInt(lo, hi), fn (t: mut test.Context, v: int): void -> (...), trials: 100, seed: 0L, maxShrinks: 200)` (Hypothesis-style shrinking with `genInt`, `genLong`, `genBool`, `genDouble`, `genChar`, `genAsciiString(minLen, maxLen)`, `genBytes(minLen, maxLen)`, `genListOf(elemGen, minLen, maxLen)`, `genOneOf`, `genConstant`).
  - `s.parallel(name, fn (p: mut test.ParallelSuite): void -> (p.test("case", fn threadsafe (t: mut test.Context): void -> (...))))` (nested parallel group builder).
  - Assertions: `t.assertEq`/`t.assertNear`/`t.assertBytesEq` take `(expected, actual)`; `t.assertSize(expected: int, actual: int)` takes two `int`s (`t.assertSize(3, xs.size())`); `t.assertContains(haystack: string, needle: string)` is `string`-only; `t.assertThrows(body: fn io (): void, expectedSubstring: string = "")` is `fn mut io` (so the enclosing `s.test` must be `fn io`). `t.assert*` aborts the test; `t.expect*` records and continues.
  - Host helpers (`def host = import("std/test/host")`): pass `t` first inside `fn io` tests (`host.tempDir(t)`, `host.assertSnapshot(t, name, actual)` on JVM/`wasm-js`; portable `wasm-bare` variants are `tempDirWith`, `assertSnapshotTextWith`/`expectSnapshotTextWith`, `assertSnapshotBytesWith`/`expectSnapshotBytesWith`, `runMainWith`).
- **Runners:** `babble -test [--root <dir>] [-I <dir>] [--modes <list>] [--parity] [--filter <pat>] [--tag <tag>] [--seed <n>] [--update-snapshots] [--ci] [--format pretty|compact|json|tap] [--watch [--port 7332] [--affected-only]] [paths...]` and Maven `babble:test` (`babble-maven-plugin`, `BIP055`, `src/test/babble/`).
- **Standalone scripts & `assert(cond, "message")`:** `assert` has signature `fn (c: bool, message: any? = ...): bool`—`pure` and throwing (never triggers unused-pure `E0314`), requiring a strict `bool` (`assert(x != null)`, not `assert(x)`).
- **Guard runtime checks against constant folding with `literally (...)` (`BIP048`):** Wrap runtime `is`, `classof`, bounds, or arithmetic checks on constant inputs in `literally (...)` (or pass through a parameter/`var`) so `-O1`/`-O2` actually executes the runtime path:

  ```babble
  def v = Vec3(1.0, 2.0, 3.0)
  literally (t.assertTrue(v is Vec3 and classof(v) == Vec3, "runtime type check failed"))
  ```
- **Equality semantics in assertions:**
  - Scalar `float`/`double` `==` is IEEE-754 (`-0.0 == 0.0` is `true`, `NaN == NaN` is `false`; use `math.isNaN(x)` for `NaN`).
  - `==` on `record`s, `array of T`, and `list`s—and `same(a, b)` on scalars/strings/ranges/records—checks structural/value equality (with total order for floating-point components).
- **Inject deterministic stdlib doubles instead of touching real OS state:**
  - Time: `std/time.FakeClock` instead of ambient `time.clock`.
  - Streams & HTTP: `std/io.BytesReader` / `BytesWriter` / `BytesMappedRegion` and `std/net.BytesHttpStream`.
  - Randomness: explicit seeds on `std/sys.Lcg32(seed)` / `std/sys.Rng(seed)`.
  - Filesystems & CLI: mock `io.Fs` (via `fs: io.Fs = io.fs` defaults on JVM/`wasm-js` or explicit `fs: io.Fs` on `wasm-bare`) and `std/cli.ArgParser` over synthetic `list("...")`.

### 1.2 `.batest.md` Specifications (`BIP029`, `BIP067`)

Inside the Babble repository, **default to `.batest.md` specs under `babble-tests/src/test/batest/<topic>/`** (not inline Babble strings in Java JUnit tests). Every `.batest.md` case is automatically verified across **all 11 engines** (`interpreter-java-jvm`, `compiler-jvm-o0`/`-o1`/`-o2`, `compiler-wasm-o0`/`-o1`/`-o2`, `interpreter-babble-jvm-o2`/`-wasm-o2`, `interpreter-lean`, `verifier-lean`), checked for pure-`SLL` parsing and idempotent formatting, and counted toward the 7-scope JaCoCo coverage gate.

**Core `.batest.md` rules:**

- **Options go on line 1 inside the fence**, never on the opening backtick line (`# <kind> <opts>` for `babble`/`stdout`/`stderr`/`error`/`diagnostic`/`stacktrace`; `;; <kind> <opts>` for `hir`/`wat`/`jvm`). Define virtual modules with `# babble module=<path>` (file-level or case-scoped) and shared setup with `# babble preamble`.
- **Prefer silent `assert(...)` on happy paths:** Omit `stdout`, `stderr`, `error`, and `diagnostic` blocks when testing normal success—omitting them asserts empty stdout, empty runtime stderr, zero compiler warnings, and `Kind.OK`.
- **Separate compile-time vs. runtime expectations strictly:**
  - `diagnostic`: **mandatory** for all compile-time errors and compiler warnings (exact `RICH_PLAIN` output with error code and source span; no `regex` allowed). Never use `error` for compile-time failures. Write the expected diagnostic directly (or bless with `-Dbatest.updateDiagnostics=true`), inspect every rendered span/code, and never leave `placeholder` blocks behind.
  - `error`: strictly for expected **runtime** exceptions only (optional `# error regex` or `# error backend:wasm`).
  - `error-any`: in place of `error` when several pure operands of one expression throw and the optimizer may raise either exception (`BIP096-D7`); at least two distinct errors, one per line (optional `# error-any regex`). To test the order itself, use `error` and wrap the expression in `literally (...)`.
  - `stderr`: expected **runtime** stderr only (compiler warnings always go in `diagnostic`).
  - `stacktrace`: expected demangled logical stack traces (`# stacktrace -O1,-O2` for `[inlined]` frames).
- **IR goldens & behavioral equivalence:**
  - `hir` / `wat` / `jvm`: exact canonical IR or JVM class/method listings (`;; hir -O2 fn=foo`, `;; wat -O2 fn=foo`, `;; jvm -O1 module`).
  - `# babble equivalent [-O<levels>] [<target>...]`: proves two Babble programs optimize to identical alpha-normalized HIR and behave identically.
- **Engine skips & divergences:** Declare genuine unsupported cases with `# skip <engine-or-group>: <reason>` at the top of the case's first `babble` block (groups: `wasm`, `babblebabble`, `lean`); stale skips fail the gate. Use `backend:jvm` / `backend:wasm` only for documented divergences.
- **Readability budgets (hard-enforced):** `<= 1,000` counted lines per file (`diagnostic` and `skip` blocks excluded), `< 800` code chars per `# babble preamble` or `# babble module=<path>`, and `< 400` code chars per `##` case (override only when genuinely needed with `# babble large="<reason>"`).
- **Soundness precision:** For guard-elision tests (e.g., testing `s!`), never wrap an already-throwing dereference like `try (s!.length()) catch (true)`; use a guard-distinguishing sink like `"" + s!` or pin the exact error message.

````markdown
# Example `.batest.md` specification

```babble
# babble preamble
def safeDiv = fn nothrow (a: int, b: int(!= 0)): int -> (a // b)
```

## Non-zero divisor compiles as nothrow

```babble
assert(safeDiv(10, 2) == 5 and safeDiv(-7, 2) == -4)
```

## Zero literal rejected at compile time

```babble
safeDiv(10, 0)
```

```diagnostic
error[E0201]: Type error: expected int(!= 0), got int
  --> <input>:2:13
   |
 2 | safeDiv(10, 0)
   |             ^
```
````

### 1.3 Fast Feedback with `-crib` & Targeted Runs (`BIP041`)

- **Millisecond parity & coverage probing (`-crib`):** Start `java -jar babble-crib/target/babble-crib-1.0-SNAPSHOT.jar [--port 7331] [--root <dir>] [--watch <dir>]` once (`GET /health` checks status/root; call `POST /recycle` after rebuilding) and `POST /crib?modes=all&format=text|json[&filter=@case][&probe=Class:line|Class:line:br][&probeBaseline=babble-tests/src/test/batest/**]` with any `.batest.md` payload to run `interpret`, `-O0`, `-O1`, `-O2`, and Wasm parity (and net-new coverage probes) in ~10–50 ms.
- **Targeted Maven / gate commands:**
  - Single `.batest.md` file or case: `./src/tools/ci_gate.sh --mode interpret --batest-filter types/ranges.batest.md --skip-spotless` or `mvn -q -pl babble-tests test -Dspotless.check.skip=true -Dtest=BatestTestCase -Dbatest.filter=file@caseName` (comma-separated patterns, never `|`).
  - Bless exact goldens after intentional compiler/diagnostic changes (inspect `git diff` and re-run without the flag): `-Dbatest.updateIr=true`, `-Dbatest.updateDiagnostics=true`, `-Dbatest.updateStacktraces=true`.
  - Reserve Java JUnit unit tests strictly for what `.batest.md` cannot express directly (bytecode/reflection assertions, CLI/REPL/AOT harnesses, or direct Java-value algebra law tests of `TypeAlgebra`/`IntBounds`/`EGraph`).

---

## 2. Static Hygiene Checklist (`BIP066`)

Babble runs 25 ErrorProne-inspired static bug and hygiene checks (always on; `--deny-warnings` / `-Werror` promotes every `W00xx` warning to a compile error). There are **no `@SuppressWarnings` annotations**—use semantic opt-outs only:

- **Hard compile errors:**
  - `E0234` disjoint `==`/`!=` (`"a" == 1`) or non-nullable `== null`
  - `E0235` incompatible collection lookup (`strList.indexOf(42)`) or self-mutating `xs.addAll(xs)`
  - `E0236` `==`/`!=` against `NaN` (use `math.isNaN(x)`)
  - `E0237` shift amount outside `0..31` (`int`) or `0..63` (`long`)
  - `E0238` compile-time integer overflow or out-of-range narrow-int comparison
  - `E0314` unused pure expression (use `discard(expr)`) or unthrown `exception(...)`
  - `E0125` exported signature exposing a private/non-exported nominal type
- **Common warnings & clean fixes:**
  - `W0004` redundant cast/`!`/`is`/`null otherwise ...`/`freeze(move(x))` (write `freeze(x)`)
  - `W0006` ambiguous `list.remove(int)` on `int`/`any` lists → use portable `remove(int(idx))` (index) or `std/collections.retainIf` (`removeFirst()`/`removeLast()` are JVM-only)
  - `W0010` `int` math widened to `long` → write `long(a) * b`
  - `W0011` `2 ^ n` / `10 ^ n` XOR-power trap → `^` is bitwise XOR, not exponentiation (`1 << n` or `math.pow`)
  - `W0012` unparenthesized mixed `and`/`or` or bitwise+arithmetic → add explicit `(...)`
  - `W0015` empty `catch` → add an explanatory `# reason` comment inside the block
  - `W0016`–`W0019` unused bindings/imports/fields or never-reassigned `var` → use `_`/`_name`, delete dead imports, switch `var` to `def`
- **Deprecation hints (`BIP103`):** Referencing a declaration documented with `@deprecated [reason]` emits an LSP/MCP `Hint` diagnostic (`code: "deprecated"`, `DiagnosticTag.Deprecated`, automatically suppressed inside enclosing `@deprecated` declarations; editor/MCP hints do not fail `--deny-warnings` builds).

---

## 3. Formatter Directives (`BIP084`)

`babble -format` recognizes **exactly four** standalone-line directives (any other `#@...` line or trailing comment on a directive line is a formatter error):

- **`#@ keep-sorted:on` / `#@ keep-sorted:off`:** Lexicographically sorts homogeneous statement lists, exports, axioms, comma lists, `match` cases (excluding `else`), and `try` catches (excluding `finally`). Leading/inline comments travel with their item. Must be explicitly closed inside nested blocks/lists.
- **`#@ formatter:off` / `#@ formatter:on`:** Preserves exact verbatim column alignment (lookup tables, bitfield matrices). Composes cleanly outside `#@ keep-sorted:on` (partial overlap across item boundaries is a formatter error—wrap the whole `keep-sorted` slice or stay strictly inside a single item).
- **Doc-comment transparency (`BIP103`):** All `#@ ...` directive lines are transparently skipped by doc-comment extraction—they never appear in hover/symbol docs and never break a leading doc comment placed directly above `#@ keep-sorted:on` or `#@ formatter:off`.

---

## 4. Coding-Agent Tooling Workflow (`BIP086`)

*(Below, `babble` stands for `java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar` after `mvn package`.)*

1. **Read-Only MCP Intelligence Server (`BIP086`, `BIP095`, `BIP103` — preferred for fast static inspection without running user code):**
   - Launch via JVM (`babble -mcp --root <dir> [-I <dir>]`) or zero-JVM WasmGC on Node 24 LTS (`node --experimental-wasm-exnref babble-lsp/wasm/babble-lsp-node.mjs --mcp [--root <dir>] [-I <dir>]`), where the self-hosted `babble-syntax` checker enforces full `BIP095` static-analysis parity (capabilities, effects, `parallel` DRF, scalar bounds, tensors/dependent `dim`s, and `BIP066` hygiene).
   - Exposes 9 strictly read-only NDJSON stdio tools: `babble_diagnostics`, `babble_hover`, `babble_definition`, `babble_references`, `babble_symbols`, `babble_completions`, `babble_explain`, `babble_format`, `babble_rename_preview`.
   - **Fast module API survey (`BIP103`):** `babble_symbols` includes each symbol's first-paragraph `doc` summary and `deprecated: true` flag (when deprecated), letting you inspect an entire module's public API (`exportedOnly: true`) in one call; `babble_hover` and `babble_completions` resolve inherited Markdown docs across re-exports, overloads, parent interfaces, `import("...")` module headers, named-argument `label:` sites, and bare built-ins.
2. **CLI Commands (`babble ...`):**
   - Explain any diagnostic code with doctested examples: `--explain E0234` (or `:explain` in REPL).
   - Machine-readable diagnostics: `--error-format=json --deny-warnings script.ba`.
   - Format / check: `-format -w file.ba` / `-format -check dir/`.
   - AOT compile: `-compile -O2 main.ba -target jvm|wasm-js|wasm-bare -o app.jar|app.wasm [-dbg] [-wasm-opt]`.
   - Dump Java axioms: `-axioms java.util.ArrayList`.
   - Interactive REPL: `:type <expr>` type-checks without executing or mutating state.
