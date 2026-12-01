# Jailbreak: effects E1 ExceptionTyper.mayBeJavaError returns false for TypeVar and Frozen Error
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Untyped catch must not certify throwing TypeVar bounded by Throwable as nothrow
```babble
def rethrow = fn of (E: java.lang.Throwable) nothrow (e: E): int -> (
    try (
        throw e
    ) catch x then (
        0
    )
)
try (println(rethrow(java.lang.Error("boom"))))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```
```error
nothrow
```
