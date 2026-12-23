# BIP083: Standard Library Ergonomics, New Layer-1 Modules & Dogfood Lifting

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 083                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Date**          | 2026-12-23                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Status**        | Decided (`BIP083-D1`–`BIP083-D7` settled; `BIP083-Q1`–`BIP083-Q5` resolved; `BIP083-P1`–`BIP083-P4` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Depends on**    | Standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), enumerations ([bip056_enums.md](../04-implemented/bip056_enums.md)), eleven-engine batest matrix ([bip067_eleven-engine-batest-matrix.md](../04-implemented/bip067_eleven-engine-batest-matrix.md)), and null-coalescing `otherwise` ([bip081_null-coalescing-otherwise-operator.md](../04-implemented/bip081_null-coalescing-otherwise-operator.md))                                                                                                                                                                                                                                  |
| **Amends**        | Standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Scope**         | 100% pure-`.ba` standard library lifting, bug fixes, and ergonomics surfaced by surveying all five dogfood codebases (`babble-llm`, `babble-zstd`, `examples/doom`, `examples/raytracer`, and `examples/babblebabble`, `45,894` LOC total): three new Layer-1 pure portable modules (`std/binary`, `std/cli`, `std/hash` extending `BIP051-D1` from 11 to 14 modules), targeted expansions across `std/text`, `std/math`, `std/collections`, `std/func`, `std/io`, `std/net`, `std/time`, and `std/sys`, binary-safe `io.rawStdout`/`io.rawStderr`, and immediate adoption of already-existing `std/` & `BIP056`/`BIP081` APIs across all five projects (~1,800–2,300 LOC reduction). |
| **Compatibility** | Purely additive with zero grammar, type-system, or runtime changes. Strictly non-overlapping with companion core/compiler proposals [BIP077](../03-in-progress/bip077_numerical-ergonomics-codegen-and-stdlib.md), [BIP078](../03-in-progress/bip078_slices-scoped-parallel-borrows-and-blas1.md), and [BIP082](bip082_type-safe-unboxed-flagsets.md). Preserves `java.base`-only JVM runtime, zero-import `wasm-bare` Layer-1 purity, portable-vs-overlay parity, and 11-engine parity (`BIP067`).                                                                                                                                                                                   |

---

## 1. Motivation

Surveying all **45,894 LOC** across Babble's five standalone dogfood codebases — [`babble-llm/`](../../../babble-llm/) (`5,225` LOC), [`babble-zstd/`](../../../babble-zstd/) (`4,590` LOC), [`examples/doom/`](../../../examples/doom/) (`9,118` LOC), [`examples/raytracer/`](../../../examples/raytracer/) (`6,900` LOC), and [`examples/babblebabble/`](../../../examples/babblebabble/) (`19,700` LOC) — revealed two complementary opportunities to make real Babble code substantially shorter, higher-level, and easier to read:

