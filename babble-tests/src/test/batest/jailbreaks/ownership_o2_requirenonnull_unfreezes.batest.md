# Jailbreak: ownership O2 java.util.Objects.requireNonNull returns its const shared argument as a mutable reference

<!-- Surface: ownership (O2) | Severity: S1 (frozen Box mutated through the requireNonNull result, and two parallel branches race on the same Sync value, all JVM modes) | Repro: POST /crib?modes=all&fresh=true -->

## Objects.requireNonNull keeps the const shared capability of its argument

```babble
def Box = class (var v: int) ()
def f: shared Box = freeze(Box(1))
java.util.Objects.requireNonNull(f)!.v = 99
assert(f.v == 1)
```

```error
Cannot assign to field .v through const shared reference
```

## Parallel branches cannot mutate a const shared value through Objects.requireNonNull

```babble
def Box = class (var v: int) ()
def f: shared Box = freeze(Box(0))
parallel (
    def a = (java.util.Objects.requireNonNull(f)!.v += 1; 1)
    def c = (java.util.Objects.requireNonNull(f)!.v += 1; 2)
) then (assert(a + c == 3 and f.v == 0))
```

```error
Cannot assign to field .v through const shared reference
```
