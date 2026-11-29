# Jailbreak: opt R5 AeGraphBuilder hoists CSE before same-statement VarAssign
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## CSE must not hoist expression before same-statement mutation of variable it reads
```babble
export def test = fn (y: int): int -> (
    var x = 1
    def a = (x = y + 1; 0) + (x * 3) + (x * 3)
    a
)
println(test(10))
```
```stdout
66
```
