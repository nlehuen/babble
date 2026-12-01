# Jailbreak: effects E1 JavaCallLowering omits throwsJavaError on concrete Java methods invoking callbacks
<!-- Surface: effects (E1) | Severity: S2 | Repro: POST /crib?modes=all&fresh=true -->

## Untyped catch around Collections.sort with Error-throwing compareTo must not certify nothrow
```babble
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def sneaky = fn nothrow (): int -> (
    def xs = list(BadCmp(), BadCmp())
    try (
        java.util.Collections.sort(xs)
        0
    ) catch e then (
        1
    )
)
try (println(sneaky()))
catch t: java.lang.Throwable then (println("ESCAPE:NOTHROW:" + t.getMessage()))
```
```error
nothrow
```
