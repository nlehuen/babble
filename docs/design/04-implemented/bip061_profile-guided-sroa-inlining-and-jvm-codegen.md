# BIP061: Profile-Guided SROA, Cross-Module Inlining, and JVM Codegen Optimizations

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 061                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| **Date**          | 2026-12-06                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| **Status**        | Implemented (`BIP061-D1`–`BIP061-D7` settled; `BIP061-I1`–`BIP061-I7` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| **Depends on**    | Mandatory static typing ([bip008_static-typing.md](bip008_static-typing.md)), core types & nullability ([bip011_core-types.md](bip011_core-types.md)), `for` loops ([bip013_iterators.md](bip013_iterators.md)), plain JVM classes ([bip020_array-types.md](bip020_array-types.md)), WebAssembly 3.0 ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), immutable `def` & `var` ([bip034_immutable-def-and-mutable-var.md](bip034_immutable-def-and-mutable-var.md)), compiler splits ([bip036_compiler-simplification-and-god-class-splits.md](../06-archived/bip036_compiler-simplification-and-god-class-splits.md)), constructors `init` ([bip040_constructors.md](bip040_constructors.md)), structured parallelism ([bip043_parallelism.md](bip043_parallelism.md)), `literally` guard ([bip048_literally-optimization-guard.md](bip048_literally-optimization-guard.md)), 2×3 capabilities & `TypedTree` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), multi-module Maven layout ([bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md)), Cranelift-style `AeGraph` ([bip057_cranelift-style-acyclic-egraph.md](bip057_cranelift-style-acyclic-egraph.md)), tuples & variadic type packs ([bip059_tuples-and-variadic-type-packs.md](bip059_tuples-and-variadic-type-packs.md)), and unified diagnostics, stack traces & debug info ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md))      |
| **Amends**        | JVM bytecode compiler ([bip001_bytecode-compiler.md](../06-archived/bip001_bytecode-compiler.md)), compiler optimization passes ([bip014_optimization-passes.md](../06-archived/bip014_optimization-passes.md)), `for` loop lowering ([bip013_iterators.md](bip013_iterators.md)), plain-class runtime metadata ([bip020_array-types.md](bip020_array-types.md)), and unified `HIR` pipeline ([bip039_mir-deorbitation.md](../06-archived/bip039_mir-deorbitation.md))                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| **Scope**         | Concrete, profile-driven compiler optimizations identified by profiling `examples/raytracer` across `-O0` and `-O2` (CPU, heap allocation, HotSpot C2 inlining, bytecode, and HIR) that are **orthogonal to** — and in `BIP061-I1` directly unblock — [BIP057](bip057_cranelift-style-acyclic-egraph.md)'s Cranelift-style `AEGraph`: retiring stale `checkedType` metadata on statically-proven `def`/`var`/`assign` bindings (`LoweringAnalyzer`), transitive `classRef` forwarding in `ScalarReplacePass`, shrinking hot JVM methods below HotSpot C2's 325-byte `FreqInlineSize` cliff (`InlinePass` trivial-arg substitution, `definitelyDefined` `Classes.member` elision, `static final` immutable class methods, `ExprMeta.nonNull` `Receivers.requireScope` elision, dead `closure()`/`recurseTarget`/`this`-`checkcast` cleanup), migrating `$spec` methods, `bm$` interface bridges, and compiled fields to nominal JVM descriptors (naturally giving all-reference nominal callables binder-free `$spec` entry points), cross-module inlining of detached external `RecordNew` and tiny `final`-class receiver-local `mut` methods (`CrossModuleInlineExporter`), `$new` default-value name caching & capture-free `BabbleClass` loading, IEEE-754 scalar floating-point comparisons (`Double.compare` → `dcmpl`/`dcmpg` and Wasm `f64.*`), indexed `for`-over-`list` lowering + direct `instanceof` + `BabbleCompiledObject` interface replacing `MethodHandle` hooks in `BabbleObjects`, and automatic `$u0` unboxed-record interface/method bridges (JVM + Wasm 3.0) |
| **Compatibility** | `BIP061-I1`–`BIP061-I4` and `BIP061-I6`–`BIP061-I7` are purely internal compiler/runtime optimizations with zero surface syntax or semantic changes (byte-identical output across `Interpreter`, JVM `-O0`/`-O1`/`-O2`, and WebAssembly 3.0). `BIP061-I5` (`BIP061-D4`) aligns all six scalar `float`/`double` comparison operators (`<`, `<=`, `>`, `>=`, `==`, `!=`) to standard IEEE-754 semantics across `Interpreter`, JVM, and WebAssembly 3.0 (`NaN != NaN`, `-0.0 == +0.0`, ordered comparisons with `NaN` are `false`), while preserving `Double.compare` total order for `record.equals` (via `Operators.structuralEqual` on `any` fields), `same()`, `match` patterns, and sorting/map keys.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                             |

---

## 1. Motivation & Empirical Profiling Evidence

While Babble's `-O2` pipeline already delivers a **3.8×–6.5×** speedup over `-O0` on [`examples/raytracer`](../../../examples/raytracer/README.md), systematic profiling reveals that `-O2` still leaves a large fraction of its potential performance on the table — and that **almost all of the remaining bottlenecks sit outside `HirAeGraphPass` ([BIP057](bip057_cranelift-style-acyclic-egraph.md))**.

### 1.1 Methodology

All measurements below were collected on `HEAD` using standalone ahead-of-time JARs compiled from [`examples/raytracer/raytracer_ppm.ba`](../../../examples/raytracer/raytracer_ppm.ba) (`babblec -compile -O0` and `-compile -O2`, separating compilation cost from steady-state execution) running on OpenJDK 27 (`-Xms1g -Xmx1g -XX:+UseParallelGC`):

- **Wall-clock baselines**: identical workloads for `-O0` and `-O2` across three scenes exercising distinct subsystems:
  - `cover` (`400×225, 20 spp`): BVH traversal, `AABB.hit`, analytic `Sphere.hit`, `Lambertian`/`Metal`/`Dielectric` scattering.
  - `sdf-cube` (`400×225, 16 spp`): sphere-traced `RaymarchedSdf.hit`, deep CSG `Sdf` interface trees (`SdfTranslate`, `SdfRotateX/Y`, `SdfSmoothSubtraction`, `SdfUnion`, `SdfBoxFrame`, `SdfRoundBox`, `SdfTwist`), `MaterialField`.
  - `cornell-box` (`300×300, 32 spp`): `Quad.hit`, 6-sided `Box.hit`, `Translate`/`RotateY` rigid transforms, and Next Event Estimation (`for light in lights` over `list of AreaLight`).
- **JFR profiles**: `jdk.ExecutionSample#period=1ms`, `jdk.ObjectAllocationSample#throttle=2000/s`, and `jdk.GarbageCollection`. To capture steady-state C2 behavior in `-O2` (~5–10 s per run), `-O2` JFR recordings were scaled up (`cover 600 40`, `sdf-cube 400 32`, `cornell-box 300 64`) and allocation weights normalized per unit work.
- **Compiler & JIT inspection**: HotSpot `-XX:+UnlockDiagnosticVMOptions -XX:+PrintInlining`, `javap -c -p` disassembly of the AOT classes, and `-Dbabble.dumpIr=hir:canonical` dumps.

### 1.2 Wall-Clock & Allocation Baseline (`-O0` vs. `-O2`)

|       Scene (same workload)       | `-O0` real | `-O2` real | Speedup (`-O0 / -O2`) | Normalized sampled alloc (`-O0` → `-O2`) | Surviving `-O0` allocs in `-O2` |
|-----------------------------------|-----------:|-----------:|----------------------:|-----------------------------------------:|--------------------------------:|
| `cover` (`400×225, 20 spp`)       |     7.44 s |     1.46 s |             **5.10×** |                      1,942 MB → 1,663 MB |                         **86%** |
| `sdf-cube` (`400×225, 16 spp`)    |    20.23 s |     3.09 s |             **6.55×** |                     18,781 MB → 6,707 MB |                         **36%** |
| `cornell-box` (`300×300, 32 spp`) |    14.88 s |     3.90 s |             **3.82×** |                    16,316 MB → 14,436 MB |                         **88%** |

Two headline takeaways emerge immediately:

1. **`-O0` is dominated by uncached module-level `Namespace.lookup` lookups** (`55%`–`83%` of total CPU): in `AABB.hit` alone, twelve `math.min`/`math.max` calls each perform `Namespace.lookup("math")` → `Module.exportAt` → `OverloadSet.memberOf`. `-O2`'s 3.8×–6.5× speedup comes overwhelmingly from eliminating those lookups and inlining `std/math` + tiny `Vec3` helpers.
2. **86%–88% of `-O0`'s heap allocations survive `-O2`** on `cover` and `cornell-box` (and `sdf-cube` still allocates 6.7 GB for a 400×225×16 image). Across all three scenes, **96%–99.7% of `-O2` allocation pressure** consists of short-lived immutable `record`s (`Vec3`: 50%–84%, `Ray`: 3.5%–41%, `HitRecord`: 1.9%–11.5%, `Scatter`: 0.8%–6.4%, `Interval`: 2.6% in `sdf-cube`).

