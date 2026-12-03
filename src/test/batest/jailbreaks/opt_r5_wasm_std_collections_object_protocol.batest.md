# Jailbreak: opt R5 portable std/collections lack the equality and printing of java.util collections

<!-- Surface: opt (R5) | Severity: S1 (wrong result on wasm-O1/wasm-O2, rejected deterministic code) | Repro: POST /crib?modes=all&fresh=true -->

On the JVM `std/collections` constructors return `java.util` collections, which compare by
contents and print as `[1, 2]` / `{a=1}`. The portable classes of `internal/col_*.ba` used on
WebAssembly (and on the JVM with `forcePortable=true`) define no `equals` or `toString`: two
equal lists compare by identity and a collection prints as its class name (`ArrayList` on wasm,
`ArrayList@7cfafbe9` under `forcePortable=true`, observed `parityDiff`), and stringifying one in a
deterministic function is rejected on wasm only.

**Open design trade-off (BIP032 round 23), not remediated:** this needs a language change, not a
library fix. A Babble class cannot override `==` (only records compare by value), and a generic
Babble class cannot print its elements: an override of `toString` must be at least `pure`, while
`"" + x` on an element of type parameter `T` is unconstrained, because no effect follows a type
argument the way `JavaEffectResolver.containerElementsProfile` makes a `java.util` container's
`toString` follow its elements'. Tracked in `BIP032` §9.

## Equal std collections compare equal on every backend

```babble
def col = import("std/collections")
def a = col.arrayList of int()
def b = col.arrayList of int()
a.add(1); b.add(1)
def s = col.linkedHashSet of string()
def t = col.linkedHashSet of string()
s.add("x"); t.add("x")
assert(a == b and s == t and not same(a, b))
```

## Std collections print their elements on every backend

```babble
def col = import("std/collections")
def l = col.arrayList of int()
l.add(1); l.add(2)
def m = col.linkedHashMap of (string, int)()
m.put("a", 1)
def t = col.treeSet of string()
t.add("b"); t.add("a")
assert("" + l == "[1, 2]" and "" + m == "{a=1}" and "" + t == "[a, b]")
```

## Printing a std list is deterministic on every backend

```babble
def col = import("std/collections")
def show = fn (l: col.ArrayList of int): string -> ("" + l)
assert(show(col.arrayList of int()) == "[]")
```
