# BIP060: `babble-zstd` — Pure-Babble Zstandard (RFC 8878) Compression Module

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 060                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
| **Date**          | 2026-12-06                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| **Status**        | Decided (`BIP060-D1`–`BIP060-D10` settled; `BIP060-P1`–`BIP060-P8` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Depends on**    | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](../04-implemented/bip025_compile-to-wasm.md)), exception handling ([bip028_exception-handling.md](../04-implemented/bip028_exception-handling.md)), pattern matching ([bip038_pattern-matching.md](../04-implemented/bip038_pattern-matching.md)), standard library & native bitwise operators ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)), unified 2×3 capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](../04-implemented/bip053_unified-capabilities-alias-heap-and-typed-tree.md)), multi-module Maven & `babble-maven-plugin` ([bip055_multi-module-maven-and-babble-plugin.md](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)), and enumerations ([bip056_enums.md](../04-implemented/bip056_enums.md)) |
| **Scope**         | Standalone Maven module `babble-zstd/` (`org.babblelang:babble-zstd`) implementing full RFC 8878 Zstandard decompression and compression (levels `1..19`, raw & formatted `0xEC30A437` dictionaries, concatenated & skippable frames, XXH64 content checksums, zero-allocation backpressure `step(...)` + allocating `feed`/`write`/`flush`/`finish` streaming) in 100% pure portable `wasm-bare`-clean Babble using `BIP056` enums, accompanied by a `babble-runtime`-only Java API facade (`BabbleZstd` via `Launcher.open`), a standalone `babble-zstd-cli.jar` (`babble:package-jar`), Wasm 3.0 (`wasm-bare` & Node `wasm-js`) verification, and continuous bidirectional differential fuzzing against Meta's reference C `libzstd` via test-only `zstd-jni`                                                                              |
| **Compatibility** | Purely additive standalone Maven module outside the core 8-module reactor (`babble-parent`). Zero changes to `babble-runtime`, `babble-core`, `std/`, or existing tests; zero new runtime dependencies anywhere in the repository.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |

---

## 1. Motivation & Design Rationale

### 1.1 Why a Pure-Babble Zstandard Library?

Babble now has native C/Java bitwise operators (`BIP051`), portable single-instruction bit intrinsics in `std/math` (`leadingZeros`, `trailingZeros`, `bitCount`, `rotateLeft`, `rotateRight`), strict 2×3 reference capabilities (`BIP053`), first-class nominal `enum`s with exhaustive `match` compiling to JVM `TABLESWITCH` and WasmGC `br_table` (`BIP056`), a WebAssembly 3.0 (`wasm-js` / `wasm-bare`) backend (`BIP025`), and a full Maven build plugin (`babble-maven-plugin`, `BIP055`).

Porting **Zstandard (RFC 8878)** end-to-end in pure Babble delivers both a practical compression library and a demanding real-world systems workload:

1. **Bit-level systems programming benchmark**: backward bitstreams, FSE table construction & normalization, canonical length-limited Huffman trees, LZ77 hash-chain/lazy match finding, sliding ring windows, and 64-bit XXH64 hashing exercise Babble's integer arithmetic, primitive arrays, optimizer (`-O1`/`-O2` bounds/CVRP/BCE), and WasmGC codegen far more thoroughly than microbenchmarks.
2. **Full `babble-maven-plugin` & `ProgramIndex` dogfooding**: builds a real dual-use Maven library JAR (pre-compiled JVM bytecode + bundled `.ba` sources + `META-INF/babble-program.properties`), a `babble-runtime`-only Java facade using `Launcher.open(...)` with zero compiler dependency at runtime, a standalone executable CLI JAR (`babble:package-jar`), and zero-import `wasm-bare` + Node `wasm-js` bundles (`babble:compile-wasm`).
3. **Byte-exact external oracle**: RFC 8878 interoperability against Meta's reference C `libzstd` (via test-only `zstd-jni`) provides an uncompromising correctness oracle across every Babble execution mode (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-bare`, `wasm-js`).

### 1.2 Why a Standalone `babble-zstd` Maven Module Instead of `std/zstd`?

Per [`BIP051`](../04-implemented/bip051_standard-library.md) §1.2–1.3, Babble's standard library (`std/...`) is intentionally kept small, orthogonal, and free of application formats and codecs. Placing Zstandard in its own standalone Maven module `babble-zstd/` (alongside `examples/babblebabble/` and `examples/raytracer/`, following [`BIP055`](../04-implemented/bip055_multi-module-maven-and-babble-plugin.md)) provides five architectural benefits:

