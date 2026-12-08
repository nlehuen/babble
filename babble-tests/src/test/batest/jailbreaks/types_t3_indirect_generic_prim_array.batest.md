# Jailbreak: types T3 indirect generic primitive-array instantiation bypasses BIP020-D13

<!-- Surface: types (T3) | Severity: S1 (cast-free ClassCastException [I to [Object;) | Repro: POST /crib?modes=all&fresh=true -->

## Indirect generic instantiation with primitive array member is rejected

```babble
def Inner of U = class () (def sz = fn (a: array of U): int -> (a.size()))
def mk of T = fn (x: T): Inner of T -> (Inner of T ())
mk(1).sz(array.of(1, 2))
```

```error
primitive
```
