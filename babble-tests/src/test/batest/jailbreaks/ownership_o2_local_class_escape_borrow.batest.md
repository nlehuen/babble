# Jailbreak: ownership O2 local class method escapes borrowed parameter

<!-- Surface: ownership (O2) | Severity: S1 (borrowed parameter escapes via throw in local class method) | Repro: POST /crib?modes=all&fresh=true -->

## Local class method throwing borrowed parameter is rejected

```babble
def leak = fn (p: java.lang.RuntimeException): int -> (
    def C = class () (
        def boom = fn () -> (throw p)
    )
    C().boom()
    0
)
def ex = java.lang.RuntimeException("escaped")
try (leak(ex)) catch e: java.lang.RuntimeException then (0)
```

```error
Borrowed parameter p escapes
```
