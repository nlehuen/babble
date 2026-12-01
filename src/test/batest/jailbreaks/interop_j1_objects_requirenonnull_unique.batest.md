# Jailbreak: interop J1 Objects.requireNonNull borrowParam + evaluateProjection fails to demote unique owner
<!-- Surface: interop (J1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Objects.requireNonNull must not duplicate a unique value and allow mutation after freeze
```babble
def Box = class (var v: int) ()
def test = fn io (): int -> (
    def u = Box(1)
    def alias = java.util.Objects.requireNonNull(u)!
    def f = freeze(u)
    alias.v = 99
    f.v
)
println(test())
```
```error
unique
```
