# Jailbreak: effects E1 enum runtime duplicate check and static block escape nothrow

<!-- Surface: effects (E1) | Severity: S0/S2 (nothrow escape + O1/O2/Wasm DCE deletes throw) | Repro: POST /crib?modes=all&fresh=true -->

## Local enum with runtime duplicate check must not be certified nothrow

```babble
def id = fn nothrow (x: int): int -> ( x )
def boom = fn nothrow (): int -> (
    def E = enum of int ( def A = id(1); def B = id(1) )
    E.A.value
)
try ( discard(boom()) ) catch e: java.lang.Throwable then ( println("ESCAPE:NOTHROW:" + e.getMessage()) )
```

```error
nothrow
```

## Local enum with throwing static block must not be certified nothrow

```babble
def boom = fn nothrow (): int -> (
    def E = enum ( def A ) static ( throw exception("boom") )
    E.A.ordinal
)
try ( discard(boom()) ) catch e: java.lang.Throwable then ( println("ESCAPE:NOTHROW:" + e.getMessage()) )
```

```error
nothrow
```
