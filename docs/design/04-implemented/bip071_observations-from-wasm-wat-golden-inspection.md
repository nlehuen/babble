# BIP071: Observations From WebAssembly `.wat` Golden Inspection

|                   |                                                                                                                                                                                                                                                                                                                                                 |
|-------------------|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 071                                                                                                                                                                                                                                                                                                                                             |
| **Date**          | 2026-12-18                                                                                                                                                                                                                                                                                                                                      |
| **Status**        | Implemented (`BIP071-D1`–`BIP071-D14`; `BIP071-I1`–`BIP071-I6` all landed)                                                                                                                                                                                                                                                                      |
| **Depends on**    | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), exact IR goldens ([bip029_batest-v2-and-ir-goldens.md](bip029_batest-v2-and-ir-goldens.md), `BIP029-D13`), profile-guided SROA and codegen ([bip061_profile-guided-sroa-inlining-and-jvm-codegen.md](bip061_profile-guided-sroa-inlining-and-jvm-codegen.md)) |
| **Scope**         | Code-quality defects, missed optimizations and printer artifacts found by reading every exact `wat` golden written by `BIP029-I7`, with a fix plan for each. Changes the WebAssembly backend (`babble-backend-wasm`), the WAT printer, and the affected `.batest.md` goldens; no language change.                                               |
| **Compatibility** | No source-level change. Every fix changes generated WebAssembly, so each phase re-blesses the affected `wat` goldens (`-Dbatest.updateIr=true`) in the same change and must keep all eleven `BIP067` engines green.                                                                                                                             |

---

## 1. Summary

`BIP029-D13` removed the `check` and `regex` modes of IR golden blocks: every `hir`, `wat` and `jvm` block is now compared on its full canonical text. Converting the 40 former `check` blocks (`BIP029-I7`) meant reading, for the first time, the complete WebAssembly that Babble emits for about thirty small functions, a handful of class and record struct types, and four module outlines.

Every golden agrees with its Babble source: power-of-two `mod`/`floorDiv` lower to `i32.and`/`i32.shr_s`, bounded division to `i32.div_u`/`i32.rem_u`, `copyAndFill` copies before it fills, `Node.go` passes the receiver first, `jvm_c2_inline_cost_model`'s `wasmInlines` has no call left on WebAssembly while the JVM keeps its two `stepA` calls past the 300-byte cliff, and the `wasm_linking` program computes `37` and `32`. The goldens are correct; they are not always good. Reading them in full shows overhead the former `contains` predicates could not see, because a predicate only asserts what is present, never what should be absent.

This BIP records those observations and turns them into work:

- three defects that cost real time or memory on hot paths (§2, `BIP071-D1`–`BIP071-D3`);
- smaller missed optimizations and dead code (§3);
- two HIR artifacts that the `hir` goldens expose (§4);
- printer and target-selection issues that make `wat` goldens longer or less faithful than they need to be (§5).

### 1.1 Non-Goals

- Changing what `wat` goldens assert or how they are blessed: `BIP029-D13` stays as decided.
- A general WebAssembly performance pass. Only what the existing goldens show is in scope; benchmarks follow the fixes, not the other way around.
- `wasm-opt` (Binaryen) post-processing. Several items below (unused locals, `local.tee; drop`) would disappear under `-wasm-opt`, but the default `babblec` output and every `.batest.md` engine run without it, so the backend should emit them clean.

---

## 2. Defects Worth Fixing First

### 2.1 `BIP071-D1` (implemented): Discarded Loop Values Are Never Materialized

**Observation.** A `for` or `while` loop in statement position still computes the loop's value on every iteration: it boxes the body's last value into a `$$forRes` or `$$whileRes` local of type `(ref null $Any)` and drops it after the loop. In `compiler/wasm_lowering.batest.md` (`fn=sumCounted`, under a heading that promises an *unboxed Wasm loop*), the body `acc += i` becomes:

```wat
local.get 1
local.get 9
i32.add
local.tee 1
call $box_int
local.set 6
```

