# `babble-zstd` — Pure-Babble Zstandard (RFC 8878) Compression Library

`babble-zstd` (`org.babblelang:babble-zstd`) is a standalone Maven module implementing full **RFC 8878 Zstandard** decompression and compression in 100% pure, portable, `wasm-bare`-clean Babble ([BIP060](../docs/design/04-implemented/bip060_babble-zstd.md)).

## Features

- **Pure portable core** (`src/main/babble/zstd/*.ba`, excluding `cli.ba`): imports only implicit `std/atoms` and `std/math` (`leadingZeros`, `rotateLeft`), strictly byte-oriented (`array of byte`), compiles to WebAssembly 3.0 `wasm-bare` with **zero host imports**.
- **Full RFC 8878 decoding & encoding**:
  - Single & concatenated standard frames, skippable frames (`0x184D2A50`..`0x184D2A5F`), `inspectFrame`, and `writeSkippableFrame`.
  - Raw, RLE, and Compressed blocks (Raw/RLE/Compressed/Treeless Huffman 1-stream & 4-stream literals, Predefined/RLE/FSE/Repeat sequence modes, repeat offsets, overlapping matches).
  - Compression levels `1..19` across five `CompressionStrategy` tiers (`FAST`, `DFAST`, `GREEDY`, `LAZY`, `LAZY2`), capped at an 8 MiB window (`windowLog <= 23`) with adaptive small-input table scaling.
  - Raw content dictionaries (`rawDictionary`) and formatted RFC 8878 §5 (`0xEC30A437`) dictionaries (`dictionary`) with `libzstd`-compatible `dictId` validation.
  - XXH64 content checksums (`std/hash`) and configurable zip-bomb `maxWindowSize` / `maxOutputSize` limits.
- **Dual-layer streaming API**: zero-allocation caller-buffered `step(...)` / `flushStep(...)` / `finishStep(...)` backpressure core plus ergonomic allocating `feed`/`write`/`flush`/`finish` wrappers.
- **Three entrypoints**:
  1. **Babble library**: `import("zstd/zstd.ba")` (pre-compiled `.class` + bundled `.ba` resources).
  2. **`babble-runtime`-only Java API facade**: `org.babblelang.zstd.BabbleZstd` loading pre-compiled bytecode via `Launcher.open(...)` with zero `babble-core` runtime dependency.
  3. **Standalone executable CLI JAR**: `target/babble-zstd-cli.jar` (`zstd/cli.ba` packaged via `babble:package-jar`).

## Building & Verifying

First install the core Babble reactor to your local Maven repository, then build and verify `babble-zstd`:

```bash
mvn -B install -DskipTests
mvn -B -f babble-zstd/pom.xml verify
```

`mvn verify` runs:

- `spotless:check` and `babble:format-check`
- `babble:compile` (`-O2`), `babble:package-jar` (`babble-zstd-cli.jar`), `babble:compile-wasm` (`zstd-core-bare.wasm`), and `babble:test` (`src/test/babble/zstd/zstd_test.ba` across `O2` and `wasm-O2` with parity)
- `ZstdDifferentialTestCase`: bidirectional differential fuzzing against Meta's reference C `libzstd` (via test-only `com.github.luben:zstd-jni`) across levels `1..22` / `1..19`, `ZstdDictTrainer` formatted & raw dictionaries, tiny-buffer streaming backpressure, and 300 adversarial corruption/truncation trials
- `ZstdEdgeCasesAndCoverageTestCase`: RFC 8878 edge cases (sliding-window history compaction across strategies, large raw dictionary seeding, Huffman depth clamping & Kraft rebalancing, RLE/treeless/5-byte literal headers, 3-byte sequence counts, 1-byte/2-byte dictionary IDs, crafted block corruption diagnostics, and one-shot XXH64 vectors)
- `ZstdInternalAndBranchCoverageTestCase`: decoder state-machine boundary sweep, `inspectFrame` & decoder limit diagnostics, streaming encoder edge cases, dictionary repeat-offset bounds, and internal `common`/`fse`/`huff` invariant checks
- `ZstdMultiModeParityTestCase`: parity across `interpret`, `-O0`, `-O1`, `-O2`, zero-import `wasm-bare`, and Node.js `wasm-js`
- `ZstdJavaFacadeAndCliTestCase`: `babble-runtime`-only JVM classpath isolation, full Java facade overloads, and CLI flag/error verification
- `jacoco:report` & `jacoco:check`: merged unit + CLI JaCoCo coverage report in `target/site/jacoco/` (enforcing `>= 96%` line / `>= 80%` branch across `babble-zstd` and `>= 95%` line on `org.babblelang.zstd`)

## CLI Usage

```bash
# Compress / decompress files
java -jar babble-zstd/target/babble-zstd-cli.jar -9 -C input.bin
java -jar babble-zstd/target/babble-zstd-cli.jar -d input.bin.zst -o restored.bin

# Stream stdin -> stdout
cat input.bin | java -jar babble-zstd/target/babble-zstd-cli.jar -5 -C | \
    java -jar babble-zstd/target/babble-zstd-cli.jar -d > restored.bin

# Inspect frame header or verify integrity
java -jar babble-zstd/target/babble-zstd-cli.jar --inspect input.bin.zst
java -jar babble-zstd/target/babble-zstd-cli.jar -t input.bin.zst

# Use a raw or trained formatted dictionary
java -jar babble-zstd/target/babble-zstd-cli.jar -D trained.dict -C input.bin -o out.zst
java -jar babble-zstd/target/babble-zstd-cli.jar -d -D trained.dict out.zst -o restored.bin
```