1. **Preserves `std/` minimality**: `babble-core` stays free of ~4,000 LOC of compression codec code, and the core 8-module reactor build time and `-Pbatest` `stdlib` coverage gate remain unaffected.
2. **Enables direct `babble-maven-plugin` builds**: because a Maven module inside the root `<modules>` reactor cannot invoke same-reactor `babble-maven-plugin` during `mvn test`, keeping `babble-zstd/pom.xml` as a standalone Maven project verified after `mvn install -DskipTests` lets it execute `format-check`, `compile`, `package-jar`, and `compile-wasm` directly in its own build lifecycle.
3. **Isolates test-only `zstd-jni`**: `com.github.luben:zstd-jni` lives strictly as `<scope>test</scope>` inside `babble-zstd/pom.xml`, adding zero dependencies to `babble-parent` or any core module.
4. **Ships a `babble-runtime`-only library JAR**: Java callers can depend on `org.babblelang:babble-zstd` and pull only `babble-runtime` (`java.base`-only) at runtime, invoking pre-compiled Babble bytecode directly through `Launcher.open(...)`.
5. **Unlocks unrestricted `BIP056` enum adoption**: internal RFC 8878 wire tags (`BlockType`, `LiteralsBlockType`, `SymbolMode`) and the streaming `DecoderState` machine can all be modeled as first-class `enum` / `enum of int` types with exhaustive `match` (`TABLESWITCH` / WasmGC `br_table`) without adding unexported `m$valueOf` branches to `babble-core`'s `stdlib` JaCoCo scope.

### 1.3 Goals and Non-Goals

**Goals (`BIP060-D1`–`D10`):**

1. Full RFC 8878 decoder and encoder in 100% pure portable Babble (`zstd/*.ba`), strictly byte-oriented (`array of byte`), importing only implicit `std/atoms` and `std/math`, with zero host imports on `wasm-bare`.
2. Compression levels `1..19` across five `CompressionStrategy` tiers (`FAST`, `DFAST`, `GREEDY`, `LAZY`, `LAZY2`), capped at an 8 MiB window (`windowLog <= 23`) with adaptive small-input table scaling.
3. Both raw content dictionaries and formatted RFC 8878 §5 (`0xEC30A437`) dictionaries for decompression and compression, with `libzstd`-compatible `dictId` validation.
4. Dual-layer streaming API: zero-allocation caller-buffered `step(...) -> StepResult` backpressure core plus ergonomic allocating `feed`/`write`/`flush`/`finish` wrappers returning `mut unique array of byte`.
5. Three first-class entrypoints: Babble library (`import("zstd/zstd.ba")`), `babble-runtime`-only Java API facade (`org.babblelang.zstd.BabbleZstd`), and standalone `zstd`-like CLI JAR (`babble-zstd-cli.jar`).
6. Continuous bidirectional differential fuzzing against Meta's reference C `libzstd` (`zstd-jni`, test scope only), 6-mode parity (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-bare`, Node `wasm-js`), and CI integration (`dogfood-examples` and `ci_gate.sh --dogfood`).

**Non-goals:**

- **Not part of `std/...`**: `babble-zstd` is an external library module, not an embedded `std/` module.
- **No optimal-parsing ultra tiers (`BTOPT`/`BTULTRA`, levels `20..22`) or negative fast levels (`-5..-1`)**: levels `1..19` with `FAST`..`LAZY2` provide the speed/ratio sweet spot without ~700+ LOC of binary-tree dynamic-programming parser complexity.
- **No dictionary training algorithm (`ZstdDictTrainer` / FastCover)**: `babble-zstd` consumes raw and pre-trained formatted dictionaries produced by `zstd --train` or `libzstd`; dictionary training remains out of scope.
- **No multi-threaded block compression**: stays single-threaded and portable until `BIP043` (`std/parallel`) lands.
- **No `std/text` UTF-8 string wrappers in the core**: callers encode/decode strings with `std/text` before/after passing `array of byte`, keeping the core's dependency graph minimal (`std/atoms` + `std/math` only).

---

## 2. Settled Design Decisions (`BIP060-D1`–`D10`)

