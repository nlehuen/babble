# Jailbreak: opt R5 HirSccpPass evalArrayOp proves inBounds against post-arg flow
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## array get bounds check must not use post-argument reassigned array length
```babble
export def test = fn (flag: bool): int -> (
    var a = (array of int).of(10, 20)
    def big = (array of int).of(1, 2, 3, 4, 5)
    if flag then ( a.get((a = big; 3)) ) else ( 0 )
)
var f = true
println(test(f))
```
```error
Index 3 out of bounds for length 2
```
