# Jailbreak: opt R3 HirConstFolder Or pattern drops earlier throwing alternative
<!-- Surface: opt (R3) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## const match with throwing first Or alternative must still throw
```babble
def f = fn (): int -> (
    match 1
    case (1 // 0) | 1 then (42)
    else (0)
)
println(f())
```
```stderr
Warning: Division by zero: always throws java.lang.ArithmeticException
```
```error
ArithmeticException
```