### 1.3 Hottest Functions (`-O0` vs. `-O2`, JFR Self-Time)

#### `-O0` Top Hot Methods (Self)

| `cover` `-O0` (8,018 samples) |         % | `sdf-cube` `-O0` (10,822 samples) |         % | `cornell-box` `-O0` (11,940 samples) |         % |
|-------------------------------|----------:|-----------------------------------|----------:|--------------------------------------|----------:|
| `Namespace.get(String)`       | **82.9%** | `Namespace.get(String)`           | **55.4%** | `Namespace.get(String)`              | **59.0%** |
| `BVHNode.m$hit$spec`          |      3.0% | `SdfBoxFrame.m$distance$spec`     |      9.8% | `java.lang.Double.compare`           |      8.4% |
| `Sphere.m$hit$spec`           |      3.0% | `SdfUnion.m$distance$spec`        |      5.9% | `Camera.m$traceRay$spec`             |      4.7% |
| `Camera.m$traceRay$spec`      |      1.1% | `AABB.m$intersect$spec`           |      5.3% | `BVHNode.m$hit$spec`                 |      4.6% |
| `Sphere.bm$hit`               |      1.1% | `RaymarchedSdf.m$hit$spec`        |      4.5% | `Vec3.fn$2$randomUnitVector`         |      4.5% |

#### `-O2` Top Hot Methods (Self, Steady-State)

|        `cover` `-O2` (6,077 samples)        |         % |    `sdf-cube` `-O2` (6,631 samples)    |         % |      `cornell-box` `-O2` (8,778 samples)      |         % |
|---------------------------------------------|----------:|----------------------------------------|----------:|-----------------------------------------------|----------:|
| `AABB.m$hit$spec`                           | **43.3%** | `java.lang.Double.compare`             | **14.5%** | `AABB.m$hit$spec`                             | **27.2%** |
| `Sphere.m$hit$spec`                         | **11.6%** | `RaymarchedSdf.m$hit$spec`             |  **8.1%** | `java.lang.Double.compare`                    | **26.0%** |
| `BVHNode.m$hit$spec`                        | **10.9%** | `SdfRoundBox.m$distance$spec`          |  **7.4%** | `BVHNode.m$hit$spec`                          | **10.7%** |
| `Vec3.$new`                                 |      4.9% | `SdfSmoothSubtraction.m$distance$spec` |      7.3% | `Quad.m$hit$spec`                             |      5.7% |
| `Vec3.fn$2$randomUnitVector`                |      4.3% | `SdfUnion.m$distance$spec`             |      6.3% | `Camera.m$traceRay$spec`                      |      5.2% |
| `Sphere.bm$hit`                             |      4.1% | `SdfCylinder.m$distance$spec`          |      6.0% | `Box.bm$hit`                                  |      4.4% |
| `Lambertian.m$scatter`                      |      3.5% | `AABB.m$hit$spec`                      |      4.6% | `RotateY.bm$hit`                              |      4.1% |
| `Camera.m$traceRay$spec`                    |      2.5% | `SdfBoxFrame.bm$distance`              |      4.3% | `Box.m$hit$spec`                              |      2.2% |
| `Vec3.fn$4$randomInUnitDisk`                |      2.0% | `Bootstrap.isSameNsAndEpoch`           |  **3.9%** | `Quad.bm$hit`                                 |      2.0% |
| `Namespace.get(String)`                     |  **1.0%** | `SdfRoundBox.bm$distance`              |      3.7% | `Vec3.$new`                                   |      2.0% |
| `Receivers.requireScope` + `Classes.member` |  **1.7%** | `SdfTorus.bm$distance`                 |      3.1% | `Invokers.invokeExact_MT` + `checkCustomized` |  **2.6%** |

### 1.4 HotSpot C2 Inlining Cliff (`-XX:+PrintInlining` on `-O2`)

HotSpot C2's default `FreqInlineSize` limit is **325 bytes**. Nearly every hot leaf method in the raytracer sits just above 325 bytes solely because of avoidable Babble codegen bloat:

|   Method (`-O2` on `HEAD`)    | Bytecode size | C2 decision (`FreqInlineSize = 325 B`) |                                          Primary cause of excess bytes                                          |
|-------------------------------|--------------:|----------------------------------------|-----------------------------------------------------------------------------------------------------------------|
| `SdfBox.m$distance$spec`      |     **325 B** | `inline (hot)` *(barely fits!)*        | Right at the 325 B edge                                                                                         |
| `SdfRoundBox.m$distance$spec` |     **333 B** | `failed to inline: hot method too big` | **8 B over**; un-scalarized `q` + `p.abs()`, `requireScope`, `checkcast`, dead `closure()`                      |
| `AABB.m$hit$spec`             |     **379 B** | `failed to inline: hot method too big` | **54 B over**; ~144 B of `dload`/`dstore` param copies from `math.min`/`max`, 12 `checkcast`s, dead `closure()` |
| `AABB.m$intersect$spec`       |     **394 B** | `failed to inline: hot method too big` | **69 B over**; same as `AABB.m$hit$spec` + `Interval.$new`                                                      |
| `Box.m$hit$spec`              |     **477 B** | `failed to inline: hot method too big` | 6× `this.<face>` `Classes.member` + `requireScope` + `checkcast`                                                |
| `Sphere.m$hit$spec`           |     **582 B** | `failed to inline: hot method too big` | Un-scalarized `oc` & `(p - center)`, 7× `requireScope`, 2× `Classes.member`, 24× `checkcast`                    |
| `RotateY.m$hit$spec`          |     **585 B** | `failed to inline: hot method too big` | Un-scalarized `Vec3`/`Ray` construction + repeated `requireScope`/`checkcast`                                   |
| `Quad.m$hit$spec`             |     **663 B** | `failed to inline: hot method too big` | Un-scalarized `planar`, un-inlined `Ray.at`/`Vec3.cross`, `Classes.member`, `requireScope`                      |
| `SdfBoxFrame.m$distance$spec` |     **913 B** | `failed to inline: hot method too big` | **5 un-scalarized `Vec3` locals** (`ap`, `q`, `v1`, `v2`, `v3`) + 4× `invokedynamic name(Vec3)`                 |

---

## 2. Division of Labor & Synergy with `BIP057` (`AEGraph`)

[BIP057](bip057_cranelift-style-acyclic-egraph.md) rebuilds `-O2`'s `HirAeGraphPass` (`AeGraphState`, `AeGraphBuilder`, `AeGraphExtractor`, and `org.babblelang.ir.egraph.AeGraph`) into a genuine Cranelift-style acyclic e-graph with `ScopedHashMap` dominator GVN, unified epoch-keyed store-to-load forwarding, and shared `AlgebraicRules`/`BitwiseRules`/`ConversionRules`. Per `BIP057` §1.4 (Non-Goals), it intentionally leaves `LoweringAnalyzer`, `InlinePass`, `ScalarReplacePass`, `UnboxedBorrowSpecializer`, `HirEmitter`, `ClassGen`, `JvmOpEmitter`, and runtime dispatch unchanged.

```mermaid
flowchart LR
    subgraph FE["Front End & Lowering"]
        LA["LoweringAnalyzer\nBIP061-P1: drop stale checkedType\non static def/var"]
    end

    subgraph HIR["HIR Optimizer (PassManager)"]
        AE["HirAeGraphPass (-O2)\nOWNED BY BIP057 (implemented)\nCross-stmt CSE/GVN, algebra,\nbitwise, conversion, store fwd"]
        INL["InlinePass + CrossModuleExporter\nBIP061-P2 / BIP061-I4: trivial-arg subst,\nexternal RecordNew + tiny mut methods"]
        SROA["ScalarReplacePass + UnboxedBorrow\nBIP061-P1 / BIP061-I7: unlocked SROA,\nclassRef fwd, auto $u0 iface/method bridges"]
    end

    subgraph BE["JVM / Wasm Backends & Runtime"]
        CODE["HirEmitter / ClassGen / MethodEntry\nBIP061-P2/BIP061-I3/BIP061-I4/BIP061-I6:\nClasses.member, requireScope, static methods,\nnominal JVM descriptors, $new, for-over-list"]
        FP["JvmOpEmitter / Interpreter / Wasm\nBIP061-P5: IEEE-754 FP comparisons\n(Double.compare -> dcmpl/dcmpg & f64.*)"]
        RT["babble-runtime\nBIP061-P6: BabbleCompiledObject\n& direct instanceof in Types.check"]
    end

    LA -->|"unblocks both!"| AE
    LA -->|"unblocks SROA!"| SROA
    AE --> INL --> SROA --> CODE --> FP --> RT
```

### Ownership Matrix (Every Profile Finding Accounted For)

