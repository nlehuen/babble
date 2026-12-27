# BIP104: `-target wasm-js` Host Exports, Portable `std/` Codecs, and Pure-Babble Playground Core

| | |
|--|--|
| **BIP** | 104 |
| **Date** | 2026-12-27 |
| **Status** | Implemented (`BIP104-D1`–`BIP104-D6` settled; `BIP104-I1`–`BIP104-I4` implemented) |
| **Depends on** | Hybrid WasmGC + linear-memory host slabs ([bip089_wasm-hybrid-linear-memory-and-simd.md](bip089_wasm-hybrid-linear-memory-and-simd.md)), sealed interfaces and ergonomics ([bip099_sealed-interfaces-and-ergonomics.md](bip099_sealed-interfaces-and-ergonomics.md)), and Babble LSP over WasmGC ([bip086_babble-lsp-and-wasm.md](bip086_babble-lsp-and-wasm.md)) |
| **Amends** | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)) and stdlib ergonomics and dogfood lifting ([bip083_stdlib-ergonomics-and-dogfood-lifting.md](bip083_stdlib-ergonomics-and-dogfood-lifting.md)) |
| **Scope** | Complete `BIP025` §6.2 `-target wasm-js` top-level `export def` host wrappers (`string`, `string?`, `array of byte`, `(array of byte)?`, and `: void`, exposed ergonomically via `instance.babble.<fn>`), lift portable IEEE 802.3 `crc32` (`std/hash`), RFC 4648 §5 Base64URL (`std/text`), and `sealed interface` RFC 8259 JSON (`std/json`) into the standard library (deduplicating `babble-lsp`'s JSON parser), add AST-backed `babble/collectImports` to `babble-lsp` and structured JSON diagnostics to `babblebabble`, and migrate the browser playground's workspace state reducer, PKZIP/permalink codecs, console tail buffer, diagnostic tokenizer, and `--explain` Markdown parser from JavaScript into a dual-target pure-Babble `playground-core.wasm`. |
| **Compatibility** | Additive. Raw unboxed scalar Wasm exports (`WasmHostExports`) remain unchanged on both `wasm-bare` and `wasm-js`, preserving zero-JS Wasm-to-Wasm module linking (`raytracer.wasm`, `doom.wasm`). |

---

## 1. Motivation

1. **Asymmetric `-target wasm-js` FFI (`BIP025` §6.2 vs. §6.3):** `axiom wasm.<mod>.<name>` host *imports* already marshal `string`/`string?` (via `wasm:js-string` `externref`), `array of byte` (via `(ref null $I8Arr)` and `BIP089-D4` linear-memory slabs), and `: void`, whereas top-level `export def` host *exports* (`WasmHostExports`) were restricted to non-`void` primitive scalars—forcing Wasm entrypoints like `babble-lsp/wasm_main.ba` to bounce string arguments and results through stateful `getArg`/`setResult` host scratch slots.
2. **Missing portable `crc32`, Base64URL, and `std/json` in `std/`:** `BIP083` reserved `std/hash` for portable `crc32`, `std/text` had standard `encodeBase64`/`decodeBase64` without URL-safe unpadded Base64URL (`RFC 4648` §5), and `babble-lsp` carried a private 418-line RFC 8259 JSON parser (`babblelsp/json.ba`) that predated `BIP099` `sealed interface`s and could not be shared by other pure-Babble projects.
3. **6,074 LOC of untyped playground JavaScript ahead of `BIP094`:** Half of `examples/babblebabble`'s browser code (`playground.js`, `playground-io.js`, `lsp-client.js`, `playground-worker.js`) consisted of pure workspace VFS state transitions, regex `import("...")` scanning, PKZIP + CRC-32 encoding, `#example`/`#code`/`#ws` permalink manifests, rolling 256 KB console truncation, diagnostic `[E####]`/`file.ba:line:col` parsing, and `--explain` Markdown parsing—logic that had to be tested through mocked-DOM Node harnesses instead of fast multi-engine `std/test` suites.

---

## 2. Settled Design Decisions

### 2.1 `BIP104-D1`: `-target wasm-js` host export trampolines and `instance.babble` JS facade

- **Raw scalar exports preserved:** Any capture-free, non-optional, non-variadic top-level `export def` function of the entry module whose parameter and return types are non-half-float primitive scalars (`bool`, `byte`, `short`, `int`, `long`, `char`, `float`, `double`) continues to export `fi.directFuncIdx` directly under `<name>` on both `-target wasm-bare` and `-target wasm-js`.
- **Extended `-target wasm-js` export ABI:** On `-target wasm-js`, top-level `export def` functions (looked up via `HirModule.ownExportedFunctions()`) whose parameters are in `{primitive scalars (excluding float16/bfloat16), string, string?, array of byte, (array of byte)?}` and whose return type adds `: void` receive a generated Wasm export wrapper under `<name>`:
  - `string` / `string?` parameters take `externref`; non-nullable `string` checks `ref.is_null` and throws `$BabbleException` on `null` before calling `rt.fnFromExternStr`.
  - `array of byte` / `(array of byte)?` parameters take `(ref null $I8Arr)`; non-nullable `array of byte` rejects `null` and wraps non-null `$I8Arr` in `(struct.new $ByteArray ...)`.
  - `: void` drops `fi.directFuncIdx`'s dummy `$Any` return and emits zero Wasm results (`undefined` in JS).
  - `: string` / `: string?` converts `(ref null $String)` via `rt.fnToExternStr` to `externref` (`string | null` in JS).
  - `: array of byte` / `: (array of byte)?` extracts `(struct.get $ByteArray 0)` as `(ref null $I8Arr)` and automatically enables `WasmHostExports.exportByteArrayHostBridge` (`_babble_mem`, `_babble_io_alloc`, `_babble_io_free`, `_babble_bytes_copy_from_mem`, `_babble_bytes_copy_to_mem`).
- **Ergonomic `instance.babble` facade in `WasmJsGlueGen`:** Generated `.mjs` loaders embed `const HOST_EXPORTS = ...` and attach `instance.babble` in `instantiateBabble`, automatically staging JS `Uint8Array` arguments/results through `_babble_mem` in one bulk copy, coercing JS `boolean` ↔ `0 | 1` for `bool` parameters/returns, and formatting any uncaught `$BabbleException` / trap via `_buildBabbleError`.

### 2.2 `BIP104-D2`: Portable `std/hash.crc32`, `std/text` Base64URL, and `sealed interface` `std/json`

- **`std/hash`:** Adds IEEE 802.3 (`0xEDB8_8320`) streaming `Crc32` (`reset`, `updateByte`, `update`, `digest`) and one-shot `crc32(data, off = 0, len = -1): int` + `crc32Utf8(s: string): int`.
- **`std/text`:** Adds RFC 4648 §5 `encodeBase64Url(bytes: array of byte, pad: bool = false): string` and `nothrow` `decodeBase64Url(s: string): mut unique array? of byte` (accepting both unpadded and `=`-padded tokens).
- **`std/json`:** Lifts `babble-lsp`'s RFC 8259 JSON parser and serializer into `org/babblelang/std/json.ba` (`WASM_BARE`-clean), upgrading `JsonVal` to a `BIP099` `sealed interface` (`JNull`, `JBool`, `JInt`, `JFloat`, `JStr`, `JArr`, `JObj`, `JRaw`—all deeply immutable `const shared`, `Send & Sync`) so callers get exhaustive `match` alongside `nothrow` typed accessors. `babblelsp/json.ba` becomes a thin re-export facade over `std/json`.

### 2.3 `BIP104-D3`: Zero-axiom dual-target `playground-core.wasm` on the main thread

- Rather than emulating DOM, CodeMirror 6, IndexedDB, WebAudio, or `CompressionStream` inside WebAssembly—or routing every UI click asynchronously through a Web Worker—the playground compiles pure-Babble modules under `examples/babblebabble/src/main/babble/playground/` (`zip.ba`, `share.ba`, `console_explain.ba`, `workspace_state.ba`, `wasm_core.ba`) with `-target wasm-js -O2` to a compact main-thread `playground-core.wasm`.
- Because `wasm_core.ba` relies exclusively on `BIP104-D1` host exports and zero `axiom wasm.*` imports, the exact same modules run natively on the JVM and WasmGC under `babble -test` (`playground_core_test.ba`) while giving the browser synchronous `0 ms` state transitions and codec calls via `core.babble.*`.

### 2.4 `BIP104-D4`: AST-backed `babble/collectImports` in `babble-lsp`

- `babble-lsp` exposes a `babble/collectImports` JSON-RPC method that traverses parsed `FileAst` expressions across `ws.vfs` to collect transitive local `/workspace` imports, `system/*` facades, and `std/*` modules without regex false positives inside comments or multiline/raw string literals. `playground/share.ba` provides a comment- and raw-string-aware lexical scanner as an immediate synchronous fallback before `babble-lsp.wasm` finishes warming up.

### 2.5 `BIP104-D5`: Structured JSON diagnostics from `babblebabble-playground.wasm`

- `wasm_playground.ba` adds `axiom wasm.playground.writeDiagnosticsJson: fn io (json: string): void`, serializing `EvalResult.warnings` and `EvalResult.errors` (`code`, `severity`, `message`, `file`, `line`, `col`, `endLine`, `endCol`) via `std/json` alongside `writeWarning`/`writeError` while `babblebabble-batest-driver.mjs` stubs `writeDiagnosticsJson` as a no-op to preserve `BIP067` parity.

### 2.6 `BIP104-D6`: Strict-CSP thin JavaScript host shell boundary

- JavaScript retains only host-bound browser responsibilities: DOM element binding and patch rendering from `playground-core.wasm` JSON models, CodeMirror 6 view/extension integration (`lsp-client.js`), IndexedDB persistence, `CompressionStream('deflate-raw')` byte compression/decompression, `<a download>` / `canvas.toBlob` triggers, Worker lifecycle (`Terminate` on **Stop**), raytracer canvas pointer gestures, and Doom WebAudio / Pointer Lock / WAD I/O—under `default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'` with zero inline scripts/styles and zero `innerHTML`.

---

## 3. Implementation Phases

- **`BIP104-I1`:** `WasmHostExports`, `WasmProgramLinker`, `WasmCompiler`, and `WasmJsGlueGen` `-target wasm-js` export wrappers (`string`/`string?`/`array of byte`/`(array of byte)?`/`: void` + `instance.babble` JS/Uint8Array marshalling) and focused Wasm export tests.
- **`BIP104-I2`:** Portable `std/hash.crc32`, `std/text.{encodeBase64Url, decodeBase64Url}`, `sealed interface` `std/json`, `babblelsp/json.ba` deduplication, and `.batest.md` stdlib parity specs.
- **`BIP104-I3`:** `babble-lsp` `babble/collectImports` AST import graph RPC + `wasm_playground.ba` `writeDiagnosticsJson` structured diagnostic channel.
- **`BIP104-I4`:** Pure-Babble `playground/{zip,share,console_explain,workspace_state,wasm_core}.ba`, `playground_core_test.ba` (`std/test`), Maven `playground-core.wasm` build, thin JS shell refactor (`playground-io.js` & `playground.js`), and Node + headless Chrome strict-CSP verification.
