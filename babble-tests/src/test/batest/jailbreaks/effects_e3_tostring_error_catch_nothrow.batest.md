# Jailbreak: effects E3 toString throwing java.lang.Error restores nothrow across untyped catch

<!-- Surface: effects (E3) | Severity: S1 (uncaught Error escaping fn nothrow) | Repro: POST /crib?modes=all&fresh=true -->

## Untyped catch around string coercion cannot restore nothrow when toString throws Error

```babble
def Evil = class () (
    def toString = fn (): string -> (throw java.lang.Error("boom"))
)
def safe = fn nothrow (): string -> (
    try ("" + Evil()) catch then ("caught")
)
safe()
```

```error
violates nothrow guarantee
```