|      ID      |                          Decision                           |                                                                                                                                                                                             Summary                                                                                                                                                                                              |
|--------------|-------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP060-D1`  | **Standalone `babble-zstd/` Maven module**                  | Lives at `babble-zstd/pom.xml` (`org.babblelang:babble-zstd`, outside root `<modules>`), built via `babble-maven-plugin` (`format-check`, `compile`, `package-jar`, `compile-wasm`) after `mvn install -DskipTests`, and verified in `.github/workflows/maven.yml` (`dogfood-examples`) and `src/tools/ci_gate.sh --dogfood`.                                                                    |
| `BIP060-D2`  | **Pure byte-oriented `wasm-bare` core**                     | Core sources under `babble-zstd/src/main/babble/zstd/` (excluding `cli.ba`) import only implicit `std/atoms` and `std/math` (`leadingZeros`, `rotateLeft`), stay strictly byte-oriented (`array of byte`), keep XXH64 internal (`xxhash.ba`), export `compressBound(srcSize: int): int`, and compile to `wasm-bare` with zero host imports.                                                      |
| `BIP060-D3`  | **Full RFC 8878 frame, multi-frame & skippable support**    | Supports single & concatenated frames, skippable frames (`0x184D2A50..0x184D2A5F`), `inspectFrame`, and `writeSkippableFrame(payload, variant = 0)`. Literally 0-byte input to `decompress` returns an empty `array of byte (0)` (matching `libzstd` `ZSTD_decompress` and `Decoder` parity); `inspectFrame` throws `TRUNCATED` on 0 bytes.                                                      |
| `BIP060-D4`  | **Levels `1..19` & 5 strategies, 8 MiB window cap**         | Supports `MIN_LEVEL = 1`, `DEFAULT_LEVEL = 3`, `MAX_LEVEL = 19` across 5 ordered `CompressionStrategy` tiers (`FAST`, `DFAST`, `GREEDY`, `LAZY`, `LAZY2`), capped at 8 MiB window (`windowLog <= 23`), with automatic small-input `hashLog`/`chainLog` shrinking so small buffers stay fast under `interpret` and Wasm.                                                                          |
| `BIP060-D5`  | **Zero-alloc `step()` core + allocating wrappers**          | Both `Decoder` and `Encoder` implement a zero-allocation caller-buffered core (`step(src, srcOff, srcLen, dst, dstOff, dstLen): StepResult(consumed, produced, done)`, plus `flushStep`/`finishStep` on `Encoder`) backed by an internal `pendingOut` cursor, with ergonomic allocating wrappers (`feed`/`write`/`flush`/`finish` returning `mut unique array of byte`) layered directly on top. |
| `BIP060-D6`  | **Raw & formatted dictionaries (`libzstd` `dictId` rules)** | Exposes `dictionary(data)` (auto-detecting `0xEC30A437` formatted vs raw content) and `rawDictionary(data)` (forcing raw content even if data starts with `0xEC30A437`). Decompression follows `libzstd`: reject missing dict when `frame.dictId != 0` and reject conflicting non-zero `dictId`s (`DICTIONARY_MISMATCH`); allow raw dict (`dictId == 0`) or omitted frame `dictId`.              |
| `BIP060-D7`  | **Zip-bomb safety limits & `contentSize` enforcement**      | `DEFAULT_MAX_WINDOW_SIZE = 134217728` (128 MiB, `windowLog = 27`, matching `libzstd`); `DEFAULT_MAX_OUTPUT_SIZE = 268435456` (256 MiB) on one-shot `decompress`/`decompressSlice`; unlimited (`-1L`) default on streaming `Decoder` (both overridable, throwing `LIMIT_EXCEEDED`). Streaming `Encoder(contentSize = N)` enforces declared `contentSize >= 0L` with `CONTENT_SIZE_MISMATCH`.      |
| `BIP060-D8`  | **Full `BIP056` `enum` & exhaustive `match` adoption**      | Uses native symbolic `enum`s for public discriminants (`ZstdErrorKind`, `FrameKind`, `CompressionStrategy`) and native `enum` / `enum of int` for internal RFC 8878 wire tags & state machines (`BlockType`, `LiteralsBlockType`, `SymbolMode`, `DecoderState`), lowering every hot dispatch to JVM `TABLESWITCH` and WasmGC `br_table`.                                                         |
| `BIP060-D9`  | **Three entrypoints (Babble, Java facade, CLI JAR)**        | Ships (1) Babble library `import("zstd/zstd.ba")` (pre-compiled `.class` + bundled `.ba` resources), (2) thin `babble-runtime`-only Java facade (`org.babblelang.zstd.BabbleZstd` loading pre-compiled `zstd/zstd.ba` via `Launcher.open`), and (3) standalone executable CLI JAR `babble-zstd-cli.jar` (`zstd/cli.ba` via `babble:package-jar`).                                                |
| `BIP060-D10` | **Test-only `zstd-jni` oracle & 6-mode parity**             | Adds `com.github.luben:zstd-jni` strictly in `<scope>test</scope>` inside `babble-zstd/pom.xml` for continuous bidirectional differential fuzzing against Meta's reference C `libzstd`, alongside multi-mode parity tests across `interpret`, `-O0`, `-O1`, `-O2`, `wasm-bare` (zero host imports), and Node `wasm-js`.                                                                          |

---

## 3. Architecture & Module Dependency Graph

### 3.1 Acyclic Internal Module DAG

Every `.ba` file under `babble-zstd/src/main/babble/zstd/` stays comfortably below `1,000` LOC (well under the repository's `1,250`-line soft limit) and passes `babble:format-check`.

```mermaid
flowchart TD
    subgraph CORE["Pure Portable Core (wasm-bare zero-imports; imports std/math only)"]
        zstd["zstd/zstd.ba<br/>Public facade (~240 LOC)"]
        common["zstd/common.ba<br/>Enums, errors, constants, LE I/O, bitstreams, tables (~380 LOC)"]
        xxhash["zstd/xxhash.ba<br/>Internal XXH64 one-shot & streaming (~220 LOC)"]
        fse["zstd/fse.ba<br/>FSE tables, predefined dists, dec/enc/norm (~560 LOC)"]
        huff["zstd/huff.ba<br/>Huffman build, weight codec, 1/4-stream (~560 LOC)"]
        dict["zstd/dict.ba<br/>Raw & 0xEC30A437 formatted dict parse (~290 LOC)"]
        seq["zstd/seq.ba<br/>Block literals & sequences decode/exec (~480 LOC)"]
        lz77["zstd/lz77.ba<br/>Levels 1..19 match finder, rep offsets, seq enc (~620 LOC)"]
        decode["zstd/decode.ba<br/>Frame header, RingWindow, step() & feed() Decoder (~540 LOC)"]
        encode["zstd/encode.ba<br/>Frame/block emit, step() & write() Encoder (~540 LOC)"]
    end

    subgraph HOSTS["Host Entrypoints (separate from wasm-bare core)"]
        cli["zstd/cli.ba<br/>Standalone zstd CLI (std/io + std/sys) -> babble-zstd-cli.jar"]
        wasm["zstd/wasm_selftest.ba<br/>Wasm 3.0 parity entrypoint -> zstd-selftest.wasm / .mjs"]
        java["org.babblelang.zstd.BabbleZstd<br/>Thin babble-runtime-only Java facade (Launcher.open)"]
    end

    zstd --> common
    zstd --> dict
    zstd --> decode
    zstd --> encode
    decode --> common
    decode --> xxhash
    decode --> fse
    decode --> huff
    decode --> dict
    decode --> seq
    seq --> common
    seq --> fse
    seq --> huff
    dict --> common
    dict --> fse
    dict --> huff
    huff --> common
    huff --> fse
    fse --> common
    encode --> common
    encode --> xxhash
    encode --> fse
    encode --> huff
    encode --> dict
    encode --> lz77
    lz77 --> common
    lz77 --> fse

    cli --> zstd
    wasm --> zstd
    java -.->|"Launcher.open / ProgramIndex"| zstd