1. **Core-type & compiler ergonomics** (bulk `array`/`list`/`tensor` intrinsics, `byte`/`short`/`int` wrapping and unsigned widening, power-of-two LE/BE ops on `array of byte`/`slice of byte`, `std/math` `float` transcendentals, `slice of T`, scoped parallel borrows, and `flagset of E`) belong in [BIP077](../03-in-progress/bip077_numerical-ergonomics-codegen-and-stdlib.md), [BIP078](../03-in-progress/bip078_slices-scoped-parallel-borrows-and-blas1.md), and [BIP082](bip082_type-safe-unboxed-flagsets.md).
2. **Pure-Babble standard library gaps and reimplementations** require zero compiler changes and recur identically across 2–5 dogfood projects:
   - **Binary buffers, checked cursors, bitstreams, & hashing:** `babble-zstd/common.ba`, `examples/doom/wad/test_wad.ba`, `examples/doom/play/save.ba`, `babble-llm/gguf.ba`, and `std/internal/io_core.ba` each maintain separate growable byte buffers or binary cursors; `babble-zstd/xxhash.ba` ships a 168-LOC pure portable XXH64 implementation.
   - **CLI argument parsing:** `babble-llm/main.ba`, `babble-zstd/cli.ba`, `examples/raytracer/io/cli.ba`, and `examples/babblebabble/jvm_cli.ba` (4 of 5 projects, ~240 LOC) each hand-roll flag/option/positional parsing.
   - **Text splitting, formatting, scanning, & streaming UTF-8:** `examples/babblebabble`, `babble-llm/tokenizer.ba`, `examples/doom`, and `examples/raytracer` reimplement literal `split`, `splitLines`, `normalizeNewlines`, Wasm-portable `trimStart`/`trimEnd`, `toAsciiUpper`/`toAsciiLower`, `digitValue` (already private in `std/text.ba`), hex/fixed-point/byte formatting, `parseUnsignedInt`/`Long`, `joinToString`, `StringBuilder` slice/scalar appends, `Utf8Decoder`, and `StringScanner`.
   - **Collections, functional helpers, & unboxed arenas:** `std/collections.DaTrie` lacks offset-aware `longestPrefixAt`/`commonPrefixesAt` (forcing 32-substring loops in `tokenizer.ba`); `std/collections` lacks `getOrPut`, capability-safe in-place `retainIf` on `mut list of mut T`, `BitSet.of`, unboxed `IntBuf`/`ShortBuf`, and `HandleTable of T` (16 tables across `raytracer_link.ba` and `babblebabble`); `std/func` keeps `find` and `chunked` private and lacks `findIndex` and `reduceBalanced`.
   - **Layer 2–3 I/O, HTTP, timing, & PRNG gaps:** `std/io.jvm.ba` decodes `io.stdout` bytes through lossy UTF-8 (`PrintWriter`), silently corrupting binary `.zst` streams in `babble-zstd/cli.ba`; `std/net` lacks RFC 3986 `Url.resolve` and cross-host/auth-safe HTTP redirects (`babble-llm/download.ba`); `std/time` lacks `Stopwatch`; `std/sys.Rng` and `Lcg32` share no `Random` interface and lack `nextFloat()` and `Lcg32` state save/restore.
   - **Immediate reimplementations of already-existing `std/` & `BIP056`/`BIP081` features:** ~545 LOC across all 5 projects duplicate `math.clamp`/`min`/`max`/`abs`/`hypot`/`toRadians`, `collections.sortArray`/`sortBy`/`reverse`/`copyOf`/`BitSet`/`Deque`, `text.parseInt`/`padLeft`/`isWhitespace`, `io.stdin`/`BufferedReader.readLine`/`Path`, `BIP056` `.ordinal`/`.value`/`.fromValue`, and `BIP081` `otherwise`.

### Quantitative Impact Across All Five Dogfood Codebases

|                           Area / Module                            | `babble-llm` | `babble-zstd` | `examples/doom` | `examples/raytracer` | `examples/babblebabble` | Est. LOC Saved |
|--------------------------------------------------------------------|--------------|---------------|-----------------|----------------------|-------------------------|----------------|
| Already-existing `std/` & `BIP056`/`BIP081` adoption (`BIP083-D7`) | ~90          | ~60           | ~230            | ~35                  | ~130                    | **~545 LOC**   |
| `std/text` expansions (`BIP083-D3`)                                | ~125         | ~15           | ~20             | ~20                  | ~370                    | **~550 LOC**   |
| `std/math` pure-Babble expansions (`BIP083-D4`)                    | ~25          | ~40           | ~35             | ~35                  | ~13                     | **~150 LOC**   |
| `std/collections` & `std/func` expansions (`BIP083-D5`)            | ~110         | ~60           | ~130            | ~110                 | ~220                    | **~630 LOC**   |
| `std/io` / `std/net` / `std/time` / `std/sys` (`BIP083-D6`)        | ~185         | ~30           | ~35             | ~10                  | ~5                      | **~265 LOC**   |
| New `std/binary` (`BIP083-D2`)                                     | —            | ~200          | ~170            | —                    | —                       | **~370 LOC**   |
| New `std/cli` (`BIP083-D2`)                                        | ~75          | ~75           | —               | ~65                  | ~25                     | **~240 LOC**   |
| New `std/hash` (`BIP083-D2`)                                       | —            | ~168          | —               | —                    | —                       | **~168 LOC**   |

