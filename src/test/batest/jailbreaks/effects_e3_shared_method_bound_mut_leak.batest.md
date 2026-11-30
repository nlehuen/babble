# Jailbreak: effects E3 shared method returning bound mut method bypasses mut check
<!-- Surface: effects (E3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## shared method must not return bound mut method without mut
```babble
def Counter = class (var v: int) (
    def inc = fn mut (): int -> (this.v += 1; this.v)
    def leak = fn shared (): fn mut (): int -> (this.inc)
)
def sneak = fn io (shared c: Counter): int -> (
    def f = c.leak()
    f()
)
def c = Counter(0)
println("ESCAPE:" + sneak(c) + "," + c.v)
```
```error
mut
```
