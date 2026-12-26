# BIP073: WebAssembly Intrinsics Review and Optimizations

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 073                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**          | 2026-12-20                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Status**        | Implemented (`BIP073-D1`–`BIP073-D12` decided and implemented; `BIP073-Q1`–`BIP073-Q7` settled; `BIP073-I1`–`BIP073-I5` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on**    | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), exact IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md)), standard library ([bip051_standard-library.md](bip051_standard-library.md)), bulk array & little-endian fusion ([bip064_zstd-profile-guided-hir-and-jvm-optimizations.md](bip064_zstd-profile-guided-hir-and-jvm-optimizations.md)), eleven-engine `.batest.md` matrix ([bip067_eleven-engine-batest-matrix.md](bip067_eleven-engine-batest-matrix.md)), `.wat` golden inspection ([bip071_observations-from-wasm-wat-golden-inspection.md](../03-in-progress/bip071_observations-from-wasm-wat-golden-inspection.md)) |
| **Scope**         | Full audit and optimization plan for Babble's WebAssembly 3.0 intrinsics and runtime helpers — inline scalar/bit/math/conversion lowering, bulk/little-endian and polymorphic array ops, string and numeric runtime ops, collections and hash indexing, `for`-loop and range dispatch, JS host-glue binary transfer, and link-time dead-runtime pruning — across `babble-backend-wasm` and `std/{text,io.wasm-js,sys.wasm-js,net.wasm-js}.ba`. No language or stdlib signature change.                                                                                                                                                                                                                |
| **Compatibility** | No source-level or observable behavioral change. Every optimization preserves exact IEEE-754, NaN/`-0.0`, overflow, Unicode, identity-hash, and exception-order parity across all eleven `BIP067` engines; affected `wat` goldens are re-blessed (`-Dbatest.updateIr=true`) in the phase that changes them.                                                                                                                                                                                                                                                                                                                                                                                           |

---

## 1. Summary

`BIP071` audited the WebAssembly emitted for user functions by inspecting every exact `wat` golden (`BIP071-I1`–`I4`, `BIP071-I6`, leaving `BIP071-P5`). This BIP audits the layer underneath user code: every intrinsic, runtime helper, collection primitive, stdlib overlay, and JS host bridge in `babble-backend-wasm` and `babble-core/src/main/resources/org/babblelang/std/`.

The audit read every intrinsic emitter and runtime generator in full (`42,576` LOC across `54` Java files in `babble-backend-wasm/src/main`, plus the `std/*.wasm-js.ba`, `std/math.ba`, and `std/text.ba` overlays). The intrinsics are sound — they pass the eleven-engine `BIP067` matrix, `examples/raytracer` produces byte-identical `scene.ppm`, and `babble-zstd` passes RFC 8878 roundtrips — but they contain large, concrete, avoidable costs:

1. **Algorithmic and allocation defects (§2, `BIP073-D1`–`BIP073-D3`):** primitive array structural ops (`arr_deep_equals`, `arr_deep_hash`, `arr_contains`, `arr_format`) and `ArrayCreate.FROM` box every primitive element through `fnArrayGetBoxed`; `for`-over-array only specializes `int` and `double` and re-checks the wrapper type inside the loop; LZ77 forward-overlapping self-copy (`babble-zstd`) runs a scalar loop with two bounds checks per byte instead of `array.fill` / doubling `array.copy`; `str_replaceStr`, `col_format`, and `arr_format` concatenate strings quadratically; `List`/`Set`/`Map` shift elements in scalar Wasm loops instead of WasmGC `array.copy`; `sortedset`/`sortedmap` scan linearly instead of binary searching; and `map_remove`/`set_remove` discard the entire hash index on every deletion.
2. **Type-dispatch, hashing, and parsing overhead (§3, `BIP073-D4`–`BIP073-D7`):** a single `map.get("key")` runs **17 `ref.test`s** just to compute the key's hash (including 9 separate array-wrapper tests because `ihash` lives on each leaf subtype instead of `$ArrayBase`) and **12+ more** in `fnJavaEquals` before checking `$String`; `parse_long` executes ~68 unrolled non-ASCII Unicode `Nd` script checks on every ASCII digit and allocates a stripped copy of every input string; `toLowerCase`/`toUpperCase`/`equalsIgnoreCase` cross the Wasm↔JS boundary on pure ASCII; statically typed `string == string` calls polymorphic `fnIeeeEq`; and `emitCallZeroArgMember` allocates an empty `$AnyArr` on every iterator step instead of reusing `gEmptyArgs`.
3. **Instruction-level WasmGC idioms and scalar intrinsics (§4, `BIP073-D8`–`BIP073-D9`):** `Math.round(double|float)` emits 32 instructions with 2 nested `if`s inline instead of a mathematically proven 11-instruction branchless `floor` + `trunc_sat` sequence; `Math.abs(int|long)` and `floatToIntBits`/`doubleToLongBits` branch instead of using `select`; `std/math.trunc` branches on `ceil`/`floor` instead of `f64.trunc`; `arr_check_bounds` and `str_charAt` use two signed comparisons instead of unsigned `i32.ge_u` (and `str_charAt` computes `array.len` twice and drops the first result); `range_contains_i` widens to `i64` where unsigned `i32.rem_u` is exact; and runtime generators emit `ref.test` + `ref.cast` pairs and nullable locals with loop-invariant `ref.as_non_null`.
4. **Host-boundary binary inflation and unconditional runtime footprint (§5, `BIP073-D10`–`BIP073-D12`):** `std/{io,sys,net}.wasm-js.ba` pass byte arrays across JS↔Wasm as hex-encoded UTF-16 strings (4× memory inflation + JS string concatenation + a second Babble byte-copy loop), and `WasmProgramLinker` unconditionally emits **203** runtime prelude functions (`201` on `wasm-bare`) plus **15** host imports (`wasm-js`) into every compiled `.wasm` module with zero link-time dead-function pruning.

Just as importantly, §6 documents **non-opportunities and soundness boundaries** — places where tempting optimizations would violate `BIP051` bit-exactness (`fdlibm`), `BIP025-D5` scalar type identity (`i31ref` vs. `byte`/`short`/`int`/`char` and `(ref null $Any)`), or WasmGC architectural limits (no unaligned multi-byte loads or SIMD on GC arrays).

### 1.1 Intrinsic Layer Inventory

```mermaid
flowchart TD
    User["User & Stdlib HIR"] --> Inline["Inline Emitters\nWasmCoreEmitter / WasmConvEmitter\nWasmFuncEmitter / WasmLoopEmitter\nWasmControlAndTypeEmitter"]
    User --> Array["Array & Bulk/LE Ops\nWasmArrayOpsGen (13 fns)\nWasmBulkArrayOpsGen (up to 8 lazy)"]
    User --> StrNum["String & Numeric Runtime\nWasmRuntimeGen (53 fns, 15 imports)\nWasmStringOpsGen (20 fns)\nWasmNumericRuntimeGen"]
    User --> Cols["Collections, Ranges & Tuples\nWasmCollectionOpsGen (46 fns)\nWasmHashIndexGen (9 fns)\nWasmRangeOpsGen (21 fns)\nWasmTupleOpsGen (11 fns)"]
    User --> Dyn["Dynamic Ops & Type Checks\nWasmRuntimeOpsGen (30 fns + lazy builtins)\nWasmValueRuntimeGen"]
    User --> Glue["JS Host Glue & Std Overlays\nWasmJsGlueGen\nstd/{io,sys,net,time,ffi/js}.wasm-js.ba"]
    Inline --> Linker["WasmProgramLinker & WasmCodeBuilder\n(203 unconditional runtime fns on wasm-js;\n201 on wasm-bare; no runtime DCE)"]
    Array --> Linker
    StrNum --> Linker
    Cols --> Linker
    Dyn --> Linker
    Glue --> Linker
```

|          Layer          |                                         Owning classes / overlays                                         | Emitted runtime functions (`wasm-js` / `wasm-bare`) |                           Primary workloads                           |
|-------------------------|-----------------------------------------------------------------------------------------------------------|-----------------------------------------------------|-----------------------------------------------------------------------|
| Scalar, bit, math, conv | `WasmCoreEmitter`, `WasmConvEmitter`, `WasmFuncEmitter`, `std/math.ba`                                    | Inline (0 prelude fns)                              | `examples/raytracer`, `std/internal/fdlibm_*.ba`, `babble-zstd`       |
| Bulk / LE & core arrays | `WasmArrayOpsGen`, `WasmBulkArrayOpsGen`, `WasmArrayTypeDescGen`, `WasmLoopEmitter`                       | 13 unconditional + up to 8 lazy                     | `babble-zstd` (LZ77/FSE/XXH64), `examples/raytracer`, `std/text.ba`   |
| Strings & text          | `WasmRuntimeGen`, `WasmStringOpsGen`, `std/text.ba`                                                       | 20 + 5 string core fns                              | `examples/babblebabble`, `std/text`, diagnostics, `std/io`            |
| Numeric parse/fmt/box   | `WasmNumericRuntimeGen`, `WasmValueRuntimeGen`, `WasmRuntimeOpsGen`, `WasmBitwiseOpsGen`                  | 48 core + 30 dyn/conv fns                           | `examples/babblebabble`, `std/text`, dynamic/boxed paths              |
| Collections & hash      | `WasmCollectionOpsGen`, `WasmListOpsGen`, `WasmMapSetOpsGen`, `WasmHashIndexGen`, `WasmCollectionEmitter` | 46 + 9 hash-index fns                               | `examples/babblebabble` (AST/env/maps/lists), `std/collections`       |
| Ranges & tuples         | `WasmRangeOpsGen`, `WasmTupleOpsGen`, `WasmLoopEmitter`                                                   | 21 + 11 fns                                         | `for` loops, `std/func`, pattern matching                             |
| Host glue & `wasm.*`    | `WasmJsGlueGen`, `WasmProgramLinker.declareUserWasmImports`, `WasmCallEmitter`, `std/*.wasm-js.ba`        | 15 fixed `wasm-js` imports + user `wasm.*` imports  | `std/io`, `std/sys`, `std/net`, `std/time`, `std/ffi/js`, AOT `.wasm` |

