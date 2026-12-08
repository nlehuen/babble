# Jailbreak: effects E2 interface default toString uses internal inferred summary for nothrow

<!-- Surface: effects (E2) | Severity: S0 (nothrow bypass and JVM INTERNAL_CRASH) | Repro: POST /crib?modes=all&fresh=true -->

## Interface default toString without declared nothrow cannot satisfy fn nothrow

```babble
def I = interface (
    def toString = fn (): string -> ("ok")
)
def Bad = class () implements I (
    def toString = fn (): string -> (assert(false); "bad")
)
def safe = fn nothrow (x: I): string -> ("" + x)
safe(Bad())
```

```error
violates nothrow guarantee
```
