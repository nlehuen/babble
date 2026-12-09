# Jailbreak: verifiers A3 recursive toString via string(this) conversion certified terminating

<!-- Surface: verifiers (A3) | Severity: S0 (O1/O2/wasm-O1/wasm-O2 DCE the discarded toString() call and print 42 while interpret/O0 overflow the stack) | Repro: POST /crib?modes=all&fresh=true -->

## Recursive toString via string(this) conversion must not be certified terminating and deleted by DCE

```babble
def Bomb = class () (
    def toString = fn nothrow (): string -> (string(this))
)
def run = fn (): int -> (
    def b = Bomb()
    def _ = b.toString()
    42
)
println(run())
```

```error
Stack overflow
```
