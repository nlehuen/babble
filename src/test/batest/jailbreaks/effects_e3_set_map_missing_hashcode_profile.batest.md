# Jailbreak: effects E3 set/map constructors omit hashCodeProfile
<!-- Surface: effects (E3) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## set() on IdentityHashMap must require volatile due to volatile hashCode
```babble
def mk = fn (): int -> (
    def m: java.util.IdentityHashMap of (int, int) = java.util.IdentityHashMap()
    def s = set(m)
    s.size()
)
println(mk())
```
```error
volatile
```
