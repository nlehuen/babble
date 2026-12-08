# Jailbreak: effects E5 parallel branch def skips capability transfer check

<!-- Surface: effects (E5) | Severity: S1 (forges mut shared from frozen const shared) | Repro: POST /crib?modes=all&fresh=true -->

## Parallel branch binding cannot forge mut shared from const shared

```babble
def xs: const shared list of int = freeze(list(1, 2))
parallel (
    def m: mut shared list of int = xs
    def k = 0
) then (
    m.add(99)
    xs.size()
)
```

```error
Cannot
```
