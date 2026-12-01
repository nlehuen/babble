# Jailbreak: opt R3 HirEGraphCodec keys static Java overloads without parameter types
<!-- Surface: opt (R3) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## E-graph Java overload symbol collision must not truncate long Math.abs to int
```babble
def test = fn (a: int, b: long): bool -> (
    ((java.lang.Math.abs(a) == 1) == (java.lang.Math.abs(b) == 1L)) == true
)
println(test(1, 4294967297L))
```
```stdout
false
```
