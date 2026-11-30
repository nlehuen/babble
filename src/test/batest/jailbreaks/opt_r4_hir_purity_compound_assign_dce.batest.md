# Jailbreak: opt R4 HirPurity.isPureStmtWithLocals ignores compound-assign //=
<!-- Surface: opt (R4) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## try-catch around compound division assignment //= must not be stripped by HirDcePass
```babble
export def f = fn (d: int): int -> (
    try (
        var x = 10
        x //= d
        1
    ) catch e then ( 99 )
)
var z = 0
println(f(z))
```
```stdout
99
```

## dead local block with throwing //= must not be eliminated by HirDcePass
```babble
export def f = fn (d: int): int -> (
    def ignored = (
        var x = 10
        x //= d
        1
    )
    42
)
var z = 0
println(f(z))
```
```error
/ by zero
```
