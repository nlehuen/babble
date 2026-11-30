# Jailbreak: interop J2 HashSet.toString leaks identityHashCode ordering into pure deterministic code
<!-- Surface: interop (J2) | Severity: S2 | Repro: POST /crib?modes=interpret,O0,O1,O2&fresh=true -->

## HashSet.toString over class without deterministic hashCode must require volatile
```babble
def Tag = class (def label: string) (
    def toString = fn (): string -> (this.label)
)
def det = fn (): string -> (
    def s = java.util.HashSet of Tag ()
    s.add(Tag("a")); s.add(Tag("b")); s.add(Tag("c")); s.add(Tag("d"))
    s.add(Tag("e")); s.add(Tag("f")); s.add(Tag("g")); s.add(Tag("h"))
    s.toString()
)
println("eq=" + (det() == det()))
```
```error
volatile
```
