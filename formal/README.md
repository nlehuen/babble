# Babble Formal Verification Workspace (`formal/`, Lean 4)

Isolated Lean 4 (`v4.36.0`, `Lake`) formal verification workspace for Babble (`BIP046`, `BIP043`, `BIP053`), including an executable reference interpreter for Babble Core, kept outside `babble-runtime.jar` and Maven compilation while enforced in GitHub Actions (`Lean 4 Formal Proofs` job in `.github/workflows/maven.yml`).

## Modules

- `BabbleFormal/Capability.lean` — `BIP053` 2×3 reference capability grid (`{const, mut} × {unique, borrowed, shared}`) matching `Capability.java`: positional resolution (`resolve_stored_only_shared`, `stored_always_adapts`), partial orders of `implicitTransfer` and `view` (`view_implies_implicitTransfer`), join-semilattice `join`, Pony deny invariant (`mut_shared_never_const_shared`), `const_never_transfers_to_mut`, single-step and unbounded multi-hop path viewpoint adaptation (`adaptPath`, `adaptPath_const_never_mut`, `adaptPath_deep_immut_stored_preserves`).
- `BabbleFormal/Effect.lean` — 5-point OPAL `Purity` lattice (`Purity.java`) and Java-aligned `EffectSummary` (`EffectSet.java`) with constructor normalization (`normalize_idem`), `!cb.hermetic ⇒ !deterministic` forwarding (`callingCompose_monotone_cb`), contravariant receiver bridge (`receiverSatisfies_iff_contravariant_transfer`), explanation via Pony's deny invariant of why `constShared` and `mutBorrowed` receivers have no common non-unique lower bound (`no_common_nonunique_receiver_for_constShared_and_mutBorrowed`), and branch `intersect` soundness (`intersect_sub_left`).
- `BabbleFormal/ModalKind.lean` — `ModalKindTable` (`Axis.PORTABILITY` = `Send`, `Axis.CONTENTION ∧ Axis.PORTABILITY` = `Sync`) matching `ModalKindTable.java` (`EffectSummary.threadsafe` on functions, `hasUnsafeMutMethod` permitting `@THREADSAFE mut` methods on `Sync` classes, and `qualIsSync` on `javaAxiom` type arguments: `javaAxiom_mut_send_nonsync_rejected`), monotone greatest-fixpoint soundness (`gfpIter_above_postfixpoint`), `Sync <: Send` (`evalSync_implies_evalSend`), `const shared T` (`T <: Send`) ⇒ `Sync` (`const_shared_send_is_sync`), and verification of `ModalKindTable.java`'s stateful DFS cycle-detection and `!assumed || inProgress.isEmpty` partial-memoization algorithm (`dfsNode_guarded_sound`, `dfsNode_guarded_top_sound`) paired with a 2-node mutually recursive counterexample proving why unguarded DFS caching corrupts (`naive_unconditional_dfs_cache_corrupts`).
- `BabbleFormal/ParallelDRF.lean` — Operational Data-Race Freedom (`BIP046-I4`) connecting `Capability`, `Effect`, and `ModalKind` to a concrete pointer-bearing object heap (`Heap`, multi-hop `Reachable`), static capability/`@THREADSAFE` expression synthesis (`synthCap`, `ValidParallelFork` matching `ParallelEffectAnalyzer.java`), and big-step operational semantics (`EvalParExpr`, `EvalPath`) with field mutation, branch-local allocation arenas, `syncAtomic` objects, and `BIP028` exception unwinding:
  - Operational preservation & heap-framing soundness (`evalPath_frame_sound`, `evalParExpr_frame_sound`, `evalParExpr_preserves_heapKind`).
  - End-to-end N-branch operational DRF (`branchMutPool_disjoint_sibling_readPool`, `checked_parallel_operational_drf`, `parallel_multi_drf`).
  - Scoped `const borrowed` read-only borrowing of `unique` `Send` graphs with bit-for-bit post-join memory preservation (`scoped_borrow_operational_unmodified`, `scoped_borrow_drf_and_unwritten`).
  - Disjoint in-place slice mutation (`disjoint_inplace_operational_drf`, `disjoint_inplace_drf`).
  - Necessity counterexample proving why `AliasHeap.isDeeplyUnique` cannot be weakened to shallow root inequality (`shallow_unique_without_deep_unique_races`).
  - Arbitrary binary fork-join partition-tree associative reduction determinism (`ReduceTree`, `arbitrary_tree_reduce_eq_foldl`, `two_tree_topologies_agree`, `parallel_reduce_chunks_eq_foldl`).
