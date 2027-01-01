# BIP054: Java Interop on a Sound Core — Unverified by Default, Pockets of Verification

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
|-------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 054                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Date**          | 2026-12-02                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| **Status**        | Implemented (`BIP054-D1`–`BIP054-D10` settled, of which `BIP054-D1`–`BIP054-D2` moved from `BIP053`; `BIP054-I1`–`BIP054-I4` landed; `BIP054-Q8` left for later)                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| **Depends on**    | The sound Babble core ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md): capabilities, `AliasHeap`, the external-callee boundary of §3), unified `CallContract` ([bip052_unified-call-contract-and-effect-checker.md](bip052_unified-call-contract-and-effect-checker.md)), axioms & bytecode analysis ([bip019_refactoring-axioms.md](bip019_refactoring-axioms.md), [bip030_axiom-nullability-and-inferred-effects.md](bip030_axiom-nullability-and-inferred-effects.md)), exception handling ([bip028_exception-handling.md](bip028_exception-handling.md)) |
| **Scope**         | Everything the Babble type and effect system assumes about Java: the contract an unknown Java callee gets (the **top contract**), the **pockets** where Babble narrows it — **verified** by Babble itself (Babble-compiled classes, bytecode analysis, runtime checks at the boundary) or **trusted** (curated axioms) — and the declarative-axiom cleanup formerly planned as `BIP053`'s first pillar                                                                                                                                                                                                                             |
| **Compatibility** | Breaking by design, under the same policy as `BIP053` §1.2: every Babble program lives in this monorepo, so each phase changes behavior outright and migrates every affected file in the same change.                                                                                                                                                                                                                                                                                                                                                                                                                              |

---

## 1. Summary

[`BIP053`](bip053_unified-capabilities-alias-heap-and-typed-tree.md) makes Babble's own type and effect system sound **in isolation**: Babble code, the prelude, core collections, and scalar operators. Every call into Java reaches that core only through a `CallContract` (`BIP052`) supplied by an **external contract provider** (`BIP053` §3), and the core's soundness argument (`BIP053` §4.8) holds *relative to* that provider: each contract must over-approximate what the callee can really do.

This BIP specifies the provider. Its starting point is that **Java is not verified**. An unknown Java method gets the **top contract** (§2): it may retain, mutate, and alias everything it is given, touch any external state, throw anything, and call its callbacks at any time. Precision comes back only through explicit **pockets** (§3), and every fact a pocket adds is labelled with how Babble knows it:

- **Verified** — established by Babble: the class was compiled from Babble, bytecode analysis proves the fact on the code that runs, or a runtime check at the boundary enforces it.
- **Trusted** — asserted, not verified: a curated axiom in `babble-core/src/main/java/org/babblelang/axioms/`, reviewable and attackable (`BIP032`), but taken on faith.

### 1.1 What Changes From Today

Today's provider ([`BIP019`](bip019_refactoring-axioms.md) §2.4 tiers) leans on trust:

