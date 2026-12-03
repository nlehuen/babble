# Jailbreak: interop J2 IdentityHashMap key identity of value types is treated as deterministic
<!-- Surface: interop (J2) | Severity: S0 (wrong code at -O2) | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

`IdentityHashMap.put`/`get`/`containsKey` compare keys by reference, but records and strings
have no meaningful identity: `-O2` CSE merges two equal pure `mk(n)` calls into one allocation.
A function the effect checker certifies deterministic then returns `2` in interpret/`-O0`/`-O1`
and `1` at `-O2` (observed `parityDiff`).

## IdentityHashMap with record keys is not deterministic
```babble
def R = record (x: int) ()
def mk = fn (n: int): R -> (R(n))
def f = fn (n: int): int -> (
    def m: java.util.IdentityHashMap of (R, int) = java.util.IdentityHashMap()
    m.put(mk(n), 1)
    m.put(mk(n), 2)
    m.size()
)
println(f(3))
```
```error
Function f violates deterministic guarantee: mark function as volatile (or io)
```

## IdentityHashMap with string keys is not deterministic
```babble
def mk = fn (n: int): string -> ("a" + n)
def f = fn (n: int): bool -> (
    def m: java.util.IdentityHashMap of (string, int) = java.util.IdentityHashMap()
    m.put(mk(n), 1)
    m.containsKey(mk(n))
)
println(f(3))
```
```error
Function f violates deterministic guarantee: mark function as volatile (or io)
```
