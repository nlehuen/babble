# Jailbreak: interop J2 iterating a Java HashSet or HashMap of identity-hashed objects is accepted as deterministic

<!-- Surface: interop (J2) | Severity: S2 (a function not marked volatile returns different values on consecutive calls in the same run, interpret/O0/O1/O2) | Repro: POST /crib?modes=all&fresh=true -->

## Iterating a HashSet of identity-hashed objects is not deterministic

```babble
def C = class (def n: int) ()
def f = fn (): int -> (
    def s = java.util.HashSet of C ()
    for i in 0..<32 then ( s.add(C(i)) )
    s.iterator().next().n
)
println(f() == f() and f() == f())
```

```error
Function f violates deterministic guarantee: mark function as volatile (or io)
```

## Iterating the key set of a HashMap of identity-hashed keys is not deterministic

```babble
def C = class (def n: int) ()
def f = fn (): int -> (
    def m = java.util.HashMap of (C, int) ()
    for i in 0..<32 then ( m.put(C(i), i) )
    var r = 0
    for k in m.keySet() then ( r = r * 31 + k.n )
    r
)
println(f() == f() and f() == f())
```

```error
Function f violates deterministic guarantee: mark function as volatile (or io)
```