|                                                                                  Profile finding                                                                                  |                                                 Impact observed in `-O2`                                                 |     Owned by     |                                                        Relationship to `BIP057`                                                         |
|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------|------------------|-----------------------------------------------------------------------------------------------------------------------------------------|
| **1. Cross-block CSE across inlined blocks** (`Sphere.hit` re-reads `r.dir.x/y/z` in `h` after CSE inside `a`'s block)                                                            | Extra `getfield`/`checkcast` in `Sphere.hit`, `Sdf*`                                                                     | **`BIP057`**     | Handled by `BIP057`'s `ScopedHashMap` + `AeGraph` extraction; `BIP061` will not duplicate it.                                           |
| **2. Cross-statement algebraic / bitwise / conversion / store-to-load folding**                                                                                                   | General `-O2` simplification                                                                                             | **`BIP057`**     | Delivered in `BIP057-I1`–`BIP057-I3`.                                                                                                   |
| **3. Stale `checkedType` on `def`/`var`/`assign` blocking SROA, purity, & AEGraph**                                                                                               | 100% of annotated local `Vec3`s (`oc`, `q`, `ap`, `v1`–`v3`, `offset`, `planar`) miss SROA                               | **`BIP061-I1`**  | **Direct synergy**: `BIP057`'s `AeGraphBuilder` also bails out on `checkedType != null`; landing `BIP061-I1` unblocks `BIP057` as well. |
| **4. `ScalarReplacePass` `classRef` forwarding**                                                                                                                                  | Penultimate `Vec3` allocated in every chain ending in an escaping `RecordNew`                                            | **`BIP061-I1`**  | Orthogonal (`ScalarReplacePass`).                                                                                                       |
| **5. `InlinePass` trivial-arg copy elision**                                                                                                                                      | ~144 B of redundant `dload`/`dstore` in `AABB.m$hit$spec` (causes C2 inline failure!)                                    | **`BIP061-I2`**  | Orthogonal (`InlinePass`, benefits `-O1`, `-O2`, and Wasm; avoids creating dead copies before `AeGraph` sees them).                     |
| **6. `Classes.member` on `definitelyDefined` `this.field`, `static final` class methods, `ExprMeta.nonNull` `requireScope`, dead `closure()`/`recurseTarget`/`this`-`checkcast`** | `AABB.hit` (43%), `Sphere.hit` (12%), `bm$hit`/`bm$distance` (4%–11%), `SdfRoundBox` (7.4%) pushed over C2's 325 B cliff | **`BIP061-I2`**  | Orthogonal (`babble-backend-jvm`); `ExprMeta.nonNull` also feeds `BIP057`'s `EGraphView.isNonNull(id)`.                                 |
| **7. Erased `Object` descriptors causing redundant `checkcast`s & blocking all-reference `$spec` (`scatter`, `randomUnitVector`, `cross`)**                                       | 12–24 `checkcast`s per hot method; `Arguments.require` + `Binder` overhead on every all-ref call                         | **`BIP061-I3`**  | Orthogonal (`ClassGen`, `InterfaceGen`, `MethodEntryEmitter`, `CallEmitter`, `ScriptClassWriter`).                                      |
| **8. Cross-module inlining of external `RecordNew` (`Ray.at`, `AABB.intersect`, `HitRecord.create`) & tiny receiver-local `mut` methods (`Lcg32`)**                               | `Ray.at` allocates 2.4 GB (`cornell-box`), 720 MB (`cover`); `Interval.$new` 2.2% CPU (`sdf-cube`)                       | **`BIP061-I4`**  | Orthogonal (`CrossModuleInlineExporter`).                                                                                               |
| **9. `$new` default-value `cacheNameReads` & capture-free `BabbleClass` / `static def` loading**                                                                                  | `Namespace.get` 1.0%–1.1% (`Scatter.$new`); `Bootstrap.isSameNsAndEpoch` 3.9% (`sdf-cube`)                               | **`BIP061-I4`**  | Orthogonal (`ClassGen`, `FrameVarEmitter`, `HirEmitter`).                                                                               |
| **10. IEEE-754 scalar FP comparisons (`Double.compare` → `dcmpl`/`dcmpg` & Wasm `f64.*`)**                                                                                        | **26.0%** of `cornell-box`, **14.5%** of `sdf-cube`                                                                      | **`BIP061-I5`**  | Orthogonal (`JvmOpEmitter`, `Interpreter`, `Operators`, Wasm; drops `a == a -> true` for `float`/`double` in `ENode`/`AlgebraicRules`). |
| **11. Indexed `for x in list` + `BabbleCompiledObject` interface + direct `instanceof` in `Types.check`**                                                                         | **2.6%** (`Types.check` / `MethodHandle.invokeExact_MT` in `cornell-box`) + `ArrayList$Itr`                              | **`BIP061-I6`**  | Orthogonal (`LoopEmitter`, `ClassGen`, `babble-runtime`).                                                                               |
| **12. Automatic `$u0` unboxed-record interface & method bridges** (`Sdf.distance(Vec3)`)                                                                                          | **84.2% / 11.3 GB** `Vec3` allocs in `sdf-cube`                                                                          | **`BIP061-I7`**  | Orthogonal (`UnboxedBorrowSpecializer`, `InterfaceGen`, `ClassGen`, Wasm 3.0).                                                          |
| **13. `StrictMath.sin`/`cos` `double[2]` allocs in `SdfTwist`**                                                                                                                   | 5.8% of `sdf-cube` allocs (772 MB)                                                                                       | **Out of scope** | Intentional `BIP051-D16` bit-exactness with Wasm `fdlibm`; preserved unless an explicit fast-math mode is proposed separately.          |

---

## 3. Root-Cause Analyses & Technical Design

### 3.1 `BIP061-I1`: Retiring Stale `checkedType` on Static `def`/`var` & SROA `classRef` Forwarding

#### A. Stale `checkedType` on `def` / `var` / `assign`

In [`LoweringAnalyzer.java`](../../../babble-core/src/main/java/org/babblelang/analysis/LoweringAnalyzer.java) (`recordDefCheck` lines 383–417 and `recordAssignCheck` lines 419–440), Babble unconditionally records `lowering.setCheckedType(nodeId, descriptor(declaredType))` on every type-annotated `def`/`var` and assignment — and even on unannotated numeric declarations. `HirBuilder` copies `lowering.checkedType(nodeId)` directly into `ExprMeta.checkedType()`.

Under mandatory static typing ([BIP008](bip008_static-typing.md)), [`AssignAndMemberEmitter.emitDef`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/AssignAndMemberEmitter.java) **never emits `Types.check`** for a frame-variable `Def`: the type checker has already statically verified assignability, and runtime `Types.check` remains only at `as` casts, `is` checks, and untyped external/collection boundaries. Yet almost every HIR optimizer pass defensively treats `meta.checkedType() != null` as a throwing runtime type check:

- [`ScalarReplacePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java) (`L400`, `L419`): `if (... || d.meta().checkedType() != null) bad.add(vid);` — **100% of type-annotated local records are disqualified from SROA!** On `Sphere.hit`, `def oc: Vec3 = this.center - r.origin` carries `checked=babble|Vec3|core/vec3.ba#Vec3`, blocking SROA even though `oc` never escapes. On `SdfBoxFrame.distance`, all five locals (`ap`, `q`, `v1`, `v2`, `v3`) are blocked for the exact same reason, whereas unannotated synthetic `$this` temps generated by `InlinePass` (`checked=null`) are scalarized immediately.
- [`HirPurity.java`](../../../babble-core/src/main/java/org/babblelang/opt/HirPurity.java) (`L69`) and [`HirEffectAnalysis.java`](../../../babble-core/src/main/java/org/babblelang/opt/HirEffectAnalysis.java) (`L329`): treat any node with `checkedType != null` as potentially throwing, inhibiting `HirLicmPass`, `HirDcePass`, `HirConstFolder`, and `BIP057`'s `HirAeGraphPass` (`AeGraphBuilder`).

**Fix (`BIP061-D1`):** Stop calling `lowering.setCheckedType` and `lowering.setBindingCheckedType` on `LocalDecl` and `Assign` in `LoweringAnalyzer` (verified unused by `Interpreter` — `visitDefExpression`/`visitAssignExpression` call `widen(...)`, not `Types.check` — and unused by `AssignAndMemberEmitter`; `bindingCheckedType` is only read by `HirDeclLowerer` for function parameters). Keep `owner.typeDescriptor().memberTypes` and `staticTypes` populated separately where member metadata needs it. Verify that every remaining `Types.check` call site (`as`, `is`, Java-boundary returns, `for`-over-untyped-iterable, dynamic call results) retains its exact check.

#### B. Transitive `classRef` Forwarding in `ScalarReplacePass`

When [`CrossModuleInlineExporter.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/CrossModuleInlineExporter.java) (`L351-L368`) detaches a record method such as `Vec3.times`, it lowers `Vec3(...)` to `RecordNew(..., classRef = ThisRef, classRefIsInstance = true)`. When inlined into a chain like:

```babble
def outwardNormal: Vec3 = (p - this.center) * this.invRadius
```

1. Inner temp `$this = RecordNew(Vec3, classRef = p, classRefIsInstance = true, ...)` produces `(p - this.center)`.
2. Outer `RecordNew(Vec3, classRef = VarRead($this), classRefIsInstance = true, ...)` escapes into `HitRecord.create(...)`.
3. Because the outer `RecordNew` is not itself scalarized, [`ScalarReplacePass.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/ScalarReplacePass.java) (`L566-L570`) visits `r.classRef()` as an escaping `VarRead($this)` and disqualifies `$this` — forcing a heap allocation solely to read `$this.$babble$class`!

**Fix:** Because every candidate `v` is proven to hold a fresh `RecordNew` of exact record type `R` (whose `$babble$class` equals the `BabbleClass` of `v`'s own `classRef`, recursively), `ScalarReplacePass` can:
1. Permit `r.classRef()` (when `r.classRefIsInstance() == true`) to reference a candidate `v` even inside an *escaping* `RecordNew` of the same `RecordLayout`, provided `v` has a unique, dominating, pure/re-evaluable `classRef` root (e.g., `p`, `this.center`, or `NameRead(Vec3)`).
2. During rewriting, replace `r.classRef()` (and `r.classRefIsInstance()`) with `v`'s resolved `classRef` root (preserving exact `BabbleClass` identity, including across record classes in different module instances).

This eliminates the intermediate `Vec3` allocation in `(p - this.center) * this.invRadius` (`Sphere.hit`), `p.abs() - this.halfExtents` (`SdfRoundBox`/`SdfBoxFrame`), `this.q + this.u * t1 + this.v * t2` (`AreaLight.samplePoint`), and `this.pixel00Loc + this.pixelDeltaU * x + this.pixelDeltaV * y` (`Camera.getRay`) — on both JVM and WebAssembly 3.0.

---

### 3.2 `BIP061-I2`: Breaking HotSpot C2's 325-Byte `FreqInlineSize` Cliff

Five surgical, semantics-preserving improvements cut hot-method bytecode sizes by **40%–55%**, moving `AABB.m$hit$spec`, `AABB.m$intersect$spec`, `SdfRoundBox.m$distance$spec`, and `Sphere.m$hit$spec` cleanly below C2's 325-byte `FreqInlineSize` threshold:

1. **`InlinePass` trivial-argument substitution (no dead parameter-copy `def`s):**
   Today, inlining `math.min(a, b)` into `AABB.hit` emits `def a = tx0; def b = tx1; Math.min(a, b)` — generating `dload 9; dstore 20; dload 11; dstore 22; dload 20; dload 22; invokestatic Math.min` (~12 bytes of pure register shuffling per call × 12 calls = **~144 bytes** in `AABB.m$hit$spec` alone!). When a callee parameter is never mutated in the callee body and the call-site argument is already a pure immutable local `VarRead` (definitely defined, non-cell, non-captured, unmodified by later arguments or the callee body) or a `Const`, `InlinePass` should substitute the argument expression directly instead of binding a fresh temp `HirVar`. (Side-effecting or mutable arguments continue to bind temps in exact left-to-right order.)
2. **Honor `g.definitelyDefined()` on own-class `this.<field>` reads:**
   In [`AssignAndMemberEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/AssignAndMemberEmitter.java), external field reads (`L992`) already skip `Classes.member` when `g.definitelyDefined()` is true, whereas own-class `this.<field>` reads (`L1024-L1032`) emit `Classes.member` unconditionally! Honoring `g.definitelyDefined()` (populated by `FieldInitAnalysis` / `BIP040`, which proves constructor parameters and `init`-assigned `def` fields are initialized before any method call on `this`) eliminates `Classes.member` on every `this.bbox`, `this.left`, `this.right`, `this.center`, `this.mat`, `this.normal`, `this.u`, `this.v`, `this.w`, `this.inner`, `this.offset`, and `this.albedo`.
3. **Hoist immutable `class` methods to `static final METHOD#` constants:**
   [`ClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java) (`L231`, `L765`) currently stores compiled methods in `static final METHOD#` fields only for `record`s (`isStaticMethodMember`); for `class`es (`Sphere`, `BVHNode`, `Quad`, `Box`, `RotateY`, `Camera`, `Lcg32`), every interface bridge (`bm$hit`, `bm$distance`) and `$m$<name>()` getter loads an instance field `this.hit` and calls `Classes.member(hit, "hit")`. Extending `isStaticMethodMember` to any non-captured, immutable (`def`) class method eliminates both the instance field per object and the `getfield + Classes.member` overhead from every `bm$hit` / `$m$nextDouble` dispatch (4.1% in `cover`, 10.6% in `cornell-box`).
4. **Static non-nullability elision for `Receivers.requireScope`:**
   [`HirEmitter.emitRequireNonNullOnStack`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/HirEmitter.java) (`L1358`) currently checks only syntactic non-nullability (`ThisRef`, `Const`, `RecordNew`) and a single-basic-block `checkedNonNullVars` set that resets on every branch. Carrying a static `nonNull` bit (proven by `TypeChecker` / `TypedTree` on non-nullable parameters `r: Ray`, non-nullable fields `this.center: Vec3`, `r.origin: Vec3`, `rec.normal: Vec3`, and non-nullable return types) allows eliding `Receivers.requireScope` completely (removing 22 calls in `Camera.traceRay`, 7 in `Sphere.hit`, 4 in `BVHNode.hit`, 1 in `AABB.hit`, and 1.0% direct self-time in `cover`). *Soundness guard (`BIP054` boundary):* unverified Java interop expressions (`@Nullable` / platform-unmarked Java returns) must keep `nonNull = false` so Java `null` smuggling still triggers `notAScope` cleanly.
5. **Dead prologue & `this`-cast cleanup:**
   - Emit `aload_0; getfield $babble$class; invokevirtual closure(); astore nsLocal` **only** when the method body actually references `nsLocal` (saves 9 bytes + 2 memory loads on `AABB.hit`, `BVHNode.hit`, `SdfRoundBox.distance`, `SdfTranslate.distance`, `SdfSmoothSubtraction.distance`).
   - Emit `aload_1; aload_0; invokevirtual CompiledMethod.recurseTarget(this); astore recurseLocal` **only** when `recurse` is referenced as a first-class value (not solely via direct self-recursive calls — eliminates a dead `BoundMethod` allocation on every `Camera.traceRay` bounce!).
   - In `AssignAndMemberEmitter.loadThisAs`, skip `checkcast <OwnClass>` when loading `aload_0` inside a method of `<OwnClass>` itself (saves 3 bytes per `this.field` read — 18 bytes in `AABB.m$hit$spec`).

#### Projected Bytecode Budget After `BIP061-I1` + `BIP061-I2`

|          Hot method           | Current `-O2` size |                                           Savings breakdown                                            | Projected size |    C2 325 B cliff    |
|-------------------------------|-------------------:|--------------------------------------------------------------------------------------------------------|---------------:|----------------------|
| `AABB.m$hit$spec`             |              379 B | −144 B (trivial-arg copies) −18 B (`this` cast) −9 B (dead `closure`) −6 B (`requireScope`)            |     **~202 B** | **Inlines cleanly!** |
| `AABB.m$intersect$spec`       |              394 B | −144 B −18 B −9 B −6 B                                                                                 |     **~217 B** | **Inlines cleanly!** |
| `SdfRoundBox.m$distance$spec` |              333 B | −90 B (SROA `q` & `p.abs()`) −36 B (copies) −18 B (`requireScope`/`Classes.member`/`closure`)          |     **~189 B** | **Inlines cleanly!** |
| `Sphere.m$hit$spec`           |              582 B | −230 B (SROA `oc` & `(p - center)`) −42 B (`requireScope`) −14 B (`Classes.member`) −9 B (`this` cast) |     **~287 B** | **Inlines cleanly!** |

---

### 3.3 `BIP061-I3`: Nominal JVM Descriptors & Binder-Free All-Reference `$spec` (`BIP061-D7`)

Today all compiled Babble `$spec` method parameters, returns, `bm$` interface bridges, and non-primitive fields have erased JVM type `Ljava/lang/Object;`, causing 12–24 redundant `checkcast` instructions per hot method (`AABB.hit`, `Sphere.hit`) and preventing all-reference callables (`Lambertian.scatter`, `Metal.scatter`, `Dielectric.scatter`, `Vec3.randomUnitVector` at 4.3% of `cover`, `Vec3.randomInUnitDisk` at 2.0%, `Vec3.cross`) from qualifying for binder-free `$spec` entry points (forcing `Arguments$Binder` + `Arguments.require` + `Arguments.rejectLeftovers(null)` on every call).

1. **Nominal JVM descriptors on compiled fields, `$spec` methods, and `bm$` bridges:**
   - Compiled Babble `class`, `record`, `enum`, and `interface` types (both `T` and `T?` → `L<JvmName>;`), `string` (`Ljava/lang/String;`), primitive arrays (`[D`, `[I`, ...), and concrete Java classes/interfaces emit their exact JVM descriptors on compiled fields, `$spec` parameters/returns, and `bm$` interface bridges.
   - Unions (`A | B`), `any`/`any?`, type parameters (`T`), and function values (`fn (...)`) remain `Ljava/lang/Object;`.
   - [`ScriptClassWriter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ScriptClassWriter.java) already tracks `generatedClassParents` and `generatedInterfaceParents` in memory without loading classes currently being generated, so `COMPUTE_FRAMES` merges nominal types cleanly across mutually-recursive classes in the same module.
   - Where a subclass/implementor narrows a return type (covariant return) or widens a parameter type (contravariant parameter) relative to an interface/superclass declaration, emit a standard JVM bridge forwarder on `bm$` matching the interface's exact nominal descriptor (leaving boxed spread `m$<name>` and dynamic `m$<name>$call` on `Ljava/lang/Object;` for dynamic/interpreted/reflective callers).
2. **Natural binder-free `$spec` for all-reference callables:**
   - Extend `fn.hasSpec()` in [`MethodEntryEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/MethodEntryEmitter.java) (`L167`, `L564`) so fixed-arity spread callables with nominal (or all-reference) signatures also emit a binder-free `$spec` entry point, eliminating `Arguments.require` and `Arguments.rejectLeftovers` on `scatter`, `randomUnitVector`, `randomInUnitDisk`, and `cross`.
   - *Phasing synergy (`BIP061-D7`):* Because `BIP061-I3` eliminates nominal `checkcast`s at the source, `BIP061-I2` stays small and skips any temporary per-local `checkcast`-caching workaround.

---

### 3.4 `BIP061-I4`: Cross-Module Inlining (`RecordNew` & Tiny Receiver-Local `mut`), `$new` Name Caching & Capture-Free `BabbleClass`

1. **Allow detached external `RecordNew` and tiny `final`-class receiver-local `mut` methods in `CrossModuleInlineExporter` (`BIP061-D3`):**
   - **Pure external `RecordNew`:** [`CrossModuleInlineExporter.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/CrossModuleInlineExporter.java) (`L490-L507`) currently rejects any `RecordNew` whose `classId() != allowedClassId` when exporting a class/record method. Because `Ray.at(t)` (`this.origin + this.dir * t`) constructs a `Vec3` (`r.classId() == -1 != Ray.id`), `Ray.at` is never exported for cross-module inlining — nor are `AABB.intersect` (constructs `Interval`) or `HitRecord.create` (constructs `-Vec3`). When `r.classId() < 0` (already detached) and `r.classRef()`/`r.args()` pass `scanCrossModuleSelfContained`, exporting it is completely safe. Inlining `Ray.at` into `Sphere.hit` and `Quad.hit` unlocks further SROA, and inlining `AABB.intersect` into `RaymarchedSdf.hit` lets `ScalarReplacePass` eliminate the `Interval` heap allocation (**2.6% of all `sdf-cube` allocations**, **2.2% of `sdf-cube` CPU**).
   - **Tiny `final`-class receiver-local `mut` methods (`Lcg32`):** Also export tiny (`<= 15` nodes), `final`-class, single-receiver `mut` nothrow terminating methods (`std/sys.Lcg32.nextInt`, `nextDouble`, `nextRange`) via detached `ThisFieldAssign` with `externalClassJvmName` (supported in both JVM and WebAssembly 3.0; note [`ClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java) (`L379`) already emits all class fields `ACC_PUBLIC`). *Revisit caveat (`BIP061-D3`):* receiver-local `mut` cross-module inlining may be revisited when implementing [BIP043 (parallelism)](bip043_parallelism.md) if concurrency/ownership barriers constrain direct cross-module field mutation.
2. **Enable `cacheNameReads = true` inside fast-record `$new` default-value evaluation:**
   [`FrameVarEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/FrameVarEmitter.java) (`L360`) falls back to uncached `Namespace.lookup(String)` when `ctx.cacheNameReads == false`, which `ClassGen` currently leaves `false` inside `$new` default-parameter evaluation. Consequently, `Scatter.$new` calls `Namespace.lookup("Vec3")` on every `Metal.scatter` and `Dielectric.scatter` bounce — accounting for **100% of the remaining 1.0%–1.1% `Namespace.get` self-time** in `cover` and `sdf-cube` `-O2`. Enabling `cacheNameReads = true` at `-O1`/`-O2` inside `$new` eliminates this immediately.
3. **Eliminate `Bootstrap.isSameNsAndEpoch` on capture-free top-level records and immutable `static def` fields (`3.9%` of `sdf-cube`):**
   Every `Vec3(...)` in `SdfBoxFrame.distance` (4×/call), `SdfRotateX/Y.distance`, `SdfTwist.distance`, and `RaymarchedSdf.estimateNormal` runs `invokedynamic name(Namespace)` → `Bootstrap.isSameNsAndEpoch(cachedNs, cachedEpoch, ns)` solely to fetch the immutable imported `Vec3` `BabbleClass` to pass to `Vec3.$new(BabbleClass, ScriptRuntime, d, d, d)`.
   - **Optimization A (immutable `final` binding guard):** When a `NameRead` targets an immutable top-level `def` (`nr.finalBinding() && nr.definitelyDefined()`) whose `Namespace` is a module namespace where that slot can never be reassigned after initialization, the call site only needs a single identity check (`ns == cachedNs`, no epoch read — or a `SwitchPoint` / per-module-class static cache in AOT single-instance mode).
   - **Optimization B (static `def` field lowering):** Deeply-immutable `static def` fields such as `Vec3.zero`, `Vec3.one`, and `AABB.empty` lower to a direct `BabbleType.staticFieldRaw(idx)` or static JVM field instead of `invokedynamic select("zero")`.

---

### 3.5 `BIP061-I5`: IEEE-754 Scalar Floating-Point Comparisons (`Double.compare` → `dcmpl`/`dcmpg` & Wasm `f64.*`) (`BIP061-D4`)

In `cornell-box` `-O2`, `java.lang.Double.compare(double, double)` is **26.0% of total CPU** (881 samples in `Quad.hit`, 566 in `randomUnitVector`, 350 in `Lambertian.scatter`, 269 in `Box→Quad.hit`, 112 in `Camera.traceRay`); in `sdf-cube` `-O2`, it is the **#1 hot method at 14.5%** (819 samples in `RaymarchedSdf.hit`).

[`JvmOpEmitter.emitPrimitiveComparisonJump`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/JvmOpEmitter.java) (`L360-L402`) currently emits `invokestatic java/lang/Double.compare(DD)I` because Babble previously used total ordering (`NaN > +Infinity`, `NaN == NaN`, `-0.0 < +0.0`) on scalar FP operators. On HotSpot x86-64, `Double.compare` performs two FP comparisons plus a `Double.doubleToLongBits` fallback on equal/zero/NaN operands instead of a single `ucomisd` + jump.

**Design (`BIP061-D4`):**
1. **Standard IEEE-754 for all six scalar `float`/`double` comparison operators (`<`, `<=`, `>`, `>=`, `==`, `!=`):**
- `NaN` compares `false` for `<`, `<=`, `>`, `>=`, `==`, and `true` for `!=`; `-0.0 == +0.0` is `true` and `-0.0 < +0.0` is `false`.
- **JVM backend (`JvmOpEmitter`):** emit single-instruction `dcmpl`/`dcmpg` (`fcmpl`/`fcmpg`) + conditional jump (`IFLT`/`IFLE`/`IFGT`/`IFGE`/`IFEQ`/`IFNE`), choosing `dcmpl` vs `dcmpg` so `NaN` always takes the false branch for `<`/`<=`/`>`/`>=`/`==` and the true branch for `!=` (including under negated `branchIfTrue = false`!).
- **WebAssembly 3.0 backend (`WasmCoreEmitter`):** emit native `f64.lt`/`le`/`gt`/`ge`/`eq`/`ne` and `f32.*` directly instead of calling `WasmNumericRuntimeGen`'s total-order helper.
- **Interpreter & boxed `any` parity (`Operators.java`):** align `Operators.equal` / `Operators.compare` on `Number` pairs to IEEE-754 so `def x: any = Double.NaN; x == x` matches `def x: double = Double.NaN; x == x` across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm`.
- **Optimizer & verifier (`HirConstFolder`, `ENode`, `AlgebraicRules`, `AlgebraicVerifier`):** drop reflexive `a == a -> true` / `a != a -> false` for `float`/`double`, and update `HirConstFolder` and `AlgebraicVerifier` to match IEEE-754 scalar comparisons.
2. **Preserve `Double.compare` total order for structural equality and ordering contracts:**
- Generated `record.equals` / `hashCode` ([`ClassGen.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/ClassGen.java) `L1610-L1680`), `same()`, `match` value/range patterns (`MatchExhaustiveness`), arrays/collections equality, and `Comparable`/sorting/map keys retain `Double.compare` total order (matching Java `record`s and satisfying Java's `Object.equals` / `HashMap` reflexivity contract).
- **Critical consistency fix (`ClassGen.java#L1676`):** generated `record.equals` for `any`-typed fields (`record Box(n: any)`) must call a dedicated `Operators.structuralEqual(Object, Object)` helper using `Double.compare` rather than IEEE-754 `Operators.equal`, so `Box(NaN) == Box(NaN)` stays `true` just like `AllPrimitives(NaN) == AllPrimitives(NaN)`.

---

### 3.6 `BIP061-I6`: Indexed `for x in list`, `BabbleCompiledObject` Interface, and Direct `instanceof` (`BIP061-D5`)

1. **Indexed `for x in xs` lowering for statically-typed `list of T`:**
   In `cornell-box` `-O2`, `for light in lights` ([`camera.ba#L136`](../../../examples/raytracer/core/camera.ba)) allocates a `java.util.ArrayList$Itr` on every diffuse bounce and executes `Types.check(elem, AreaLight)` per element (**2.6% total CPU** in `Invokers$Holder.invokeExact_MT` + `Invokers.checkCustomized`).
   - When `f.iterable()` has static Babble type `list of T` (backed by `java.util.ArrayList`, `RandomAccess`) and the loop body is statically proven not to structurally mutate `xs` (preserving exact `ConcurrentModificationException` parity with `Interpreter` whenever a loop mutates the iterated list!), [`LoopEmitter.java`](../../../babble-backend-jvm/src/main/java/org/babblelang/backend/jvm/LoopEmitter.java) emits a zero-allocation `for (int i = 0, n = xs.size(); i < n; i++) { elem = xs.get(i); ... }` loop.
   - When `xs` originates from pure Babble code (not an unverified Java `List` per `BIP054`), `Types.check` on `xs.get(i)` is elided completely (matching `array of T`).
2. **`BabbleCompiledObject` runtime interface & direct `instanceof` in `Types.check`:**
   - [`BabbleObjects.java`](../../../babble-runtime/src/main/java/org/babblelang/runtime/jvm/BabbleObjects.java) (`L20-L107`) currently wraps all six `$babble$*` metadata hooks (`$babble$class`, `$babble$rt`, `$babble$field`, `$babble$setField`, `$babble$isDefined`, `$babble$lookup`) in `ClassValue<CompiledInfo>` + `MethodHandle.invokeExact`, causing `Invokers$Holder.invokeExact_MT` and `Invokers.checkCustomized` to show up in hot profiles.
   - Introduce a lightweight `BabbleCompiledObject` interface in `org.babblelang.runtime.jvm` implemented by every compiled Babble class — preserving `BIP020-D18` (compiled classes still `extends java.lang.Object` or their Java superclass directly) while replacing all six reflective `MethodHandle` paths with direct `invokeinterface`.
   - Emit direct `instanceof <TargetJvmClass>` when `Types.check` / `is` / `as` targets a statically known compiled class or interface.

---

### 3.7 `BIP061-I7`: Automatic Unboxed-Record Interface & Method Bridges (`BIP061-D6`)

Even after `BIP061-I1`–`BIP061-I6` eliminate intra-method `Vec3` allocations and `checkcast`s, cross-interface record passing remains the single largest allocation source in `sdf-cube`: **84.2% of all allocations (11.3 GB)** are `Vec3` objects allocated solely to pass `(x, y, z)` through `Sdf.bm$distance(ScriptRuntime, Vec3)` (`SdfTranslate`: 5.45 GB, `SdfRotateY`: 2.47 GB, `SdfRotateX`: 1.62 GB, `SdfTwist`: 0.50 GB) and from `RaymarchedSdf.hit` (`ro + rd * s` at every raymarching step).

**Design (`BIP061-D6` — extending `UnboxedBorrowSpecializer`):**
[`UnboxedBorrowSpecializer.java`](../../../babble-core/src/main/java/org/babblelang/opt/hir/UnboxedBorrowSpecializer.java) already flattens `borrowed` plain-record parameters into primitive field parameters for intra-module free functions. Extend it **automatically (no `borrow` annotation required)** to interface declarations and compiled methods whenever a parameter is a plain primitive-only `record` with `<= 6` primitive fields (covering `Vec3` (3 doubles), `Interval` (2 doubles), and `AABB` (6 doubles), while leaving nested 12-double `Ray` as nominal `LRay;` from `BIP061-I3`):

1. On `interface Sdf`: synthesize a companion JVM default bridge method `double bm$distance$u0(ScriptRuntime rt, double p_0, double p_1, double p_2)` delegating to `bm$distance(rt, Vec3.$new(...))` (guaranteeing 100% compatibility with unspecialized, escaping, Java, or interpreted implementors).
2. On every `Sdf` implementor whose `distance(p: Vec3)` only reads `p.x`, `p.y`, `p.z` (or forwards `p` to another `$u0` callee): generate `m$distance$u0(CompiledMethod, ScriptRuntime, double, double, double)` and override `bm$distance$u0` to call it directly — **zero `Vec3` heap allocations across the entire `RaymarchedSdf` → `SdfTranslate` → `SdfRotateY` → `SdfSmoothSubtraction` → `SdfRoundBox`/`SdfBoxFrame` call chain!**
3. At call sites `sdf.distance(Vec3(x, y, z))` or `sdf.distance(p - offset)` (after inlining `Vec3.minus`), rewrite to `sdf.bm$distance$u0(rt, x, y, z)`, triggering `ScalarReplacePass` to eliminate the temporary `Vec3` completely.
4. On WebAssembly 3.0 (`WasmObjectSystem` / `WasmDispatchTableGen`), the exact same HIR `$u0` companion maps to flat `(param f64 f64 f64)` Wasm function types, permanently eliminating WasmGC `struct.new $Vec3` allocations per raymarch step (where Project Valhalla will never help).

---

## 4. Design Decisions (`BIP061-D1`–`BIP061-D7`)

All seven design questions were resolved via `/grill-me` review before promoting `BIP061` to `02-decided/`:

- **`BIP061-D1` — Retire stale `checkedType` directly in `LoweringAnalyzer`:** Stop calling `lowering.setCheckedType` / `setBindingCheckedType` on `LocalDecl` and `Assign` (verified unused by `Interpreter` and `AssignAndMemberEmitter`), keeping `memberTypes`/`staticTypes` on `TypeDescriptor` separately. Restores the single clean invariant that `ExprMeta.checkedType != null` means a runtime check is actually emitted, unblocking `ScalarReplacePass`, `HirPurity`, `HirEffectAnalysis`, and `BIP057`'s `AeGraphBuilder`. *(Rejected: stripping only in `HirBuilder`, or ignoring `checkedType` solely in `ScalarReplacePass`.)*
- **`BIP061-D2` — Carry `boolean nonNull` on `ExprMeta` (plus `checkedNonNullVars` for flow narrowing):** Populate `ExprMeta.nonNull` from `TypedTree` in `HirBuilder` (conservatively `false` for nullable types and unverified Java interop expressions per `BIP054`), while retaining `checkedNonNullVars` in `HirEmitter` for branch-narrowed locals. Feeds JVM `Receivers.requireScope` elision, `BIP057`'s `EGraphView.isNonNull(id)`, and WebAssembly 3.0 `ref.as_non_null` elimination. *(Rejected: JVM-only control-flow tracking inside `HirEmitter`.)*
- **`BIP061-D3` — Export detached external `RecordNew` AND tiny `final`-class receiver-local `mut` methods (`Lcg32`) in `CrossModuleInlineExporter`:** Allow already-detached external `RecordNew` (`r.classId() < 0`) in pure methods (`Ray.at`, `AABB.intersect`, `HitRecord.create`), AND allow tiny (`<= 15` nodes), `final`-class, single-receiver `mut` nothrow terminating methods via detached `ThisFieldAssign` (leveraging `ClassGen`'s `ACC_PUBLIC` fields and benefiting both JVM and JIT-less WebAssembly 3.0). **Revisit note:** cross-module inlining of receiver-local `mut` methods (`ThisFieldAssign`) may be revisited when implementing [BIP043 (parallelism)](bip043_parallelism.md). *(Rejected: restricting `CrossModuleInlineExporter` strictly to pure methods.)*
- **`BIP061-D4` — Full IEEE-754 semantics for all six scalar FP comparisons (`<`, `<=`, `>`, `>=`, `==`, `!=`); `Double.compare` total order for structural equality and ordering:** Align all six scalar `float`/`double` operators (including boxed `Operators.equal`/`compare` on `Number`s for `any`/`interpret` parity) to IEEE-754 across `Interpreter`, JVM (`dcmpl`/`dcmpg`), and Wasm 3.0 (`f64.*`), dropping `a == a -> true` for `float`/`double` in `ENode`/`AlgebraicRules`. Retain `Double.compare` total order for `record.equals`/`hashCode` (introducing `Operators.structuralEqual` for `any` record fields so `Box(NaN) == Box(NaN)` stays consistent with primitive fields), `same()`, `match` patterns, and sorting/map keys — preserving Java's `Object.equals`/`HashMap` reflexivity contract and SROA value substitutability. *(Rejected: ordered-only IEEE-754 split, constant-only total-order fast path, or IEEE-754 on `record.equals`.)*
- **`BIP061-D5` — Indexed `for x in list` + direct `instanceof` + `BabbleCompiledObject` runtime interface:** Combine zero-allocation indexed `for`-over-`list` (guarded on non-mutating loop bodies to preserve `ConcurrentModificationException` parity), direct `instanceof` in `Types.check` for statically known compiled types, and a `BabbleCompiledObject` interface on compiled classes replacing all six `ClassValue<MethodHandle>` hooks in `BabbleObjects` while respecting `BIP020-D18`. *(Rejected: leaving `BabbleObjects` on `ClassValue<MethodHandle>`.)*
- **`BIP061-D6` — Automatic `$u0` unboxed-record interface & method bridges (`<= 6` primitive fields) across JVM and Wasm 3.0:** Automatically synthesize `$u0` companion default bridges for plain primitive-only `record` parameters (`<= 6` fields, no `borrow` annotation required) across both JVM and WebAssembly 3.0, eliminating 11.3 GB (`84.2%`) of `Vec3` allocations in `sdf-cube` today on JDK 21+ and permanently on WasmGC. *(Rejected: opt-in `borrow`-only bridges or deferring to Project Valhalla `BIP018-P4`.)*
- **`BIP061-D7` — Migrate `$spec` methods, `bm$` interface bridges, and compiled fields to nominal JVM descriptors in a dedicated phase (`BIP061-I3`):** Emit nominal JVM descriptors (`L<JvmName>;`, `Ljava/lang/String;`, `[D`, etc.; unions/`any`/type-vars/closures remain `Ljava/lang/Object;`) leveraging `ScriptClassWriter`'s existing in-memory parent hierarchy tracking and standard JVM override bridges. Landing this as its own phase right after `BIP061-I2` keeps `BIP061-I2` small, drops the throwaway per-local `checkcast`-caching workaround, isolates signature verification cleanly, and naturally gives all-reference nominal callables (`scatter`, `randomUnitVector`, `cross`) binder-free `$spec` entry points. *(Rejected: keeping erased `Object` with cast-caching, or folding nominal descriptors into `BIP061-I2`.)*

---

## 5. Sequenced Implementation Plan (`BIP061-I1`–`BIP061-I7`)

Every phase is an independent, benchmarkable PR with clear before/after attribution:

```mermaid
flowchart LR
    P1["BIP061-I1\nRetire stale checkedType +\nSROA classRef forwarding\n(also unblocks BIP057!)"]
    P2["BIP061-I2\nBeat C2 325B cliff:\nInlinePass copies, Classes.member,\nstatic methods, ExprMeta.nonNull,\ndead prologues"]
    P3["BIP061-I3\nNominal JVM descriptors\n(fields, $spec, bm$ bridges) +\nall-ref $spec"]
    P4["BIP061-I4\nCross-module RecordNew +\ntiny mut inline (Lcg32) +\n$new cacheNameReads +\ncapture-free BabbleClass"]
    P5["BIP061-I5\nIEEE-754 scalar FP comparisons\n(Double.compare -> dcmpl/dcmpg\n& Wasm f64.*)"]
    P6["BIP061-I6\nIndexed for-over-list +\nBabbleCompiledObject +\ndirect instanceof"]
    P7["BIP061-I7\nAutomatic $u0 unboxed-record\ninterface & method bridges\n(JVM + Wasm 3.0)"]

    B57["BIP057 (Implemented)\nCranelift-style AEGraph"]

    P1 --> P2 --> P3 --> P4
    P1 -.->|"unblocks typed locals"| B57
    P2 -.->|"nonNull feeds EGraphView"| B57
    P3 --> P7
    P5
    P6
```

### Phase Breakdown & Affected Files

|      Phase      |                                                                                                                                           Deliverables                                                                                                                                            |                                                                                                                            Primary files touched                                                                                                                             |                             Coverage scope(s)                              |
|-----------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------|
| **`BIP061-I1`** | Retire stale `checkedType` on static `LocalDecl`/`Assign` (`BIP061-D1`); add transitive `classRef` forwarding in `ScalarReplacePass`                                                                                                                                                              | `babble-core/.../analysis/LoweringAnalyzer.java`, `babble-core/.../opt/hir/ScalarReplacePass.java`, `babble-core/.../opt/hir/RecordLayout.java`                                                                                                                              | `Frontend`, `Optimizer (-O1)`                                              |
| **`BIP061-I2`** | `InlinePass` trivial-arg substitution; own-field `definitelyDefined` `Classes.member` elision; `static final` immutable `class` methods; `ExprMeta.nonNull` `requireScope` elision (`BIP061-D2`); omit dead `closure()`, `recurseTarget`, and `this`-`checkcast`                                  | `babble-core/.../opt/hir/InlinePass.java`, `babble-core/.../ir/hir/{ExprMeta,HirBuilder}.java`, `babble-backend-jvm/.../jvm/{AssignAndMemberEmitter,ClassGen,HirEmitter,MethodEntryEmitter}.java`                                                                            | `Optimizer (-O1)`, `JVM Backend`                                           |
| **`BIP061-I3`** | Nominal JVM descriptors on compiled fields, `$spec` parameters/returns, and `bm$` interface bridges (with covariant/contravariant override bridges) + binder-free `$spec` for all-reference callables (`BIP061-D7`)                                                                               | `babble-backend-jvm/.../jvm/{ClassGen,InterfaceGen,MethodEntryEmitter,CallEmitter,AssignAndMemberEmitter,ScriptClassWriter}.java`                                                                                                                                            | `JVM Backend`                                                              |
| **`BIP061-I4`** | Detached external `RecordNew` + tiny `final`-class receiver-local `mut` cross-module inlining (`BIP061-D3`); enable `cacheNameReads` in `$new` defaults; fast capture-free `BabbleClass` + `static def` loading                                                                                   | `babble-core/.../opt/hir/CrossModuleInlineExporter.java`, `babble-backend-jvm/.../jvm/{ClassGen,FrameVarEmitter,HirEmitter}.java`, `babble-backend-wasm/.../wasm/WasmCoreEmitter.java`                                                                                       | `Optimizer (-O1)`, `JVM Backend`, `Wasm Backend`                           |
| **`BIP061-I5`** | Full IEEE-754 scalar `float`/`double` comparisons (`<`, `<=`, `>`, `>=`, `==`, `!=`) across `Interpreter`, `Operators`, JVM (`dcmpl`/`dcmpg`), Wasm (`f64.*`), `HirConstFolder`, `ENode`/`AlgebraicRules`, `AlgebraicVerifier`; `Operators.structuralEqual` for `any` record fields (`BIP061-D4`) | `babble-backend-jvm/.../jvm/{JvmOpEmitter,ClassGen}.java`, `babble-backend-wasm/.../wasm/WasmCoreEmitter.java`, `babble-runtime/.../jvm/Operators.java`, `babble-core/.../{ir/egraph/ENode,ir/egraph/AlgebraicRules,opt/hir/HirConstFolder,analysis/AlgebraicVerifier}.java` | `JVM Backend`, `Interpreter`, `Wasm Backend`, `Optimizer (-O2)`, `Runtime` |
| **`BIP061-I6`** | Indexed `for x in list` lowering (guarded on non-mutating bodies); `BabbleCompiledObject` interface replacing `MethodHandle` hooks in `BabbleObjects`; direct `instanceof` in `Types.check` (`BIP061-D5`)                                                                                         | `babble-backend-jvm/.../jvm/{LoopEmitter,ClassGen,ControlOpsEmitter}.java`, `babble-runtime/.../jvm/{BabbleCompiledObject,BabbleObjects,Types}.java`                                                                                                                         | `JVM Backend`, `Runtime`                                                   |
| **`BIP061-I7`** | Automatic `$u0` unboxed-record interface & method bridges (`<= 6` primitive fields) across `UnboxedBorrowSpecializer`, JVM `InterfaceGen`/`ClassGen`, and Wasm 3.0 (`BIP061-D6`)                                                                                                                  | `babble-core/.../opt/hir/UnboxedBorrowSpecializer.java`, `babble-backend-jvm/.../jvm/{InterfaceGen,ClassGen,CallEmitter}.java`, `babble-backend-wasm/.../wasm/WasmObjectSystem.java`                                                                                         | `Optimizer (-O1)`, `JVM Backend`, `Wasm Backend`                           |

All modified files remain below Babble's 1,250-LOC soft limit (`2,000`-LOC hard limit in `ArchitectureBoundaryTestCase`; where `ClassGen.java` or `HirEmitter.java` approaches ceiling, helper extraction follows `periodic-refactor`).

---

## 6. Verification Protocol & Exit Criteria

Every phase follows Babble's mandatory verification bar (`AGENTS.md`):

1. **Before/after profiling & C2 verification:**
   - Re-run AOT `cover 400 20`, `sdf-cube 400 16`, and `cornell-box 300 32` (`-O0`, `-O1`, `-O2`) plus `Benchmarks` (`argon`, `babblebabble`, microbenchmarks) in isolated fixed-heap JVMs (`-Xms1g -Xmx1g -XX:+UseParallelGC`), recording wall-clock speedup, JFR allocation MB, and `-XX:+PrintInlining` confirmation that `AABB.m$hit$spec`, `AABB.m$intersect$spec`, `SdfRoundBox.m$distance$spec`, and `Sphere.m$hit$spec` inline cleanly after `BIP061-I1` + `BIP061-I2`.
   - Confirm byte-identical `examples/raytracer/assets/scene.ppm` across `interpret`, `-O0`, `-O1`, `-O2`, AOT JAR, and WebAssembly 3.0 (`wasm-js`).
2. **`-crib` coverage hill-climbing (`BIP041`):**
   - Add `.batest.md` specs under `babble-tests/src/test/batest/compiler/` (including `hir` goldens verifying SROA on annotated records, `classRef` forwarding, trivial-arg inlining, external `RecordNew` & `Lcg32` cross-module inlining, IEEE-754 NaN/signed-zero parity, and automatic `$u0` unboxed interface bridges) until every new/modified class reaches `>= 90%` line and branch coverage, confirmed by `./src/tools/ci_gate.sh --full`.
3. **Preemptive `BIP032` adversarial soundness campaign (per phase):**
   - **`BIP061-I1`:** Attack `checkedType` removal with `as` casts, Java interop `Object` returns, numeric narrowing/widening, `var` reassignments to union types, and `classRef` forwarding across subclasses / separate module instances / side-effecting receivers.
   - **`BIP061-I2`:** Attack `definitelyDefined` `this.field` reads inside `init` *before* field assignment (including via helper methods called from `init`), static `nonNull` elision with Java `@Nullable`/unannotated `null` smuggling, `recurse` captured as a first-class closure value, and mutable-argument evaluation order in `InlinePass`.
   - **`BIP061-I3`:** Attack nominal JVM descriptors with mutually-recursive classes/modules, covariant return & contravariant parameter interface overrides, `null` passed to nullable nominal parameters (`HitRecord?`), union/`any`/generic erasure boundaries, `AotBackend` separate JAR verification, ASM `CheckClassAdapter`, and all-reference `$spec` calls via dynamic/named/default/spread call sites.
   - **`BIP061-I4`:** Attack cross-module `RecordNew` and receiver-local `mut` inlining with side-effecting receivers/arguments, aliased receivers, default parameter evaluation mutating module `var`s (verifying `cacheNameReads` still observes epoch bumps on mutable `var`s), and multiple module instances.
   - **`BIP061-I5`:** Exhaustive `NaN`, `-0.0` vs `+0.0`, `±Infinity`, `float` vs `double`, boxed `any` `Number` equality (`def a: any = NaN; a == a`), negated comparisons (`not (a < b)`), `Box(NaN) == Box(NaN)` vs `AllPrimitives(NaN) == AllPrimitives(NaN)` (`Operators.structuralEqual`), `HashSet`/`HashMap` record keys with `NaN`, and `match` range/relational arm parity across `interpret`, `-O0`, `-O1`, `-O2`, and `wasm`.
   - **`BIP061-I6`:** Attack `for x in list` with list mutation (`add`/`remove`) inside the loop body (direct and via called helpers, verifying `ConcurrentModificationException` parity), custom Java `List` subclasses, `null` elements smuggled from Java, and `BabbleCompiledObject` with Java superclasses and reflection.
   - **`BIP061-I7`:** Attack automatic `$u0` unboxed interface bridges with `null` arguments (where nullable), mixed Babble/Java/interpreted implementors, recursive interface calls, and aliasing/escaping `p` inside an implementor method.
4. **Docs & Optimization Zoo:**
   - Update [BIP045 (The Optimization Zoo)](../05-reference/bip045_the-optimization-zoo.md) (`babble-tests/src/test/batest/zoo/`), `docs/ARCHITECTURE.md`, and `README.md` as phases land.
   - Full `./src/tools/ci_gate.sh --full`, `mvn spotless:check`, `ArchitectureBoundaryTestCase`, `RuntimeBoundaryTestCase`, `AxiomsTestCase`, and standalone `examples/raytracer/pom.xml` + `examples/babblebabble/pom.xml` builds green.

### 6.1 Post-Implementation Measurements (`BIP061-I1`–`BIP061-I7`)

Standalone AOT JAR renders (`babblec -compile -O0` vs. `-compile -O2`, OpenJDK 27, `-Xms1g -Xmx1g -XX:+UseParallelGC`) confirm byte-for-byte PPM parity across all scenes (`cover` matches `examples/raytracer/assets/scene.ppm` byte for byte; `sdf-cube` and `cornell-box` match `-O0 == -O2` byte for byte):

|       Scene (same workload)       | `-O0` real | `-O2` real (pre-`BIP061` → post-`BIP061`) |     `-O2` JFR alloc (pre → post) | Speedup vs. `-O0` |
|-----------------------------------|-----------:|------------------------------------------:|---------------------------------:|------------------:|
| `cover` (`400×225, 20 spp`)       |     6.21 s |                       1.46 s → **1.32 s** |          1,663 MB → **1,540 MB** |         **4.70×** |
| `sdf-cube` (`400×225, 16 spp`)    |    16.70 s |                       3.09 s → **2.51 s** | 6,707 MB → **1,505 MB (−77.6%)** |         **6.66×** |
| `cornell-box` (`300×300, 32 spp`) |    13.27 s |                       3.90 s → **3.40 s** |            14,436 MB → 14,469 MB |         **3.91×** |

Hot method bytecode sizes (`javap -c` on `-O2` AOT JAR) and HotSpot C2 `-XX:+PrintInlining` decisions:

|            Hot method             | Pre-`BIP061` `-O2` | Post-`BIP061` `-O2` |          HotSpot C2 decision (`FreqInlineSize = 325 B`)          |
|-----------------------------------|-------------------:|--------------------:|------------------------------------------------------------------|
| `AABB.m$hit$spec`                 |              379 B |           **206 B** | `inline (hot)`                                                   |
| `AABB.m$intersect$spec`           |              394 B |           **230 B** | `inline (hot)`                                                   |
| `Box.m$hit$spec`                  |              477 B |           **273 B** | `inline (hot)`                                                   |
| `SdfRoundBox.m$distance$u0$spec`  |              333 B |           **127 B** | `inline (hot)`                                                   |
| `SdfTranslate.m$distance$u0$spec` |                  — |            **44 B** | `inline (hot)` (zero `Vec3` allocation)                          |
| `SdfRotateY.m$distance$u0$spec`   |                  — |            **57 B** | `inline (hot)` (zero `Vec3` allocation)                          |
| `SdfBoxFrame.m$distance$u0$spec`  |              913 B |           **362 B** | −60% bytecode size; zero intermediate `Vec3`s                    |
| `Sphere.m$hit$spec`               |              582 B |           **430 B** | −26% bytecode size                                               |
| `RotateY.m$hit$spec`              |              585 B |           **422 B** | −28% bytecode size                                               |
| `Quad.m$hit$spec`                 |              663 B |           **476 B** | −28% bytecode size; `Double.compare` replaced by `dcmpl`/`dcmpg` |

In `sdf-cube`, automatic `$u0` bridges (`Sdf.bm$distance$u0(ScriptRuntime, double, double, double)`) cut sampled `Vec3` allocations by **88.7%** (`5,647 MB → 640 MB`) and total allocations by **77.6%** (`6,707 MB → 1,505 MB`, only 5 young GCs for the full `400×225×16` render).

---

## 7. References

- [BIP001 — Compiling Babble to JVM bytecode](../06-archived/bip001_bytecode-compiler.md)
- [BIP008 — Removing dynamic typing](bip008_static-typing.md)
- [BIP013 — Iterator support and `for` loops](bip013_iterators.md)
- [BIP014 — Compiler optimization passes](../06-archived/bip014_optimization-passes.md)
- [BIP018 — Tracking Java improvements (Valhalla `BIP018-P4`)](../03-in-progress/bip018_tracking-java-improvements.md)
- [BIP020 — Array types & plain JVM classes](bip020_array-types.md)
- [BIP039 — MIR deorbitation](../06-archived/bip039_mir-deorbitation.md)
- [BIP040 — Constructors (`init`)](bip040_constructors.md)
- [BIP043 — Parallelism](bip043_parallelism.md)
- [BIP045 — The Optimization Zoo](../05-reference/bip045_the-optimization-zoo.md)
- [BIP051 — Standard library (`std/math` `fdlibm` bit-exactness)](bip051_standard-library.md)
- [BIP053 — Sound Babble core: 2×3 capabilities & `TypedTree`](bip053_unified-capabilities-alias-heap-and-typed-tree.md)
- [BIP057 — Cranelift-style acyclic e-graph (`AEGraph`) for unified structured `HIR`](bip057_cranelift-style-acyclic-egraph.md)
