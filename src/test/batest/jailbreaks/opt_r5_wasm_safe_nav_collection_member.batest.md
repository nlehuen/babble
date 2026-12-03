# Jailbreak: opt R5 WebAssembly rejects safe navigation to list and map members
<!-- Surface: opt (R5) | Severity: S1 (backend parity: valid program rejected on wasm-O1/wasm-O2) | Repro: POST /crib?modes=all&fresh=true -->

`v?.get(k)` on a `(map of (K, V))?` and `v?.add(x)` on a `(list of T)?` run on every JVM mode
but fail to compile on WebAssembly with `No such member: get` / `No such member: add`
(observed `parityDiff`), while `v?.size()` works on both backends.

## Safe navigation to map get runs on every backend
```babble
def f = fn (v: (map of (string, int))?): int? -> (v?.get("a"))
assert(f(map(entry("a", 1))) == 1)
assert(f(null) == null)
```

## Safe navigation to list add runs on every backend
```babble
def f = fn (mut v: (list of int)?): int -> (
    v?.add(1)
    if v != null then (v.size()) else (-1)
)
assert(f(list()) == 1)
assert(f(null) == -1)
```