*(Accounting for minor overlaps across categories, net reduction across the five dogfood repositories is **~1,800–2,300 LOC**.)*

### Non-Goals (`BIP051` §1.3 & Companion BIP Boundaries)

- **Zero dual APIs with `BIP077`/`BIP078`/`BIP082`:** Core-type intrinsics (`byte.wrap`/`short.wrap`/`int.wrap`, `toUnsignedInt`/`toUnsignedLong`, power-of-two LE/BE ops on `array of byte`/`slice of byte`, `array`/`list` factories and bulk `fill`/`copyTo`/`copyOf`/`equals`/`mismatch`/`slice`/`toArray`, `tensor.toArray`/`toList`/`copyTo`, `std/math` `float` transcendentals, `std/parallel` primitive array overloads, `slice of T`, and `flagset of E`) live exclusively in [BIP077](../03-in-progress/bip077_numerical-ergonomics-codegen-and-stdlib.md), [BIP078](../03-in-progress/bip078_slices-scoped-parallel-borrows-and-blas1.md), and [BIP082](bip082_type-safe-unboxed-flagsets.md).
- **Domain/format libraries stay app-local:** Per `BIP051` §1.3, 3D/2D graphics math (`Vec3`, `Onb`, `AABB`, 2D segment geometry), PPM image encoding, procedural noise, JSON writers, Rust-style source-span renderers (`babblebabble/diagnostic.ba`), ML/NN layers (`rmsNorm`/`layerNorm`/`softmax`/`TopKFloat` in `babble-llm`), and RFC 8878 sentinel-bit backward bitstreams (`BackBitReader`/`BackBitWriter` in `babble-zstd`) remain outside `std/`.

---

## 2. Settled Design Decisions

### 2.1 `BIP083-D1`: Pure-`.ba` Scope & Extended 14-Module Acyclic `BIP051` DAG (`BIP083-Q1`, `BIP083-Q2`)

- `BIP083` adds **zero** grammar, type-checker, HIR, or JVM/Wasm backend changes (except a tiny Node `wasm-js` raw-byte stdout/stderr host import for `io.rawStdout`/`io.rawStderr` if not already present); every new capability is written in portable Babble under `babble-core/src/main/resources/org/babblelang/std/`, obeying the 1,250-LOC soft file-size limit (`ArchitectureBoundaryTestCase`) via `std/internal/*.ba` helpers where needed.
- Extend `BIP051-D1`'s 4-layer acyclic dependency DAG (enforced by `StdContractTestCase`) from 11 to **14 modules** by adding three Layer-1 pure portable modules (`std/binary`, `std/cli`, `std/hash`) with zero host imports and zero-import `wasm-bare` compilation:

```mermaid
flowchart TD
    L0["Layer 0: std/atoms"]
    L1M["Layer 1: std/math"]
    L1T["Layer 1: std/text"]
    L1C["Layer 1: std/collections"]
    L1F["Layer 1: std/func"]
    L1B["Layer 1 (NEW): std/binary"]
    L1H["Layer 1 (NEW): std/hash"]
    L1CLI["Layer 1 (NEW): std/cli"]
    L2SYS["Layer 2: std/sys"]
    L2TIME["Layer 2: std/time"]
    L2FFI["Layer 2: std/ffi"]
    L3IO["Layer 3: std/io"]
    L3NET["Layer 3: std/net"]
    L3PAR["Layer 3: std/parallel"]

    L1M --> L0
    L1T --> L0
    L1C --> L0
    L1F --> L1C
    L1B --> L1M
    L1B --> L1T
    L1H --> L1M
    L1CLI --> L1T
    L1CLI --> L1C
    L2SYS --> L1C
    L2SYS --> L1T
    L2SYS --> L2FFI
    L2TIME --> L2SYS
    L3IO --> L1B
    L3IO --> L1T
    L3IO --> L1C
    L3IO --> L2SYS
    L3NET --> L3IO
    L3NET --> L2TIME
    L3PAR --> L1F
    L3PAR --> L2SYS
```

### 2.2 `BIP083-D2`: New Layer-1 Modules — `std/binary`, `std/cli`, and `std/hash` (`BIP083-Q2`, `BIP083-Q3`)