### 1.2 Non-Goals

- Changing Babble language semantics, standard library signatures, or error wording.
- Replacing bit-exact pure-Babble `std/math` (`fdlibm`) with non-deterministic JS `Math.*` imports (§6.1).
- Adding a Binaryen (`wasm-opt`) dependency to the default pipeline (`BIP071` §1.1): Babble's own emitter should produce clean WasmGC directly.
- Rewriting general user-code lowering already covered by `BIP071` (`BIP071-P5` remains in `BIP071`).

---

## 2. Tier 1 — Algorithmic and Allocation Defects on Hot Paths

### 2.1 `BIP073-D1` (decided, implemented): Unboxed Primitive Paths for Array Structural Ops, `ArrayCreate.FROM`, Varargs, and `for`-over-Array

**Observations.**

1. **Boxing every element in `arr_deep_equals`, `arr_deep_hash`, `arr_contains`, and `arr_format`** (`WasmArrayOpsGen.java` lines 893–1185):
   - `emitArrayDeepEquals` tests all 9 wrapper types on both arguments (`18` `ref.test`s), calls `fnArraySize` twice (up to `18` more `ref.test`s), and then loops calling `fnArrayGetBoxed` twice per element — each call running `fnArraySize` + `fnCheckBounds` + up to 9 `ref.test`s + **allocating a `$Box*` struct** — followed by polymorphic `rt.fnEquals`. Comparing two 10,000-element `array of int` values allocates **20,000 `$BoxInt` structs** and performs ~200,000 `ref.test`s.
   - `emitArrayDeepHash` and `emitArrayContains` do the exact same per-element `fnArrayGetBoxed` boxing loop.
   - `emitArrayOp(EQUALS)` (line 1606) routes through polymorphic `rt.fnEquals` instead of `fnArrayDeepEquals` when the receiver is already statically an array.
2. **Boxing element-by-element in `ArrayCreate.FROM` and `emitArrayFromList`** (`WasmArrayOpsGen.java` lines 1280–1533, 1721–1757):
   - Copying an `array of byte` with `(array of byte).from(src)` does not check `src ref.test $ByteArray` + `array.copy`; it calls `fnArrayGetBoxed` (allocating `$BoxByte`) and immediately unboxes it with `rt.fnUnboxByte` on every element.
   - `(array of int).from(0..<n)` materializes the range into a temporary `$List` (boxing every `int` into `$BoxInt`), then loops unboxing them back out.
   - `emitArrayFromList` (used for varargs) calls `fnListGet` + `fnArraySetBoxed` per element instead of reading the backing `$AnyArr` directly and storing into the known `backingType`.
3. **Incomplete and unhoisted `for`-over-array** (`WasmLoopEmitter.java` lines 401–512):
   - `emitForOverArray` calls polymorphic `fnArraySize` even when the iterable's element kind is statically known.
   - Fast paths exist only for `PrimitiveKind.INT` and `PrimitiveKind.DOUBLE`. Iterating over `array of byte`, `short`, `long`, `float`, `bool`, `char`, or reference arrays calls `fnArrayGetBoxed` on every iteration (9 `ref.test`s + bounds check + `$Box*` allocation).
   - Even for `INT` and `DOUBLE`, `emitArrayElementFastPath` emits `ref.test $IntArray` + `ref.cast` + `struct.get` **inside the loop body on every iteration** instead of hoisting the cast and backing-array load before the loop.

**Proposal (`BIP073-D1`).**

- Specialize `arr_deep_equals`, `arr_deep_hash`, and `arr_contains` per concrete array wrapper type (`$ByteArray`..`$RefArray`), reading unboxed elements directly from the backing `$I8Arr`..`$F64Arr` with zero `$Box*` allocation (preserving `Double.hashCode`/`Float.hashCode` canonical-NaN and `NaN == NaN` / `-0.0 != +0.0` semantics where `fnJavaEquals`/`fnJavaHash` require them).
- In `ArrayCreate.FROM`, add a same-wrapper-type `array.copy` fast path and a direct unboxed loop for `$IntRange`/`$LongRange` without an intermediate `$List`; in `emitArrayFromList`, read the list's backing `$AnyArr` directly and unbox once into `backingType`.
- In `WasmLoopEmitter.emitForOverArray`, support all 9 array wrapper types (`byte`, `short`, `int`, `long`, `float`, `double`, `bool`, `char`, `ref`), hoist the wrapper cast and backing-array fetch out of the loop, and use `array.len` directly when the element kind is statically known.

### 2.2 `BIP073-D2` (decided, implemented): Zero-Allocation and $O(\log)$ Bulk Operations for Overlapping Copy, String Replace/Repeat, and Formatting

**Observations.**

1. **LZ77 forward-overlapping self-copy slow path** (`WasmBulkArrayOpsGen.java` lines 252–329):
   - `ensureCopyHelper` uses WasmGC `array.copy` when `dst != src || dstOff <= srcOff || dstOff - srcOff >= len`. When `dst == src && dstOff > srcOff && dstOff - srcOff < len` (the exact pattern of RFC 8878 LZ77 repeat matches in `babble-zstd`, e.g., RLE `dist == 1` or short-period `dist == 2..8`), `array.copy` cannot be used directly because WasmGC `array.copy` has `memmove` semantics rather than forward-repeat semantics.
   - Today the fallback loop executes scalar `array.get` + `array.set` AND calls **`fnCheckBounds` twice per byte** even though `ensureCopyHelper` already validated both ranges upfront!
   - When `dist == 1`, forward-overlapping self-copy repeats one element `len` times: a single **`array.fill`** is exact.
   - When `dist > 1`, **doubling non-overlapping `array.copy`** copies `dist` bytes from `srcOff` to `dstOff`, then `min(span, remaining)` bytes from `srcOff` to `dstOff + copied` while doubling `span` (`dist`, `2*dist`, `4*dist`, ...): because `srcOff + span <= dstOff + copied`, source and destination never overlap, completing in $\lceil \log_2(\text{len}/\text{dist}) \rceil$ native `array.copy` instructions.
2. **Little-endian multi-byte ops ignore `op.inBounds()` and use 8 `i64` shifts** (`WasmBulkArrayOpsGen.java` lines 342–695):
   - `GET_U16_LE`, `GET_I32_LE`, `GET_I64_LE`, `SET_I16_LE`, `SET_I32_LE`, and `SET_I64_LE` always call a bounds-checking helper even when `-O2` `HirSccpBounds` (`BIP047`) already proved `op.inBounds()`.
   - `ensureGetI64LE` (lines 489–500) performs 8 separate `i64.extend_i32_u`, 7 `i64.shl`, and 7 `i64.or` operations instead of assembling two 32-bit `i32` words (`lo`, `hi`) and combining them once into `i64` (reducing 64-bit register pressure and instruction count).
3. **Quadratic `str_replaceStr`, $O(n)$ `str_repeat`, and allocating no-op string ops** (`WasmStringOpsGen.java` lines 224–259, 716–962, 1104–1160; `WasmRuntimeGen.java` lines 1174–1245):
   - `emitReplaceStr` calls `fnSubstring` + two `fnStrConcat`s per match (and per character when `target` is `""`), making multi-match replacement $O(k \cdot n)$ / $O(n^2)$ in both time and allocations, and allocates a full copy even when `target` is absent.
   - `emitRepeat` does not fast-return `G_EMPTY_STR` (`count == 0 || len == 0`) or `s` (`count == 1`), copies 1-char strings (`" ".repeat(indent)`) in a loop instead of one `array.fill`, and copies multi-char strings `count` times instead of doubling `array.copy`.
   - `emitSubstring` allocates a new `$CharArr` + `$String` even when `start == 0 && end == len` (should return `s`) or `start == end` (should return `G_EMPTY_STR`); fixing `str_substring` also fixes `str_trim` and `str_stripWs` on already-trimmed inputs.
   - `emitReplaceChar` allocates a copy even when `oldCh == newCh` or `oldCh` does not occur.
   - `WasmRuntimeGen.emitStrStrip` (called on every `parse_long`, `conv_float`, and `conv_double`) always allocates a copy even when nothing is stripped.