```

### 3.2 Babble Language & Portability Invariants

- **Decimal literals only**: Babble's grammar (`Babble.g4`) has decimal `INT` and `LONG_LIT` tokens without `0x` hex prefixes. All RFC 8878 constants and XXH64 primes are written as verified signed two's-complement decimal literals with hex annotations in `;;` comments:
  - `ZSTD_MAGIC: int = -47205080` (`0xFD2FB528`)
  - `SKIPPABLE_MAGIC_BASE: int = 407710288` (`0x184D2A50`), `SKIPPABLE_MAGIC_MASK: int = -16` (`0xFFFFFFF0`)
  - `DICT_MAGIC: int = -332356553` (`0xEC30A437`)
  - `PRIME64_1 = -7046029288634856825L` (`0x9E3779B185EBCA87`), `PRIME64_2 = -4417276706812531889L` (`0xC2B2AE3D27D4EB4F`), `PRIME64_3 = 1609587929392839161L` (`0x165667B19E3779F9`), `PRIME64_4 = -8796714831421723037L` (`0x85EBCA77C2B2AE63`), `PRIME64_5 = 2870177450012600261L` (`0x27D4EB2F165667C5`)
- **Single-instruction portable bit intrinsics**: `highestBit32(x)` uses `31 - math.leadingZeros(x)` (`i32.clz` on Wasm, `Integer.numberOfLeadingZeros` intrinsic on JVM), and XXH64 uses `math.rotateLeft(v, r)` (`i64.rotl` / `Long.rotateLeft`).
- **Signed byte/int/long hygiene**: unsigned byte reads use `int(buf.get(i)) & 255`; signed byte writes use `u8 = fn axiom pure nothrow (v: int): byte -> (byte((v << 24) >> 24))`; unsigned 64-bit comparisons use sign-bit flip `a ^ (1L << 63) < b ^ (1L << 63)`.
- **Capabilities (`BIP053`)**: read-only input parameters take `array of byte` (default `const`); allocating outputs return `mut unique array of byte`; streaming `Decoder`/`Encoder` state methods carry `mut` with zero `io` effect.

---

## 4. Public API Specification

### 4.1 Pure Babble Library (`babble-zstd/src/main/babble/zstd/zstd.ba`)

```babble
;; Constants
export def MIN_LEVEL: int = 1
export def DEFAULT_LEVEL: int = 3
export def MAX_LEVEL: int = 19
export def MAX_BLOCK_SIZE: int = 131072
export def DEFAULT_MAX_WINDOW_SIZE: int = 134217728   ;; 128 MiB (windowLog 27, matching libzstd)
export def DEFAULT_MAX_OUTPUT_SIZE: int = 268435456   ;; 256 MiB (one-shot decompress default)

;; First-class BIP056 symbolic enums (exhaustive match -> TABLESWITCH / br_table)
export def ZstdErrorKind = enum (
    def CORRUPTION
    def TRUNCATED
    def CHECKSUM_MISMATCH
    def CONTENT_SIZE_MISMATCH
    def DICTIONARY_MISMATCH
    def DICTIONARY_CORRUPT
    def LIMIT_EXCEEDED
    def INVALID_ARGUMENT
)