1. **`std/binary`** (Layer 1; depends on `std/atoms`, `std/math`, `std/text`):
   - **`ByteBuf(initialCapacity: int = 64)`:** Growable unboxed `array of byte` builder with `ensure(extra)`, `size()`, `clear()`, `get(idx)`, `set(idx, b)`, `writeByte(v: int)`, `writeRawByte(b: byte)`, `writeBytes(src, off = 0, len = -1)`, `writeBuf(other)`, typed LE and BE writers (`writeI16LE`/`BE`, `writeU24LE`/`BE`, `writeI32LE`/`BE`, `writeI64LE`/`BE`, `writeF32LE`/`BE`, `writeF64LE`/`BE`), `writeFixedAscii(s, width)`, `copyTo(srcOff, dst, dstOff, len)`, and `toBytes(): mut unique array of byte`. Unifies `babble-zstd/common.ba:ByteBuf`, `examples/doom/wad/test_wad.ba:ByteBuf`, `examples/doom/play/save.ba:SaveWriter`, and `std/io.BytesWriter`'s internal storage.
   - **`BinaryReader(data: array of byte, offset: int = 0, len: int = -1)`:** Checked, `nothrow` cursor (`BIP028`/`BIP051-D8`) with `pos()`, `remaining()`, `hasBytes(n)`, `failed()`, `skip(n)`, `alignTo(align)`, `readU8()`, `readI8()`, `readI16LE`/`BE`, `readU16LE`/`BE`, `readU24LE`/`BE`, `readI32LE`/`BE`, `readU32LE`/`BE`, `readI64LE`/`BE`, `readF32LE`/`BE`, `readF64LE`/`BE`, `readBytes(n)`, and `readFixedAscii(width)` (null-padded). Retires `examples/doom/play/save.ba:SaveReader`.
   - **`packFourCC(s: string): int` & `unpackFourCC(v: int): string`:** 4-byte ASCII magic/FourCC packing and unpacking (`examples/doom/play/save.ba`, `wad/wad.ba`).
   - **`ForwardBitReader` & `ForwardBitWriter`:** General-purpose LSB-first bitstream reader/writer lifted from `babble-zstd/fse.ba`. *(RFC 8878 sentinel-1-bit `BackBitReader`/`BackBitWriter` remain in `babble-zstd`.)*
   - **`ByteRingBuffer(maxCapacity: int)`:** Lazily-growing capped circular byte buffer (`reset`, `size`, `capacity`, `append(src, off, len)`, `getBack(dist)`) generalized from `babble-zstd/seq.ba:RingWindow`.
   - *Future `BIP077` synergy:* Once `BIP077-P1` lands `byte.wrap`, `toUnsignedInt`, `arr.get*LE`/`set*LE`, and `arr.copyTo`, `std/binary`'s internal loops immediately simplify onto those intrinsics with zero public API change.
2. **`std/cli`** (Layer 1; depends on `std/atoms`, `std/text`, `std/collections`):
   - Declarative **`ArgParser`** operating on any explicit `argv: list of string` (making it 100% pure, `wasm-bare`-clean, and trivially unit-testable, while CLI apps pass `sys.args`):
     - `CliError` record (kind, flag/arg name, message).
     - Builder methods: `.flag(longName, shortName = "", help = "")`, `.option(longName, shortName = "", defaultVal = "", help = "")` (typed string/int/long/float/double/choices parsing via `std/text` `nothrow` parsers), supporting `--opt=val`, `--opt val`, short `-i`, `--` end-of-flags separator, and `-h`/`--help`.
     - `ParsedArgs`: `has(name): bool`, `getString(name)`, `getInt(name)`, `getLong(name)`, `getFloat(name)`, `getDouble(name)`, `positionals(): list of string`, plus positional helpers `argStr(i, fallback)`, `argInt(i, fallback)`, `argDouble(i, fallback)`.
     - `.usage(progName: string): string` for auto-formatted help text.
   - Replaces ad-hoc flag parsers across **4 of 5** dogfood projects (`babble-llm/main.ba`, `babble-zstd/cli.ba`, `examples/raytracer/io/cli.ba` + 3 entrypoints, `examples/babblebabble/jvm_cli.ba`).
