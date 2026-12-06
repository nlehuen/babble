# Jailbreak: verifiers A3 recursion hidden in local enum init or static block bypasses SCP

<!-- Surface: verifiers (A3) | Severity: S0/S3 (O1/O2/Wasm DCE deletes infinite recursion) | Repro: POST /crib?modes=all&fresh=true -->

## Recursion inside local enum constant initializer must not be certified terminating

```babble
def loop = fn nothrow (): int -> (
    def E = enum of int (
        def A = loop()
    )
    E.A.value
)
discard(loop())
println("ESCAPED")
```

```error
Stack overflow
```

## Recursion inside local enum static block must not be certified terminating

```babble
def loop = fn nothrow (): int -> (
    def E = enum ( def A ) static ( discard(loop()) )
    E.A.ordinal
)
discard(loop())
println("ESCAPED")
```

```error
Stack overflow
```
