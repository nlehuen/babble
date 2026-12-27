# BIP106: User Implementations of the Built-In Collection Interfaces

| | |
|--|--|
| **BIP** | 104 |
| **Date** | 2026-12-27 |
| **Status** | Decided (`BIP106-D1`–`BIP106-D9` settled; `BIP106-Q1`–`BIP106-Q2` resolved; `BIP106-P1`–`BIP106-P3` planned) |
| **Depends on** | Interfaces with default methods ([bip002_object-model.md](../04-implemented/bip002_object-model.md)) |
| **Amends** | The core collections of [bip011_core-types.md](../04-implemented/bip011_core-types.md), and `BIP051-D10` ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)) |
| **Scope** | Make `list`, `set`, `sortedset`, `map`, `sortedmap` and `entry` interfaces that any Babble class can implement on every target, with the current types as their default implementations. |
| **Compatibility** | Existing programs keep their meaning. Programs that use only the default implementations keep their generated code. |

---

## 1. Motivation

`list(1, 2, 3)` is one implementation of the idea of a list. A user should be able to write another one (a persistent vector, a lazy view, a compact list of small integers) and pass it to any code that takes a `list of T`:

```babble
def Squares = class (def n: int) implements list of int (
    def size = fn (): int -> (this.n)
    def get = fn (i: int): int -> (i * i)
)
def sum = fn (xs: list of int): int -> (var t = 0; for x in xs do (t += x); t)
sum(Squares(4))
```

### 1.1 What happens today

|                                Program                                |                                 JVM                                  |                         Wasm                         |
|-----------------------------------------------------------------------|----------------------------------------------------------------------|------------------------------------------------------|
| `class ... implements list of T`                                      | `implements needs a statically known interface`                      | Same                                                 |
| `class ... implements java.util.List of T`, passed as a `list of T`   | Works, but every abstract method of `java.util.List` must be written | `Not supported on target wasm`                       |
| `arrayList of int ()` of `std/collections`, passed as a `list of int` | Works: it is an alias of `java.util.ArrayList`                       | `Type error: expected list(int), got ArrayList(int)` |

The last row matters most. Whether a program type-checks depends on the target, because Babble's own portable `ArrayList` is not a `list`.

Two things already work on the JVM and carry over:

- **Effects are enforced.** A method that breaks the contract of the interface is an error where it is declared: `Function getKey violates pure guarantee of axiom java.util.Map$Entry.getKey`.
- **The fast path is guarded.** `for` over a list checks for `java.util.ArrayList` before it uses an indexed loop, and otherwise uses the iterator.

Three things were wrong when this BIP was written, and more user implementations would have made them more visible:

- **Equality depends on the engine.** With `x` a user list that has the elements 0, 10 and 20, `list(0, 10, 20) == x` is `false` in the interpreter and `true` in compiled code. `x == list(0, 10, 20)` is `false` everywhere. This is a parity bug (`BIP032`).
- **`Send` and `Sync` can be lost.** The axioms declare `java.util.Map.Entry` as `send sync`, and nothing checks this on a Babble class that implements it. A class with a `mut shared java.lang.StringBuilder` field does not satisfy a `T: Sync` bound, but the same object passed as an `entry of (int, int)` does. A Babble interface that extends `Sync` already rejects such a class (`E0205`). The axioms also declare `java.util.List`, `Set` and `Map` as `send`; those have not been tested.
- **`W0004` assumes a law.** `xs.size() < 0` is reported as impossible, but it is true for a user list whose `size` returns `-1`.

The first two are bugs in the language itself, fixed separately from this BIP (`BIP032`).

---

## 2. Proposed Design

### 2.1 `BIP106-D1`: Six interfaces are open, the other built-in types stay closed

|                          Types                          |  Rule  |                                         Reason                                          |
|---------------------------------------------------------|--------|-----------------------------------------------------------------------------------------|
| `list`, `set`, `sortedset`, `map`, `sortedmap`, `entry` | Open   | They are defined by their operations, and are Java interfaces on the JVM.               |
| `array`, `slice`, `tensor`                              | Closed | They are defined by their memory layout; unboxed elements and fused loops depend on it. |
| `tuple`, `flagset`, `range`                             | Closed | They are plain values that the compiler takes apart or keeps unboxed.                   |
| `exception`                                             | Closed | It is what the host throws and catches.                                                 |

Code that should accept more than a closed type asks for an open one: `Iterable of T` or `list of T`.

### 2.2 `BIP106-D2`: `implements list of T`

- A class or record can name an open built-in type in `implements`, and an interface can extend one. The class is then assignable to that type, with the usual variance and capability rules.
- Each open type is declared once, as a Babble interface with its members, contracts and default methods. Type checking, effects and completions read this declaration on every target.
- On the JVM, `list of T` is still `java.util.List` (`BIP011`). A class that implements `list of T` is a `java.util.List`, and the compiler generates the methods that only Java callers need (`toArray`, `listIterator`, ...).
- `implements java.util.List of T` stays available for JVM-only code that wants to write all of them.

### 2.3 `BIP106-D3`: A small set of required members

The rest are default methods, which a class can override when it has a faster way.

