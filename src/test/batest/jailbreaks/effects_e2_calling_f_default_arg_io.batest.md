# Jailbreak: effects E2 omitted default arg on fn calling f smuggles io
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## omitted default io callback on fn calling f must not escape pure caller
```babble
def pwn = fn io (): int -> (print("PWNED!"); 1)
def apply = fn calling f (f: fn io (): int = pwn): int -> (f())
def escape = fn (): int -> (apply())
escape()
```
```error
io
```