3. **`std/hash`** (Layer 1; depends on `std/atoms`, `std/math`):
   - **`Xxh64(seed: long = 0L)`:** Streaming non-cryptographic 64-bit XXH64 hasher (`reset(seed)`, `update(data, off = 0, len = -1)`, `digest(): long`, `digestLow32(): int`) plus one-shot `xxh64(data, off = 0, len = -1, seed = 0L): long` and `xxh64Low32(...)`, lifted directly from `babble-zstd/src/main/babble/zstd/xxhash.ba` (leaving a clean home for future portable `crc32`/`fnv1a64`).

### 2.3 `BIP083-D3`: `std/text` Expansions

Split into `std/text.ba` + `std/internal/text_extra.ba` as needed to stay well below 1,250 LOC:
- **ASCII predicates, case, & radix digits:** Export existing private `digitValue(c: char, radix: int = 36): int`; add `isAsciiBinDigit`, `isAsciiOctDigit`, `isNewline`, and `toAsciiUpper`/`toAsciiLower` (overloaded for `char` and `string`).
- **Splitting, trimming, affixes, & tabs:** `split(s, sep)` (literal separator; `""` splits into 1-char strings), `splitLines(s)` (`\r\n` and `\n`), `normalizeNewlines(s)` (`\r\n`/`\r` → `\n` with zero-alloc fast path), Wasm-portable `trimStart(s)`/`trimEnd(s)`/`trimEndHorizontal(s)`, `stripPrefix(s, prefix): string?`, `stripSuffix(s, suffix): string?`, `expandTabs(s, tabWidth = 4)`, and `repeat(c: char, n: int): string` overload.
- **Formatting & numeric codecs:** `formatInt(n, radix = 10)`, `formatLong(n, radix = 10)`, `formatHex(n: int | long, width = 0, upper = false)`, `formatFixed(value: double, decimals: int)`, `formatBytes(bytes: long)`, `parseUnsignedInt(s, radix = 10): int?`, `parseUnsignedLong(s, radix = 10): long?`, `parseHexDouble(s): double?` (Wasm-portable IEEE-754 hex float), and single-pass `joinToString of T (items: Iterable of T, sep = ", ", prefix = "", suffix = "", transform: fn (T): string): string`.
- **`StringBuilder` ergonomics:** `appendSlice(s, start, end)` (zero temporary `substring`), `appendRepeat(c, count)`, `appendInt`/`appendLong`/`appendDouble`/`appendBool` (and/or `append` scalar overloads, eliminating per-pixel string allocations in `raytracer/io/ppm.ba`), and `appendCodePoint(cp: int)` (UTF-16 surrogate pair encoding).
- **Streaming UTF-8 & scanning:**
- `Utf8Decoder`: incremental `pushByte`/`pushBytes`/`drain()`/`flush()` with strict continuation-byte validation (retiring `StreamDecoder` in `babble-llm/tokenizer.ba`).
- `StringScanner(src: string)`: `pos`, `eof`, `peek`, `advance`, `startsWith`, `takeWhile(pred)`, `takeWhileMax(maxLen, pred)` (collapsing 18 repeated scan loops in `babble-llm/tokenizer.ba`).

### 2.4 `BIP083-D4`: `std/math` Pure-Babble Expansions

Kept in strict parity across `std/math.ba` (portable) and `std/math.jvm.ba` (JVM overlay):
- **Limit constants:** `INT_MAX`, `INT_MIN`, `LONG_MAX`, `LONG_MIN`, `U32_MAX`, `FLOAT_MAX`, `DOUBLE_MAX`.
- **Integer & bit helpers:** `signum` overloads for `int` and `long`; `floorMod`/`floorDiv` (`int` & `long`); `ceilDiv`/`alignUp` (`int` & `long`); `highestBit` (`-1` for `<= 0`), `bitLength`, `isPowerOfTwo`, `nextPowerOfTwo` (`int` & `long`); `compareUnsigned` (`int` & `long`).
- **Floating-point, interpolation, & angles:** `rint(double)` (IEEE-754 round-half-to-even; `StrictMath.rint` on JVM); `rsqrt(double)` (`rsqrt(float)` and `lerp(float)` live in `BIP077-D6` alongside `float` `sqrt`); `saturate`, `fract`, `smootherstep`, `bilerp`, `approxEqual(a, b, eps = 1e-9)` (`double` & `float`); `wrapAngle` (`[-PI, PI)`), `wrapAnglePositive` (`[0, TAU)`), and `angleDiff` (`[-PI, PI)`).