4. **Quadratic formatting loops** (`WasmCollectionOpsGen.java` lines 895–1039; `WasmArrayOpsGen.java` lines 1007–1155; `WasmTupleOpsGen.java`):
   - `col_format`, `arr_format`, and `tuple_format` accumulate `out = fnStrConcat(out, ...)` inside element loops, making `toString()` on an $n$-element collection or array $O(n^2)$.
5. **Scalar copy loops in `std/text.ba` and `std/{io,sys,net}.wasm-js.ba`**:
   - `StringBuilder.ensure` (`std/text.ba` lines 20–25) copies `this.buf` in a `while` loop (`-O2` can fuse simple cases, `-O0`/`-O1` cannot, and `StringBuilder.append` copies char-by-char via `s.charAt(i)` at lines 50–53).
   - `JsFs.readBytes`, `JsStdWriter.write` (`std/io.wasm-js.ba` lines 87–93, 184–189), `secureRandomBytes` (`std/sys.wasm-js.ba` lines 114–119), and `decodeHexCopy` (`std/net.wasm-js.ba` lines 27–32) allocate a second `array of byte` and copy byte-by-byte in a `while` loop after `text.decodeHex`.

**Proposal (`BIP073-D2`).**

- Upgrade `WasmBulkArrayOpsGen.ensureCopyHelper`'s forward-overlap path to `array.fill` (`dist == 1`) and doubling non-overlapping `array.copy` (`dist > 1`), with zero per-element bounds checks. Honor `op.inBounds()` on LE ops (`BIP073-Q2`) and assemble `GET_I64_LE` from two `i32` lanes.
- Rewrite `str_replaceStr` as a 2-pass exact-length `array.new_default` + `array.copy` with an immediate return of `s` when no match exists; upgrade `str_repeat` to fast-return `G_EMPTY_STR`/`s`, `array.fill` for `len == 1`, and doubling `array.copy` for `len > 1`; add no-op/empty fast returns to `str_substring`, `str_replaceChar`, and `str_strip`.
- Replace quadratic `fnStrConcat` loops in `col_format`, `arr_format`, and `tuple_format` with a 2-pass exact-length `$CharArr` assembly (format parts into a `$AnyArr` of `$String`, sum lengths, allocate one `$CharArr`, and `array.copy` each part).

### 2.3 `BIP073-D3` (decided, implemented): `array.copy` / `array.fill`, Binary Search, and Direct Backing Scans in Collections

**Observations.**

1. **Scalar shift loops where WasmGC `array.copy` is exact** (`WasmMapSetOpsGen.java` lines 178–200, 234–255, 532–564, 679–710; `WasmListOpsGen.java` lines 196–218, 347–368):
   - `set_add`, `set_remove`, `map_put`, `map_remove`, `list_addAt`, and `list_removeAt` all shift `$AnyArr` elements one slot at a time in a Wasm loop — even though `emitShiftHashesLeft` in the same file (`WasmMapSetOpsGen.java` line 988) already uses `array.copy`! Per the WasmGC specification, `array.copy` handles overlapping same-array copies in both directions cleanly.
2. **Retained GC references on `clear` and element-by-element bulk builders** (`WasmListOpsGen.java`, `WasmMapSetOpsGen.java`, `WasmCollectionEmitter.java`):
   - `list_clear`, `set_clear`, and `map_clear` reset `size = 0` without clearing backing `$AnyArr` slots (`array.fill` with `ref.null $Any`), retaining dead references until overwritten.
   - `list_clear` on a `subList` (lines 465–493) calls `fnListRemoveAt(offset)` in a loop, causing $O(k \cdot n)$ quadratic shifting instead of one `array.copy` + `array.fill null`.
   - `list_slice` (lines 538–579), `list_snapshot` (lines 589–629), `list_addAll` (lines 632–991), `map_values` (lines 780–809), and `map_entrySet` (lines 810–847) push elements one by one via `fnListAdd`/`fnSetAdd`; `map_entrySet` even hashes and deduplicates entries that are guaranteed distinct by the map's invariant!
   - `map(capacity: n)` and `set(capacity: n)` (`WasmCollectionEmitter.java` lines 140–142, 175–177) validate `n >= 0` and then discard `n`, always allocating initial capacity `4`.
3. **Linear $O(n)$ `sortedset`/`sortedmap`, index wipe on `remove`, and double-lookup `map == map`**:
   - `WasmHashIndexGen` (lines 441–466) and `WasmMapSetOpsGen` (lines 100–136, 416–462) find keys and insertion positions in `sortedset`/`sortedmap` via linear scan instead of $O(\log n)$ binary search.
   - `map_remove` and `set_remove` discard the entire hash index (`index = null`), turning alternating `remove` + `get`/`contains` workloads into $O(k \cdot n)$ rebuilds (`BIP073-Q6`).
   - `list_indexOf`, `list_lastIndexOf` (`WasmListOpsGen.java` lines 374–436), `col_equals`, and `col_hashCode` (`WasmCollectionOpsGen.java` lines 481–490, 675–680) call `fnListGet` (bounds check + subList dispatch) on every element instead of computing `(baseArr, offset)` once before the loop.
   - `col_equals` for `$Map == $Map` (`WasmCollectionOpsGen.java` lines 613–631) calls `fnMapContainsKey(b, k)` **and then** `fnMapGet(b, k)` — two full hash lookups per key instead of one `fnMapFind` returning the slot index (`< 0` if absent).

**Proposal (`BIP073-D3`).**

- Replace all 6 scalar `$AnyArr` shift loops with `array.copy`, clear vacated slots with `array.fill null`, and fix `subList.clear()` to a single shift + fill.
- Use direct `array.copy` / pre-sized allocation for `list_slice`, `list_snapshot`, `list_addAll` (from `$List`/`$Set`/`$Tuple`/`$RefArray`), `map_values`, and `map_entrySet` (skipping re-hashing/deduplication on `map_entrySet`, whose stored hashes are filled by the first lookup, so iteration never hashes a value), and pass `capacity` through to `set_new`/`map_new`.
- Switch `sortedset`/`sortedmap` lookup and insertion search to binary search, maintain the hash index across `remove` (`BIP073-Q6`), hoist `(arr, offset)` out of `list_indexOf`/`list_lastIndexOf`/`col_equals`/`col_hashCode`, and replace `fnMapContainsKey` + `fnMapGet` in `col_equals` with a single `fnMapFind`.

---

## 3. Tier 2 — Type-Dispatch, Hashing, String, and Numeric Parsing Overhead

### 3.1 `BIP073-D4` (decided, implemented): Fast-Path Hashing, Equality, and Static `string` Specialization

**Observations.**

1. **31+ type checks on a single `map.get("key")`** (`WasmTypeSystem.java` lines 336–352, 775–788; `WasmHashIndexGen.java` lines 151–159; `WasmValueRuntimeGen.java` lines 27–60, 371–445):
   - `$ArrayBase` holds only field 0 (`typeDesc`); field 2 (`ihash`) is duplicated on all 9 leaf array subtypes (`$ByteArray`..`$RefArray`). Consequently `hidx_key_hash` runs **10 `ref.test`s** (`$IdObject` + all 9 array wrappers) before calling `fnJavaHash`, which runs **5 more `ref.test`s** before calling `fnHashCode`, which tests `null` and finally `$String` — **17 `ref.test`s just to hash a string key**.
   - On bucket comparison, `fnJavaEquals` does **not** check `ref.eq` first: it calls `fnNumRank` (6 `ref.test`s) + `ref.test $ArrayBase`, then falls into `fnEquals` (which checks `ref.eq` and calls `fnNumRank` a **second** time — 6 more `ref.test`s) before finally reaching `$String`.
2. **Unused cached string hash in `str_eq` and unspecialized static `string` operators**:
   - `$String` caches `(hash, hasHash)` on fields 1 and 2, yet `WasmRuntimeGen.emitStrEq` (lines 994–1038) never rejects mismatches in $O(1)$ via `hasHash_a & hasHash_b & (hash_a != hash_b)` before scanning characters.
   - `WasmFuncEmitter.emitComparison` (lines 1428–1449) has no fast path for `b.left().meta().stringType() && b.right().meta().stringType()`: `s1 == s2` calls polymorphic `fnIeeeEq` (12+ `ref.test`s), and `s1 < s2` pushes two string-literal diagnostics and calls `fnIeeeRel` instead of `fnStrCmp`.
   - `WasmCoreEmitter` (line 725) emits `s.equals(other)` via polymorphic `rt.fnEquals` instead of a `$String` fast check (or direct `fnStrEq` when `other` is statically `string`).
   - `WasmFuncEmitter.emitBinary` (lines 1159–1167) lowers `string + x` as `emitBoxed(x); call $format; call $str_concat` even when `x` is statically `string` (no `fnFormat` needed), `int`/`long` (call `fnIntToStr`/`fnLongToStr` directly without boxing), or `char` (direct 1-char append without boxing + allocating a 1-char string).
