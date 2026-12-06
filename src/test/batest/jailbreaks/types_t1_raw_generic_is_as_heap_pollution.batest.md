# Jailbreak: types T1 raw generic is/as does not downgrade capability to const borrowed

<!-- Surface: types (T1) | Severity: S1 (heap pollution / ClassCastException / Wasm illegal cast) | Repro: POST /crib?modes=all&fresh=true -->

## Raw `is list` narrowing must downgrade mutability to prevent heap pollution

```babble
def xs: mut shared list of string = list of string ("hello")
def a: mut shared any = xs
if a is list then (a.add(42))
println(xs.get(1).length())
```

```error
const
```

## Raw `as Box` cast must downgrade mutability to prevent generic class pollution

```babble
def Box of T = class (var v: T) ()
def b: mut shared Box of string = Box of string ("hi")
def a: mut shared any = b
def c = a as Box
c.v = 42
println(b.v.length())
```

```error
const
```