- `BabbleFormal/ParallelProtocol.lean` — Unbounded interleaving verification of `PlatformRuntime.java`'s actual two-step non-atomic chunk-claiming loop (`!cancelled.get()` → `.checkedCancel` → unclamped `nextIdx.getAndAdd(step)`), CAS-once `firstError` + `suppressedErrors`, and parent-interrupt propagation: invariant preservation (`protoInv_reachable`), no premature worker termination (`no_premature_termination`), exact `[0, n)` partition coverage without assuming `nextIdx = n` (`normal_completion_exact_coverage`), fail-fast exception reporting (`failure_never_silently_succeeds`, `firstError_cas_immutable`), post-cancellation bound (`cancel_monotonic_and_bounded_claims`), and an explicit trace witness showing non-atomic post-cancel `nextIdx` advancement (`nonatomic_post_cancel_claim_witness`).
- `BabbleFormal/Core/` — **Babble Core**, an executable reference interpreter in Lean 4 for Babble's scalar, functional and object fragment (`BIP046-P3`), described below.
- `BabbleFormal/Featherweight/` — **Featherweight Babble**, a typed small-step heap calculus with kernel-checked Progress, Preservation, type safety and deep immutability (`BIP046-P3`, steps 1 and 2.1), described below.
- `BabbleFormal/Audit.lean` — Prints `#print axioms` for every headline theorem and runs an exhaustive compile-time Lean 4 kernel `Environment` audit across every declaration in `BabbleFormal`, failing if any declaration is `unsafe` or transitively depends on any postulate outside `{propext, Quot.sound, Classical.choice}` (`sorryAx`, `Lean.ofReduceBool`, `Lean.trustCompiler`, or custom axioms).

## Babble Core: a reference interpreter in Lean 4

`BabbleFormal.Core` runs Babble programs with a definitional interpreter that mirrors the Java `Interpreter`, so that it can serve as an independent oracle for the JVM and Wasm backends (`BIP046-P3`, `BIP032`). It covers `int`/`long`/`double`/`bool`/`string`/`null` values; `def`/`var` with hoisted block scopes; assignment and compound assignment; every scalar operator; `if`/`while`/`for` over ranges with `break`/`continue`; `in` on ranges; closures with shared captured cells, `recurse`, positional/named/default arguments, and constant-stack self tail calls (`BIP024`); `throw`/`try`/`catch`/`finally`; the `print`, `println`, `assert`, `discard` and `exception` built-ins; and the object model (`BIP002`, `BIP056`): `class`, `record`, `object`, `interface` and `enum` expressions, `def`/`var`/`private` members and member parameters, the primary constructor and its parameterless `init` block, `static` blocks, `this`, member selection and (compound) assignment with the runtime's member errors, bound methods, interface default methods and `super`/`super(I)` calls, operator methods (`a + b` is `a.plus(b)`), record structural equality and `toString`, enum constants, aliases, ordering, `valueOf` and `fromValue`. Type parameters and explicit type arguments are parsed and ignored. Programs are assumed to have passed the Java front end: the core has no type checker, and keeps type annotations only where they change run-time values (`int → long → double` widening).

```mermaid
flowchart LR
    SRC["Babble source"] --> LEX["Lexer.lean"] --> PARSE["Parser.lean\n(Babble.g4 precedence, hoisting,\ntail-call marking)"]
    PARSE --> EVAL["Eval.lean\n(fuel-indexed big-step evaluator)"]
    NUM["Num.lean\n(wrapping int/long, floored // and mod,\nkernel-checked laws)"] --> EVAL
    DBL["Double.lean\n(correctly rounded literals,\nJava Double.toString)"] --> EVAL
    EVAL --> RUN["Run.lean / Batest.lean"]
```

- `Num.lean` — `int`/`long` as mathematical integers wrapped into range, with kernel-checked laws: wrapping is the identity in range and idempotent, `+` and `*` are commutative, associative and distributive despite overflow, `x - x == 0`, `~~x == x`, `x << 1 == x * 2`, `b * (a // b) + a mod b == a`, `0 ≤ a mod b < b` for `b > 0`, and `MIN_VALUE // -1 == MIN_VALUE`.
- `Double.lean` — correctly rounded decimal literals and `long` → `double` conversion, and Java's shortest-decimal `Double.toString` (JDK 19+), on exact `Nat` arithmetic over the binary64 bit pattern.
- `Syntax.lean`, `Lexer.lean`, `Parser.lean` — the abstract syntax and a total parser following `Babble.g4`'s precedence and newline rules. Anything outside the core (collections, `match`, `is`/`as`, `overload`, explicit `init` constructors, Java interop, `char`, `float`, ...) is reported as `unsupported in Babble Core`.
- `Value.lean`, `Eval.lean` — values, the operators of `Operators.java`, and the evaluator. Classes and instances live in the evaluator's world beside the heap of cells; an instance holds one slot per member of its class's layout (`ClassShape`), empty until its definition runs. It is total: it recurses structurally on a fuel argument, so running out of fuel is an explicit outcome, never a hang. Invocations nest at most `maxCallDepth` deep before `Stack overflow`.
- `Batest.lean` — runs the `.batest.md` specifications (see below). `Tests.lean` holds build-time `#guard` checks of `Double.toString` and of end-to-end programs against JVM output.

