# Jailbreak: interop J1 BytecodeEffectAnalyzer skips clearParamBits on AASTORE into fresh array in List.of(3+)
<!-- Surface: interop (J1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## List.of(3+ args) must not treat stored elements as borrowed and keep unique owner alive
```babble
def Box = class (var v: int) ()
def test = fn io (): int -> (
    def u = Box(1)
    def xs = java.util.List.of(u, u, u)
    def f = freeze(u)
    xs.get(0).v = 99
    f.v
)
println(test())
```
```error
unique
```