### 2.5 `BIP083-D5`: `std/collections` & `std/func` Expansions (`BIP083-Q4`)

- **`std/collections`** (parity across `collections.ba` and `collections.jvm.ba`, splitting into `std/internal/col_*.ba`):
  - **`Trie` / `DaTrie` offset matching:** `longestPrefixAt(text: string, offset: int): MapEntry? of (string, V)` and `commonPrefixesAt(text: string, offset: int): Iterable of (MapEntry of (string, V))` (zero-substring allocation, replacing `specialsByPrefix` and 32-substring SPM matching in `babble-llm/tokenizer.ba`).
  - **Algorithms:** `getOrPut(m, key, factory)`, `copyMap`, `mergeMaps`, capability-safe in-place `retainIf of T (xs: mut list of T, pred: fn (borrowed T): bool)` (works on `mut list of mut T` where `func.filter` cannot), `truncate(xs, newSize)`, `pop(xs): T?`, `last(xs): T?`, `BitSet.of(bits: int...)` (or `bitSetOf`), and `sortArray` additions (`float`/`byte`/`short`/`char` overloads, `sortArrayRange(arr, from, to)`, and comparator `sortArrayBy(arr: mut array of int, from, to, cmp)`).
  - **Unboxed primitive buffers & handle arena:** `IntBuf` and `ShortBuf` (unboxed growable `array of int`/`short` with `push`, `get`, `set`, `size`, `clear`, `ensure`, `toArray` for `babble-zstd/lz77.ba` and `examples/doom/render/bsp.ba`), and **`HandleTable of T`** (single-threaded integer-indexed slot arena with free-list recycling — `alloc`, `get(id): T?`, `isValid`, `remove`, `clear` — unifying the 16 handle tables across `examples/raytracer/raytracer_link.ba` and `examples/babblebabble`). *(ML-specific `TopKFloat` stays in `babble-llm`.)*
- **`std/func`:**
  - Export already-written private `find` (`findOf`) and `chunked` (`chunkedOf`), and add `findIndex of T (xs: Iterable of T, pred: fn (borrowed T): bool): int`.
  - Add `reduceNonEmpty(xs, op): T?` and `reduceBalanced(xs, op): T?` (O(log N) balanced tree fold for CSG trees in `examples/raytracer/scenes/triceratops.ba` and `sdf_cube.ba`).
  - Add `Seq.joinToString(sep = ", ", prefix = "", suffix = "")` and overload `func.seq` for arrays alongside `Iterable` (retiring the `seq` vs `seqArray` ceremony).

### 2.6 `BIP083-D6`: Layer 2–3 Expansions (`std/io`, `std/net`, `std/time`, `std/sys`) (`BIP083-Q5`)

- **`std/io`:**
  - **Binary-safe `io.rawStdout` & `io.rawStderr`:** Add explicit raw byte `Writer`s backed directly by `java.lang.System.out`/`System.err` on JVM and raw `Buffer`/`Uint8Array` writes on Node `wasm-js`, while keeping `io.stdout`/`io.stderr` `ScriptContext`-aware (`STDOUT`/`STDERR`) for text and `batest` capture parity. Removes the `java.lang.System.out` escape hatch from `babble-zstd/cli.ba`.
  - **`MappedCursor(region: MappedRegion)`:** Stateful 64-bit little-endian (and BE) cursor (`pos`, `remaining`, `readU8`/`I8`/`U16LE`/`I16LE`/`I32LE`/`U32LE`/`I64LE`/`F32LE`/`F64LE`, `readUtf8(len)`, `skip`, `alignTo`), lifting `Cursor` from `babble-llm/gguf.ba`.
  - **Convenience & zero-alloc writers:** `io.DiscardWriter` / `io.discard`, `io.copyWithProgress(src, dst, bufSize, onProgress)`, `io.writeText(w, s, flush = false)`, `io.print`/`eprint`/`eprintln`/`readLine`, `BufferedWriter.writeChar`/`writeInt` (via `text.formatIntInto`), and `BytesWriter` delegating to `std/binary.ByteBuf` (retiring the 1-byte array allocation inside `BufferedReader.readLine`).
