# Jailbreak: interop J1 AtomicReference.get curated non-null despite null default

<!-- Surface: interop (J1) | Severity: S1 (null returned for non-null V in nothrow function) | Repro: POST /crib?modes=all&fresh=true -->

## AtomicReference.get returns nullable V?

```babble
def f = fn volatile nothrow (): string -> (
    java.util.concurrent.atomic.AtomicReference of string ().get()
)
f()
```

```error
Type error
```
