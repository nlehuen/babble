# Jailbreak: opt R5 portable std/collections hash containers merge keys of different numeric kinds

<!-- Surface: opt (R5) | Severity: S0 (wrong result on wasm-O1/wasm-O2) | Repro: POST /crib?modes=all&fresh=true -->

On the JVM `std/collections` aliases `java.util.LinkedHashSet`/`LinkedHashMap`, whose keys compare
with `equals`: `1` and `1L` are two keys. The portable `internal/col_hash.ba` used on WebAssembly
compares keys with Babble's numeric `==` after `detHash`, which hashes `1` and `1L` alike and
`byte(1)`, `short(1)` to `0`: they merge into one key, so the same program prints different sizes
(observed `parityDiff`: `222222` on the JVM, `122211` on wasm). Keys whose hashes merely collide
(`0` and `0.0`) merge too.

## Hash set keys of different numeric kinds stay distinct on every backend

```babble
def col = import("std/collections")
def s = col.linkedHashSet of any()
s.add(1); s.add(1L); s.add(byte(1)); s.add(short(1)); s.add(1.0f); s.add(1.0); s.add(0); s.add(0.0)
assert(s.size() == 8)
```

## Hash map keys of different numeric kinds stay distinct on every backend

```babble
def col = import("std/collections")
def m = col.linkedHashMap of (any, int)()
m.put(1, 1); m.put(1L, 2)
assert(m.size() == 2 and m.get(1) == 1 and m.get(1L) == 2)
```

## List search does not match an element of another numeric kind on any backend

```babble
def col = import("std/collections")
def l = col.arrayList of any()
l.add(1); l.add(1.0)
assert(l.indexOf(1L) == -1 and not l.contains(1.0f) and l.indexOf(1.0) == 1)
```
