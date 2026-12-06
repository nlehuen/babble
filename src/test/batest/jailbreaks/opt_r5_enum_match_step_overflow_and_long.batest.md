# Jailbreak: opt R5 enum match range step overflow crashes compiler and long step diverges

<!-- Surface: opt (R5) | Severity: S0 (compiler INTERNAL_CRASH + JVM ClassCastException / Interp / by zero) | Repro: POST /crib?modes=all&fresh=true -->

## Max-int step in enum range pattern must not overflow and crash compiler

```babble
def D = enum ( def A; def B; def C )
def f = fn (d: D): int -> (
    match d
    case (D.B..D.C).step(2147483647) then ( 1 )
    else ( 2 )
)
println(f(D.B))
```

```stdout
1
```

## Long step in enum range pattern must be rejected or handled consistently across modes

```babble
def D = enum ( def A; def B; def C )
def f = fn (d: D): int -> (
    match d
    case (D.A..D.C).step(-4294967295L) then ( 1 )
    else ( 2 )
)
println(f(D.B))
```

```error
step
```

## 2^32 long step in enum range pattern must not divide by zero or ClassCastException

```babble
def D = enum ( def A; def B; def C )
def f = fn (d: D): int -> (
    match d
    case (D.A..D.B).step(4294967296L) then ( 1 )
    else ( 2 )
)
println(f(D.C))
println(f(D.B))
```

```error
step
```
