# Jailbreak: effects E4 concurrent data race on this across parallel branches

<!-- Surface: effects (E4) | Severity: S1 (BIP043 DRF violation on this) | Repro: POST /crib?modes=all&fresh=true -->

## Sibling parallel branches cannot concurrently mutate this

```babble
def C = class (var n: int) (
    def race = fn mut (): int -> (
        parallel (
            def a = (this.n += 1; 1)
            def b = (this.n += 1; 2)
        ) then (a + b)
    )
)
C(0).race()
```

```error
parallel
```