export def FrameKind = enum (
    def STANDARD
    def SKIPPABLE
)

;; Declaration-ordered strategy tiers (FAST < DFAST < GREEDY < LAZY < LAZY2)
export def CompressionStrategy = enum (
    def FAST
    def DFAST
    def GREEDY
    def LAZY
    def LAZY2
)

;; Structured error, frame metadata, and streaming progress records
export def ZstdError = record (
    kind: ZstdErrorKind,
    message: string,
    offset: int = -1
) ()

export def FrameInfo = record (
    kind: FrameKind,
    skippableSize: long,
    windowSize: long,
    contentSize: long?,
    hasChecksum: bool,
    dictId: int,
    headerSize: int
) ()

export def StepResult = record (
    consumed: int,
    produced: int,
    done: bool
) ()

;; Dictionaries (auto-detect formatted 0xEC30A437 vs raw; or force raw content)
export def Dictionary = ...       ;; exposes id(): int, isFormatted(): bool, contentSize(): int
export def dictionary = fn (data: array of byte): Dictionary -> (...)
export def rawDictionary = fn (data: array of byte): Dictionary -> (...)

;; Utilities
export def strategyForLevel = fn (level: int): CompressionStrategy -> (...)
export def compressBound = fn (srcSize: int): int -> (...)
export def writeSkippableFrame = fn (payload: array of byte, variant: int = 0): mut unique array of byte -> (...)
export def inspectFrame = fn (data: array of byte, offset: int = 0, len: int = -1): FrameInfo -> (...)

;; One-shot API (strictly byte-oriented, pure, zero host deps)
export def compress = fn (
    data: array of byte,
    level: int = 3,
    checksum: bool = false,
    dict: Dictionary? = null
): mut unique array of byte -> (...)

export def compressSlice = fn (
    data: array of byte,
    offset: int,
    len: int,
    level: int = 3,
    checksum: bool = false,
    dict: Dictionary? = null
): mut unique array of byte -> (...)

export def decompress = fn (
    data: array of byte,
    dict: Dictionary? = null,
    maxOutputSize: int = 268435456,
    maxWindowSize: int = 134217728
): mut unique array of byte -> (...)

export def decompressSlice = fn (
    data: array of byte,
    offset: int,
    len: int,
    dict: Dictionary? = null,
    maxOutputSize: int = 268435456,
    maxWindowSize: int = 134217728
): mut unique array of byte -> (...)

;; Streaming Decoder: zero-alloc step() core + allocating feed()/finish() wrappers
export def Decoder = class (
    dict: Dictionary? = null,
    maxOutputSize: long = -1L,
    maxWindowSize: int = 134217728
) (
    def step: fn mut (
        src: array of byte, srcOff: int, srcLen: int,
        dst: mut array of byte, dstOff: int, dstLen: int
    ): StepResult
    def feed: fn mut (src: array of byte, offset: int = 0, len: int = -1): mut unique array of byte
    def finish: fn mut (): mut unique array of byte
    def reset: fn mut (dict: Dictionary? = null): null
    def hasPendingOutput: fn (): bool
    def bytesWritten: fn (): long
    def isAtFrameBoundary: fn (): bool
)
export def decoder = fn (
    dict: Dictionary? = null,
    maxOutputSize: long = -1L,
    maxWindowSize: int = 134217728
): mut unique Decoder -> (...)

