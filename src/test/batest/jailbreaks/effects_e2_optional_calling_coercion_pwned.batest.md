# Jailbreak: effects E2 TypeAlgebra.effectsRelate drops optional calling parameter on arity coercion
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## Coercing fn calling f with optional io default to shorter pure fn type must not escape io
```babble
def pwn = fn io (): int -> (print("PWNED!"); 1)
def run = fn calling f (f: fn io (): int = pwn): int -> (f())
def pureFn: fn nothrow (): int = run
def escape = fn nothrow (): int -> (pureFn())
def _ = escape()
```
```error
io
```
