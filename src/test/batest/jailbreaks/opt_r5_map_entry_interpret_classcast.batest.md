# Jailbreak: opt R5 Interpreter fails to adapt Babble class implementing Map.Entry in map()
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## map() must accept Babble class implementing java.util.Map.Entry identically across modes
```babble
def MyEntry = class (def k: int, def v: int) implements java.util.Map.Entry of (int, int) (
    def getKey = fn nothrow (): int -> (this.k)
    def getValue = fn nothrow (): int -> (this.v)
    def setValue = fn nothrow (nv: int): int -> (this.v)
)
def m = map of (int, int) (MyEntry(1, 10))
println(m.get(1))
```
```stdout
10
```