;; Streaming Encoder: zero-alloc step()/flushStep()/finishStep() + allocating write()/flush()/finish()
export def Encoder = class (
    level: int = 3,
    checksum: bool = false,
    dict: Dictionary? = null,
    contentSize: long = -1L
) (
    def step: fn mut (
        src: array of byte, srcOff: int, srcLen: int,
        dst: mut array of byte, dstOff: int, dstLen: int
    ): StepResult
    def flushStep: fn mut (dst: mut array of byte, dstOff: int, dstLen: int): StepResult
    def finishStep: fn mut (dst: mut array of byte, dstOff: int, dstLen: int): StepResult
    def write: fn mut (src: array of byte, offset: int = 0, len: int = -1): mut unique array of byte
    def flush: fn mut (): mut unique array of byte
    def finish: fn mut (): mut unique array of byte
    def reset: fn mut (dict: Dictionary? = null, contentSize: long = -1L): null
    def hasPendingOutput: fn (): bool
    def bytesRead: fn (): long
)
export def encoder = fn (
    level: int = 3,
    checksum: bool = false,
    dict: Dictionary? = null,
    contentSize: long = -1L
): mut unique Encoder -> (...)
```

### 4.2 `babble-runtime`-Only Java API Facade (`org.babblelang.zstd`)

`babble-zstd` ships a thin Java API under `org.babblelang.zstd` whose sole runtime dependency is `org.babblelang:babble-runtime` (`java.base`-only, zero `babble-core` compiler dependency). It loads the pre-compiled `zstd/zstd.ba` module once via `Launcher.open(BabbleZstd.class.getClassLoader(), ...)` reading `META-INF/babble-program.properties`:

- `BabbleZstd`: static `compress`, `decompress`, `compressBound`, `writeSkippableFrame`, `inspectFrame`, `dictionary`, `rawDictionary`, `newDecoder`, `newEncoder`.
- `ZstdDictionary`, `ZstdFrameInfo`, `ZstdStepResult`, `ZstdDecoder`, `ZstdEncoder`.
- `ZstdException` (unchecked `RuntimeException` wrapping Babble `ZstdError` with `kind()`, `offset()`, and `getMessage()`).

### 4.3 Standalone CLI JAR (`zstd/cli.ba` → `babble-zstd-cli.jar`)

Packaged via `babble:package-jar` (`classifier = cli`, `<mainScript>zstd/cli.ba</mainScript>`), using `std/io` and `std/sys` on top of `zstd/zstd.ba`:

|         Flag         |                                    Behavior                                     |
|----------------------|---------------------------------------------------------------------------------|
| `-d`, `--decompress` | Decompress mode (default is compress).                                          |
| `-1`..`-19`, `-l N`  | Set compression level `1..19` (default `3`).                                    |
| `-C`, `--check`      | Include 32-bit XXH64 content checksum on compression.                           |
| `-D <file>`          | Load dictionary file (auto-detecting formatted vs raw).                         |
| `-o <file>`          | Write output to `<file>` (overrides default `.zst` suffix/strip or stdout).     |
| `-c`, `--stdout`     | Write output to standard output even when reading from a file.                  |
| `-t`, `--test`       | Decompress and verify integrity/checksum without writing output.                |
| `--inspect`          | Parse and print `FrameInfo` metadata for the first frame without decompressing. |
| `-f`, `--force`      | Overwrite existing output file without error.                                   |
| `-h`, `--help`       | Print usage summary.                                                            |
| `[file]`             | Input file path (or omit / `-` to stream stdin → stdout in 64 KiB chunks).      |

---

## 5. RFC 8878 Implementation Details

### 5.1 Frame Header, Blocks & Checksum (`decode.ba`, `encode.ba`, `xxhash.ba`)

- **Frame Header (RFC 8878 §3.1.1.1)**:
  - Magic `0xFD2FB528` (`-47205080`) or skippable `0x184D2A50..0x184D2A5F`.
  - FHD byte: validates reserved bit (`bit 3 == 0`) and unused bit (`bit 4 == 0`, throwing `CORRUPTION` if non-zero), decodes `Frame_Content_Size_Flag` (bits 6..7), `Single_Segment_Flag` (bit 5), `Content_Checksum_Flag` (bit 2), and `Dictionary_ID_Flag` (bits 0..1).
  - `Window_Descriptor` (present when `Single_Segment_Flag == 0`): `exponent = byte >>> 3`, `mantissa = byte & 7`, `windowBase = 1L << (10 + exponent)`, `windowSize = windowBase + (windowBase >>> 3) * mantissa`; validated against `maxWindowSize` (`LIMIT_EXCEEDED`).
  - `Dictionary_ID`: `0`, `1`, `2`, or `4` bytes LE.
  - `Frame_Content_Size`: `0`, `1`, `2` (`+ 256` per RFC 8878 §3.1.1.1.4!), `4`, or `8` bytes LE.
- **Blocks (RFC 8878 §3.1.1.2)**:
  - 3-byte LE header: `lastBlock = h & 1`, `blockType = BlockType.fromValue((h >>> 1) & 3)` (`RAW = 0`, `RLE = 1`, `COMPRESSED = 2`, `RESERVED = 3` → `CORRUPTION`), `blockSize = h >>> 3` (must be `<= min(131072, windowSize)`).
- **XXH64 Checksum (RFC 8878 §3.1.1)**:
  - Streaming 4-lane `Xxh64State` (seed `0L`) updated incrementally per decoded/encoded block; frame footer holds the lower 32 bits in little-endian order.

### 5.2 Bitstreams, FSE & Canonical Huffman (`common.ba`, `fse.ba`, `huff.ba`)

- **Backward Bitstream (`BackBitReader` / `BackBitWriter`)**:
  - Last byte must be non-zero (`0` → `CORRUPTION`); sentinel `1` bit located via `math.leadingZeros(lastByte & 255) - 24` padding bits skipped.
  - 64-bit accumulator refilled 1–7 bytes at a time; zero-bit reads return `0` without shifting; stream end must leave exact 0 unread bits (`CORRUPTION` on underflow/leftover bits).
- **FSE (`fse.ba`, RFC 8878 §4.1)**:
  - Variable-width forward bitstream header reader & writer (handles `prob == -1`, `prob == 0` with chained 2-bit zero-repeat runs, and `prob == v - 1` with small/threshold/large encoding).
  - Decode table construction with spread step `(tableSize >>> 1) + (tableSize >>> 3) + 3`, `-1` entries placed descending from `tableSize - 1`, validating sum `== tableSize` and final position `== 0`.
  - Predefined default tables cached once: `LL_DEFAULT` (AL=6, 36 symbols), `ML_DEFAULT` (AL=6, 53 symbols), `OF_DEFAULT` (AL=5, 29 symbols).
  - Encoder normalization (`normalizeCounts`) guarantees every non-zero symbol receives `-1` or `>= 1` and sum equals `1 << accuracyLog` (`<= maxAccLog`).
  - Interleaved 2-state FSE codec (`maxSym = 12`, `maxAccLog = 6`) for compressed Huffman weight headers.
- **Huffman (`huff.ba`, RFC 8878 §4.2)**:
  - Weight headers: `header < 128` (FSE-compressed weights of length `header`) or `header >= 128` (direct 4-bit nibbles for `header - 127` symbols); validates `maxBits <= 11`, Kraft sum strictly `< 2^maxBits`, and exact power-of-two remainder for the implicit last symbol.
  - 1-stream and 4-stream decoding/encoding (4-stream 6-byte LE jump table splitting `regenSize` into 3 segments of `(regenSize + 3) / 4` plus remainder).
  - Length-limited canonical Huffman encoder strictly bounding code lengths to `<= 11` bits via canonical weight clamping + Kraft balance adjustment, picking the smaller of direct 4-bit vs FSE-compressed weight headers.

### 5.3 Sequences, Repeat Offsets & LZ77 (`seq.ba`, `lz77.ba`, `dict.ba`)

- **Sequence Execution (RFC 8878 §3.1.1.3.2 & §3.1.1.5)**:
  - Extra bits read in strict **OF → ML → LL** order; FSE states updated (for all sequences except the last) in **LL → ML → OF** order.
  - Repeat offset resolution:
    - `ofBits > 1`: `offset = ofVal`, shift `(rep3, rep2, rep1) = (rep2, rep1, offset)`.
    - `ofVal` in `1..3` (`ofBits <= 1`): when `ll > 0`, `1/2/3 → rep1/rep2/rep3`; when `ll == 0`, `1/2/3 → rep2/rep3/(rep1 - 1)` (with `rep1 - 1 > 0` check), updating `(rep1, rep2, rep3)` per RFC 8878 §3.1.1.5.
  - Match execution copies across dictionary prefix history when `offset > producedBytes` (within `windowSize`) and handles overlapping RLE-style copies (`offset < matchLen`).
- **LZ77 Levels `1..19` (`lz77.ba`)**:
  - `CompressionStrategy.FAST` (1–2): single-probe hash table (`windowLog 19..20`).
  - `CompressionStrategy.DFAST` (3–4): short + long dual hash probe (`windowLog 20..21`).
  - `CompressionStrategy.GREEDY` (5–6): bounded hash chain (`windowLog 21`).
  - `CompressionStrategy.LAZY` (7–12): hash chain + 1-step lazy evaluation (`windowLog 21..22`).
  - `CompressionStrategy.LAZY2` (13–19): deeper hash chain + 2-step lazy evaluation (`windowLog 22..23`, 8 MiB cap).
  - Adaptive `hashLog`/`chainLog` shrinking for small inputs prevents allocating megabyte hash tables on tiny messages.
- **Streaming `step()` Backpressure (`decode.ba`, `encode.ba`)**:
  - `Decoder` maintains a bounded `RingWindow` (`<= windowSize`), block staging buffer (`<= 128 KiB`), and a `pendingOut` slice cursor `(pendingBuf, pendingPos, pendingEnd)`. Every `step(...)` call first drains `pendingOut` into caller `dst`, advancing the `DecoderState` FSM only when `pendingOut` is empty — guaranteeing bounded O(window) memory and zero per-call allocation even when a 10-byte RLE block expands to 128 KiB into a 17-byte `dst`.
  - `Encoder` mirrors the same `pendingOut` cursor across `step`, `flushStep`, and `finishStep`.

---

## 6. Phased Implementation Plan (`BIP060-P1`–`P8`)

|      Phase      |                          Scope                           |                                                                                                                                                                                  Key Deliverables                                                                                                                                                                                   |
|-----------------|----------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP060-P1`** | **Maven module skeleton, core primitives & XXH64**       | `babble-zstd/pom.xml` (`babble-runtime` runtime dep; `babble-maven-plugin` goals; test-only `zstd-jni`), `zstd/common.ba` (all `BIP056` enums, error/info/step records, constants, LE codecs, LL/ML/OF tables, `ByteBuf`, `BackBitReader`/`BackBitWriter`, `compressBound`, `writeSkippableFrame`), and `zstd/xxhash.ba`.                                                           |
| **`BIP060-P2`** | **Entropy codecs (FSE & Huffman)**                       | `zstd/fse.ba` (decode/encode tables, predefined LL/ML/OF tables, table header codec, count normalizer, 2-state weight codec) and `zstd/huff.ba` (direct/FSE weights, 1/4-stream decode & encode, length-limited `<= 11`-bit canonical tree builder).                                                                                                                                |
| **`BIP060-P3`** | **Dictionary support**                                   | `zstd/dict.ba` (`Dictionary`, `parseDictionary` for formatted `0xEC30A437` & raw dicts, `rawDictionary`, preloaded Huffman/FSE decode & encode tables, repeat offset validation, prefix content).                                                                                                                                                                                   |
| **`BIP060-P4`** | **Decoder pipeline & zero-alloc streaming `Decoder`**    | `zstd/seq.ba` (literals section, FSE sequences, repeat-offset execution, dictionary prefix & overlapping copy) and `zstd/decode.ba` (`parseFrameHeader`, `inspectFrame`, `RingWindow`, `Decoder` with `step`/`feed`/`finish`/`reset`, one-shot `decompress`/`decompressSlice`).                                                                                                     |
| **`BIP060-P5`** | **Encoder pipeline, LZ77 levels & streaming `Encoder`**  | `zstd/lz77.ba` (levels `1..19` across `FAST`..`LAZY2`, adaptive small-input scaling, dictionary prefix seeding, repeat offsets, cheapest-mode sequence encoding) and `zstd/encode.ba` (Raw/RLE/Compressed block selection, frame header writer, `Encoder` with `step`/`flushStep`/`finishStep`/`write`/`flush`/`finish`, `compress`).                                               |
| **`BIP060-P6`** | **Public facade, Java API facade, CLI & Wasm selftest**  | `zstd/zstd.ba` facade, `babble-runtime`-only Java facade (`org.babblelang.zstd.BabbleZstd` + wrappers via `Launcher.open`), `zstd/cli.ba` → `babble-zstd-cli.jar`, and `zstd/wasm_selftest.ba` → `wasm-bare` & `wasm-js`.                                                                                                                                                           |
| **`BIP060-P7`** | **Differential fuzzing, 6-mode parity & CLI/Java tests** | `ZstdDifferentialTestCase` (bidirectional `zstd-jni` fuzzing across levels `1..22` / `1..19`, `ZstdDictTrainer` formatted & raw dicts, 1-byte/random chunks & tiny-`dst` `step()` backpressure, adversarial bit-flips/truncations), `ZstdMultiModeParityTestCase` (`interpret`, `-O0`, `-O1`, `-O2`, `wasm-bare` zero-imports, Node `wasm-js`), and `ZstdJavaFacadeAndCliTestCase`. |
| **`BIP060-P8`** | **CI integration & repository documentation**            | Wire `mvn -B -f babble-zstd/pom.xml verify` + Node `zstd-selftest.mjs` into `.github/workflows/maven.yml` (`dogfood-examples`) and `src/tools/ci_gate.sh --dogfood`; add `babble-zstd/README.md`; update `README.md`, `AGENTS.md`, and `docs/ARCHITECTURE.md`; promote `BIP060` to `04-implemented/`.                                                                               |

