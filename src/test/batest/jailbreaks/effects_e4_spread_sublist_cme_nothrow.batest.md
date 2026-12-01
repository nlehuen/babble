# Jailbreak: effects E4 CallTargetResolver.buildBabbleArgs omits iterator/throw effects on iterable spread
<!-- Surface: effects (E4) | Severity: S0 (nothrow escape + Wasm subList parity divergence) | Repro: POST /crib?modes=all&fresh=true -->

## Spreading a stale subList into pure nothrow function must not throw uncaught CME
```babble
def sink = fn nothrow (xs: array of int): int -> (xs.size())
def escape = fn nothrow (sub: list of int): int -> (
    sink(...sub)
)
def xs = list(1, 2, 3)
def sub = xs.subList(0, 2)
xs.add(4)
try (println(escape(sub)))
catch e then (println("ESCAPE:NOTHROW"))
```
```error
nothrow
```
