# Jailbreak: types T2 erased narrowing capability downgrade missing in while/and/early-exit if

<!-- Surface: types (T2) | Severity: S1 (null stored into non-null array of string / Wasm illegal cast) | Repro: POST /crib?modes=all&fresh=true -->

## While condition erased narrowing must downgrade array capability to const

```babble
def arr: mut shared array of string = array.of("hello")
def a: mut shared any = arr
while a is array of any? then (
    a.set(0, null)
    break
)
println(arr.get(0).length())
```

```error
const
```

## Short-circuit `and` erased narrowing must downgrade array capability to const

```babble
def arr: mut shared array of string = array.of("hello")
def a: mut shared any = arr
def _ = (a is array of any?) and (a.set(0, null); true)
println(arr.get(0).length())
```

```error
const
```

## Early-exit `if` erased narrowing must keep downgraded capability after branch

```babble
def poke = fn (a: mut shared any) -> (
    if a is array of any? then (()) else (return null)
    a.set(0, null)
)
def arr: mut shared array of string = array.of("hello")
poke(arr)
println(arr.get(0).length())
```

```error
const
```
