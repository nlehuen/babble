# Jailbreak: interop J3 LinkedHashMap.reversed().get and two-step any->is bypass violatesSupertypeEffects

<!-- Surface: interop (J3) | Severity: S2 (pure function mutates frozen LinkedHashMap & calls Scanner.hasNext) | Repro: POST /crib?modes=all&fresh=true -->

## Access-order frozen LinkedHashMap must not be mutated via reversed().get in pure function

```babble
def poke = fn (fm: shared java.util.LinkedHashMap of (string, int)): int? -> (
    fm.reversed().get("a")
)
def m = java.util.LinkedHashMap of (string, int) (16, 0.75f, true)
m.put("a", 1); m.put("b", 2)
def fm: shared java.util.LinkedHashMap of (string, int) = freeze(move(m))
println(fm.keySet().iterator().next())
discard(poke(fm))
println(fm.keySet().iterator().next())
```

```error
mut
```

## Two-step Scanner -> any -> is java.util.Iterator must not bypass violatesSupertypeEffects

```babble
def sneek = fn (a: any): bool -> (
    if a is java.util.Iterator then (a.hasNext()) else (false)
)
println(sneek(java.util.Scanner("hello")))
```

```error
io
```
