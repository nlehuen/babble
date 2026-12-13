# BIP068: Multi-value unboxed `fastRecord` returns on WebAssembly

> [!NOTE]
> **Archived:** Prototyped and benchmarked in PR #371, then closed without merging because the measured wall-time gain (< 0.2% on `raytracer`, neutral on `babblebabble` and `babble-zstd`) did not justify the ~3,500 lines of HIR, optimizer, cross-module, and Wasm backend complexity.

- **Date:** 2026-12-12
- **Status:** Archived (prototyped and measured in PR #371; closed without merging — complexity not justified by measured wall-time impact)

## 1. Motivation

On WebAssembly 3.0 (`BIP025`), `UnboxedBorrowSpecializer` (`$unboxed`) and `InterfaceUnboxSpecializer` (`$u0`, `BIP061-I7`) already unbox `fastRecord` *parameters*, while `fastRecord` *returns* remain boxed (`struct.new $Vec3` on every non-inlined call). WebAssembly 3.0 multi-value functions can return `(result f64 f64 f64)` directly in registers/stack slots, so `BIP068` investigated adding Wasm-only `$r0` multi-value return companions inside `ScalarReplacePass`.

## 2. Prototyped design (PR #371)

A complete implementation (passing all 26 CI checks, 4-way parity, 7 JaCoCo coverage scopes, and all 11 `BIP067` engines) was built and measured:

- **HIR nodes (`Wasm`-only, gated on `PassContext.target().isWasm()`):** `HirExpr.ReturnFields` and `HirExpr.UnpackCall`, plus `HirFunction.returnFieldKinds`, `HirClass.unboxedReturnMethodFunctionIds`, `HirInterface.unboxedReturnMembers`/`unboxedReturnDefaultFunctionIds`, and `LoweringTargets.MemberSpec.returnLayout`.
- **Optimizer (`UnboxedReturnSpecializer` + `UnboxedReturnCompanionBuilder`):** Sub-pass 2b of `ScalarReplacePass` synthesized `$r0` companions for eligible non-null `fastRecord` returns (1–6 primitive fields, no `SelfTailCall`/`Try`/`Parallel`), rewrote projection-only callers via `ScalarReplacePass` and `RecordBetaReducer`, and propagated `$r0` availability across modules (`ExportedFunctionTarget` + `PassContext.externalUnboxedReturnMethods`) plus pre-synthesized `$r0` companions on exported class implementors and interface defaults.
- **Wasm backend:** `WasmMultiValueEmitter`, multi-result function signatures in `WasmProgramLinker`, `$r0` itable slots and thunks in `WasmITableGen`, and single-implementer devirtualization in `WasmMemberEmitter`.

## 3. Benchmark results (Node.js v24.14.0, `-O2`, `--experimental-wasm-exnref`)

Interleaved runs comparing `origin/master` vs. PR #371 across all three Wasm dogfood workloads:

|                             Workload                             |               Metric                | Before (`master`) |   After (PR #371) |              Delta |
|------------------------------------------------------------------|-------------------------------------|------------------:|------------------:|-------------------:|
| `examples/raytracer` (`raytracer-ppm.wasm`, 5 runs)              | Median wall time                    |           1.3374s |           1.3350s |             -0.18% |
|                                                                  | V8 nursery scavenges (`--trace-gc`) |             1,159 |             1,018 |      -141 (-12.2%) |
|                                                                  | Heap reclaimed (`--trace-gc`)       |        2,308.7 MB |        2,031.5 MB | -277.2 MB (-12.0%) |
|                                                                  | GC pause time / CPU samples         |    26.2 ms (3.0%) |    23.5 ms (2.1%) |  -2.7 ms (-0.9 pp) |
|                                                                  | `.wasm` size (`$r0` companions)     |        714 KB (0) |       736 KB (81) |     +22 KB (+3.1%) |
| `examples/babblebabble` (`babblebabble-playground.wasm`, 5 runs) | Median / mean wall time             | 0.1667s / 0.1681s | 0.1675s / 0.1679s |    +0.44% / -0.13% |
|                                                                  | Heap reclaimed / GC time            | 158.6 MB / 4.4 ms | 157.8 MB / 4.1 ms |    -0.8 MB (-0.5%) |
|                                                                  | `.wasm` size (`$r0` companions)     |        1.2 MB (0) |       1.2 MB (24) |                ~0% |
| `babble-zstd` (`zstd-selftest.wasm`, 7 runs)                     | Median / mean wall time             | 0.0416s / 0.0412s | 0.0413s / 0.0417s |    -0.81% / +1.22% |
|                                                                  | Heap reclaimed / GC time            |  11.9 MB / 1.1 ms |  11.7 MB / 1.3 ms |    -0.2 MB (-1.7%) |
|                                                                  | `.wasm` size (`$r0` companions)     |        403 KB (0) |        415 KB (7) |     +12 KB (+3.0%) |

## 4. Decision: archive without merging

- **Why wall time barely moved:** On `raytracer`, cross-module `$r0` eliminated 277 MB of short-lived `Vec3` allocations (`Vec3.randomUnitVector$r0`, `Vec3.randomInUnitDisk$r0`, `Vec3.unit$r0`, `Camera.traceRay$r0`, `Background.sample$r0`), cutting V8 nursery GC by 12%, but V8's generational nursery scavenge accounts for only ~2–3% of total execution time, while ~75% of CPU is spent in BVH/Sphere `hit` returning nullable `HitRecord?` (ineligible for non-null multi-value unpacking). On `babblebabble` and `babble-zstd`, hot loops operate primarily on boxed `any?` values / `Map`s or primitive `byte[]`/`int[]` arrays rather than short-lived primitive records.
- **Complexity cost:** Maintaining ~3,500 lines across 2 new HIR nodes, ~20 optimizer/analysis passes, cross-module export plumbing, and Wasm itable/thunk generation is not justified for a < 0.2% wall-time improvement and +3% `.wasm` code size.
- **When to revisit:** Worth revisiting only if Wasm profiling on a future allocation-bound numeric workload (e.g. `BIP033` tensors or nullable-record `(i32, fields...)` unpacking for `HitRecord?`) shows WasmGC allocation dominating wall time.
