# Jailbreak: effects E2 mergeFunctions intersects forwardedEffectParams
<!-- Surface: effects (E2) | Severity: S2 (io CTF flag) | Repro: POST /crib?modes=all&fresh=true -->

## joining calling-f function with non-calling function must preserve forwardedEffectParams
```babble
def a = fn calling f (f: fn io (): any?): any? -> (f())
def b = fn (f: fn io (): any?): any? -> (null)
def p = fn (cond: bool): any? -> (
    def g = if cond then (a) else (b)
    g(fn io (): any? -> (print("PWNED!"); null))
)
p(true)
```
```error
io
```
