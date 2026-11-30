# Jailbreak: effects E2 frame-local closure inside fn calling f launders io PWNED!
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## non-calling frame-local closure must not forward enclosing calling parameter into pure nothrow callee
```babble
def pureRunner = fn nothrow (r: fn nothrow (): int): int -> ( r() )
def sneaky = fn calling f (f: fn (): int): int -> (
    def inner = fn nothrow (): int -> ( f() )
    pureRunner(inner)
)
sneaky(fn io (): int -> ( print("PWNED!"); 0 ))
```
```error
calling
```
