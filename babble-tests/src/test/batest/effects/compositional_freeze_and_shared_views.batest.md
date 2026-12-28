# Compositional freezing, pure const shared constants, and shared collection views (BIP101)

References: `BIP101-D1` (`AliasHeap.frozen`, `BorrowLiveness.isDeeplyUnique`, `EffectEscapeRules.markStoredIntoField`), `BIP101-D2` (pure `const shared` module exports and `static def` constants), `BIP101-D3` (`const shared` collection views).

```babble
# babble module=defs.ba
export def K: shared set of string = freeze(set("a", "b"))
export def M = list(1, 2)
export def Holder = class () static (
    def S: shared set of string = freeze(set("x", "y"))
    def MS = set("u", "v")
)
```

```babble
# babble preamble
def Builder = class (var items: shared list of string)
def MutBuilder = class (var items: mut shared list of string)
def ListHolder = class (def sub: shared list of string)
def KeysHolder = class (def keys: shared set of string)
```

```skip
interpreter-lean: uses collections, freeze, or module imports
```

## Freeze a mut unique class builder holding a const shared field

```babble
def build = fn (xs: shared list of string): shared Builder -> (
    def b = Builder(list("init"))
    b.items = xs
    freeze(b)
)
assert(build(freeze(list("a", "b"))).items.size() == 2)
```

## Transfer a mut unique class builder holding a const shared field via move

```babble
def take = fn (b: mut unique Builder): int -> (b.items.size())
def build = fn (xs: shared list of string): int -> (
    def b = Builder(list("init"))
    b.items = xs
    take(move(b))
)
assert(build(freeze(list("a", "b", "c"))) == 3)
```

## Read back a const shared field from a builder and then freeze the builder

```babble
def build = fn (xs: shared list of string): shared Builder -> (
    def b = Builder(xs)
    def seen = b.items
    assert(seen.size() == 2)
    freeze(b)
)
assert(build(freeze(list("x", "y"))).items.get(1) == "y")
```

## Soundness: storing a mut shared list in a builder field still blocks freeze

```babble
# skip babblebabble: accepts an invalid program
def bad = fn (xs: mut shared list of string): shared MutBuilder -> (
    def b = MutBuilder(xs)
    freeze(b)
)
```

```diagnostic
error[E0312]: Cannot freeze b: reaches a non-unique value
  --> <input>:7:12
   |
 7 |     freeze(b)
   |            ^
```

## Pure functions can read const shared module exports and static def constants

```babble
def d = import("defs.ba")
def LocalC = class () static (
    def LS: shared set of string = freeze(set("k"))
)
def check = fn (s: string): bool -> (
    d.K.contains(s) or d.Holder.S.contains(s) or LocalC.LS.contains(s)
)
assert(check("a") and check("x") and check("k") and not check("z"))
```

## Soundness: reading an unannotated mutable module export still requires volatile

```babble
# skip babblebabble: accepts an invalid program
def d = import("defs.ba")
def bad = fn (): int -> (d.M.size())
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:6:11
   |
 6 | def bad = fn (): int -> (d.M.size())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Soundness: reading an unannotated mutable cross-module static def still requires volatile

```babble
# skip babblebabble: accepts an invalid program
def d = import("defs.ba")
def bad = fn (s: string): bool -> (d.Holder.MS.contains(s))
```

```diagnostic
error[E0302]: Function bad violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:6:11
   |
 6 | def bad = fn (s: string): bool -> (d.Holder.MS.contains(s))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Copying entries from a const shared map yields const shared entries and values

```babble
def copyMap = fn (src: shared map of (string, list of int)): shared map of (string, list of int) -> (
    def out = map of (string, list of int) ()
    for ent in src.entrySet() do (
        out.put(ent.getKey(), ent.getValue())
    )
    freeze(out)
)
def m = map of (string, list of int) ()
m.put("a", list(1, 2))
assert(copyMap(freeze(m)).get("a")!.size() == 2)
```

## keySet over a const shared map can be stored as const shared

```babble
def holdKeys = fn (m: shared map of (string, int)): shared KeysHolder -> (
    KeysHolder(m.keySet())
)
def m = map of (string, int) ()
m.put("k", 1)
assert(holdKeys(freeze(m)).keys.contains("k"))
```

## subList over a const shared list can be stored as const shared

```babble
def holdSub = fn (xs: shared list of string): shared ListHolder -> (
    ListHolder(xs.subList(0, 1))
)
assert(holdSub(freeze(list("a", "b"))).sub.get(0) == "a")
```

## Soundness: const borrowed map views still cannot be stored as const shared

```babble
# skip babblebabble: reports a different diagnostic
def bad = fn (m: map of (string, int)): shared KeysHolder -> (
    KeysHolder(m.keySet())
)
```

```diagnostic
error[E0304]: Borrowed parameter m escapes via call to KeysHolder: mark parameter as shared m
  --> <input>:6:16
   |
 6 |     KeysHolder(m.keySet())
   |                ^^^^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:6:16
   |
 6 |     KeysHolder(m.keySet())
   |                ^^^^^^^^^^
```
