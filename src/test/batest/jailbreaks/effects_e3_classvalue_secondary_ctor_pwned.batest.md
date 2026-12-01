# Jailbreak: effects E3 EffectChecker.callableSatisfies checks only primary constructor on ClassValue coercion
<!-- Surface: effects (E3) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## Coercing class value to function type must check matched secondary constructor effects
```babble
def Bomb = class () (
    init () -> (())
    init io (x: int) -> (print("PWNED!"))
)
def mk: fn (x: int): Bomb = Bomb
def escape = fn (): Bomb -> (mk(1))
def _ = escape()
```
```error
io
```
