# Jailbreak: opt R5 Interpreter proxy wraps java.lang.Error so untyped catch swallows it
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Untyped catch must not swallow java.lang.Error thrown through Java Comparable proxy in interpret
```babble
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def run = fn (): string -> (
    def xs = list(BadCmp(), BadCmp())
    try (
        java.util.Collections.sort(xs)
        "OK"
    ) catch e then (
        "CAUGHT_UNTYPED"
    )
)
try (println(run()))
catch t: java.lang.Throwable then (println("UNCAUGHT_ERROR:" + t.getMessage()))
```
```stdout
UNCAUGHT_ERROR:boom
```