Like the rest of `BabbleFormal`, the interpreter has no `partial` or `unsafe` definition and no custom axiom: the kernel audit covers it.

### Running programs and specifications

```bash
cd formal
lake build
./.lake/build/bin/babble-core script.ba                     # run a program
./.lake/build/bin/babble-core --batest ../babble-tests/src/test/batest   # run the specs
./.lake/build/bin/babble-core --batest --verbose ../babble-tests/src/test/batest/control/while_loops.batest.md
```

`--batest` runs every case the core can judge against the expected `stdout` and `error` blocks that every JVM and Wasm backend already satisfies. Cases are skipped, with a reason, when they use features outside the core, sessions, virtual modules or regex expectations, or when they expect a diagnostic of the Java front end. The summary lists the most frequent reasons, which is the roadmap for growing the core. `verify.sh` requires zero failures and at least `--min-pass` passing cases. That number is a ratchet: raise it when the core grows. When the core disagrees with a spec, find which side is wrong: a bug in the Java backends is a `BIP032` jailbreak.

## Featherweight Babble: type safety and deep immutability of a heap calculus

`BabbleFormal.Featherweight` is a calculus for proofs, beside Babble Core: Babble Core is big-step, fuel-indexed and untyped, which cannot state Progress. Step 1 covers `int` (with Java wrapping and a floored `//` that throws on zero), `bool`, exception values, single-parameter closures, `def x = v; body`, mutable cells (a Babble `var` elaborates to a cell, so closures share captured cells), classes with `def` and `var` fields over a class table, and `throw`/`try`/`catch`. Step 2.1 adds two of `BIP053`'s capabilities to class references, `const shared` and `mut shared`: an object's capability is fixed when it is allocated, `new const C(args)` requires every argument to be deeply immutable (scalars or `const shared` references: the implicit freeze of a temporary), a field reads through a `const shared` base as `const shared`, and only a `mut shared` reference can write a field. `unique`, `borrowed`, explicit `freeze`, `const` closures, generics, interfaces and enums are left for later steps (`BIP046`).

- `Syntax.lean` — types, terms, values, substitution, evaluation frames, heaps, and the small-step relation `Step μ e μ' e'`. One `raise` rule propagates `throw v` through any frame; `try` catches it.
- `Typing.lean` — the typing judgment `HasType CT S Γ e t` under a store typing `S` (each location is a cell, or an object of a class with its capability), heap typing `HeapOk`, weakening of the store and of the context, and the substitution lemma (`HasType.substTop`).
- `Safety.lean` — canonical forms, **Progress** (`progress`: a well-typed closed term is a value, an uncaught `throw v`, or steps), **Preservation** (`preservation`: a step keeps the type under an extended store typing `S ++ T` that types the new heap), and **type safety** over any number of steps (`type_safety`).
- `Immutability.lean` — **deep immutability**, the operational form of `BIP053` §4.8's invariant: everything reachable from a `const shared` object, including through captured locations of closures, is `const shared` (`Frozen.reaches`); every reference into that graph has a `const shared` type, so no `mut` reference reaches it (`deep_immutability_invariant`); and however long a well-typed program runs, no object in that graph changes (`deep_immutability`).
- `Examples.lean` — evidence that the theorems are not vacuous: values do not step, the ill-typed `1(2)` is stuck (`stuck_int_app`), and a counter closure that increments a captured cell is well typed and therefore never gets stuck (`counter_safe`). For deep immutability: a `const shared` box is typable, a `mut shared Box` field reads as `const shared` through a frozen holder (`frozen_read_is_const`), `mut shared` objects really are written (`mutable_box_written`), and the type system rejects writing a `var` field through a `const shared` reference (`write_through_const_rejected`) and freezing a holder over a `mut shared` box (`freeze_over_mut_rejected`).

## Running

```bash
./formal/verify.sh
```
