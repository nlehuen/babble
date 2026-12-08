# Jailbreak: types T4 unsound Comparable proof for union and pack tuples

<!-- Surface: types (T4) | Severity: S1 (runtime Not comparable in pure cast-free code) | Repro: POST /crib?modes=all&fresh=true -->

## Union-element tuple is not Comparable across incompatible branches

```babble
def a: tuple of (int | string) = tuple(1)
def b: tuple of (int | string) = tuple("x")
a.compareTo(b)
```

```error
No such name
```

## Variadic pack tuple rejects ordering against incompatible concrete tuple

```babble
def f = fn of (A...: int) (a: tuple of (A...), b: tuple of (string)): bool -> (a < b)
f(tuple(1), tuple("x"))
```

```error
Type error
```
