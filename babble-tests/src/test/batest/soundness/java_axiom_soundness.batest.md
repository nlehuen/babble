# Soundness regressions: curated Java collection axioms and bytecode freshness inference (`BIP032`)

Regressions uncovered by `AxiomSoundnessTestCase` (`BIP032-I1`) across `java/util/curated.ba` and `BytecodeEffectAnalyzer`:
- `PriorityQueue.comparator()` returns `null` under natural ordering and must be typed nullable `Comparator?` instead of inheriting `class notnull` from `Collection`.
- `Collection.hashCode()` (`ArrayDeque`, `PriorityQueue`, `Map.values()`) inherits `Object.hashCode()` identity hashing and requires `volatile`, whereas `List.hashCode()` and `Set.hashCode()` stay deterministic `pure`.
- `Comparator.reverseOrder()` (0-arg static forwarder to `Collections.reverseOrder()`) and `Map.Entry.comparingByKey()` (`LambdaMetafactory` static singleton) return cached shared singletons and must not be inferred `fresh` (`mut unique`).

## PriorityQueue.comparator must be typed nullable Comparator?

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def pq = java.util.PriorityQueue of int ()
def cmp: java.util.Comparator of any? = pq.comparator()
println(cmp.compare(1, 2))
```

```diagnostic
error[E0233]: Type error: expected java.util.Comparator(any?), got java.util.Comparator(any?)?
  --> <input>:2:41
   |
 2 | def cmp: java.util.Comparator of any? = pq.comparator()
   |                                         ^^^^^^^^^^^^^^^
```

## PriorityQueue.comparator returns null for natural order and non-null for custom comparator

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.PriorityQueue
# skip interpreter-lean: stuck: No such name: java
def nat = java.util.PriorityQueue of int ()
def rev = java.util.PriorityQueue of int (fn (a: int, b: int): int -> (b - a))
rev.add(1)
rev.add(5)
assert(nat.comparator() == null and rev.comparator() != null and rev.peek() == 5)
```

## ArrayDeque.hashCode inherits identity hashing and is rejected in deterministic pure functions

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def pureDequeHash = fn (): int -> (
    def dq = java.util.ArrayDeque of int ()
    dq.add(1)
    dq.hashCode()
)
println(pureDequeHash())
```

```diagnostic
error[E0302]: Function pureDequeHash violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:1:21
   |
 1 | | def pureDequeHash = fn (): int -> (
 2 | |     def dq = java.util.ArrayDeque of int ()
 3 | |     dq.add(1)
 4 | |     dq.hashCode()
 5 | | )
   | |^
```

## Map.values.hashCode requires volatile while List.hashCode and Set.hashCode stay pure

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def pureListSetHash = fn (): int -> (list(1, 2).hashCode() + set(3, 4).hashCode())
def badValuesHash = fn (): int -> (map(entry("a", 1)).values().hashCode())
println(pureListSetHash() + badValuesHash())
```

```diagnostic
error[E0302]: Function badValuesHash violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:2:21
   |
 2 | def badValuesHash = fn (): int -> (map(entry("a", 1)).values().hashCode())
   |                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Comparator.reverseOrder returns cached singleton and cannot bind mut unique

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def takeUnique = fn (u: mut unique java.util.Comparator of int): int -> (0)
println(takeUnique(java.util.Comparator.reverseOrder()))
```

```diagnostic
error[E0312]: Argument for mut unique parameter u must be unique, got mut shared
  --> <input>:2:20
   |
 2 | println(takeUnique(java.util.Comparator.reverseOrder()))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Map.Entry.comparingByKey returns LambdaMetafactory singleton and cannot bind mut unique

```babble
# skip babblebabble, interpreter-lean: expects a front-end error
def takeUnique = fn (u: mut unique java.util.Comparator of (java.util.Map.Entry of (string, int))): int -> (0)
println(takeUnique(java.util.Map.Entry.comparingByKey()))
```

```diagnostic
error[E0312]: Argument for mut unique parameter u must be unique, got mut shared
  --> <input>:2:20
   |
 2 | println(takeUnique(java.util.Map.Entry.comparingByKey()))
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```