and the loop's block ends with `local.get 6`, `end`, `drop`. The same pattern appears at `-O2` in `compiler/array_bounds_check_elimination.batest.md` (`fn=sumArrayFor`, `fn=sumArrayWhile`), `compiler/bounds.batest.md` (`fn=fastStep`) and `zoo/representation_and_backends.batest.md` (Z9.8 `fn=sumScaled`). For an `int` accumulator that is a `$box_int` call per iteration, an allocation unless the value is cached, in loops whose whole point is to be allocation-free.

**Decision.** When the loop's value is discarded (statement position, or a value of type `nothing`), the WebAssembly lowering emits no result local, no result block type, and no boxing call: the loop block has an empty block type and the body's last value is dropped where it is produced. Only a loop whose value is used keeps `$$forRes`/`$$whileRes`, typed with the loop body's unboxed type when it has one.

**Verification.** The five goldens above lose `$$forRes`/`$$whileRes`, `call $box_int` and the trailing `drop`. The headings of `sumCounted` and Z9.8 become accurate as written. A new case keeps a used loop value (`def last = for i in 0..<n (i)`) to pin the retained path.

**Implementation.** The JVM backend already emits a statement-position loop without a result local (`LoopEmitter`'s `valueNeeded`), so the fix is in the WebAssembly lowering alone (`BIP071-Q1`). `WasmFuncEmitter.emitVoid` routes `while` and `for` to a `discard` mode, like statement-position `if`s and blocks (`BIP025-D7`): no result local, an empty block type, a body emitted for effect only, and a `break` that evaluates its operand for effect before leaving, through any enclosing `finally`, with no value. `wasm_lowering.batest.md` pins the kept path (`fn=lastOver`, a function that returns its `while`), and `control/for_loops.batest.md` runs a discarded loop's value `break` through two nested `finally` blocks on every engine.

### 2.2 `BIP071-D2` (implemented): `object` Fields Are Typed Like Record and Class Fields

**Observation.** In `objects/interface_field_reads.batest.md`, the record, the class header field and the class body field all store `tag` as an immutable `(ref null $String)`, but the singleton `object` stores it as `(mut (ref null $Any))`, and its `int`/`double` fields are `(mut i32)`/`(mut f64)` with a `$$defMask`:

```wat
(type $C3_object (sub final $IdObject (struct (field $vtable (ref $VTable)) (field $$ihash (mut i32)) (field $f_tag (mut (ref null $Any))) (field $f_n (mut i32)) (field $f_w (mut f64)) (field $$defMask (mut i32)))))
```

Because one implementation of `Tagged` stores `tag` as `$Any`, the interface getter `$get_I0_Tagged_tag` returns `(ref null $Any)` for every implementation, so every `t.tag` read site loses the `string` type the interface declares. The `int` and `double` getters already come back unboxed (`$get_I0_Tagged_n_int`, `$get_I0_Tagged_w_double`), which shows the `BIP025-D16` getter machinery is in place: only the `object` field typing lags.

**Decision.** `object` `def` fields get the same WasmGC field types as class body `def` fields (`BIP025-D11`, `BIP025-D15`): their declared or inferred static type, immutable when no constructor-time definite-assignment tracking requires `mut`. The `$$defMask` stays only when an `object` body can observe a field before it is defined.

**Verification.** `objects/interface_field_reads.batest.md`'s module outline shows `(field $f_tag (ref null $String))` on `$C3_object` and a `$String`-returning `$get_I0_Tagged_tag`. `objects/typed_reference_fields.batest.md` gains an `object=` (or `class=`) target for a singleton object.

**Implementation.** The front end never marked an `object`'s `def` fields final-safe: `FieldInitAnalysis` checked an `object`'s `init` block but recorded nothing, `HirDeclLowerer` forced `allDefFinalSafe` off for objects, and `TypeHierarchyIndex` gave them no nominal field descriptors. An `object` is now marked under the same rule as a class, so `$C3_object` holds `(field $f_tag (ref null $String))`, `(field $f_n i32)` and `(field $f_w f64)`, all immutable, with no `$$defMask` (`BIP071-Q2`: an `object` whose initializer or `init` block can observe `this` early keeps the old layout, and reports `Member used before definition` or `Cannot use this before all fields are initialized` the same way on every engine). `objects/typed_reference_fields.batest.md` pins a singleton's layout with `class=object`. The getter `$get_I0_Tagged_tag` still returns `(ref null $Any)`: a `BIP025-D16` getter returns a typed result for primitive kinds only, since the emitter's stack model has no reference kinds, so a `$String` getter is left to `BIP071-Q7`.

**`BIP071-D13` (implemented, resolves `BIP071-Q7`): an interface getter returns the reference type the interface declares.** The stack model needs no reference kind: a `(ref null $String)` result is a subtype of `(ref null $Any)`, so every consumer that expects a boxed value accepts it unchanged, and the code builder, which already drops a cast that a `local.get` or `struct.get` makes redundant (`BIP071-D11`), now asks the module for a `call`'s result type too. The getter's type comes from the interface's declaration, neither from the read site nor from the implementations: `HirInterface.fieldNominalDescriptors` gives the nominal descriptor of each instance field the interface declares with a `string`, class, enum, interface or `array of T` type, which maps to a heap type as a parameter's does (`BIP071-D11`). The getter returns `(ref null $T)` and casts after each arm whose own type does not guarantee `$T` (a struct field stored as `$Any`, a class's `getMember`, the vtable fallback). That cast never fails: every implementation holds a value of the declared type, and `getMember` throws `Member used before definition` before it could return an undefined field. A field of a type variable keeps the boxed result, since one getter serves every instantiation. `$get_I0_Tagged_tag` now returns `(ref null $String)`, and `show`'s `t.tag` is followed by `ref.as_non_null` instead of `ref.cast (ref $String)` (`objects/interface_field_reads.batest.md`, `fn=show`). `objects/typed_interface_getters.batest.md` reads class, enum, interface, array, nullable `string` and type-variable fields from records, classes and objects, through a sub-interface and through `getMember`, on every engine.

### 2.3 `BIP071-D3` (implemented): Class-Specific Thunks Call the Method Directly

**Observation.** In `compiler/wasm_itable_companions.batest.md`, the unboxed-record companion dispatcher `$dispatch_I0_S_d_u0` first switches on the receiver's class id, and for class `C` tail-calls `$thunk_C1_I0_d_u0`. The thunk then boxes the record (`call $C0_V$new`) and dispatches **again**, through the itable:

```wat
call $C0_V$new
local.get 0
struct.get $Object 0
struct.get $VTable 4
ref.as_non_null
i32.const 0
array.get $ITableArr
ref.cast (ref $ITable_0_S)
struct.get $ITable_0_S 0
call_ref $t2
```

The thunk is specific to class `C`, so the target is statically known (`$M0_fn4_d`). The itable load, the cast and the indirect call are wasted, and `call_ref` (not `return_call_ref`) keeps an extra frame.

**Decision.** A thunk generated for a known class calls that class's implementation directly, with `return_call` when the signature allows it. Indirect itable dispatch is reserved for code that does not know the receiver's class.

**Verification.** The `fn=d_u0` golden shows `return_call $M0_fn4_d` after `call $C0_V$new`, with no `$ITableArr` access.

**Implementation.** A class struct is `final`, so the boxed slot of the receiver's itable holds the thunk's own class entry: the thunk calls `itableEntry` for that slot directly, as a tail call when the return kinds agree. The `fn=d_u0` golden now ends in `return_call $M0_fn4_d`.

---

## 3. Smaller Missed Optimizations and Dead Code

None of these changes a result; each one costs code size or a few instructions per call. They are grouped by the phase that would fix them (§7).

### 3.1 Redundant Checks

- **Exhaustive enum `match`** (`compiler/enum_lowering.batest.md`, `fn=num`). The parameter `d: Day` arrives as `(ref null $Any)`, so the match tests `ref.test (ref $C0_Day)` on a value whose static type already guarantees it, then range-checks the ordinal (`i32.lt_s 0`, `i32.gt_s 3`) before a `br_table` whose default target already covers every out-of-range index (`br_table` compares unsigned), and keeps the *no case matched* error path (`call $format`, `call $throw_msg`, `unreachable`) for a match the type checker proved exhaustive. `compiler/match_lowering.batest.md` (`fn=classify`) shows the same range checks.
- **Cast, then null check again.** Receivers are cast into a nullable local and then re-asserted with `ref.as_non_null` (`$$devRecv`, `$$ifRecv` in `compiler/wasm_itable_exact_methods.batest.md` and `compiler/wasm_itable_boxing_thunks.batest.md`). Reference fields already typed `(ref null $Object)` are cast again on read.
- **`array of T` parameters** are typed `(ref null $Any)`, so a loop over one re-casts with `ref.cast (ref $IntArray)` on every iteration (`compiler/array_bounds_check_elimination.batest.md`) instead of once at entry, or not at all with a typed parameter.

**`BIP071-D11` (implemented, resolves `BIP071-Q4`): a reference parameter takes its heap type in the function's signature.** Every Babble program lives in this repository and every WebAssembly module is linked whole, so a typed signature has no compatibility cost. A direct function or method whose signature is not erased (`$generic` entry points keep `$Any`) types a parameter of a class or enum type `(ref null $C<n>_<Name>)`, of an interface type `(ref null $Object)`, of type `string` `(ref null $String)` and of type `array of T` its array struct (`$IntArray`, `$ByteArray`, ..., `$RefArray`). Parameters that receive a sentinel stay `$Any`: a parameter with a default value (it receives `$G_MISSING`), a rest parameter, and the parameters of an interface's default method. Every call path that pushes an argument for such a parameter (direct calls, bound and super method calls, operator hooks, overload dispatchers, itable thunks, the generic trampoline) casts a boxed argument once with `ref.cast (ref null $T)`, which never fails because the type checker already proved the argument's type. `WasmCodeBuilder` asks the module for the static type of a `local.get` or a `struct.get`'s field and removes a `ref.cast` or `ref.test` the operand's type already guarantees (a non-nullable `ref.test` becomes `ref.is_null; i32.eqz`), a `ref.as_non_null` on a value that cannot be null, and a `ref.as_non_null` right before a `struct.get` or `array.len`, which trap on null anyway. Locals copied from a typed parameter, such as a `match` scrutinee, take its type, and an interface call casts its receiver once on the stack instead of through a nullable `$$devRecv` or `$$ifRecv` local. `compiler/wasm_typed_parameters.batest.md` pins the cast at the caller and the uncast reads in the callee, and `functions/typed_reference_parameters.batest.md` runs interface, nullable enum, array, named, tail-called and function-valued parameters on every engine.

**`BIP071-D12` (implemented): an exhaustive `match` ends in `unreachable`, and an ordinal `br_table` is not range-checked.** A `match` without `else` that the type checker proved exhaustive cannot fall through, so its no-match path is `unreachable` instead of a formatted error. A `br_table` treats its index as unsigned and sends every index past its last label to the default target, so the `i32.lt_s`/`i32.gt_s` guards before an integer or ordinal `br_table` run were redundant and are gone (`compiler/enum_lowering.batest.md` `fn=num`, `compiler/match_lowering.batest.md` `fn=classify`); `functions/typed_reference_parameters.batest.md` runs a `br_table` run at `int`'s minimum and maximum.

### 3.2 Boxed Module State

Module-level `def`s are stored in `(mut (ref null $Any))` globals even when their type is a primitive: `def n = 21` is boxed (`compiler/wasm_linking.batest.md`), and an update of a module-level `var` unboxes, adds, re-boxes and checks against `$G_UNDEFINED` (`compiler/wasm_linking.batest.md`, `cleanup`). Module globals should take their static type, like fields do (`BIP025-D11`), with an initialization flag only where the module's own initialization order can observe an undefined global. `mut` reference fields of classes stay `$Any` while their primitive `var` fields are typed (`objects/typed_reference_fields.batest.md`, `class=Cell`); the same rule applies.

Immutable module-level `def`s are already folded to constants or stored in unboxed primitive globals (`_gp_`). A module-level `var` cannot be typed from the backend alone: HIR names a module-level variable without its kind or nominal type, so typing these globals starts with a HIR change (`BIP071-I5`).

**`BIP071-D14` (implemented): module globals and definite-assignment `var` reference fields take their static WebAssembly types.** `HirModule` carries parallel `topLevelDeclaredKinds`, `topLevelDeclaredDescriptors`, and `topLevelDeclaredFlagSets` arrays populated from unique file-scope `BindingInfo`s in `HirBuilder`. At link time, `WasmModuleGlobalAnalyzer` updates each file-scope global `$M<m>_g_<name>` directly to its static WebAssembly value type (`i32`, `i64`, `f32`, `f64`, `(ref null $T)` for `string`, a Babble class or enum, an interface as `$Object`, or `array of T` including `$Float16Array` and `$BFloat16Array`, and `(ref null $Any)` otherwise), retiring the duplicate `$M<m>_gp_<name>` globals, dropping `$defTmp`/`$asgnTmp` temporaries and `$G_UNDEFINED` preambles, peeling `$BoxFlagSet` coercions on unboxed `flagset` globals and compound bitwise updates, and boxing primitive exports only when populating `$ModuleVal.exports`. An auxiliary `$M<m>_gd_<name>` `(mut i32)` initialization guard (reset in `$M<m>_init`'s exception handler if module initialization throws) is allocated only when execution order can reach a non-definite read or write of `<name>` before its top-level definition finishes. On classes, `WasmObjectSystem` and `WasmConstructorEmitter` extend nominal reference field typing (`BIP025-D14`) to mutable (`var`) header and `allDefFieldsFinalSafe` body or `init`-assigned fields, initializing staged constructor locals to typed `ref.null` instead of `$G_UNDEFINED` and checking dynamic `setMember` writes with `ref.test` before casting so an invalid dynamic write still raises a catchable Babble type error.

### 3.3 Dead Locals and Instructions

- Every function declares `(local $v_$recurse (ref null $Any))`, used or not, and many declare several `$$stTmp` locals that nothing reads (`fn=sumCounted` declares three).
- `local.tee N` followed by `drop` where `local.set N` is meant (every golden with a `def`).
- A `drop` after `throw`, `return` or `return_call`, which is unreachable.
- `fn=safeFinally` (`compiler/wasm_lowering.batest.md`) keeps an `$$exitKind` dispatch for a `return` path that its nothrow `finally` never takes.
- Empty `$ModuleVal` field arrays are allocated twice during module initialization (`compiler/wasm_linking.batest.md`, `top-level`).

**`BIP071-D7` (implemented): the code builder drops dead code and the linker prunes unused locals.** `WasmCodeBuilder` stops recording instructions after an unconditional transfer (`unreachable`, `return`, `throw`, `throw_ref`, `br`, `br_table`, `return_call`, `return_call_ref`) until the `else` or `end` that closes the enclosing structured block, rewrites `local.tee N; drop` to `local.set N`, and removes a `drop` together with the push it discards (`local.get`, `global.get`, a constant or `ref.null`); none of the three rewrites crosses a recorded source-position mark. After linking, `WasmModule.pruneUnusedLocals` removes every local that no instruction reads or writes and renumbers the rest, which removes the unused `$v_$recurse` and `$$stTmp` locals without changing how the emitters allocate them. A `try`/`finally` now initializes `$$exitKind` and emits a dispatch arm only for the exits its body can take (a `return` anywhere; a `break` or `continue` outside a nested loop's body), so `fn=safeFinally` keeps no exit dispatch. `control/finally_exits.batest.md` runs `return`, `continue` and value `break` through one and two `finally` blocks, a `finally` that throws after a `break`, and a `break` in a `for` loop's iterable on every engine. The duplicate empty `$ModuleVal` arrays are two arrays (export values and export names) that happen to be empty, and stay.

### 3.4 Generic Bound-Method Adapters

Every method gets a `$C<n>_bm_<name>` adapter of type `$GenericCallSig` that decodes positional and named arguments for dynamic calls (`compiler/wasm_itable_boxing_thunks.batest.md`, `fn=go`). Each adapter loops over the `names` array even for a method that has no parameter, with empty branches, and does not check arity: a missing argument is left as `$G_MISSING` and then unboxed. Whether a Babble program can reach that path (through `any`-typed calls or `babblebabble`) is open (`BIP071-Q3`). The closed-world dispatcher's fallback itable path (the default `br_table` target in `$dispatch_*` functions) also looks unreachable once every implementing class has a case.

**`BIP071-D10` (implemented, resolves `BIP071-Q3`): arity is a compile-time property, so a parameterless adapter binds nothing.** No Babble program reaches an adapter with a missing or surplus argument: a call through a union or interface member with the wrong arity or an unknown name is a compile-time error (`Missing parameter: y`, `No such parameter: x`), a value cannot be cast to a function type (`Cannot cast to a function type`), and a bound method with a default parameter receives `$G_MISSING` as the optional-argument signal it is meant to be. The probes agreed on `interpret`, `-O0`, `-O1`, `-O2` and WebAssembly. The generic trampoline behind adapters and closure entry points therefore skips the whole `args`/`names` binding section, and its `argLen`, `idx`, `nameAny` and `valAny` locals, for a function with no parameter. Adapters with parameters keep their binding loop; `fn=` still leaves adapters out of goldens (`BIP071-D4`), and the dispatcher's fallback itable path stays.

---

## 4. HIR Artifacts Seen Alongside

- **Dead callee spill.** `compiler/try_normalization_calls_and_arrays.batest.md` keeps `(def $try0 name(addIO))` at `-O2`: try normalization spills the callee name of a call inside `try` into a temporary that nothing reads after the call is rewritten. Dead-definition elimination should remove it, as it does for other unused pure `def`s.
- **Duplicated catch type.** Catch-all handlers print as `(catch _:java|org.babblelang.runtime.jvm.BabbleException|org.babblelang.runtime.jvm.BabbleException ...)` (148 lines across the `hir` goldens). This observation first blamed union construction; it is the descriptor format instead (`BIP071-D9`).

**`BIP071-D8` (implemented): try normalization does not spill a settled callee.** The spill was not dead: the call read the temporary, so dead-definition elimination could not remove it. It was unnecessary: `HirTryNormalize` hoists a callee ahead of the arguments so that their effects cannot change which function is called, and a function reference or a `final`, definitely defined name cannot change. Such a callee stays in place, and only the arguments are spilled. The `hir` goldens of the four `try_normalization_*` specs lose the `(def $try0 name(...))` line at every optimization level and renumber the remaining temporaries.

**`BIP071-D9` (implemented): canonical text prints a Java type's name once.** A lowering type descriptor is `kind|display|id`, and for a Java class both the display and the id are the class name, so the catch type was never a union. `IrCanonicalSupport.JAVA_TYPE_ID` collapses `java|X|X` to `java|X` in canonical text, as `BABBLE_TYPE_ID` already drops a Babble type's id, and leaves the descriptor itself unchanged: the JVM and WebAssembly backends read the id. 175 `hir` golden lines changed, all of them catch clauses.

---

## 5. Golden Readability and Fidelity

These items change the WAT printer or target selection, not the generated module. `BIP071-I4` fixed all five (§5.1).

- **Outline signatures name types the outline does not define.** `module` outlines print program functions with `(type $t6)`, `(type $t11)` where `$t6` is a runtime type the outline omits, and name program signatures after runtime types that happen to be structurally equal (`(func $_babble_run (type $EnvArgsCount) ...)`). The signature line already spells out every parameter and result, so the outline should drop the `(type ...)` clause altogether.
- **`fn=` dumps lose the first line's indentation.** The function's opening line is printed flush-left while its body keeps the module's indentation (`(func ...` at column 0, `    (local ...` at column 4), because the dump is `strip()`ped as a whole. Dedent the whole block by the common prefix instead.
- **Duplicate local names make the text invalid WAT.** Locals named `$$stTmp` repeat in one function, which the WebAssembly text format forbids. Number them (`$$stTmp0`, `$$stTmp1`) so a golden can be pasted into `wasm-tools parse` or `wat2wasm` as is.
- **`fn=<name>` also selects bound-method adapters.** `fn=sum`, `fn=go` and `fn=f` dumps run to 240–270 lines, most of them `$C*_bm_<name>` adapters matched by name suffix (`compiler/wasm_itable_exact_methods.batest.md`, `compiler/wasm_itable_boxing_thunks.batest.md`). Without the adapters they would be about 60 lines. Either `fn=` excludes adapters and a separate `bm=<name>` target selects them, or the adapters disappear where §3.4 makes them unnecessary.
- **`top-level` HIR targets include the preamble.** A `top-level` `hir` dump includes `def`s from the `# babble preamble` block, contradicting the documented promise that goldens are preamble-independent (`babble-tests/src/test/batest/AGENTS.md`). Either the target excludes preamble statements or the documentation says it does not.

### 5.1 Decisions

- **`BIP071-D4` (resolves `BIP071-Q5`): `fn=` leaves out bound-method adapters, with no `bm=` target yet.** An adapter decodes a dynamic call's arguments the same way for every method, so a golden that shows it says nothing about the method. `fn=<name>` skips functions named `C<n>_bm_<name>`; the dumps of `compiler/wasm_itable_exact_methods.batest.md` and `compiler/wasm_itable_boxing_thunks.batest.md` dropped from 240–270 lines to 69–85. A `bm=` target is added when a spec needs to pin an adapter, which §3.4's cleanup may.
- **`BIP071-D5` (resolves `BIP071-Q6`): names are unique by construction, not checked by a parser.** No WAT parser runs in the Java build or the CI image, and adding one for goldens would cost more than the one rule it checks. `WatPrinter` numbers every parameter or local name that occurs more than once in a function, by occurrence (`$$stTmp0`, `$$stTmp1`, `$v_a0`, ...), and `WasmWriterTestCase` pins the rule on a hand-built module.
- **`BIP071-D6`: `top-level` covers the preamble.** The preamble's statements are top-level statements of the compiled unit, and the `wat` `top-level` target (`M0_init`) contains them too. "Preamble-independent" in `BIP029` means that preamble edits do not shift names or ids in a golden (§4.2 of `BIP029`), not that preamble code is left out; `babble-tests/src/test/batest/AGENTS.md` now says so.

---

## 6. Open Questions

- **`BIP071-Q1`** (resolved: WebAssembly lowering, `BIP071-D1`): For `BIP071-D1`, is "the loop's value is discarded" decided in `HirBuilder` (emit a statement-form loop node) or in the WebAssembly lowering from the use site? The JVM backend should be checked for the same boxing; if it has it, the fix belongs in HIR.
- **`BIP071-Q2`** (resolved: yes, and such an `object` keeps its mask, `BIP071-D2`): For `BIP071-D2`, does any `object` initialization order allow reading a field before its definition? If not, `$$defMask` goes too.
- **`BIP071-Q3`** (resolved: no, `BIP071-D10`): Can a Babble program reach a bound-method adapter with a missing or surplus argument (dynamic call through `any`, named arguments, `babblebabble`)? Run a `BIP032` probe across all engines; if it reaches `unbox(G_MISSING)`, it is a jailbreak to fix at its root before §3.4's cleanup.
- **`BIP071-Q4`** (resolved: typed signatures, `BIP071-D11`): Should enum and `array of T` parameters be typed with their struct or array type in the function signature (removing §3.1's casts at the source), or should the backend cast once at entry? Typed signatures interact with `$generic` entry points and itable slot types.
- **`BIP071-Q5`** (resolved by `BIP071-D4`): Should `fn=` exclude bound-method adapters (and add a `bm=` target), or should adapters be generated lazily only for methods that escape as values?
- **`BIP071-Q6`** (resolved by `BIP071-D5`): Should a `wat` golden be checked for validity (parse it with a WAT parser in `WasmBatestTestCase`) once §5's duplicate-name fix lands, so the printer cannot regress?
- **`BIP071-Q7`** (resolved: typed results, `BIP071-D13`): Should interface getters return a typed reference (`$get_I0_Tagged_tag` returning `(ref null $String)` when every implementation stores the field as `$String`), which needs a reference kind in the WebAssembly emitter's stack model, or is the cast at the use site cheap enough to keep `BIP025-D16`'s boxed results?

---

## 7. Phases

### `BIP071-I1` (implemented) — Loop Values, `object` Fields and Direct Thunks

Implemented `BIP071-D1`, `BIP071-D2` and `BIP071-D3` (§2), settling `BIP071-Q1` and `BIP071-Q2`, re-blessed the affected `wat` goldens, and added the kept-loop-value, nested-`finally` and singleton-layout cases. The WebAssembly runs of `examples/raytracer` and `babble-zstd` were not benchmarked before and after.

### `BIP071-I2` (implemented) — Typed Parameters and Redundant Checks

Removed the checks of §3.1 with `BIP071-D11` (typed reference parameters and the code builder's cast peepholes, settling `BIP071-Q4` for typed signatures) and `BIP071-D12` (exhaustive `match` and `br_table` range checks). The `wat` goldens of ten specs were re-blessed; their diff narrows parameter and local types, removes casts, range checks and receiver locals, and replaces the exhaustive `match` error path with `unreachable`.

### `BIP071-I5` (planned) — Typed Module State

Applied `BIP071-D14` (§3.2) after extracting `WasmOperatorEmitter` from `WasmFuncEmitter` for file-size headroom: `HirModule` records the primitive kind, nominal descriptor, and `HirFlagSetMeta` of unique file-scope bindings, `WasmModuleGlobalAnalyzer` types `$M<m>_g_<name>` globals directly and allocates `$M<m>_gd_<name>` initialization flags only when execution order can observe a global before its definition finishes (retiring `$M<m>_gp_<name>` globals), and `WasmObjectSystem`/`WasmConstructorEmitter` type definite-assignment `var` reference and `array of T` (including `float16`/`bfloat16`) fields. Re-blessed five existing `wat` specs (`compiler/wasm_linking.batest.md`, `compiler/wasm_lowering.batest.md`, `compiler/wasm_itable_companions.batest.md`, `objects/interface_field_reads.batest.md`, `objects/typed_reference_fields.batest.md`) and added `compiler/wasm_typed_globals.batest.md` plus `array of float16`/`bfloat16` parameter and field cases.

### `BIP071-I6` (implemented) — Typed Interface Getters

Applied `BIP071-D13`, settling `BIP071-Q7`: `HirInterface` records the declared reference type of each interface field, the `BIP025-D16` getter returns it, and the code builder drops a cast that a call's result type guarantees. Of the fifteen specs with `wat` goldens, only `objects/interface_field_reads.batest.md` changed (the getter's result type in its module outline); it gains `fn=get_I0_Tagged_tag` and `fn=show` goldens, and `objects/typed_interface_getters.batest.md` is new.

### `BIP071-I3` (implemented) — Dead Code and HIR Cleanup

Removed the dead locals and instructions of §3.3, the callee spill and duplicated catch type of §4, and the argument binding of parameterless adapters (§3.4) after the `BIP071-Q3` probe: `BIP071-D7` (dead code, unused locals and `finally` exit arms), `BIP071-D8` (no settled-callee spill), `BIP071-D9` (single Java type name in canonical text) and `BIP071-D10` (no argument binding for parameterless adapters), settling `BIP071-Q3`. The `wat` goldens of eleven specs and the `hir` goldens of thirteen specs were re-blessed; their diff only removes instructions, locals and spill temporaries, renumbers what remains, and shortens Java catch types.

### `BIP071-I4` (implemented) — Golden Printer Fidelity

Applied §5 in `WatPrinter`: `module` outline signatures carry no `(type ...)` clause, scoped targets are dedented to column 0 instead of `strip()`ped, duplicate parameter and local names are numbered (`BIP071-D5`), `fn=` skips bound-method adapters (`BIP071-D4`), and the `top-level` documentation matches the target (`BIP071-D6`). Every `wat` golden was re-blessed: the diff, read with whitespace ignored, only renames duplicate locals, drops outline `(type ...)` clauses, and removes adapters from `fn=` dumps.

---

## 8. Verification

- Each phase re-blesses the touched `wat` and `hir` goldens with `-Dbatest.updateIr=true` and reviews the diff line by line: a fix must only remove instructions or narrow types, never change a result.
- `-crib` parity runs (`?modes=all&fresh=true&strict=true`) on every spec under `compiler/`, `objects/` and `zoo/` that has a `wat` block, plus the `BIP032` probe of `BIP071-Q3`.
- The `BIP067` engine gate stays green, and `examples/raytracer/assets/scene.ppm` still matches byte for byte.
