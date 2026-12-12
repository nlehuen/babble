# BIP068: Multi-Value Unboxed `fastRecord` Returns on WebAssembly

- **Status:** Implemented (`BIP068-I1`–`I3`)
- **Date:** 2026-12-12
- **Related BIPs:** [BIP025](bip025_compile-to-wasm.md), [BIP061](bip061_profile-guided-sroa-inlining-and-jvm-codegen.md), [BIP014](../06-archived/bip014_optimization-passes.md)

## 1. Motivation

On WebAssembly 3.0 (`WasmGC`), record *parameters* are already unboxed: `UnboxedBorrowSpecializer` synthesizes `$unboxed` companion functions for `borrow` record parameters (`BIP014-I4`), and `InterfaceUnboxSpecializer` synthesizes `$u0` interface table slots (`BIP061-I7`). Record *returns*, however, remained boxed on every non-inlined call: each callee allocated a WasmGC struct (`struct.new $Vec3`) even when the caller immediately projected `.x`/`.y`/`.z` and discarded the reference.

WebAssembly 3.0 natively supports multi-value function returns (`(result f64) (result f64) (result f64)`). Because the JVM cannot return multiple unboxed scalars from a method, this optimization is strictly WebAssembly-only, gated on `PassContext.target().isWasm()` (the same target gate used by `FbipReusePass`).

## 2. Semantics & Design Decisions

- **`BIP068-D1` (Wasm-only, projection-only consumers):** Records carry value identity (`same(a, b)`, `BIP002-D7`). A call site is rewritten to unpack multi-value fields only when its result is consumed purely by field projection (or non-escaping local copies/destructuring) — the exact escape rule enforced by `ScalarReplacePass`. Escaping calls (such as `same(f(), f())`), nullable return types (`Vec3?`), and generic/non-`fastRecord` returns are never rewritten.
- **`BIP068-D2` (Target-specific HIR nodes inside SROA):** Two target-specific `HirExpr` nodes are added alongside `RecordReuse`:
  - `HirExpr.ReturnFields(List<HirExpr> fields, ExprMeta meta)`: a multi-value return terminator legal only inside a function with `HirFunction.returnFieldKinds != null`.
  - `HirExpr.UnpackCall(List<HirVar> targets, HirExpr call, ExprMeta meta)`: invokes a `$r0` companion (`DirectBabbleCall`, `DirectStaticMethodCall`, `DirectThisMethodCall`, or `InterfaceCall`) and stores the `N` returned primitives into `targets` in order (popped in reverse order from the Wasm value stack).
  - `HirFunction` gains `returnFieldKinds` (`PrimitiveKind[]`, null by default) and `returnRecordLayout` (`LoweringTargets.UnboxParamLayout`, computed in `HirDeclLowerer` via shared `TypeHierarchyIndex.unboxLayoutForType(Type)`).
- **`BIP068-D3` (Callee companion `$r0` eligibility & SROA synergy):** Sub-pass 2b (`UnboxedReturnSpecializer`) clones eligible functions/methods returning a non-null top-level plain `fastRecord` with 1 to 6 primitive fields into a `$r0` companion:
  - Disqualifies `SelfTailCall` (preserving Wasm `return_call` O(1) stack depth), `RecurseRef`, `Try` and `Parallel` (avoiding multi-value `finally` return-slot spilling in P1), captured locals, and non-method capturing closures (whose `$env` struct type is per-function).
  - Rewrites own-level `Return(e)` and tail `e` (threading through `Block` and `If`/`else` tails) into `Block(def $ret = e; ReturnFields($ret.f0 ... $ret.fN))`, and rewrites `SelfRecurseCall` into an explicit call to the original (which sub-pass 3 can then retarget to `$r0`).
  - Sub-pass 3 (`ScalarReplacePass`) then scalarizes `$ret` inside every `$r0` companion: `DirectNew` returns become pure scalars with zero `struct.new`; chained `$r0` calls become `UnpackCall`s; `If`/`Block` joins thread cleanly; and shared/field returns remain `struct.get`s.
  - Unused companions (including those whose callers were all disqualified by SROA) are pruned by a reachability walk after sub-pass 3 and `RecordBetaReducer`.
  - Composes automatically with `$unboxed` borrow parameter companions (`f$unboxed$r0`).
- **`BIP068-D4` (Interface table `$r0` slots & thunks):** `LoweringTargets.MemberSpec` carries `returnLayout` (`UnboxParamLayout`). For interface members with surviving `$r0` call sites (and without a `$u0` parameter companion; combined `$u0$r0` slots are deferred), `UnboxedReturnSpecializer` populates `HirInterface.unboxedReturnMembers`, `HirInterface.unboxedReturnDefaultFunctionIds`, and `HirClass.unboxedReturnMethodFunctionIds`, and synthesizes `$r0` companions for implementors and default methods. `WasmITableGen` adds an `m$r0` slot with a multi-result signature, fills it directly via `exactSlotSig` (or inherited `$r0` default), and emits `thunk_C*_I*_m$r0` (calling the boxed slot and unpacking via `struct.get`) for implementors needing adaptation (optional parameters, overloads, rest parameters, or cross-module implementors without a pre-synthesized `$r0` companion). `WasmMemberEmitter` also supports single-implementer devirtualization for `$r0` slots.

## 3. Implementation Phases

- **`BIP068-I1` (Direct-call companions & plumbing):** `HirExpr.ReturnFields`, `HirExpr.UnpackCall`, `HirFunction.returnFieldKinds`/`returnRecordLayout`, `TypeHierarchyIndex.unboxLayoutForType`, IR/optimizer/backend plumbing (including `HirVerifier`, `HirDcePass`, `HirLiveness`, `HirSccpPass`/`HirSccpBounds`, `AeGraphBuilder`, `InlinePass`/`InlineSubstHelper`, `HirEGraphSimplifyPass`, `HirArrayIdiomPass`, `FbipReusePass`, `CrossModuleInlineExporter`, `WasmMultiValueEmitter`), `UnboxedReturnSpecializer`, `ScalarReplacePass`, and `RecordBetaReducer` direct-projection unpacking.
- **`BIP068-I2` (Interface table `$r0` slots & thunks):** `LoweringTargets.MemberSpec.returnLayout`, `HirInterface.unboxedReturnMembers`/`unboxedReturnDefaultFunctionIds`, `HirClass.unboxedReturnMethodFunctionIds`, `WasmObjectSystem.ITableSlot.unboxedReturnLayout`, `WasmITableGen` `$r0` slots/`exactSlotSig`/`emitUnboxedReturnITableThunk`, and `WasmMemberEmitter` single-implementer devirtualization.
- **`BIP068-I3` (Measurement & verification):** Verified byte-for-byte `scene.ppm` parity on `examples/raytracer` (`--argon`) plus `--dogfood` (`babblebabble`, `babble-zstd`), with `raytracer-ppm.wasm` emitting multi-value `$r0` companions for `traceRay`, `remPio2`, `kernelRemPio2`, `randomRange`, `worldToHead`, `boundingBox`, and cross-module interface slots `Background.sample$r0` and `Hittable.boundingBox$r0` (1.392s min / 1.402s median on Node.js v24.14.0).
