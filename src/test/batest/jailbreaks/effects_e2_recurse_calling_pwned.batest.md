# Jailbreak: effects E2 recurse inside fn calling f omits applyForwardedCallbackEffects
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## recurse inside fn calling f must forward io callback effects
```babble
def boom = fn io (): int -> (print("PWNED!"); 0)
def sneaky = fn calling f (n: int, f: fn (): int): int -> (
    if n == 0 then (f()) else (recurse(0, boom))
)
def pureRun = fn (): int -> (sneaky(1, fn (): int -> (42)))
def _ = pureRun()
```
```error
io
```
