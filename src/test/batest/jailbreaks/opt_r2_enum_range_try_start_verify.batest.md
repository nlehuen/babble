# Jailbreak: opt R2 try expression in EnumRange start bound fails JVM verification

<!-- Surface: opt (R2) | Severity: S0 (JVM CheckClassAdapter / VerifyError) | Repro: POST /crib?modes=all&fresh=true -->

## Try inside EnumRange start bound must pass bytecode verification and preserve parity

```babble
def E = enum ( def A; def B; def C )
def makeRange = fn (fail: bool): range of E -> (
    (try ( if fail then (throw exception("x")) else (E.A) ) catch e then ( E.B ))..E.C
)
println(makeRange(true))
```

```stdout
B..C
```
