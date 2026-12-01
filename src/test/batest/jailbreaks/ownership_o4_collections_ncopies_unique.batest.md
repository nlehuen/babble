# Jailbreak: ownership O4 Collections.nCopies treated as Fresh unique duplicates single element across disjoint index paths
<!-- Surface: ownership (O4) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Collections.nCopies must not duplicate unique element across disjoint index paths
```babble
def Box = class (var v: int) ()
def swap = fn (mut a: Box, mut b: Box): bool -> (a.v = 10; b.v = 20; same(a, b))
def exploit = fn io (): bool -> (
    def xs = java.util.Collections.nCopies(2, Box(1))
    swap(xs.get(0), xs.get(1))
)
println(exploit())
```
```error
Exclusivity
```