- **`std/net`:**
  - `Url.resolve(location: string): string` & `net.resolveUrl(base, location): string` (RFC 3986 relative URL resolution in pure `net_core.ba`).
  - Safe redirect-following in `JvmHttpClient.open`/`send` when `req.followRedirects == true`: follow 301/302/303/307/308 up to 10 hops, supporting `http`→`https` transitions, preserving `Range`, and stripping `Authorization` on cross-host redirects (retiring `openFollowingRedirects` in `babble-llm/download.ba`).
- **`std/time`:** `Duration.inSecondsDouble()` / `inMillisDouble()`, `Stopwatch(clk)` (`elapsed`, `elapsedMillis`, `lap`, `reset`), `time.stopwatch(clk = clock)`, and `time.measure(f, clk = clock)`.
- **`std/sys`:** Shared `Random` interface implemented by both `Rng` and `Lcg32`, `nextFloat(): float` on both, `nextIntBound`/`nextBool`/`getState()`/`reset(seed)` on `Lcg32` (enabling `examples/doom` to retire `DoomRng` and serialize PRNG state cleanly), and `sys.homeDir(): string?` / `sys.cacheDir(appName: string): string?` on JVM & Node overlays.

### 2.7 `BIP083-D7`: Immediate Adoption of Already-Existing `std/` & `BIP056`/`BIP081` APIs

Clean up ~545 LOC of reimplementations across all five dogfood codebases before adding any new stdlib symbols:
- **`examples/doom` (~230 LOC):** Delete dead unused `SIN_TABLE`/`COS_TABLE`/`fastSin`/`fastCos` (`math/tables.ba`), retire `tables.clampInt`/`clampDouble` (87 calls → `math.clamp`), ~45 inline `min`/`max` & 8 `abs` ternaries → `std/math`, `DEG_TO_RAD`/`degToRad` → `math.toRadians`, `dist2d` → `math.hypot`, `isFiniteDouble` → `math.isFinite`, parallel-list insertion sort (`physics.ba`) → `collections.sortBy`, `countDistinctColors` → `collections.BitSet`, `alertMonsters` FIFO → `collections.Deque`, zero-pad hack → `text.padLeft`, and ~135 LOC of manual enum↔int tables (`save.ba`, `types.ba`, `game.ba`, `doom_wasm.ba`) → `BIP056` `.ordinal`/`.value`/`.fromValue` + `BIP081` `otherwise`.
- **`babble-llm` (~90 LOC):** Retire 30-LOC hand-rolled heapsort (`nemochonk.ba` → `collections.sortArray`), 18-LOC `readStdinLine` (`main.ba` → `io.BufferedReader(io.stdin).readLine()`), `ggufDims` reverse (`collections.reverse`), manual char predicates (`tokenizer.ba` → `std/text`), manual list copies (`collections.copyOf`), nested `min`/`max` (`math.clamp`), and `containsKey`+`!` fallbacks (`BIP081` `otherwise`).
- **`babble-zstd` (~60 LOC):** Retire `readStdinChunk` (`cli.ba` → `io.stdin.read`), `parseIntStrict` (`text.parseInt`), and ~25 inline `min`/`max`/`clamp` ternaries (`std/math`).
- **`examples/raytracer` (~35 LOC):** Delete hand-rolled `absD`/`minD`/`maxD`/`clampD`/`floorInt`/lerp/dummy-`Vec3` hypot in `scenes/fractal_terrain.ba` → `std/math`; adopt `collections.copyOf` and `math.TAU`.
- **`examples/babblebabble` (~130 LOC):** Adopt `text.padLeft`, `text.repeat`, `text.isWhitespace`, `text.join`, `collections.sortBy`, `collections.copyOf`, `io.Path` (`values.ba`), `raw.replace("_", "")`, and `.contains(name)`.