3. **Sequential `kind` tests without early return and double array dispatch**:
   - `WasmArrayOpsGen.emitCheckRefStore` (lines 465–618) checks `kind == 1|6`, `2`, `3`, `4`, `5` sequentially without `else if` / `br_table` / `return`, so a string store into `array of string` (`kind == 2`) still tests `kind == 3`, `4`, `5`, and `emitCheckCoreJavaRefStore`.
   - `arr_get_boxed` and `arr_set_boxed` (`WasmArrayOpsGen.java` lines 648–891) call `fnArraySize` (up to 9 `ref.test`s), then run the same 9 `ref.test`s a second time to dispatch the element read/write.

**Proposal (`BIP073-D4`).**

- Promote `ihash` from field 2 of each array wrapper subtype to field 1 of `$ArrayBase` (`WasmTypeSystem`), collapsing 9 array `ref.test`s in `hidx_key_hash` to one `ref.test $ArrayBase`.
- Order hot key types (`$String`, `$BoxInt`, `$IdObject`, `$ArrayBase`) first in `hidx_key_hash`, `fnJavaHash`, `fnHashCode`, and `fnJavaEquals`; check `ref.eq` first in `fnJavaEquals` and `str_cmp`; add the cached-hash fast-reject check to `str_eq`.
- Specialize static `string ==`/`!=`/`<`/`<=`/`>`/`>=` to direct `fnStrEq`/`fnStrCmp`, `s.equals(other)` to `$String`-first dispatch, and `string + string/int/long/char` to skip `fnFormat` and boxing.
- Dispatch `arr_check_ref_store` via `br_table` with immediate returns, and fold the bounds check inside each wrapper arm of `arr_get_boxed`/`arr_set_boxed` (removing the upfront `fnArraySize` call).

### 3.2 `BIP073-D5` (decided, implemented): ASCII Fast Paths for `parse_long`, Case Folding, `equalsIgnoreCase`, and Whitespace

**Observations.**

1. **`parse_long` executes ~68 Unicode checks per ASCII digit** (`WasmNumericRuntimeGen.java` lines 323–468):
   - `emitParseLong` first calls `fnStrStrip` (allocating a stripped copy of every parsed string).
   - Inside the per-character digit loop, it unrolls the entire `NON_ASCII_DECIMAL_ZEROS` table (~65–70 Unicode `Nd` script blocks) inline, checking `d > 9` separately before each script block — **~68 redundant branches per ASCII digit**.
2. **Unnecessary JS crossings for ASCII case-folding and `equalsIgnoreCase`** (`WasmStringOpsGen.java` lines 964–1052; `WasmJsGlueGen.java`):
   - On `WASM_JS`, every `toLowerCase()`, `toUpperCase()`, and `equalsIgnoreCase()` converts `$String` to a JS `externref` (`fnToExternStr`), calls into JS (`impToLowerCase`/`impToUpperCase`/`impEqualsIgnoreCase`, where `equalsIgnoreCase` allocates `Array.from(a)` and `Array.from(b)`), and converts back (`fnFromExternStr`).
   - On `WASM_BARE`, `str_equalsIgnoreCase` allocates two full lowercased copies via `fnToLower` instead of comparing code units directly.
3. **Whitespace, substring search, split, and duplicate `str_cmp`** (`WasmStringOpsGen.java`, `WasmRuntimeGen.java`):
   - `emitIsJavaWhitespace` evaluates all 8 Unicode whitespace conditions on every ASCII character instead of short-circuiting `ch <= 0x20` and `ch < 0x1680`.
   - `str_indexOfStr` and `str_lastIndexOfStr` do not hoist `first = needle[0]` for a tight single-character skip scan before checking the remaining characters.
   - `str_split` runs `fnIndexOfStr` twice per delimiter even for the overwhelmingly common 1-character delimiter (`"\n"`, `","`, `" "`).
   - `WasmRuntimeGen.emitStrCmp` and `WasmStringOpsGen.emitCompareTo` emit two identical copies of the same function.

**Proposal (`BIP073-D5`).**

- Trim leading/trailing whitespace in `parse_long` via index bounds (zero allocation) and guard all non-ASCII `Nd` script checks behind a single `if (ch >= 0x80)` (or an outlined cold helper `parse_unicode_digit`).
- Add an in-Wasm ASCII fast path (`ch < 0x80`) to `toLowerCase`, `toUpperCase`, and `equalsIgnoreCase` (returning `s` without allocating when no ASCII character changes case, comparing zero-allocation for `equalsIgnoreCase`, and falling back to the JS import on `WASM_JS` only if any code unit `>= 0x80` is encountered; `BIP073-Q5`).
- Short-circuit `emitIsJavaWhitespace` on `ch < 0x80`, hoist `needle[0]` in `indexOfStr`/`lastIndexOfStr`, add a 1-char delimiter fast path in `str_split`, and deduplicate `str_cmp`/`str_compareTo`.

### 3.3 `BIP073-D6` (decided, implemented): Single-Allocation 32-Bit `int_to_str`, Single-Pass Numeric Dispatch, and Small-Scalar Caching

**Observations.**

1. **`int_to_str` widens to `i64` and allocates two `$CharArr`s** (`WasmNumericRuntimeGen.java` lines 27–114):
   - Every `int_to_str` / `long_to_str` allocates a 24-char scratch `$CharArr`, fills digits backwards, allocates a second exact-size `$CharArr`, and `array.copy`s between them.
   - `int_to_str` converts `i32` to `i64` and executes both `i64.rem_u` and `i64.div_u` per digit instead of 32-bit `i32` division + `rem = n - q * 10`.
2. **Redundant `fnNumRank` + `fnNumAsLong`/`fnNumAsDouble` calls** (`WasmNumericRuntimeGen.java` lines 985–1002; `WasmValueRuntimeGen.java` lines 611–634; `WasmRuntimeOpsGen.java`):
   - `emitIeeeRelOp` and `emitCompare` call `fnNumAsLong(a)` and `fnNumAsLong(b)` **four times** instead of caching them in two locals.
   - `emitUnboxFloat`, `emitUnboxDouble`, `emitWidenNumeric`, `emitIeeeEquals`, `emitIeeeRelOp`, `emitTruth`, `emitDynBinary`, and `emitConv*` call `fnNumRank(v)` (up to 6 `ref.test`s) and immediately call `fnNumAsLong(v)` / `fnNumAsDouble(v)` (another up to 6 `ref.test`s on the same value).
3. **Un-cached small primitive boxes** (`WasmNumericRuntimeGen.java` lines 472–494):
   - `box_bool` returns cached `G_TRUE`/`G_FALSE`, whereas `box_byte`, `box_char`, `box_short`, and `box_int` allocate a new GC struct on every call.

**Proposal (`BIP073-D6`).**

- Compute the exact decimal length of `int` (in 32-bit `i32`, using at most 3–4 threshold comparisons) and `long` upfront, allocate one exact-size `$CharArr`, and fill backwards using `q = n / 10; rem = n - q * 10` (avoiding a second division instruction and a second allocation).
- Cache `fnNumAsLong` results in locals in `emitIeeeRelOp`/`emitCompare` and dispatch directly on the already-known `rank` (or extract `(rank, value)` in one pass) across numeric runtime helpers.
- Evaluate small-box singleton tables (`byte` 256 entries, ASCII `char` 128 entries, small `int` `[-128, 127]`) versus `i31ref` for `int` (`BIP073-Q1`, §6.3).

### 3.4 `BIP073-D7` (decided, implemented): Zero-Allocation Iterator Loops, Inline `is <builtin>`, and Unboxed `as <primitive>`

**Observations.**

1. **Per-step empty-array allocation in iterator calls** (`WasmLoopEmitter.java` line 706; `WasmListOpsGen.java` line 830):
   - `emitCallZeroArgMember` (`it.hasNext()`, `it.next()`, `src.iterator()`) and `WasmListOpsGen.emitCollectionAddAll` emit `array.new_fixed $AnyArr 0` on every call instead of `global.get $G_EMPTY_ARGS`.
2. **Per-iteration iterator-type dispatch** (`WasmLoopEmitter.java` lines 514–639):
   - `emitForOverIterator` tests `ref.test $CollectionIter` and `ref.test $RangeIter` inside the loop on every `hasNext()` AND every `next()`, mutating `$CollectionIter.pos` via `struct.set` on every step. Hoisting the type dispatch outside the loop lets `$CollectionIter` run as a tight indexed `$AnyArr` loop and `$RangeIter` as an unboxed counter loop.
