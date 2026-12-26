# BIP100: Frozen Element Reads, Pure-Call Narrowing, and Capability Hints

| | |
|--|--|
| **BIP** | 100 |
| **Date** | 2026-12-26 |
| **Status** | Implemented (`BIP100-D1`–`BIP100-D4`, `BIP100-I1`) |
| **Depends on** | Sealed interfaces and ergonomics ([bip099_sealed-interfaces-and-ergonomics.md](bip099_sealed-interfaces-and-ergonomics.md)) and unified diagnostics ([bip062_diagnostics-stack-traces-and-debug-info.md](bip062_diagnostics-stack-traces-and-debug-info.md)) |
| **Amends** | 2×3 capabilities and `AliasHeap` ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)) |
| **Scope** | Second round of friction found while writing `babble-syntax` in Babble: `freeze` after reading a `const shared` element back out of a container, `var` field narrowing across pure Java calls, and `help:` lines for capability errors whose fix is a missing keyword elsewhere. |
| **Compatibility** | Additive. No syntax, runtime, or code generation change. Some programs that were rejected now compile, and six `!` assertions in `examples/babblebabble` became redundant. |

---

## 1. Friction Reports and Findings

Each report was reproduced on top of `BIP099` before anything was changed.

| Report | Finding | Outcome |
|--|--|--|
| `freeze(m)` fails on a map of already shared lists | Storing shared values was fine. Reading one back (`m.get(k)`, or the previous value from `m.put(k, v)`) and then using it cost the map its uniqueness. | Fixed (`BIP100-D1`) |
| `ce.cap` loses its null check after `ent.getKey()` | Every Java call evicted Tier-2 narrowings. | Fixed (`BIP100-D2`) |
| Read-only methods cannot be called on `mut shared` receivers | A plain `fn` method accepts every receiver and may recurse and pass `this` to helpers. Only `fn shared` is refused, because it may keep `this` as deeply immutable. | Hint (`BIP100-D3`) |
| A closure that changes `this` is refused by a synchronous higher-order function | Works when the closure is written `fn mut` and the function declares `calling f`. | Hint (`BIP100-D3`) |
| A bare collection return type cannot be stored | Working as designed (`BIP053-D4`), but the error did not name the function to change. | Hint (`BIP100-D3`) |
| `volatile` spreads from `map`/`set` iteration | Core maps and sets iterate in insertion or sorted order and are deterministic. Only `java.util.HashMap`/`HashSet` with identity-hashed keys, and printing such keys, need `volatile`. | No change (`BIP100-D4`) |
| No `copy()` on collections | `list`, `set`, `map`, and their sorted variants have `copy()`. | No change |

## 2. Settled Design Decisions

### 2.1 `BIP100-D1`: A `const shared` element read back is a plain shared value

A `const shared` value is deeply immutable for good. `AliasHeap` already records no edge when one is stored into a container. Reading one back, however, materialized a placeholder node below the container, and handing that value on demoted the placeholder, so the container was no longer deeply unique.

`CallTransfer.evaluateProjection` now returns a fresh `SHARED` node, unrelated to the container, when all of these hold:

1. The receiver is a `java.util` list, set, or map.
2. Every key and element type is `const shared` or deeply immutable.
3. The result type is one of those element types.

The third condition matters. A `Map.Entry` writes through to its map with `setValue`, so it stays tied to the map and still blocks `freeze`, as do iterators, views, and live closures. A version that ignored that difference let `ent.setValue(...)` change a frozen map; the counterexample is now a spec. The result is `SHARED`, never `UNIQUE`, so it cannot satisfy a `unique` slot.

### 2.2 `BIP100-D2`: Pure calls on core Java receivers keep Tier-2 narrowing

Amends `BIP099-D5`. A Java call keeps `var` field narrowings when:

1. The receiver is a `string`, a `java.util` list, set, or map, or a `Map.Entry`.
2. Every overload with that name and arity is hermetic and mutates neither its receiver nor its arguments, according to the axioms.
3. Every argument is a scalar or a `string`.

The third condition keeps out arguments that can carry Babble code, such as closures and comparators. Babble overrides of `getKey`, `hashCode`, `equals`, and `toString`, and comparators kept by a collection, are already held to the purity of the axiom they implement (`E0501`).

### 2.3 `BIP100-D3`: `help:` lines that name the missing keyword

`CapabilityHints` adds one line to three capability errors:

- A plain closure inside a `mut` method that changes `this`: write `fn mut` on the closure.
- A `const borrowed` call result that is stored: the name of the function whose return type needs `shared`, also when the result went through a local `def`.
- `fn shared` called on a `mut shared` value: a method that only reads does not need `shared`.

### 2.4 `BIP100-D4`: Not changed

- **`volatile`:** the rule is already precise for core collections. Annotations that are no longer needed can simply be removed.
- **`min`, `max`, `abs` in the prelude:** they stay in `std/math`. Prelude names are in scope in every program.
- **Reserved type names (`list`, `map`, `entry`, `range`, `type`):** freeing them as local names is a grammar change across every parser, and needs its own proposal.
- **Capability-polymorphic methods:** one method that returns `mut shared` from a `mut` receiver and `const` from a `const` one (`lookupBinding` and `lookupBindingConst`) needs a language extension, and its own proposal.

## 3. Implementation

- **`BIP100-I1`:** `CallTransfer.readsFrozenElement`, `Narrowing.isMutationFreeJavaCall`, `JavaEffectResolver.isMutationFree`, and `CapabilityHints`. Specs: `effects/frozen_elements_and_capability_hints.batest.md` and `types/var_field_narrowing.batest.md`.
