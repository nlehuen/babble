# Jailbreak: interop J2 Java static view/wrapper factories mutate frozen arrays and collections

<!-- Surface: interop (J2) | Severity: S2 (mutates frozen shared array and frozen shared list) | Repro: POST /crib?modes=all&fresh=true -->

## Arrays.asList must not yield a mutable wrapper over a frozen array

```babble
def a: shared array of string = freeze(array.of("hello"))
def xs = java.util.Arrays.asList(a)
xs.set(0, "MUTATED")
println(a.get(0))
```

```error
const
```

## Collections.synchronizedList must not yield a mutable wrapper over a frozen list

```babble
def fl: shared list of int = freeze(list of int (1, 2))
def sl = java.util.Collections.synchronizedList(fl)
sl.add(3)
println(fl.size())
```

```error
const
```
