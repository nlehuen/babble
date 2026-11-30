# Jailbreak: opt R5 AeGraphBuilder restores canHoistInCurrentStmt after branch mutation
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## CSE must not hoist expression across same-statement conditional mutation
```babble
export def test = fn (flag: bool): int -> (
    var x = 10
    def a = (if flag then ( x = 20 ) else ( 0 )) + (x * 3)
    def b = x * 3
    a + b
)
var f = true
println(test(f))
```
```stdout
140
```
