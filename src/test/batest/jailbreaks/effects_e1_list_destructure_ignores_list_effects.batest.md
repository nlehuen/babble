# Jailbreak: effects E1 / opt R4 list destructuring ignores List.size and List.get effects
<!-- Surface: effects (E1), opt (R4) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## list destructuring on stale subList must not pass nothrow
```babble
def boom = fn nothrow (xs: list of int): int -> (
    match xs
    case is list(def a, ...) then (a)
    else (0)
)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
try (println("RES:" + boom(view)))
catch e: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + e.getClass().getSimpleName()))
```
```error
nothrow
```

## discarded list destructuring on stale subList must not be DCEd
```babble
def f = fn (xs: list of int): int -> (
    def _ = match xs
    case is list(def a, ...) then (1)
    else (0)
    42
)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
try (println("RES:" + f(view)))
catch e: java.lang.Throwable then (println("THREW:" + e.getClass().getSimpleName()))
```
```stdout
THREW:ConcurrentModificationException
```