|                                                                                        Today                                                                                        |                                                                                                                   This BIP                                                                                                                    |
|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| Curated axioms **override** bytecode inference "wherever it is wrong, too weak, or must not be relied on" (`BIP019` §2.2).                                                          | Verified facts are never overridden by trusted ones. A curated axiom adds facts that verification cannot prove (natives, interfaces, and bodies too complex to analyze); an axiom that the bytecode disproves is a build error (`BIP054-D5`). |
| Interface contracts are trusted for **every implementation** (`Collection`, `Map`, `Iterator`, `Iterable`: `BIP019` §2.6, still `QUESTIONABLE` for arbitrary Java implementations). | What bytecode analysis infers from a method body counts only when that body is known to run (`BIP054-D8`). An interface call gets the top contract unless a curated axiom, a trusted pocket, covers it (`BIP054-D5`).                         |
| Facts inferred from the **compile-time** JDK's bytecode are relied on wherever the program runs, including an AOT jar on another JRE.                                               | A verified fact is tied to the bytecode it was verified on (`BIP054-D7`).                                                                                                                                                                     |
| Hardcoded JDK tables remain in `JavaEffectResolver` and `JavaCallLowering` (PR #277).                                                                                               | Removed by `BIP054-I1` (§6).                                                                                                                                                                                                                  |
| The unconstrained tier (`BIP019` §2.4, tier 8) is the fallback but its meaning in capability terms is implicit.                                                                     | The top contract is defined exactly in `BIP053`'s capability terms (§2).                                                                                                                                                                      |

### 1.2 Non-Goals

- Changing the core: `BIP053` defines capabilities, `AliasHeap`, and the `CallContract` boundary. This BIP only produces contracts.
- Verifying arbitrary third-party Java. Pockets are chosen where precision pays off; everything else stays top.
- Reflection, `sun.misc.Unsafe`, and JNI acting behind the type checker's back (out of scope for `BIP032` too).

---

## 2. `BIP054-D3`: The Top Contract

An unknown Java callee — no verified or trusted fact applies — gets the **top contract**, stated in `BIP053`'s terms:

- **Arguments and receiver:** each reference argument must be transferable to **`mut shared`** (`BIP053` §4.3.1): the callee may retain it, mutate its whole graph, and hand it to other code. Deeply immutable values cross modes and pass freely (`BIP053` §4.9). Consequently a frozen (`const unique` / `const shared`), borrowed (`borrowed`), or `const` Babble value cannot be passed to an unverified Java parameter, and a `mut unique` argument demotes to `mut shared`. (Java can mutate a Babble object only by calling its JVM methods, which include `fn mut` ones; `BIP054-D6` explains why no adapter relaxes this.)
- **Return:** `mut shared`, nullable, possibly aliasing any argument's graph, the receiver's, and `External`. Its data type is the one fact always checked: `Types.check` / `JavaTypes` at the boundary (dynamically verified, §3.1).
- **Effects:** `io` and `volatile`, non-hermetic (so `BIP053` §5.3 rule 10 havocs every `mut` argument's graph with `External`), may throw any `Throwable` including `java.lang.Error` (`BIP028`), may not terminate. The asynchronous `VirtualMachineError`s that any call can raise (`StackOverflowError`, `OutOfMemoryError`, `InternalError`) are not counted, here or in any pocket: otherwise no call would be `nothrow` (§6.3, `BIP032-D5`).
- **Callbacks:** a Babble function value passed to a top callee may be called any number of times, with any arguments, during the call or at any later time (it is retained). Its effects join the caller's, and its captures escape as `shared` (`BIP054-D9`). It may also run on another thread, so what it captures must be safe to share (`BIP054-D10`).

With the top contract for every Java callee, `BIP053`'s soundness argument holds without trusting anything about Java. Every pocket below must keep it holding: a pocket may only narrow the top contract to something that is still an over-approximation of the callee.

---

## 3. `BIP054-D4`: Pockets, and How Each Fact Is Known

Every fact a Java `CallContract` states beyond the top contract carries its **tier**: `VERIFIED` or `TRUSTED`. Verified beats trusted, and both beat top. `-axioms` prints the tier of each fact, and diagnostics that depend on a trusted fact say so.

### 3.1 Verified Pockets

|                      Pocket                      |                                                                                                     What is verified                                                                                                     |                                                                                                           Notes                                                                                                            |
|--------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **Babble-compiled classes**                      | Everything: classes, records, objects, interfaces, and SAM lambdas compiled from Babble carry the contracts the Babble analysis derived.                                                                                 | Includes `RM003` adapters generated by Babble and [`BIP065`](bip065_idiomatic-jvm-codegen-and-synthetic-cleanup.md)'s `$`-free `babble.<path>.<stem>.<Name>` / `<PascalStem>Ba` Java package, constructor, and method ABI. |
| **Bytecode analysis** (`BytecodeEffectAnalyzer`) | Effects, mutation, retention, `throwsJavaError` (`BIP054-D2`), nullness of returns, for **closed** targets: `static`, `private`, `final`, constructors, and calls on receivers whose exact class is known (`BIP054-D8`). | Relative to the bytecode analyzed (`BIP054-D7`). Open dispatch (`INVOKEINTERFACE`, non-final `INVOKEVIRTUAL` on an inexact receiver) yields top for that call.                                                             |
| **Structural immutability**                      | A `final` class whose fields are all `final`, of deeply immutable types, and that does not leak `this` from its constructors is deeply immutable.                                                                        | Lets value classes (`String`, boxed numbers, `java.time`) be `immutable` by proof where bytecode allows, instead of by axiom.                                                                                              |
| **Runtime checks at the boundary**               | Return data types and `T!` nullness (`Types.check`, `JavaTypes`, `BIP030`); optionally exact-class guards (`BIP054-D8`).                                                                                                 | A false fact fails at the boundary instead of continuing unsoundly.                                                                                                                                                        |

### 3.2 Trusted Pockets

Curated axioms (`curated.ba`, `*Axioms.java` stubs) remain the **only** place trust lives (`BIP019`'s invariant, enforced by `AxiomsTestCase`). They cover what bytecode cannot show:

- `native` methods (`StrictMath.sin`, `System.nanoTime`);
- interface and protocol contracts (`Comparable.compareTo`, `Object.hashCode` as applied to Babble implementations, `BIP019` §2.6);
- `foldable` / `idempotent` optimizer facts;
- `immutable` for JDK classes whose immutability bytecode cannot prove;
- the declarative `unordered` and `aliasesElements` words of `BIP054-D1`.

A trusted fact never overrides a verified one, and a fact that bytecode analysis merely fails to prove stays trusted (`BIP054-D5`). Each trusted fact remains reviewable as one axiom, and `BIP032` campaigns attack built-in axioms as before.

### 3.3 Candidate Pockets, in Order of Payoff

1. **Pure math and natives** (`Math`, `StrictMath`): what the ray tracer's hot paths need; trusted for natives, verified for the pure-Java methods.
2. **Value classes** (`String`, boxed numbers, `BigInteger`, `BigDecimal`, `java.time`): verified immutability where the structure allows, trusted otherwise.
3. **Java collections Babble creates itself** (`java.util.ArrayList()` constructed in Babble): the exact class is known, so its methods are closed targets for bytecode analysis; element protocol calls (`equals`, `hashCode`, `compareTo`) take the elements' own contracts.
4. **Babble callbacks run during the call only** (`List.forEach`, `Collections.sort` with a comparator): `calling` within the frame instead of retained (`BIP054-D9`).
5. **Everything else** — I/O, networking, reflection-heavy APIs, third-party libraries — stays top: `io` is the honest answer.

### 3.4 `BIP054-D5`: An Unproven Axiom Stays, a Disproved Axiom Is a Build Error

*(Settles `BIP054-Q3`.)*

Bytecode analysis over-approximates. When it reports that a method may write, may read mutable state or may throw, it often has only failed to prove the contrary. That is not a verified fact, and it must not cost an optimization. Each curated fact is therefore compared with the bytecode on its own, with three outcomes:

|    Outcome     |                                                               Meaning                                                                |                                      Result                                       |
|----------------|--------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------|
| **Proved**     | The analysis establishes the fact.                                                                                                   | `VERIFIED`                                                                        |
| **Not proved** | The analysis is silent, runs out of budget, or finds only that the contrary may happen.                                              | The axiom stands, labelled `TRUSTED`. Contracts and generated code do not change. |
| **Disproved**  | The contrary happens on every path that returns normally, such as a write to a receiver field in a method declared not to mutate it. | Build error naming the axiom and the instruction.                                 |

An effect on only some paths is not a disproof: `String.hashCode` writes its cache field, yet no caller can observe it. `AxiomSoundnessTestCase` keeps testing trusted axioms by running them.

**Why it matters.** In a survey of the public methods of 12 JDK classes at `af493ddf` (`Math`, `Integer`, `Long`, `Double`, `Character`, `String`, `BigInteger`, `BigDecimal`, `LocalDate`, `java.time.Duration`, `ArrayList` and `Arrays`), 439 of 923 methods are pure today, and 222 are both pure and `nothrow`. When the analysis ignores each method's own axiom, it proves 370 and 188. `String` falls from 83 pure methods to 38, losing `charAt` and `hashCode`, and `ArrayList` from 18 to 6, losing `get`. These are lower bounds on the loss, since callees kept their axioms.

### 3.5 Objects, Classes, Callbacks and Threads at the Boundary

- **`BIP054-D6` — A Babble object that Java must not mutate is rejected** (settles `BIP054-Q1`). A `const` or borrowed mutable object cannot be passed to an unverified parameter, as the top contract says. A view whose mutating methods throw would break object identity, and a capability check inside every `fn mut` method would slow down Babble's own calls. An adapter can be proposed later if real programs need one.
- **`BIP054-D7` — A jar records the JDK it was compiled with** (settles `BIP054-Q2`). The program warns at startup when the major version of the running JDK differs. Verifying the facts again at startup would be safer but slower. The remaining risk is a JDK method whose behavior changes between versions.
- **`BIP054-D8` — When the exact class of a Java object is known** (settles `BIP054-Q4`). It is known when the static type is a `final` class, when Babble code constructed the object, or when a verified method returned an object of known class. There is no `exact` axiom. A run-time `getClass()` check, with the top contract as fallback, is added only where the audit of `BIP054-I3` finds a hot path that needs it.
- **`BIP054-D9` — Java keeps a callback unless shown otherwise** (settles `BIP054-Q5`). A callback runs only during the call if the bytecode proves that it is neither stored nor passed to code that may store it (`VERIFIED`), or if an axiom says so (`TRUSTED`). `BIP054-D5` applies to such axioms like any other.
- **`BIP054-D10` — A callback given to unknown Java code must be `threadsafe`** (settles `BIP054-Q6`). Java may run it on another thread while the caller still uses the same data, so its captures must be `Sync`. `Send` alone would only make a transfer safe. A callback proved or trusted to run during the call, on the calling thread, is exempt. §7.3 describes the rule as built: it looks at the captures, not at the `threadsafe` effect, which also fails for any callback that calls unknown Java code.

---

## 4. Relationship to `BIP053`, `BIP043`, and `BIP062`

- [`BIP053`](bip053_unified-capabilities-alias-heap-and-typed-tree.md) (`BIP053-I1`–`I3`) has landed: it already treats Java through the provider boundary of its §3 and maps today's provider onto the 2×3 capability grid (Java returns `mut shared`, `fresh` returns `mut unique` temporaries, `immutable` classes deeply immutable).
- [`BIP062`](bip062_diagnostics-stack-traces-and-debug-info.md) (`BIP062-I1`–`I8`) and [`BIP043`](bip043_parallelism.md) (`BIP043-I1`–`I6`) have also landed: axiom diagnostics already carry semantic code `E0501` (`BIP062-I6`), `Diagnostic.notes()` / `LabeledSpan`s are ready to render `BIP054-D4` trusted-fact attributions, and `Send`/`Sync` + `@THREADSAFE` (`BIP043`) provide the exact thread-crossing vocabulary needed by `BIP054-D10`.
- `BIP054-I1`–`I4` have landed; `BIP054-I4` builds directly on `BIP053`'s capabilities, its `AliasHeap` havoc rule for non-hermetic callees, `BIP043`'s `Send`/`Sync`, and `BIP062`'s structured diagnostic notes.

---

## 5. Open Questions

- **`BIP054-Q8` — Exceptions.** Whether `throwsJavaError` (`BIP054-D2`) generalizes into a verified "throws only these types" fact usable by `catch` exhaustiveness. Left for later: it adds precision, not safety.

Settled: `BIP054-Q1` → `BIP054-D6`, `BIP054-Q2` → `BIP054-D7`, `BIP054-Q3` → `BIP054-D5`, `BIP054-Q4` → `BIP054-D8`, `BIP054-Q5` → `BIP054-D9`, `BIP054-Q6` → `BIP054-D10`, `BIP054-Q7` → the audit of §7.2 (curated axioms stay trusted, interfaces included).

---

## 6. `BIP054-I1`: Declarative JDK Axioms, Bytecode `throwsJavaError`, and `AxiomParser` Split

*(Moved from `BIP053`, where it was the first pillar and phase; `BIP054-D1`–`BIP054-D2` were that BIP's first two decisions before it was renumbered.)*

### 6.1 Problem Statement

`AxiomsTestCase` enforces that `BuiltinAxioms.EMPTY` with bytecode analysis disabled knows nothing about Java classes — yet four JDK assumptions were still hardcoded in Java analysis code to close `BIP032` escapes:

1. [`JavaEffectResolver.java`](../../../babble-core/src/main/java/org/babblelang/analysis/interop/JavaEffectResolver.java) (`unorderedHashKeyType`, lines 504–519): hardcodes `HashSet`, `HashMap`, `Hashtable`, `ConcurrentHashMap`, `ConcurrentHashMap.KeySetView`, `IdentityHashMap`, and `WeakHashMap` (expanded in PR #277) to detect hash-iteration-order nondeterminism (`volatile`).
2. [`JavaEffectResolver.java`](../../../babble-core/src/main/java/org/babblelang/analysis/interop/JavaEffectResolver.java) (`isCollectionFactoryMethod`, lines 779–801): hardcodes `List.of`/`copyOf`, `Set.of`/`copyOf`, `Map.of`/`copyOf`, `Arrays.asList`, and `Collections.nCopies`/`singleton*`/`empty*` so elements stored via static factory methods taint the returned collection's element provenance.
3. [`JavaCallLowering.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/JavaCallLowering.java) (line 1428): hardcodes `owner == Collections.class && "nCopies".equals(methodName)` to set the `CallContract.ReturnRecipe.Fresh.aliasesElements` flag added in PR #277.
4. [`JavaCallLowering.java`](../../../babble-core/src/main/java/org/babblelang/analysis/effects/JavaCallLowering.java) (lines 503–513): hardcodes `Collections`, `Arrays`, `Collection`, `Map`, and `Optional` (expanded in PR #277) alongside `isInterface()`/`isAbstract()` to estimate whether a Java call may throw a `java.lang.Error` (which Babble `catch (e: exception)` does not intercept).

Simultaneously, [`AxiomData.java`](../../../babble-core/src/main/java/org/babblelang/analysis/interop/AxiomData.java) (1,829 LOC after `AxiomBuiltinParser.java` was extracted in PR #306 and `BIP043` added `send`/`sync`/`threadsafe` axioms) still embeds ANTLR4 parse-tree traversal alongside the immutable `AxiomTable` lookup model, blocking its admission to `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES` (`BIP036-I9`).

### 6.2 `BIP054-D1`: `unordered`, `aliasesElements`, and `AxiomParser` Split

1. **Extract `AxiomParser.java` (completing `BIP036-I9`'s axiom split):**
   - Move all ANTLR4 `BabbleParser.*Context` walking, canonical word-order validation, and `.ba` axiom loading out of `AxiomData.java` into a package-private `AxiomParser.java` in `org.babblelang.analysis`.
   - `AxiomData.java` becomes **100% AST-free** (~800 LOC), owning only the immutable data records (`ClassAxiom`, `MemberAxiom`, `AxiomTable`, `ReturnBound`, `CLASS_WORD_ORDER`, `EFFECT_WORD_ORDER`) and lookup queries.
   - Add `"AxiomData"` to `ArchitectureBoundaryTestCase.AST_FREE_ANALYSIS_CORES`.
2. **Add `unordered` to `AxiomData.CLASS_WORD_ORDER`:**
   - Extend `CLASS_WORD_ORDER` to:

     ```java
     static final List<String> CLASS_WORD_ORDER =
             List.of("exact", "notnull", "immutable", "unordered");
     ```
   - Meaning: iterating this collection/map yields elements/keys in an implementation-defined hash/memory-address order that becomes `volatile` (non-deterministic) unless the element/key type has a deterministic `hashCode` (e.g., scalars, deep `record`s, `immutable` classes with deterministic hash).
   - Annotate `java.util.HashMap`, `java.util.HashSet`, `java.util.Hashtable`, `java.util.IdentityHashMap`, `java.util.WeakHashMap`, `java.util.concurrent.ConcurrentHashMap`, and `java.util.concurrent.ConcurrentHashMap.KeySetView` (and any other unordered JDK hash containers) with `unordered` in [`java/util/curated.ba`](../../../babble-core/src/main/java/org/babblelang/axioms/java/util/curated.ba) (and sibling package `curated.ba` files; `LinkedHashMap`/`LinkedHashSet` preserve insertion order and are *not* `unordered`).
   - Retire `JavaEffectResolver.unorderedHashKeyType`: query `axioms.classAxiom(cls).isUnordered()` (plus interface/supertype fallback for `java.util.Set`/`java.util.Map` when exact concrete class is unknown and not known-ordered like `SortedSet`/`SortedMap`/`LinkedHashSet`/`LinkedHashMap`).
3. **Add `aliasesElements` to `AxiomData.EFFECT_WORD_ORDER`:**
   - Extend `EFFECT_WORD_ORDER` (right alongside `view`, `shallow`, `storesCallback`, `fresh`) with `"aliasesElements"`, wiring it directly into `CallContract.ReturnRecipe.Fresh.aliasesElements` (already added to `CallContract` and `CallTransfer` in PR #277).
   - Meaning: the returned collection/array/container stores references to its non-scalar argument values as elements (so those argument origins enter the returned container's element set / `AliasHeap` element edges, and for `Collections.nCopies(n, x)` with $n \ge 2$ the element is aliased across multiple slots — preventing `unique` element extraction).
   - Annotate `List.of`/`copyOf`, `Set.of`/`copyOf`, `Map.of`/`copyOf`, `Arrays.asList`, `Collections.nCopies`, `Collections.singleton*`, and `Collections.unmodifiable*` in `java/util/curated.ba` with `aliasesElements` (and keep `emptyList`/`emptySet`/`emptyMap` as plain `fresh` with zero element arguments).
   - Delete `JavaEffectResolver.isCollectionFactoryMethod` and the hardcoded `Collections.nCopies` check in `JavaCallLowering` completely.
   - Extend `AxiomsTestCase` to verify both `unordered` and `aliasesElements` round-trip through `-axioms` formatting and respect `BuiltinAxioms.EMPTY`.

### 6.3 `BIP054-D2`: Bytecode-Inferred `throwsJavaError` (Zero New Axiom Keyword)

No new `throwsError` axiom keyword is added to `curated.ba`. Instead, `BytecodeEffectAnalyzer` infers `boolean throwsJavaError` directly on `BytecodeEffectAnalyzer.Result` (preserving PR #277's `PUTFIELD`/`AASTORE`/`ARETURN` escape fixes and `BuiltinAxioms`'s tier-7 concrete-superclass Liskov check):

- **Instruction rules inside `analyzeSingleMethod`:**
  - `ATHROW` whose abstract stack value has type assignable to `java.lang.Error` or bare `java.lang.Throwable` (not strictly `java.lang.Exception`) sets `throwsJavaError = true`.
  - Any `INVOKEINTERFACE`, `INVOKEDYNAMIC`, or non-final/non-private `INVOKEVIRTUAL` whose resolved target is open/polymorphic (cannot be closed to a single final/private bytecode body) sets `throwsJavaError = true` unless the declared signature is proven `nothrow` by a curated axiom.
  - Any `native` method without a curated `nothrow` axiom sets `throwsJavaError = true`.
  - Any static/special/final call to callee `M` propagates `M.throwsJavaError` (fixed-point union across recursive SCCs in `BytecodeEffectAnalyzer`'s existing Tarjan/worklist solver).
  - Note: bytecode instructions that throw standard `RuntimeException` subclasses (`NullPointerException`, `IndexOutOfBoundsException`, `ArithmeticException`, `ClassCastException`, `ArrayStoreException`) do **not** set `throwsJavaError` (they are `Exception`s, caught by Babble's `catch (e: exception)`). Only explicit `Error`/`Throwable` throws or unverified open virtual/interface dispatch (such as `Collection.add` / `Arrays.sort` calling user `Comparator` or `Object.hashCode` which might throw an `Error`) set `throwsJavaError`.
- **Curated axiom fallback (when no concrete bytecode body exists):**
  - If a curated axiom declares `nothrow`, `throwsJavaError = false`.
  - Otherwise, if the resolved owner is an interface or `abstract` method without bytecode proof, default `throwsJavaError = true`.
- **Purpose and scope of the bit:** `throwsJavaError` is accumulated through call summaries (`CallTransfer`, `SymbolicEffectSummary`) so that `TryEffectAnalyzer` does not let a `try` whose catches do not accept `java.lang.Error` make the region `nothrow` (`BIP028`: untyped and `exception` catches skip `Error`s). Asynchronous `java.lang.VirtualMachineError`s that any call can raise (`StackOverflowError`, `OutOfMemoryError`, `InternalError`) are excluded, consistent with `nothrow`'s scope in `BIP032`. Otherwise the bit would be `true` on every call and carry no information. Open dispatch sets it because user callbacks (`Comparator`, `hashCode`) can `throw` an `Error` deliberately.
- **Deletion in `JavaCallLowering`:** Replace lines 503–513 (`Collections`/`Arrays`/`Collection`/`Map`/`Optional` whitelist) with simply `profile.throwsJavaError()`.

### 6.4 As Implemented (`BIP054-I1`)

`BIP054-I1` follows §6.2–§6.3 with these refinements, each found while keeping today's precision or soundness:

- **`AxiomParser` split.** `AxiomData` is `735` LOC and AST-free, in `AST_FREE_ANALYSIS_CORES`; `AxiomParser` (`1,120` LOC) holds the ANTLR walking and canonical-order checks. This closes `BIP036`.
- **`unordered` is not inherited.** Unlike the other class words, it holds for the class it names only (`BuiltinAxioms.isUnordered`), because `LinkedHashMap` and `LinkedHashSet` extend `HashMap` and `HashSet` yet iterate in insertion order. `Hashtable` and `ConcurrentHashMap.KeySetView` gained member-less class axioms to carry it, and `CLASS_WORD_ORDER` places it after `immutable`, before `send` and `sync`. `java.util.Properties` is `unordered` too: like any container class without type arguments, it counts as holding `any`.
- **`aliasesElements` sits after `fresh` in `EFFECT_WORD_ORDER`** and is a shape fact, so it combines with `...`: `List`/`Set`/`Map` `of` and `copyOf` are curated as `fn of T ... aliasesElements` and keep their bytecode-inferred effects. `emptyList`/`emptySet`/`emptyMap` carry it too (vacuously, with no arguments) so they keep the `Fresh` return recipe the factory list gave them. The `Collections.unmodifiable*` views are **not** annotated: they are `view`s, and `aliasesElements` would turn their projection recipe into a fresh container. Every annotated factory now sets `ReturnRecipe.Fresh.aliasesElements`, which only `nCopies` did before; that drops unique-element extraction from `List.of(u)`, a precision loss no spec relied on, and is also right for `List.of(u, u)`.
- **`throwsJavaError` is its own pass, `JavaErrorAnalyzer`**, rather than a bit of `BytecodeEffectAnalyzer.Result`: that analysis stops at every callee with a curated effect axiom, and curated axioms say nothing about `Error`s, so the bit would have been `true` behind every curated call. `JavaErrorAnalyzer` searches the callee's closed call graph (`256`-method budget) for any of these:
  - a `throw` whose operand's static type is neither an `Exception` nor a `VirtualMachineError` (the JDK throws `OutOfMemoryError` explicitly for oversized arrays). The operand's type is read from the instruction that produced it: a call's return type, a constructor's class, a `GETFIELD`/`GETSTATIC`'s field type (not a `PUTFIELD`/`PUTSTATIC`'s), a `CHECKCAST`, or an unassigned parameter;
  - open dispatch without a curated `nothrow` target. A call on a `sealed` type is closed over its permitted subclasses when none of them is `non-sealed` or open, and the analyzer walks each implementation instead;
  - a native without a curated axiom (a curated native such as `System.arraycopy` is trusted to throw what its axiom describes);
  - an `invokedynamic` other than `LambdaMetafactory` and string concatenation of `String`s and scalars;
  - a static initializer of a classpath class that the walked code touches (`NEW`, `GETSTATIC`/`PUTSTATIC`, a static call, or the walked method's own class) and its superclasses up to the first JDK class, analyzed like any other method, since a throwing `<clinit>` surfaces as `ExceptionInInitializerError`.

  `JavaCallLowering` sets the call's bit to `!nothrow && JavaEffectResolver.throwsJavaError(...)`.

- **By-design exclusions.** Four sources of `Error`s are not reported, each because reporting it would make the bit `true` on every call:

  - asynchronous `VirtualMachineError`s, which any call can raise (`BIP032-D5`);
  - JDK static initializers and linkage failures (`NoClassDefFoundError`, `IncompatibleClassChangeError`): the JVM runs most JDK initializers before any Babble code, and a class missing at run time is a fault of the environment, not of the program;
  - rethrowing a slot that only ever holds a caught exception (`finally`, `synchronized`, try-with-resources), which adds nothing the protected region did not already throw;
  - code guarded by `$assertionsDisabled`, since the JDK runs with system assertions off. javac's initializer for that field calls `Class.desiredAssertionStatus`, curated `volatile nothrow` so that walking a classpath class's `<clinit>` does not stop at it.
- **The root is trusted as written.** As in `BytecodeEffectAnalyzer`, an overridable method of a concrete class (`HashMap.put`, `ArrayList.add`) is analyzed as that class writes it, so a receiver whose runtime class is a subclass overriding the method is not considered. Abstract and interface roots are open and count as possibly throwing. Since `BIP054-I3`, the answer is used only when no override can run, or when an axiom covers every implementation.
- **Curated JDK internals.** Two methods the JDK's index checks and digit parsing reach are curated `pure nothrow` because the analyzer cannot close them on its own: `jdk.internal.util.Preconditions.outOfBounds` calls a `BiFunction` exception formatter, and its package is not exported, so only the JDK's own formatters reach it; `java.lang.CharacterData.digit` is abstract on a package-private class whose implementations are the JDK's per-plane tables. `CuratedAxiomValidation` matches a JDK-internal class's (non-public, or in an unexported package) declared methods rather than its public ones, so these axioms are still checked against real methods.
- **Precision.** The old whitelist missed `String.valueOf` on a Babble object whose `toString` throws an `Error`, which let a `try` around it certify `nothrow`; `soundness/java_error_inference.batest.md` now covers that case and the `Arrays.sort`, `HashMap.put` and `Optional.map` callbacks. In the other direction, `Math.floorDiv`, `Objects.requireNonNull`, `Optional.get`, the `ArrayList` constructor, `String.substring`, `Integer.parseInt` and `StringBuilder.append` are inferred `Error`-free, and the same spec pins the last three, so the `T?` `nothrow` parse idiom of `BIP028` keeps working around them. (Bytecode inference makes `parseInt` and `append` `io` on master already, so those two cases declare `io`.) Making every non-`nothrow` Java call throw an `Error` changed no other `.batest.md` outcome, so no spec depended on the old whitelist's precision.

---

## 7. Phases

```mermaid
flowchart LR
    I1["BIP054-I1 (landed)\nDeclarative JDK axioms,\nbytecode throwsJavaError,\nAxiomParser split"]
    C["BIP053 (landed)\n(sound core)"] --> I2["BIP054-I2 (landed)\nTiered contracts\n(VERIFIED / TRUSTED)"]
    I1 --> I2
    I2 --> I3["BIP054-I3 (landed)\nTop by default"]
    I3 --> I4["BIP054-I4 (landed)\nPockets"]
```

### `BIP054-I1` (landed) — Declarative JDK Axioms, Bytecode `throwsJavaError`, and `AxiomParser` Split

- **Primary files:**
  - `[NEW]` `babble-core/src/main/java/org/babblelang/analysis/AxiomParser.java`
  - `[MODIFY]` `babble-core/src/main/java/org/babblelang/analysis/AxiomData.java` (strip ANTLR, add `unordered` & `aliasesElements`)
  - `[MODIFY]` `babble-core/src/main/java/org/babblelang/axioms/java/util/curated.ba` (and sibling `curated.ba` files: mark unordered hash containers + collection factory `aliasesElements`)
  - `[MODIFY]` `babble-core/src/main/java/org/babblelang/analysis/BytecodeEffectAnalyzer.java` (infer `throwsJavaError` + SCC propagation)
  - `[MODIFY]` `babble-core/src/main/java/org/babblelang/analysis/JavaEffectResolver.java` (delete `unorderedHashKeyType`, `isCollectionFactoryMethod`)
  - `[MODIFY]` `babble-core/src/main/java/org/babblelang/analysis/JavaCallLowering.java` (delete hardcoded `Collections.nCopies` & `throwsJavaError` class whitelist)
  - `[MODIFY]` `babble-tests/src/test/java/org/babblelang/tests/ArchitectureBoundaryTestCase.java` (add `AxiomData` to `AST_FREE_ANALYSIS_CORES`), `AxiomsTestCase.java`
- **Entry criteria:** Clean `origin/master` (`BIP053-I1`–`I3` already merged).
- **Exit criteria:** Zero hardcoded JDK class/method whitelists in `JavaEffectResolver` or `JavaCallLowering`; `AxiomData` 100% AST-free and `<= 1,200` LOC; `AxiomsTestCase` + `-format -check` + `-crib` coverage (`>= 90%` on modified code) + preemptive `BIP032` trials + full `./src/tools/ci_gate.sh` green.

### `BIP054-I2` (landed) — Tiered Contracts

- Every Java contract fact records `VERIFIED` or `TRUSTED`; `-axioms` and diagnostics (`BIP062` notes) show it. Bytecode analysis distinguishes disproved facts from unproven ones, and a disproved axiom is a build error (`BIP054-D5`). §7.1 describes what landed.
- **Exit criteria:** contracts are unchanged except where a disproved axiom was corrected; existing `hir` and `wat` goldens pass unchanged.
- **Entry criteria:** `BIP054-I1` merged (`BIP053` already landed).

### `BIP054-I3` (landed) — Top by Default

- An unknown Java callee gets the top contract of §2. A fact inferred from a method's bytecode counts only when no override can run: the method is closed, or Babble built the receiver in the same function (`BIP054-D8`). Curated axioms stay trusted for every implementation.
- The audit of §7.2 came first and settled `BIP054-Q7`.
- **Exit criteria:** the optimized code of the ray tracer and `babble-llm` is unchanged, and every other lost fact is listed in the pull request.
- **Entry criteria:** `BIP054-I2` merged, and `BIP054-Q7` settled by the audit.

### `BIP054-I4` (landed) — Pockets

- Callback lifetime (`BIP054-D9`) with the thread rule that depends on it (`BIP054-D10`), and verified structural immutability. §7.3 describes what landed.
- Exact receivers returned by verified methods (`BIP054-D8`) were left out: none of the five programs of §7.2 loses a fact for lack of them.
- **Entry criteria:** `BIP054-I3` merged; the relevant questions settled.

### 7.1 As Implemented (`BIP054-I2`)

No contract changed: on the 877 curated member axioms, none is disproved, and every `hir` and `wat` golden passes unchanged.

- **Where the labels live.** `JavaCallProfile.facts()` (`JavaFactTiers`) maps each `JavaFact` to its tier, on the provider's side of the boundary. `CallContract` itself has no tier, because `CallTransfer` must treat verified and trusted facts alike. Tiers are computed on first use, so a build without Java diagnostics pays nothing, and profile equality ignores them.
- **Verified means proved without any axiom** (`JavaFactClassifier`): the fact must still hold when `BytecodeEffectAnalyzer` runs with an empty axiom registry. A method that calls `Math.sqrt` has inferred effects, but they are trusted because they rest on that native's axiom.
- **Only closed targets are verified:** static, private and final methods, constructors, and methods of final classes. Facts about an overridable or interface method are trusted for every implementation, even when the declared body proves them. `BIP054-I3` refines this for exact receivers.
- **Granularity.** Facts about arguments cover all the arguments of the call together. A class's `immutable` is verified when its structure proves it (§7.3). Java annotations (`@Pure`) and Babble-compiled classes have no special tier: their facts are verified when the bytecode proves them.
- **Disproof is a separate analysis** (`AxiomDisproof`). `BytecodeEffectAnalyzer` over-approximates, so its negative answers prove nothing. `AxiomDisproof` under-approximates: it keeps only the instructions that every normal return passes through, and follows calls to closed targets. It disproves a missing `mut` receiver or parameter, a missing `shared` parameter that is always stored, a missing `io` for a write to a static field, `nothrow` on a method that always throws, a non-null return that is always null, and `fresh` on a method that always returns its receiver or a parameter. Ordinary loops, branches and open calls leave it silent.
- **Which axioms are checked.** Axioms written in a program are checked when they apply (`E0501`). Checking all curated axioms in each compilation would waste time, so `AxiomsTestCase` checks them and fails the build of Babble itself.
- **Diagnostics with a note:** an unused pure expression (`E0314`), an unreachable catch (`W0005`), a broken `nothrow` guarantee, and an override that breaks an inherited axiom (`E0501`). Warnings of the type checker that rest on an axiom, such as a redundant `!`, have no note yet.
- **Known gap, closed by `BIP054-I3`.** Class files compiled by javac 18 or older call an operand's `toString()` inside `StringConcatFactory`. That call never yields a verified fact, but the inferred contract ignored it.

### 7.2 As Implemented (`BIP054-I3`)

**The audit.** Trial compilers dropped one family of facts at a time. The ray tracer, Doom, `babble-llm`, `babble-zstd` and `babblebabble` were compiled at `-O2` with each, and the `.batest.md` suite was run.

|                         Facts dropped                          |                                                              Result                                                               |
|----------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------|
| Inferred from the bytecode of a method a subclass may override | All five programs compile to byte-identical jars once `Throwable.getMessage` has an axiom. 6 of 11,146 specs fail.                |
| Also curated facts, except those of core collections           | `std/io` no longer compiles (`MappedRegion`, `ConcurrentHashMap`).                                                                |
| Also every curated interface contract                          | `std` itself no longer compiles: calls on Babble lists, maps and sets use the `java.util` interface axioms at about 8,300 places. |

The first row was adopted. Curated interface axioms stay trusted, as `BIP054-D5` says, and remain listed as `QUESTIONABLE` in the axioms README.

- **When a body is known to run** (`JavaEffectResolver`, `JavaCallLowering.runsExactly`): the method is static, private or final, or its class is final; or every object that the receiver may be was constructed in the same function, by classes whose implementation of the method is this one. An object that arrives through a parameter, a field, a collection or another function has no known class. Otherwise only axioms and annotations narrow the top contract.
- **Errors** (`BIP054-D2`): on a method without an axiom that an override may replace, `catch` no longer makes the call `nothrow`, since the override may throw a `java.lang.Error`.
- **Axioms added:** `Throwable.getMessage` and `StringWriter.getBuffer` state what was inferred before. They are trusted.
- **Upcasts.** A Java object may be used as its supertype unless the subclass breaks a *curated* contract of the supertype. Inferred contracts of open methods no longer count here, because no call relies on them.
- **String concatenation in old class files** now has the contract of `String.valueOf`.
- **`-axioms`** marks the inferred facts of an overridable method with "only on an object built in the same function".
- **Non-null results** inferred from an overridable method are still used. A wrong one fails at the boundary, where the result is checked (§3.1).
- **`BIP054-D6` was already enforced** (`E0304`, `E0306`): a parameter without a contract keeps and mutates its argument.
- **`BIP054-D10` moved to `BIP054-I4`.** Requiring `threadsafe` of every callback that Java may keep rejects about 35 specs whose callbacks run during the call (`Optional.map`, `Function.andThen`, `LocalDate.with`), because nothing tells the two kinds of call apart before `BIP054-D9`. The data race that this left open, `java.lang.Thread(fn io () -> xs.add(1))`, is closed (§7.3).

### 7.3 As Implemented (`BIP054-I4`)

**Callback lifetimes** (`CallbackLifetimes`). The proof follows the callback through the method's bytecode and through every callee that no subclass can replace. It holds only if the callback is never stored in a field or an array, returned, thrown, captured by a lambda, or passed to an open or native method. Calling the callback's abstract method is what the proof allows. `Optional.map`, `Optional.ifPresent` and `LocalDate.with` are proved. Like every fact of §7.2, the proof counts only when that body is known to run.

- **A function that ends with the call is borrowed.** It may capture borrowed values: `Optional.ifPresent(fn io (x: int) -> (xs.add(x); null))` is accepted for a parameter `xs: mut list of int`. What it *returns* may still be kept, so returning `xs` from `Optional.map` stays an error.
- **Axioms added** for what bytecode cannot show, since the method is open: `Map.compute`, `computeIfAbsent`, `computeIfPresent`, `merge` and `Iterator.forEachRemaining` run their callback during the call, and `andThen`, `compose`, `and` and `or` of `java.util.function` keep it without running it elsewhere (`storesCallback`). `ServerSocket` is `send sync`.

**The thread rule** (`SharedCaptures`, `E0311`). When a method may keep a callback, the callback may not share anything that only one thread may use:

- a captured variable that is reassigned, or whose type is not `Sync`, and a `this` whose type is not `Sync`;
- the same for every function that the callback calls, creates or captures, in this module or another one (`CallableEffectTemplate.sharedCapture`);
- a function value whose origin is unknown, unless its type says `threadsafe`.

A callback may use its own local objects and call any Java code. That is why the rule does not ask for the `threadsafe` effect itself: a callback that reads a socket never has it. An axiom without `io` exempts a method, and so do the contracts that Java imposes on kept callbacks (`Comparator`, `Stream`), which already forbid such captures.

- **Cost:** sequential `IntStream.forEach` with a mutable capture is rejected, because its type does not tell it from a parallel stream.
- **Known gap.** A Java object that wraps a Babble function is followed only when the same file shows the conversion (`def r: java.lang.Runnable = fn ...`). One that arrives through a parameter, a field or a collection is accepted.

**Structural immutability** (`StructuralImmutability`). A `final` class is deeply immutable when every instance field, inherited ones included, is `final` and holds a primitive, a string, a box, or another immutable class without type parameters, and when no constructor lets `this` out. Among the public classes of `java.base` this proves `LocalDate`, `LocalDateTime`, `Instant`, `Duration`, `UUID`, `MathContext` and enums whose constants have no body, as well as Java records of such values. Their objects may now cross threads and pass from `const` to `mut` places. `String`, `Optional` and `Locale` keep their axioms, because of an array field, a type parameter and cached state. A `long` may be an address, so a class with a native method, or one that passes a `long` to native code, is not proved.

**Measured.** The ray tracer, Doom, `babble-llm`, `babble-zstd` and `babblebabble` compile at `-O2` to jars that are byte-identical to those of `BIP054-I3`.

---

## 8. Verification

Each phase follows `BIP053` §8's protocol. `BIP032` campaigns for this BIP target the provider: a Java call whose real behavior exceeds its contract (a "pure" method that mutates, a "borrowed" parameter that is retained, a "verified" fact that fails on another JRE) is an escape to remediate at its root cause.
