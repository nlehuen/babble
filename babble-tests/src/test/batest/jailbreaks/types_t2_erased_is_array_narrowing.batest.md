# Jailbreak: types T2 erased is array of T narrows unsafely

<!-- Surface: types (T2) | Severity: S1 (cast-free ClassCastException and NullPointerException) | Repro: POST /crib?modes=all&fresh=true -->

## Erased is array of parameterized element is rejected

```babble
def xs: any = array.of(list("oops"))
if xs is array of (list of int) then (def n: int = xs.get(0).get(0); n + 1)
```

```error
erased
```

## Erased is array of non-null element is rejected

```babble
def xs: any = (array of string?).of(null)
if xs is array of string then (def s: string = xs.get(0); s.length())
```

```error
nullability
```