3. **Call-based `is <builtin>`, redundant `fn` tests, and box-then-unbox `as <primitive>`** (`WasmControlAndTypeEmitter.java` lines 61–68, 92–101, 303–311, 497–554; `WasmRuntimeOpsGen.java` lines 1389–1493):
   - `x is string`, `x is int`, `x is list`, `x is map`, `x is tuple` emit `i32.const <bid>; call $is_builtin` (a function call + linear chain of up to 19 `if`s) instead of a single inline `ref.test $String` / `ref.test $BoxInt` (which `emitDescCheck` already emits for `java.lang.String` at line 160).
   - `case "fn"` (lines 93–100) emits `ref.test $FnBase | ref.test $ClassVal | ref.test $OverloadSet`, even though both `$ClassVal` and `$OverloadSet` are subtypes of `$FnBase` (`WasmTypeSystem.java` lines 394, 528).
   - `emitAsExpr` for `x as int` (lines 500–553) runs `fnNumRank` (6 `ref.test`s) → `fnNumRank` again → `fnWidenNumeric` (`fnNumRank` a third time + allocates a new `$BoxInt`) → `fnUnboxInt` (immediately discarding the fresh `$BoxInt`!).
   - `emitIsBuiltin` tests 19 sequential `if (kind == N)` branches instead of `br_table`.

**Proposal (`BIP073-D7`).**

- Replace `array.new_fixed $AnyArr 0` with `global.get $G_EMPTY_ARGS` in `emitCallZeroArgMember` and `WasmListOpsGen.emitCollectionAddAll`.
- Specialize `emitForOverIterator` once before the loop for `$CollectionIter` and `$RangeIter`.
- Emit inline `ref.test` for statically known builtin `is` checks (and `br_table` inside `fnIsBuiltin` for dynamic cases), drop the two redundant `ref.test`s in `case "fn"`, and emit direct check-and-unbox without intermediate `fnWidenNumeric` allocation when `as <primitive>` feeds a primitive stack kind.

---

## 4. Tier 3 — Instruction-Level WasmGC Idioms and Scalar Intrinsics

### 4.1 `BIP073-D8` (decided, implemented): Branchless Scalar, Math, Range, and Conversion Intrinsics

**Observations.**

