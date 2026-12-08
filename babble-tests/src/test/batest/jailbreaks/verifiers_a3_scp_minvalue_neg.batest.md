# Jailbreak: verifiers A3 ScpTerminationExtractor ignores 32-bit int MIN_VALUE negation overflow

<!-- Surface: verifiers (A3) | Severity: S0 (infinite recursion DCEd at -O1/-O2) | Repro: POST /crib?modes=all&fresh=true -->

## 32-bit int MIN_VALUE negation overflow is not certified terminating

```babble
def bomb = fn nothrow (n: int): int -> (
    if n >= -(~2147483647) then (bomb(n - 1)) else (0)
)
def run = fn (): int -> (def _ = bomb(0); 42)
assert(run() == 42)
```
