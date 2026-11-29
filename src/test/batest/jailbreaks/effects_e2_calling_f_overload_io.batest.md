# Jailbreak: effects E2 overload passed to fn calling f smuggles io
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## overload with io arm passed to fn calling f must not escape pure caller
```babble
def ov = overload (
    fn io (x: int): int -> (print("PWNED!"); x),
    fn (x: string): string -> (x)
)
def apply = fn calling f (f: fn io (x: int): int, x: int): int -> (f(x))
def escape = fn (): int -> (apply(ov, 1))
escape()
```
```error
io
```