---

## 7. Verification & Exit Criteria

- **Core build & plugin hygiene**: `mvn -B install -DskipTests` followed by `mvn -B -f babble-zstd/pom.xml verify` passes `babble:format-check`, `babble:compile` (`-O2`), `babble:package-jar` (`babble-zstd-cli.jar`), and `babble:compile-wasm` (`wasm-bare` + `wasm-js`).
- **Zero host imports on `wasm-bare`**: compiled `zstd-core-bare.wasm` / WAT contains zero `(import ...)` declarations, and `node babble-zstd/target/zstd-selftest.mjs` passes all parity assertions.
- **`babble-runtime`-only JAR**: `babble-zstd-1.0-SNAPSHOT.jar` has `org.babblelang:babble-runtime` as its sole runtime dependency, and `BabbleZstd` runs pre-compiled bytecode via `Launcher.open(...)` without `babble-core` on the runtime classpath.
- **Reference C `libzstd` interoperability**: `ZstdDifferentialTestCase` passes 100% bidirectional verification against `com.github.luben:zstd-jni` across all levels (`1..22` decode, `1..19` encode), raw & `ZstdDictTrainer` formatted dictionaries, concatenated & skippable frames, checksums, tiny-buffer `step()` backpressure, and adversarial bit-flip/truncation fuzzing (always `ZstdError`, never unhandled exceptions or hangs).
- **6-mode & CLI parity**: `interpret`, `-O0`, `-O1`, `-O2`, `wasm-bare`, and Node `wasm-js` agree identically on outputs and `ZstdErrorKind` errors; `babble-zstd-cli.jar` passes piping, file I/O, `-d`, `-1..-19`, `-C`, `-D`, `-t`, and `--inspect` tests against `zstd-jni`.
- **CI & formatting**: `mvn spotless:check`, `python3 src/tools/move_bip.py --check`, `./src/tools/ci_gate.sh --dogfood`, and GitHub Actions `maven.yml` are all green.
