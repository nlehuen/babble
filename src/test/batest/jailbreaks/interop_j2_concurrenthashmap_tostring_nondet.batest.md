# Jailbreak: interop J2 JavaEffectResolver.unorderedHashKeyType omits ConcurrentHashMap
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## ConcurrentHashMap.toString over identity-hashed keys must require volatile
```babble
def Tag = class (def label: string) (
    def toString = fn (): string -> (this.label)
)
def detChm = fn (): string -> (
    def m = java.util.concurrent.ConcurrentHashMap of (Tag, int) ()
    m.put(Tag("a"), 1)
    m.put(Tag("b"), 2)
    m.toString()
)
println(detChm())
```
```error
deterministic
```