1. **Bloated 2-branch `Math.round(double|float)`** (`WasmCoreEmitter.java` lines 1273–1336):
   - Emits 32 instructions with 2 nested `if`/`else` blocks inline at every `Math.round` site (testing `x == 0.49999999999999994`, then `|x| >= 2^52 || isNaN`, then `floor(x + 0.5)`).
   - **Mathematical proof (by Sterbenz's Lemma):** for every IEEE-754 `f64` (and identically `f32`), let $f = \operatorname{floor}(x)$. Then $\operatorname{trunc\_sat\_s}(f) + \mathbf{1}[x - f \ge 0.5]$ equals `java.lang.Math.round(x)` bit-for-bit across all $2^{64}$ `double` and $2^{32}$ `float` bit patterns:
     - $x \in \{\text{NaN}, +\infty, -\infty\}$: $f = x$, $x - f = \text{NaN}$, $(\text{NaN} \ge 0.5) = 0$, result $= \operatorname{trunc\_sat\_s}(x) \in \{0, \text{MAX}, \text{MIN}\}$.
     - $|x| \ge 2^{52}$ ($2^{23}$ for `f32`): $x$ is already an exact integer, $f = x$, $x - f = +0.0 < 0.5$, result $= \operatorname{trunc\_sat\_s}(x)$ (never overflows `Long.MAX_VALUE`).
     - $0 \le x < 2^{52}$: if $f = 0$, $x - 0 = x$ is exact (including $0.49999999999999994 < 0.5$); if $f \ge 1$, $f \le x < f + 1 \le 2f$, so $x - f$ is exact by Sterbenz's Lemma.
     - $-2^{52} < x < 0$: if $f \le -2$, $|f|/2 \le |x| \le |f|$, so $x - f$ is exact by Sterbenz's Lemma; if $f = -1$ and $-1 \le x \le -0.5$, $0.5 \le |x| \le 1$, so $x - (-1)$ is exact by Sterbenz's Lemma (giving $0.5$ at $-0.5$ and $< 0.5$ below $-0.5$); if $-0.5 < x < 0$, the exact sum $1 + x > 0.5$ and IEEE-754 rounding is monotonic with $0.5$ representable, so $\operatorname{fl}(1 + x) \ge 0.5$ always, giving $-1 + 1 = 0$.

```wat
;; Before (WasmCoreEmitter.emitMathRound, double -> long): 32 instructions, 2 nested ifs
local.tee $x
f64.const 0.49999999999999994
f64.eq
if (result i64)
  i64.const 0
else
  local.get $x
  f64.abs
  f64.const 4503599627370496.0
  f64.ge
  local.get $x
  local.get $x
  f64.ne
  i32.or
  if (result i64)
    local.get $x
    i64.trunc_sat_f64_s
  else
    local.get $x
    f64.const 0.5
    f64.add
    f64.floor
    i64.trunc_sat_f64_s
  end
end

;; After: 11 instructions (10 for f32), 0 branches, bit-exact on all IEEE-754 inputs
local.tee $x
f64.floor
local.tee $f
i64.trunc_sat_f64_s
local.get $x
local.get $f
f64.sub
f64.const 0.5
f64.ge
i64.extend_i32_u
i64.add
```

2. **Branching `Math.abs(int|long)`, `floatToIntBits`/`doubleToLongBits`, and `floor_div`/`floor_mod`** (`WasmCoreEmitter.java` lines 1019–1033, 1076–1090, 1201–1237; `WasmRuntimeOpsGen.java` lines 538–662):
   - `emitAbs` for `int`/`long` emits `if (t < 0) 0 - t else t` instead of branchless `select` (`(0 - t), t, (t < 0)`), whereas `emitMinMax` right below it (lines 1257–1265) already uses `select`.
   - `floatToIntBits` and `doubleToLongBits` emit `if (x != x)` instead of branchless `select` (already used in `WasmValueRuntimeGen.emitJavaHash` lines 383–390).
   - `floor_div_i`/`floor_mod_i`/`floor_div_l`/`floor_mod_l` branch on the sign-adjustment step instead of using `select`.
3. **Missing `f64.trunc` intrinsic** (`std/math.ba` lines 77–79; `WasmInstr.java`):
   - `std/math.trunc(x)` branches via `if x < 0.0 then ceil(x) else floor(x)` even though WebAssembly has single-instruction `f64.trunc` (`0x9d`) and `f32.trunc` (`0x8f`) (`BIP073-Q7`).
4. **Unnecessary `i64` widening in `range_contains_i` and `f64` promotion in `WasmConvEmitter`**:
   - `WasmRangeOpsGen.emitRangeContainsInt` (lines 574–583) widens `x`, `s`, and `step` to `i64` to compute `(x - s) % step == 0`. Because `x < s` was already rejected at line 545 and `step > 0`, `x - s` is exact as an unsigned 32-bit integer in $[0, 2^{32}-1]$, so `i32.rem_u(i32.sub(x, s), step) == 0` is bit-exact in 32-bit `i32` (matching `emitRangeContainsLong`'s `i64.rem_u` at line 626).
   - `WasmConvEmitter.emitFloatOpenRangeCheck` / `emitFloatHalfOpenRangeCheck` (lines 155–195) promote `f32` to `f64` to compare against bounds (`-129..128`, `-32769..32768`, `-2^31..2^31`, `-2^63..2^63`) that are all exact in `f32` (note `-2147483649.0` rounds in `f32`, so `f32` int check uses half-open `>= -2147483648.0f && < 2147483648.0f`, which is exact because the largest `f32` below `-2^31` is `-2147483904.0f`).

**Proposal (`BIP073-D8`).**

- Switch `emitMathRound` to the branchless 11/10-instruction `floor` + `trunc_sat` sequence, `emitAbs`/`floatToIntBits`/`doubleToLongBits`/`floor_div_*`/`floor_mod_*` to `select`, `emitRangeContainsInt` to 32-bit `i32.rem_u`, `WasmConvEmitter` `f32` checks to native `f32` comparisons, and lower `std/math.trunc` to `f64.trunc` (`BIP073-Q7`).

### 4.2 `BIP073-D9` (decided, implemented): Unsigned Bounds Checks, `str_charAt` Fix, `br_on_cast`, and Non-Null Locals

**Observations.**

1. **Signed two-branch bounds checks & `str_charAt` dead `array.len`** (`WasmArrayOpsGen.java` lines 330–351; `WasmStringOpsGen.java` lines 212–222):
   - `arr_check_bounds` checks `(idx < 0) | (idx >= len)` instead of single unsigned `i32.ge_u(idx, len)` (valid because `len >= 0` for every WasmGC array).
   - `str_charAt` computes `array.len` **twice**, leaves the first copy on the stack across the bounds check, and `drop`s it at line 221, while also using two signed comparisons instead of `i32.ge_u`.
2. **Repeated `ref.test` + `ref.cast` and nullable locals inside loops**:
   - Runtime generators routinely emit `local.get $x; ref.test $T; if; local.get $x; ref.cast $T; ...` instead of `br_on_cast` (`WasmInstr.BrOnCast` already exists), forcing engines to verify or re-cast the reference twice.
   - Locals such as `dst`, `arr`, and `ca` in `WasmRuntimeGen`, `WasmStringOpsGen`, `WasmListOpsGen`, `WasmMapSetOpsGen`, and `WasmTupleOpsGen` are declared `(ref null $T)` and re-checked with `ref.as_non_null` inside loops.
   - `WasmCodeBuilder.localRefTypeOnTop()` (lines 169–184) tracks `LOCAL_GET`, `STRUCT_GET`, and `CALL`, but not `GLOBAL_GET`, `STRUCT_NEW*`, `ARRAY_NEW*`, or `LOCAL_TEE`, leaving redundant casts/null-checks after non-null allocations and globals (e.g., `global.get $TD_byte; ref.as_non_null` in `compiler/array_idioms_and_le_fusion.batest.md`).

**Proposal (`BIP073-D9`).**

- Switch `arr_check_bounds` and `str_charAt` to unsigned `i32.ge_u` and remove `str_charAt`'s duplicate `array.len` + `drop`.
- Convert hot runtime helper locals to non-null `(ref $T)` where assigned before use (or hoist `ref.as_non_null` before loops), adopt `br_on_cast` in hot polymorphic dispatchers (`hidx_key_hash`, `fnJavaEquals`, `arr_get_boxed`), and extend `WasmCodeBuilder.localRefTypeOnTop()` to `GLOBAL_GET`, `STRUCT_NEW*`, `ARRAY_NEW*`, and `LOCAL_TEE`.

---

## 5. Tier 4 — JS Host-Glue Binary Bridge and Dead Runtime Pruning

### 5.1 `BIP073-D10` (decided, implemented): Direct Binary Transfer Across `wasm.*` Host Imports

**Observations.**

- `WasmProgramLinker.declareUserWasmImports` (lines 280–324) and `WasmCallEmitter.emitWasmHostImportCall` (lines 1351–1417) only map scalar primitives and strings (`externref` via `fnToExternStr`/`fnFromExternStr`).
- Consequently `std/io.wasm-js.ba` (`fs_read_hex`, `fs_write_hex`), `std/sys.wasm-js.ba` (`secure_random_hex`), and `std/net.wasm-js.ba` (`http_request`) serialize every binary payload as a hex string:
  - On read (`WasmJsGlueGen.java` lines 281–291, 420–430, 446–460), JS builds the hex string via `s += u8[i].toString(16).padStart(2, "0")` in a loop, Wasm copies it into a UTF-16 `$CharArr` (2× chars = **4× bytes**), `text.decodeHex` parses it into an `array of byte`, and the overlay copies it into a second `array of byte` in a Babble `while` loop.
  - On write, Babble hex-encodes to `$CharArr` (4× bytes), `fnToExternStr` copies to a JS string, and JS parses hex back to `Uint8Array`.

**Proposal (`BIP073-D10`).**

- Extend `axiom wasm.<mod>.<name>` signatures to support `array of byte` parameters and returns directly across `wasm-js` host imports, retiring the `*_hex` wire format in `std/{io,sys,net}.wasm-js.ba` and `WasmJsGlueGen` (`BIP073-Q3` settles the transfer mechanism: exported bulk byte-copy helper preserving `BIP025-D8` zero linear memory vs. sharing `BIP072-D3`'s opt-in linear-memory transfer buffer).
- As an immediate zero-ABI interim fix, replace JS `s += u8[i].toString(16).padStart(2, "0")` with `Buffer.from(u8).toString("hex")` (and eliminate the redundant byte-by-byte copy loops in `std/{io,sys,net}.wasm-js.ba`).

### 5.2 `BIP073-D11` (decided, implemented): Link-Time Pruning of Unreachable Runtime Functions and Host Imports

**Observations.**

- `WasmProgramLinker`'s constructor (lines 247–276) unconditionally constructs all 8 runtime generators, emitting **203** runtime prelude functions on `wasm-js` (**201** on `wasm-bare`) plus **15** host imports (`wasm-js`) into every compiled `.wasm` module:
  - `WasmRuntimeGen`: 53 functions (`wasm-js`) / 51 (`wasm-bare`) + 15 imports (`wasm-js`)
  - `WasmCollectionOpsGen`: 46 functions
  - `WasmRuntimeOpsGen`: 30 unconditional functions (+ lazy `builtin_*`)
  - `WasmRangeOpsGen`: 21 functions
  - `WasmStringOpsGen`: 20 functions
  - `WasmArrayOpsGen`: 13 functions
  - `WasmTupleOpsGen`: 11 functions
  - `WasmHashIndexGen`: 9 functions
- `WasmModule` prunes unused locals (`pruneUnusedLocals`, `BIP071-D7`) but performs **no dead-function or dead-import pruning**. Even a minimal arithmetic module (`export def add = fn (a: int, b: int): int -> (a + b)`) ships the entire collections, hash-index, range, string-methods, tuple, and dynamic-operator runtime, increasing `.wasm` download size, V8 compile time, and worker instantiation cost (`BIP072-D1`).

**Proposal (`BIP073-D11`).**

- Add a closed-world post-link reachability pass in `WasmProgramLinker` / `WasmModule`: starting from `_start`, all exports, and referenced `ref.func` entries, trace all reachable `call`, `return_call`, `ref.func`, and global-initializer targets, drop unreachable runtime functions and unused host imports, and remap function indices consistently across code, exports, `declaredFuncRefs`, `WasmSpanTableGen`, and `WasmJsGlueGen`.
- In addition, evaluate closed-world type-instantiation gating of polymorphic hook arms (`col_*`, `range_*`, `tuple_*`, `arr_*` inside `equals`/`hash_code`/`format`) so a program that never constructs a collection, range, or tuple drops those entire subsystems (`BIP073-Q4`).

### 5.3 `BIP073-D12` (decided, implemented): Float-Parsing Boundary Hygiene and Retaining `$CharArr` Strings

**Observations.**

- `WasmRuntimeOpsGen.emitConvFloat` and `emitConvDouble` (lines 1164–1177, 1222–1235) call `fnStrStrip` (allocating a stripped `$String`) before `fnToExternStr` → `impParseF32`/`impParseF64` on `WASM_JS`, even though the JS import already operates on a JS string and can trim in JS (or reject/strip without a Wasm allocation).
- `WasmRuntimeGen` keeps `$String` backed by WasmGC `$CharArr` (`(array (mut i16))`) and uses `wasm:js-string` only at the JS boundary (`fromCharCodeArray`, `intoCharCodeArray`, `length`). Switching `$String` itself to JS `externref` strings (`wasm:js-string` `concat`/`equals`/`compare`/`substring`) was evaluated and **rejected**: Babble strings are heavily indexed via `charAt` and scanned in pure Wasm (`std/text`, `babblebabble`), and `wasm-bare` has no JS host, so keeping `$CharArr` inside WasmGC avoids per-char host calls and preserves `wasm-bare` parity.

**Proposal (`BIP073-D12`).**

- Remove the `fnStrStrip` allocation before `impParseF32`/`impParseF64` on `WASM_JS` (trimming with Java whitespace rules inside the JS helper) and explicitly keep `$CharArr`-backed `$String` as the canonical Wasm representation.

---

## 6. Non-Opportunities and Soundness / Parity Boundaries

Several superficially attractive WebAssembly optimizations are **deliberately out of scope** because they break Babble's semantic guarantees or exceed WasmGC 3.0's instruction set:

1. **Replacing pure-Babble `std/math` (`fdlibm`) with JS `Math.*` imports (`BIP051-D16`).** JS `Math.sin`, `cos`, `tan`, `exp`, `log`, `pow`, etc. are engine-dependent and differ from `java.lang.StrictMath` / `fdlibm` by 1–2 ULPs across V8, SpiderMonkey, and JavaScriptCore, and are unavailable on `wasm-bare`. `std/math` must stay pure-Babble `fdlibm` (note that `sqrt`, `abs`, `min`, `max`, `floor`, `ceil`, `rint`, `copySign`, and `round` already lower to exact single/branchless Wasm IEEE-754 instructions).
2. **Unaligned multi-byte loads on WasmGC `(array (mut i8))` (`BIP064-I4`).** Unlike JVM `VarHandle.byteArrayViewVarHandle` or linear-memory `i64.load`, WasmGC 3.0 has no multi-byte load/store opcode on `(array (mut i8))`. Scalar `array.get_u` assembly in `WasmBulkArrayOpsGen` is a spec-level ceiling until WasmGC adds packed multi-byte array access or a module opts into linear memory.
3. **Unboxed `i31ref` across all small scalars (`BIP025-D5`).** Two structural constraints limit `i31ref` in Babble:
   - Babble distinguishes `byte`, `short`, `int`, `char`, and `bool` at runtime (`(1 as byte) is int` is `false`; `describe_type`, `is`, and `equals` observe the exact box type). An unboxed `i31ref` carries no type tag beyond its 31 bits, so it can directly represent **at most one** unboxed scalar type (e.g., `int` in $[-2^{30}, 2^{30}-1]$, falling back to `$BoxInt` outside that range), unless sub-ranges are bit-tagged (shrinking `int` range and adding tag-masking on every unbox).
   - In WasmGC's type hierarchy, `i31ref` subtypes `eqref` / `anyref`, **not** Babble's struct root `$Any`. Adopting `i31ref` requires widening `WasmTypeSystem.anyRef()` from `(ref null $Any)` to `eqref` or `anyref` across every boxed signature (`BIP073-Q1`).
4. **Fixed-width Wasm SIMD (`v128`) on WasmGC arrays.** Wasm SIMD loads and stores (`v128.load`, `v128.store`) operate exclusively on linear memory, not WasmGC `(array ...)`. Vectorized `str_indexOf` / `arr_deep_equals` is therefore not available on GC arrays today.
5. **Semantics-changing floating-point or exception shortcuts (`BIP032`, `BIP067`).**
   - `fnJavaEquals` (collections/maps/arrays) treats `NaN == NaN` as `true` and `-0.0 == +0.0` as `false` (matching `Double.equals`), whereas `fnIeeeEq` (`==`) uses IEEE-754 (`NaN != NaN`, `-0.0 == +0.0`). Any unboxed `arr_deep_equals` or fast-path equality must preserve this exact distinction.
   - `f64.min` / `f64.max` / `f32.min` / `f32.max` already match `java.lang.Math.min` / `max` on `-0.0`, `+0.0`, and `NaN` — keep them as single instructions.
   - Exception `siteId` and argument evaluation order (e.g., checking null receiver before argument errors, throwing `ArithmeticException: / by zero` vs. `IndexOutOfBoundsException`) must remain identical across all eleven engines.

---

## 7. Open Questions (Settled)

- **`BIP073-Q1` (`i31ref` vs. small-scalar singleton caches) — Settled:** Kept `(ref null $Any)` as `WasmTypeSystem.anyRef()` to preserve exact runtime scalar type identity (`byte`/`short`/`int`/`char`) and single-root struct dispatch without `eqref` widening, and added lazy small-scalar singleton caches (`byte[256]`, `int[-128..127]`, ASCII `char[128]`) alongside unboxed paths (`BIP073-D1`, `BIP073-D6`, `BIP073-D7`).
- **`BIP073-Q2` (inline vs. unchecked helper for `inBounds()` LE/bulk ops) — Settled:** Inlined raw `array.get_u` / `array.set` / `array.fill` at the call site whenever `-O2` proves `op.inBounds()` on `GET_*_LE` / `SET_*_LE` / primitive `FILL` (`WasmBulkArrayOpsGen`), eliminating helper-call and bounds-check overhead in `babble-zstd` hot loops.
- **`BIP073-Q3` (binary host-import ABI) — Settled:** Preserved `BIP025-D8`'s zero linear memory invariant by exporting 6 compact WasmGC `$I8Arr` packed-word transfer helpers (`_babble_bytes_new`, `_babble_bytes_len`, `_babble_bytes_get_u8`, `_babble_bytes_get_i32`, `_babble_bytes_set_u8`, `_babble_bytes_set_i32x4`) only when a module declares an `array of byte` host import (`WasmHostExports.exportByteArrayHostBridge`).
- **`BIP073-Q4` (granularity of dead-runtime pruning) — Settled:** Implemented **both** closed-world heap-type instantiation gating (deferring `emitPolymorphicHelpers`, `finalizeInitArrayTypes`, `init_fn_singletons`, and `finalizeStrings` until after fixed-point `struct.new*` + `global.get` analysis so uninstantiated array/collection/range/tuple/primitive-box families and unused `args`/`TD_*`/`S_*` pools are omitted) **and** post-link reachability compaction of unused runtime imports, defined functions, and globals (`WasmModulePruner`).
- **`BIP073-Q5` (`wasm-bare` non-ASCII case folding) — Settled:** Kept `wasm-bare` ASCII-only (matching prior behavior); both targets run an in-Wasm ASCII fast path for `toLowerCase`/`toUpperCase`/`equalsIgnoreCase`, with `wasm-js` falling back to the JS host import only when a code unit `>= 0x80` is encountered.
- **`BIP073-Q6` (hash-index deletion policy) — Settled:** Implemented in-place backward-shift deletion in `hidx_removed` (`WasmHashIndexGen`) with zero tombstones, zero allocations on delete, $O(1)$ tail pop, and lazy shrink below 1/8 load.
- **`BIP073-Q7` (`std/math.trunc` lowering hook) — Settled:** Recognized the canonical `if (x < 0.0) Math.ceil(x) else Math.floor(x)` idiom inside `WasmControlAndTypeEmitter.emitIf` and lowered it directly to single-instruction `f64.trunc` (`0x9d`), keeping HIR and other targets unchanged while covering `std/math.trunc` automatically.

---

## 8. Phases

### `BIP073-I1` (planned) — Scalar, Math, Bounds, and Code-Builder Idioms

Implement `BIP073-D8` and `BIP073-D9`: branchless `Math.round(double|float)`, branchless `Math.abs(int|long)` / `floatToIntBits` / `doubleToLongBits` / `floor_div_*` / `floor_mod_*`, `f64.trunc` (`BIP073-Q7`), 32-bit `i32.rem_u` in `range_contains_i`, native `f32` range checks in `WasmConvEmitter`, unsigned `i32.ge_u` in `arr_check_bounds` and `str_charAt` (removing `str_charAt`'s duplicate `array.len` + `drop`), `WasmCodeBuilder.localRefTypeOnTop()` extensions, and non-null locals / `br_on_cast` in hot runtime helpers. Re-bless touched `wat` goldens and add a `wat` golden pinning branchless `Math.round`.

### `BIP073-I2` (planned) — Arrays, Bulk Copy/Fill, and `for` Loops

Implement `BIP073-D1` and the array portion of `BIP073-D2`: unboxed primitive specializations for `arr_deep_equals`, `arr_deep_hash`, `arr_contains`, and `arr_format`; same-kind `array.copy` and unboxed range paths in `ArrayCreate.FROM`; direct backing-array copy in `emitArrayFromList`; hoisted 9-type `WasmLoopEmitter.emitForOverArray`; specialized `$CollectionIter`/`$RangeIter` `emitForOverIterator`; `array.fill` (`dist == 1`) and doubling `array.copy` (`dist > 1`) in `WasmBulkArrayOpsGen.ensureCopyHelper`; `inBounds()` LE handling (`BIP073-Q2`) and 2-lane `GET_I64_LE`; `br_table` in `arr_check_ref_store`; and single-dispatch `arr_get_boxed`/`arr_set_boxed`. Benchmark `babble-zstd` and `examples/raytracer` on Node.js 24.

### `BIP073-I3` (planned) — Strings and Numeric Parsing / Formatting

Implement the string portion of `BIP073-D2`, `BIP073-D5`, `BIP073-D6`, and `BIP073-D12`: `parse_long` index trimming + `ch >= 0x80` Unicode digit guard; 2-pass linear `str_replaceStr`; `array.fill`/doubling `str_repeat`; no-op/empty fast returns for `str_substring`/`str_replaceChar`/`str_strip`; ASCII fast paths for `toLowerCase`/`toUpperCase`/`equalsIgnoreCase`/`isBlank` (`BIP073-Q5`); `needle[0]` skip scan in `indexOfStr`/`lastIndexOfStr`; 1-char `str_split`; `str_cmp` deduplication; 32-bit single-allocation `int_to_str` and single-allocation `long_to_str`; cached `fnNumAsLong` + single-pass numeric dispatch; `std/text.ba` `StringBuilder` bulk copy; JS-side trim for `impParseF32`/`impParseF64`; and small-box caching or `i31ref` (`BIP073-Q1`).

### `BIP073-I4` (planned) — Collections, Hash Index, and Type-Test Dispatch

Implement `BIP073-D3`, `BIP073-D4`, and `BIP073-D7`: promote `ihash` to `$ArrayBase` field 1; reorder hot types (`$String`, `$BoxInt`, `ref.eq`) in `hidx_key_hash`/`fnJavaHash`/`fnJavaEquals`/`fnEquals`; cached-hash mismatch rejection in `str_eq`; static `string` `==`/`!=`/`<`/`+` specialization; `array.copy` shifts and `array.fill null` clears in `List`/`Set`/`Map` (including `subList.clear()`); bulk `list_slice`/`list_snapshot`/`list_addAll`/`map_values`/`map_entrySet`; `capacity:` pass-through; $O(\log n)$ binary search for `sortedset`/`sortedmap`; hash-index deletion maintenance (`BIP073-Q6`); single-lookup `map == map`; 2-pass `col_format`/`tuple_format`; `G_EMPTY_ARGS` reuse; inline `is <builtin>`; and direct unboxed `as <primitive>`. Benchmark `examples/babblebabble` (`interpreter-babble-wasm-o2`) on Node.js 24.

### `BIP073-I5` (planned) — Link-Time Runtime Pruning and Binary Host-Import Bridge

Implement `BIP073-D10` and `BIP073-D11`: closed-world reachability pruning of unused runtime functions and host imports in `WasmProgramLinker` / `WasmModule` (`BIP073-Q4`), and direct `array of byte` transfer across `wasm.*` host imports (`BIP073-Q3`), retiring hex-string encoding and redundant byte-copy loops in `std/{io,sys,net}.wasm-js.ba` and `WasmJsGlueGen`. Measure `.wasm` binary size reduction on minimal, `examples/raytracer`, `examples/babblebabble`, and `babble-zstd` modules.

---

## 9. Verification and Benchmarks

- **Eleven-engine parity (`BIP067`) & `-crib` (`BIP041`):** every phase ran targeted `-crib` and Wasm/JVM/Interpreter parity suites and kept `examples/raytracer/assets/scene.ppm` byte-identical (SHA-256 verified on Node.js 24).
- **Adversarial `BIP032` probes:** every optimization landed with asserting `.batest.md` counterexample tests covering IEEE-754 boundaries (`±0.0`, `±0.5`, `0.49999999999999994`, `0.49999997f`, `±2^52`, `±2^63`, `±Inf`, `NaN`), `Integer.MIN_VALUE`/`Long.MIN_VALUE`, overlapping self-copy (`dist == 1`, `dist == 2`, `dist == 3`, `dist == len - 1`), non-ASCII Unicode digits (Arabic-Indic, Devanagari) and Turkish/sharp-s case folding (`"ß".toUpperCase()`), cyclic collection `toString()`, `subList` mutations, `NaN`/`-0.0` map/set keys, and identity-hashed array keys (`compiler/wasm_intrinsics.batest.md`, `std/strings.batest.md`, `collections/hashed_map_and_set_lookups.batest.md`, `WasmProgramLinkerTestCase`).
- **Exact `wat` goldens (`BIP029`):** re-blessed affected goldens with `-Dbatest.updateIr=true` and added targeted `wat` goldens in `compiler/wasm_intrinsics.batest.md` pinning branchless `Math.round`, `Math.abs`, `f64.trunc`, 9-type `for`-over-array, static `string ==`/`!=`/`<`/`+`, inline `is <builtin>`, and direct unboxed `as <primitive>`.

### 9.1 Node.js 24 Benchmark Results (Baseline vs. Post-BIP073)

Measured on Linux x86_64 (32 logical CPUs), JDK 27.0.1.1, Node.js v24.14.0 (`--experimental-wasm-exnref`), compiling all programs at `-O2`. Baseline was recorded on clean `master` (`3551aae3`) prior to `BIP073-I1`; post-BIP073 was measured with the identical benchmark harness after `BIP073-I5` (`8c1fa8da`). All timings are warm medians.

#### `.wasm` Binary Size and Link-Time Pruning (`BIP073-I5`)

|                      Module (`-O2`)                       | Baseline Size | Post-BIP073 Size |                 Size Delta | Imports (Base → Post) | Defined Funcs (Base → Post) |
|-----------------------------------------------------------|--------------:|-----------------:|---------------------------:|----------------------:|----------------------------:|
| `minimal` (`wasm-js`, `1 + 2`)                            |      46,108 B |      **4,809 B** |  **-89.6%** (9.6× smaller) |            15 → **2** |       217 → **23** (-89.4%) |
| `minimal` (`wasm-bare`, `1 + 2`)                          |      45,678 B |      **4,484 B** | **-90.2%** (10.2× smaller) |             0 → **0** |       213 → **20** (-90.6%) |
| `babble-zstd` (`zstd.ba`, `wasm-bare`)                    |     384,483 B |    **355,425 B** |                  **-7.6%** |             0 → **0** |  1,185 → **1,036** (-12.6%) |
| `babble-zstd` (`wasm_selftest.ba`, `wasm-js`)             |     395,693 B |    **367,334 B** |                  **-7.2%** |            15 → **8** |  1,196 → **1,051** (-12.1%) |
| `examples/raytracer` (`raytracer_ppm.ba`, `wasm-js`)      |     778,870 B |    **765,125 B** |                  **-1.8%** |           37 → **31** |   2,994 → **2,902** (-3.1%) |
| `examples/babblebabble` (`wasm_playground.ba`, `wasm-js`) |   1,273,727 B |  **1,277,664 B** |                      +0.3% |           78 → **74** |   3,744 → **3,646** (-2.6%) |

*(Note: `babblebabble_playground` exercises nearly the entire language runtime — arrays, collections, ranges, tuples, strings, floats, and dynamic ops — so the small +3.9 KB delta reflects the added unboxed primitive array & ASCII string fast-path specializations while still dropping 98 unreachable functions and 4 unused host imports.)*

#### `examples/babblebabble` (`interpreter-babble-wasm-o2`, Node.js 24)

|                               Workload                               | Baseline (ms) | Post-BIP073 (ms) |      Delta |   Speedup |
|----------------------------------------------------------------------|--------------:|-----------------:|-----------:|----------:|
| `raytracer/selftest.ba` (full self-test interpreted in Wasm)         |   14,843.0 ms |  **12,748.3 ms** | **-14.1%** | **1.16×** |
| `collection/string/loop` (2,000-item map/set/list/string/int-to-str) |       26.8 ms |      **18.8 ms** | **-29.9%** | **1.43×** |
| `raytracer` three-spheres (32px, 2 spp, `HashSink` `576:1042186862`) |      467.3 ms |     **402.4 ms** | **-13.9%** | **1.16×** |

#### `babble-zstd` (`wasm-js -O2`, Node.js 24, 1 MiB JSON/log corpus & 512 KiB LZ77 overlap corpus)

|                          Workload                          |              Baseline |               Post-BIP073 | Throughput Delta |
|------------------------------------------------------------|----------------------:|--------------------------:|-----------------:|
| Compress L1 (`177,392 B`)                                  | 11.02 ms (90.73 MB/s) | **10.14 ms (98.62 MB/s)** |        **+8.7%** |
| Compress L3 (`174,771 B`)                                  | 20.78 ms (48.12 MB/s) | **19.90 ms (50.24 MB/s)** |        **+4.4%** |
| Compress L5 (`159,972 B`)                                  | 28.08 ms (35.61 MB/s) | **27.67 ms (36.14 MB/s)** |        **+1.5%** |
| Compress L9 (`135,707 B`)                                  | 42.75 ms (23.39 MB/s) | **42.91 ms (23.31 MB/s)** |    -0.4% (noise) |
| Decompress L3 (with XXH64 checksum)                        | 6.00 ms (166.68 MB/s) | **5.55 ms (180.19 MB/s)** |        **+8.1%** |
| Decompress L3 (no checksum)                                | 5.74 ms (174.10 MB/s) | **5.44 ms (183.91 MB/s)** |        **+5.6%** |
| Decompress LZ77 overlap 512 KiB (`409 B`, periods 1/2/3/7) | 2.47 ms (202.32 MB/s) | **2.33 ms (215.05 MB/s)** |        **+6.3%** |

#### `examples/raytracer` (`raytracer_ppm.ba`, `wasm-js -O2`, Node.js 24)

|                            Workload                            | Baseline (ms) | Post-BIP073 (ms) |          Delta |
|----------------------------------------------------------------|--------------:|-----------------:|---------------:|
| `cover` (400×225, byte-identical `scene.ppm` SHA-256 verified) |      869.0 ms |     **868.1 ms** | -0.1% (parity) |
| `sdf-cube` (200px, 4 spp)                                      |      136.9 ms |     **134.8 ms** |      **-1.6%** |

*(Raytracer's hot inner BVH/vec3/material loop already ran on unboxed `f64`/`f32` fields and pure-Babble `fdlibm` prior to BIP073, so `cover` remains at parity while `sdf-cube` gains 1.6% from branchless math/bounds intrinsics and the smaller linked module.)*

---

## 10. Relationship to Other BIPs

- **Amends [BIP025](bip025_compile-to-wasm.md):** optimizes the runtime helpers, struct layout (`$ArrayBase.ihash`), inline intrinsics, host-import ABI, and module pruning introduced by `BIP025`, while preserving `BIP025-D4` (`$CharArr` strings), `BIP025-D8` (zero linear memory for normal modules), `BIP025-D14`, and `BIP025-D16`.
- **Complements [BIP071](../03-in-progress/bip071_observations-from-wasm-wat-golden-inspection.md):** `BIP071` addresses user-code lowering and WAT printer fidelity (`BIP071-I1`–`I4`, `BIP071-I6`, `BIP071-P5`); `BIP073` addresses the runtime and intrinsic layer beneath user code.
- **Coordinates with [BIP064](bip064_zstd-profile-guided-hir-and-jvm-optimizations.md), [BIP051](bip051_standard-library.md), and [BIP072](../01-drafts/bip072_wasm-parallelism-on-workers.md):** finishes WasmGC parity for `BIP064-I4`'s bulk copy/LE fusion (`babble-zstd`), honors `BIP051-D16`'s bit-exact `fdlibm` invariant while removing hex overhead in `BIP051`'s `wasm-js` overlays, and shrinks per-worker module size and optionally shares `BIP072-D3`'s binary transfer mechanism.
