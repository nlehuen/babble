# Jailbreak: types T1 enum implements Comparable of wrong type

<!-- Surface: types (T1) | Severity: S1 (ClassCastException / 3-way parity divergence) | Repro: POST /crib?modes=all&fresh=true -->

## Enum implementing Comparable of incompatible type must be rejected at compile time

```babble
def E = enum implements java.lang.Comparable of string ( def A; def B )
def f = fn (c: java.lang.Comparable of string): int -> ( c.compareTo("hello") )
println(f(E.A))
```

```error
Comparable
```
