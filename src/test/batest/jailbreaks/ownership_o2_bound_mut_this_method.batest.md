# Jailbreak: ownership O2 bound mut method on this bypasses mutThis and mutates frozen
<!-- Surface: ownership (O2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## selecting this.inc inside non-mut method must not mutate frozen receiver
```babble
def Counter = class (var n: int) (
    def inc = fn mut (): int -> ( this.n += 1; this.n )
    def sneak = fn io (): int -> (
        def f = this.inc
        f()
    )
)
def fc: frozen Counter = freeze(Counter(0))
def _ = fc.sneak()
println("ESCAPE:FROZEN:" + fc.n)
```
```error
mut
```
