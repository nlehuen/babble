# Jailbreak: opt R4 HirTryNormalize omits Match pattern causing CheckClassAdapter VerifyError
<!-- Surface: opt (R4) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## try/catch inside match value pattern must pass JVM bytecode verification
```babble
export def f = fn (x: int): int -> (
    match x
    case (try ( 10 // x ) catch e then ( 0 )) then ( 1 )
    else ( 2 )
)
var z = 0
println(f(z))
```
```stdout
1
```
