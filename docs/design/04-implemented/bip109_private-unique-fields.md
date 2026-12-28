# BIP109: Private Unique Fields

| | |
|--|--|
| **BIP** | 109 |
| **Date** | 2026-12-28 |
| **Status** | Implemented (`BIP109-D1`–`BIP109-D7` settled; `BIP109-I1`–`BIP109-I3` implemented) |
| **Depends on** | The capability grid ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)) |
| **Amends** | `BIP053` §1.2 and §4.4, and [bip044_babble-hierarchies.md](../05-reference/bip044_babble-hierarchies.md) §6.2, which both left owned fields out |
| **Scope** | Let a `private` instance field of a class or record own its value, so that an object can update a long-lived tensor or array in place. |
| **Compatibility** | Existing programs keep their meaning. Every program that declares a `unique` field was rejected before. |

## 1. Motivation

An operation reuses its input's memory only when the input is a `unique` value that is moved into it. Stored positions were never `unique`, so a tensor held in a field was copied by every update:

```babble
this.kGpu = cur.sliceUpdate(0, pos, kStep)    # copies the whole cache to write one row
```

The key-value cache of `babble-llm` did this twice per layer for every token. The cost grew with the capacity of the cache, not with the size of the update.

`BIP053` §1.2 named the difficulty: while one path borrows `h.f`, another path to `h` can move or replace `h.f`. Following every alias of `h` would need a borrow checker for heap paths. This proposal avoids the question. A field that can change is never borrowed. Its value is moved out, which empties the field at run time, and is later put back.

## 2. Rules

```babble
def Cache = class () (
    private var k: unique tensor? of (float, 4096, 64) = null

    def write = fn mut (row: tensor of (float, 1, 64), at: int): void -> (
        def k = move(this.k) otherwise (return)          # the field is now null
        this.k = move(k).sliceUpdate(0, at, row)         # in place
    )
)
```

| ID | Rule |
|--|--|
| **`BIP109-D1`** | Only a `private` instance field, declared in the header or the body of a class or record, may be `unique` or `mut unique`. Public and static fields, module globals and collection elements stay non-`unique`. |
| **`BIP109-D2`** | A `private var` field that is `unique` must have a nullable type, because `move(this.f)` leaves `null` in it. |
| **`BIP109-D3`** | `move(this.f)` on such a field returns its value with the declared, nullable type and capability, and sets the field to `null`. It mutates `this`, so it needs a `fn mut` method, and is not allowed in `init`. |
| **`BIP109-D4`** | No other expression reads the field. `this.f == null`, `this.f.m()` and `this.f += v` are rejected with a message that points to `move(this.f)`. |
| **`BIP109-D5`** | `this.f = v` needs a `v` that is deeply unique and that no name keeps: a temporary, or `move(x)`. The assignment yields `null` instead of `v`, so that it never gives a second reference. |
| **`BIP109-D6`** | A `def` field that is `unique`, which includes every such field of a record, only lends its value. It reads as `mut borrowed` through a `mut` receiver, as `const borrowed` through a `const borrowed` one, and as `const shared` through a deeply immutable one. It can never be moved out. |
| **`BIP109-D7`** | A type alias does not carry `unique` into a field. The field's own annotation must say it. |

### 2.1 Why this is sound

The invariant is that the value of an owned `var` field has one reference, the field itself.

- **Filling keeps it.** `BIP109-D5` accepts only a value whose whole graph is unique, and no variable names it afterwards.
- **Nothing borrows it.** `BIP109-D4` leaves no expression that yields a reference while the field still holds the value.
- **Emptying ends it.** The read and the store of `null` in `move(this.f)` have no user code between them, so the caller's reference is the only one.

None of this depends on how many aliases the object has. A second alias, a re-entrant call, or a second `move(this.f)` finds `null`, which the type makes the program handle. `move(this.f)` counts as a mutation of `this`, so parallel branches that could reach the same object are rejected as for any other field write.

A `def` field is never replaced, so a borrow of it can't dangle, and the borrow checks that already apply to `this` apply to it.

### 2.2 Exceptions

If code throws between the `move` and the assignment, the field stays `null` and the value is dropped. That is safe but loses the value, so a class that must survive such a failure has to treat `null` as "rebuild it".

## 3. Alternatives considered

- **Borrowing from a `var` field.** This needs exclusive access to the object for as long as the borrow lives, across aliases that the type system allows. It is the hard case of `BIP053` §1.2.
- **A swap operation**, `swap(this.f, v)`. It needs no nullable type, but the caller must have a spare value. For a tensor that means an allocation, which is what this proposal removes. It can be added later on the same invariant.
- **A runtime reference count** on tensors. It would find in-place updates without any annotation, but it costs every tensor operation, and a program could lose the reuse without notice.

## 4. Implementation

- **`BIP109-I1`: language and engines.** `Capability.Position.PRIVATE_FIELD` admits the two new cells and `Capability.adapt` gives their reads. `UniqueFields` holds the typing rules and `OwnedFieldEffects` the ownership rules. `move(this.f)` and `this.f = v` lower to ordinary field reads and writes in HIR, so the JVM and Wasm back ends need no change, and the reuse pass already turns `move(k).sliceUpdate(...)` into an in-place update.
- **`BIP109-I2`: self-hosted front end.** `babble-syntax` checks the same rules and `babblebabble` empties the field. Its checker doesn't follow aliases through the heap, so it still accepts some stores that the reference checker rejects. Those specs declare the skip.
- **`BIP109-I3`: `babble-llm`.** `GpuKvBuffers` owns the K and V tensors. On the JVM with CPU tensors, four heads of 256 floats and 200 appended tokens, one `appendGpu` took these times:

| Capacity (tokens) |   Copying | In place |
|------------------:|----------:|---------:|
|               512 |  1,507 µs |    65 µs |
|             2,048 |  4,773 µs |    27 µs |
|             8,192 | 14,183 µs |    22 µs |

Specs: `effects/unique_fields.batest.md`, `soundness/unique_fields_soundness.batest.md`, and the HIR golden in `compiler/tensor_optimizations.batest.md`.

## 5. Known limits

- After `def v = k.slice(...)`, `k` can't be stored back in the same function, even when `v` is no longer used. Taking the slice inside a helper function that borrows `k` avoids this, as `withPrefix` in `kvcache.ba` does.
- An object that was filled through a method can't be frozen in the function that built it. The same holds for a `mut` field.