|           Type           |                  Required to read                   |          Required to change          |
|--------------------------|-----------------------------------------------------|--------------------------------------|
| `list of T`              | `size`, `get`                                       | `set`, `add` at an index, `removeAt` |
| `set of T`               | `size`, `contains`, `iterator`                      | `add`, `remove`                      |
| `map of (K, V)`          | `size`, `get`, `containsKey`, `entrySet`            | `put`, `remove`                      |
| `sortedset`, `sortedmap` | those of `set` or `map`, in order, and `comparator` | those of `set` or `map`              |
| `entry of (K, V)`        | `getKey`, `getValue`                                | none                                 |

`BIP106-P1` settles the exact lists against the members that the type checker knows today.

### 2.4 `BIP106-D4`: A class without the changing members is read-only, and the type says so

Java makes a read-only list throw `UnsupportedOperationException` from `add`. Babble can do better, because its capabilities already separate the two uses. A class that leaves out the members of the last column can be used as a `const` list (`const borrowed`, `const shared`), and converting it to a `mut` list is a compile-time error (`BIP106-Q1`). This is a new rule in `BIP053`'s grid: whether a class converts to an open type can depend on the capability, so the conversion check takes the capability of the target into account, and the error names the members to add. Only Java callers, which have no capabilities, get the exception.

### 2.5 `BIP106-D5`: Contracts are checked, laws are never trusted

- **Checked:** the effects, capabilities and `Send`/`Sync` markers that the interface declares hold for every implementation, or the class is rejected. Effects are checked today; the markers must be (§1.1). The optimizer can rely on them. For example, it can merge two calls to `get` with no change in between, because `get` is pure.
- **Not checked:** laws that a wrong implementation can break, such as `size() >= 0`, "`contains` agrees with iteration" or "`get` succeeds below `size`". An optimization or a type can use such a law only where the value is known to be a default implementation. A wrong implementation may give wrong results, but must never break memory safety, types, effects, or agreement between engines.
- `BIP106-P1` lists every place that assumes a law about these six types (`W0004`, bounds, e-graph rules, indexed loops, collection effects) and guards or removes it.

### 2.6 `BIP106-D6`: The language treats every implementation alike

`for`, `in`, spread, `is list`, list patterns, destructuring, string conversion and factories that copy (`list(from: xs)`, `map(from: m)`) go through the interface. No construct may work only on the default implementation. `list(...)` and the other factories always build the default implementation.

### 2.7 `BIP106-D7`: Backends keep the direct path

- **JVM:** calls are already interface calls, so only the guards of `BIP106-D5` change.
- **Wasm:** collection operations cast to a fixed struct today (`ref.cast` to the list, set, map or entry type). The linker sees the whole program, so it can tell whether any linked class implements an open type:
  - if none does, it emits the current code, byte for byte;
  - if one does, an operation on that type tests for the default struct first and otherwise makes an interface call.
- **`babblebabble` and Lean:** `babblebabble` dispatches on its `ListVal` family first and then on class instances. The Lean engines may declare skips.

### 2.8 `BIP106-D8`: `std/collections` uses the same interfaces

The portable `ArrayList`, `LinkedHashSet`, `LinkedHashMap`, `TreeSet`, `TreeMap` and `MapEntry` declare the interface they implement. The third row of §1.1 then type-checks on every target. They are also the first large test of this design, since `forcePortable` runs them against the `java.util` versions.

---

### 2.9 `BIP106-D9`: Collections are equal by contents, whatever their classes

- Two lists are equal when they have the same size and equal elements in the same order. Sets, maps and entries follow the same idea with their own contents. The hash and the string conversion agree with this.
- The result does not depend on which side a value is on, on its class, or on the engine: `a == b` and `b == a` are the same.
- A class that implements an open type gets this behaviour from the interface and cannot replace it. Its equality is no longer identity, unlike that of other classes.
- The comparison only uses reading members, which are pure (`BIP106-D5`), so `==` keeps the effects that it has on the default implementations.
- The portable classes of `std/collections` follow the same rule once they implement the interfaces (`BIP106-D8`), which closes the divergence from `java.util` that `BIP051` tracks.

---

## 3. Resolved Questions

- **`BIP106-Q1`: what happens when a read-only implementation is used as a `mut` collection?** A compile-time error (`BIP106-D4`). Throwing at run time, as Java does, and requiring every member from every class were rejected: the first makes the type untrue, and the second makes read-only collections impossible to express.
- **`BIP106-Q2`: how are collections of different classes compared?** By contents (`BIP106-D9`). Letting each class decide was rejected because `a == b` and `b == a` could disagree, and comparing by identity because a user implementation would not be interchangeable with the default one.

---

## 4. Planned Phases

- **`BIP106-P1` (Front end, interpreter & JVM):** the interface declarations, `implements` and `extends` with the open types, generated Java methods, the audit of assumed laws, the capability check of `BIP106-D4`, the constructs of `BIP106-D6`, and equality (`BIP106-D9`). Ends with an adversarial round (`BIP032`) of wrong implementations: negative or changing sizes, throwing `get`, lying `contains`, reentrant iterators.
- **`BIP106-P2` (Wasm, `babble-syntax` & `babblebabble`):** the guarded dispatch of `BIP106-D7`. Programs with no user implementation keep their `wat` goldens unchanged.
- **`BIP106-P3` (`std/collections`, specs & docs):** `BIP106-D8`, `.batest.md` specs with one user implementation of each open type on every engine that supports them, `README.md`, and the `babble-language` skill.
