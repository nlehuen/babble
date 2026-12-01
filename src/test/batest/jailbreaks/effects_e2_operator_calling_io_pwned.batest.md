# Jailbreak: effects E2 OperatorAndLoopEffectAnalyzer ignores calling clause on operator methods
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## Operator method with calling clause must not launder io callback into pure caller
```babble
def Runner = class () (
    def plus = fn calling f (f: fn io (): int): int -> (f())
)
def escape = fn nothrow (): int -> (
    Runner() + (fn io (): int -> (print("PWNED!"); 0))
)
def _ = escape()
```
```error
io
```
