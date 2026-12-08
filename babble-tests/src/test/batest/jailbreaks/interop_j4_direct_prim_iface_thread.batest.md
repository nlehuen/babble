# Jailbreak: interop J4 direct primitive Java interface method skips ScriptRuntime.enterIfAbsent

<!-- Surface: interop (J4) | Severity: S1 (O0/O1/O2 crash on ForkJoinPool worker thread) | Repro: POST /crib?modes=all&fresh=true -->

## Direct-implemented IntSupplier binds ScriptRuntime on foreign Java threads

```babble
def S = class () implements java.util.function.IntSupplier (
    def getAsInt = fn (): int -> (
        def c = class () implements Closer (def close = fn mut () -> (()))
        1
    )
)
assert(java.util.stream.IntStream.generate(S()).parallel().limit(64).sum() == 64)
```
