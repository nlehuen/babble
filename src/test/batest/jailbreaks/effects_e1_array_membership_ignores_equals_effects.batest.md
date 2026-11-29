# Jailbreak: effects E1 array membership ignores equals effects
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## array membership with throwing equals must not pass nothrow
```babble
def check = fn nothrow (x: any, a: array of any): bool -> (x in a)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
try (println("RES:" + check(view, (array of any).of(list(1, 2)))))
catch e: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + e.getClass().getSimpleName()))
```
```error
nothrow
```
