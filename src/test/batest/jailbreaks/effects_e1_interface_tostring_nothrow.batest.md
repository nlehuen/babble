# Jailbreak: effects E1 JavaEffectResolver.toStringProfile certifies Babble interface toString as nothrow
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Stringifying a Babble interface whose implementation throws in toString must not be nothrow
```babble
def I = interface ()
def Bomb = class () implements I (
    def toString = fn (): string -> (throw java.lang.RuntimeException("boom"))
)
def safe = fn volatile nothrow (x: I): string -> ("" + x)
try (println(safe(Bomb())))
catch e then (println("ESCAPE:NOTHROW"))
```
```error
nothrow
```