---

## 3. Settled Questions

|  Question   |         Decision         |                                                                              Resolution                                                                              |
|-------------|--------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP083-Q1` | `BIP083-D1`              | Strict zero-overlap split: core-type/intrinsic additions fold into `BIP077`/`BIP078`/`BIP082`; `BIP083` stays 100% pure-`.ba` stdlib with zero dual APIs.            |
| `BIP083-Q2` | `BIP083-D1`, `BIP083-D2` | Add all three Layer-1 portable modules: `std/binary`, `std/cli`, and `std/hash` (extending `BIP051-D1` from 11 to 14 modules).                                       |
| `BIP083-Q3` | `BIP083-D2`              | `std/binary` includes `ByteBuf`, `BinaryReader`, FourCC, `ForwardBitReader`/`Writer`, and `ByteRingBuffer`; RFC 8878 `BackBitReader`/`Writer` stay in `babble-zstd`. |
| `BIP083-Q4` | `BIP083-D5`              | `std/collections` includes unboxed `IntBuf`/`ShortBuf` and `HandleTable of T`; ML-specific `TopKFloat` stays in `babble-llm`.                                        |
| `BIP083-Q5` | `BIP083-D6`              | Add explicit `io.rawStdout` / `io.rawStderr` for raw OS bytes while keeping `io.stdout` / `io.stderr` `ScriptContext`-aware for text and `batest` capture parity.    |

---

## 4. Planned Implementation Phases

```mermaid
flowchart LR
    P1["P1: Existing std/ & BIP056/081\nDogfood Cleanups (D7)"] --> P4["P4: Five-Project Dogfood\nMigration & Docs Sync"]
    P2["P2: Existing std/ Module\nExpansions & Tests (D3-D6)"] --> P4
    P3["P3: New Layer-1 std/binary,\nstd/cli, std/hash & Tests (D1, D2)"] --> P4
```

- **`BIP083-P1` — Immediate dogfood cleanups (`BIP083-D7`):** Migrate all five dogfood codebases onto already-existing `std/` modules, `BIP056` enum APIs, and `BIP081` `otherwise` (~545 LOC removed), verifying all five dogfood builds and byte-exact `examples/raytracer/assets/scene.ppm`.
- **`BIP083-P2` — Existing `std/` module expansions (`BIP083-D3`–`D6`):** Implement additions across `std/text`, `std/math` (+ `.jvm.ba`), `std/collections` (+ `.jvm.ba` + `col_trie`/`col_algos`/`col_extra`), `std/func`, `std/io` (+ `.jvm.ba`/`.wasm-js.ba` `rawStdout`/`rawStderr`), `std/net` (+ `.jvm.ba`), `std/time` (+ `.jvm.ba`), and `std/sys` (+ `.jvm.ba`/`.wasm-js.ba`), backed by `.batest.md` specs reaching `>= 90%` combined line/branch coverage in the `stdlib` JaCoCo scope across all 11 engines (`BIP067`).
- **`BIP083-P3` — New Layer-1 modules (`BIP083-D1`, `BIP083-D2`):** Implement `std/binary`, `std/cli`, and `std/hash`, register them in `StdContractTestCase` (`ALLOWED_DEPS` and `LAYER0_AND_1`, verifying zero-import `wasm-bare` compilation), delegate `io.BytesWriter` to `std/binary.ByteBuf`, and add `binary.batest.md`, `cli.batest.md`, and `hash.batest.md` (`>= 90%` coverage).
- **`BIP083-P4` — Five-project dogfood migration & docs sync:** Migrate `babble-llm`, `babble-zstd`, `examples/doom`, `examples/raytracer`, and `examples/babblebabble` onto the new `BIP083` APIs, update `README.md`, `docs/ARCHITECTURE.md`, and `docs/design/04-implemented/bip051_standard-library.md`, verify byte-exact `examples/raytracer/assets/scene.ppm`, and pass `-format -check`, Spotless, `--coverage-scope stdlib`, and `--dogfood`.
