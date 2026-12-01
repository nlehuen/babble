# Jailbreak: types T6 FieldInitAnalysis skips non-literal overload field initializers
<!-- Surface: types (T6) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Non-literal overload field initializer must not skip TDZ and nothrow field-init analysis
```babble
println("COMPILED")
def C = class () (
    def f = overload ((def n = this.s.length(); fn (): int -> (n)), fn (x: int): int -> (x))
    def s: string = "hello"
)
def run = fn nothrow (): int -> (
    def c = C()
    0
)
println(run())
```
```error
nothrow
```
