# Babble Formal Verification Workspace (`formal/`, Lean 4)

Isolated Lean 4 (`Lake`) formal verification workspace for Babble (`BIP046`, `BIP043`), kept completely outside `babble-runtime.jar` and standard `mvn test`.

## Modules

- `BabbleFormal/Capability.lean` — `BIP053` 2×3 reference capability grid (`{const, mut} × {unique, borrowed, shared}`): partial order of `implicitTransfer`, join-semilattice `join`, Pony deny invariant (`mut shared ⇏ const shared`), `const_* ⇏ mut_*`, and viewpoint adaptation (`adapt`) deep-immutability soundness.
- `BabbleFormal/Effect.lean` — 5-point OPAL `Purity` lattice (`Purity.java`) and `EffectSet` extended with covariant `@THREADSAFE`, branch `intersect`, and `BIP017` `fn calling f` monotonicity.
- `BabbleFormal/ModalKind.lean` — `ModalKindTable` (`Axis.PORTABILITY` = `Send`, `Axis.CONTENTION ∧ Axis.PORTABILITY` = `Sync`), monotone greatest-fixpoint soundness for recursive nominal types, `Sync <: Send`, and `const shared T` (`T <: Send`) ⇒ `Sync`.
- `BabbleFormal/ParallelDRF.lean` — Pre-implementation Data-Race Freedom (`BIP046-I4`) for `BIP043` structured parallelism over `BIP053`'s capability grid: N-way `parallel (...)` DRF (`parallel_multi_drf`), scoped `const borrowed` read of `mut unique` (`scoped_borrow_drf_and_unwritten`), disjoint in-place `fill`/`mapInPlace`/`forEachMut` over `AliasHeap.isDeeplyUnique` collections (`disjoint_inplace_drf`), and associative tree reduction determinism (`parallel_reduce_chunks_eq_foldl`).
- `BabbleFormal/ParallelProtocol.lean` — State-machine verification of `PlatformRuntime`'s adaptive dynamic chunk claiming and fail-fast structured cancellation protocol across arbitrary interleavings (`protoInv_reachable`, `cancel_monotonic_and_no_new_claims`, `normal_completion_exact_coverage`, `failure_never_silently_succeeds`).
- `BabbleFormal/Audit.lean` — Mechanical `#print axioms` audit checking zero `sorryAx` and zero custom axioms.

## Running

```bash
./formal/verify.sh
```
