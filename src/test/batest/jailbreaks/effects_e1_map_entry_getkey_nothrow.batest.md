# Jailbreak: effects E1 CollectionEffectAnalyzer omits Map.Entry getKey/getValue throw effects in map()
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Custom Map.Entry throwing in getKey must not compile inside nothrow map()
```babble
def MyEntry = class () implements java.util.Map.Entry of (int, int) (
    def getKey = fn (): int -> (throw java.lang.RuntimeException("boom"))
    def getValue = fn nothrow (): int -> (10)
    def setValue = fn nothrow (nv: int): int -> (10)
)
def trigger = fn nothrow (shared e: MyEntry): int -> (
    def m = map of (int, int) (e)
    0
)
try (println(trigger(MyEntry())))
catch ex then (println("ESCAPE:NOTHROW"))
```
```error
nothrow
```
