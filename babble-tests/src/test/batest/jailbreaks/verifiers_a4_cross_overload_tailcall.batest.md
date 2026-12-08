# Jailbreak: verifiers A4 TailCalls misclassifies cross-overload this.f() as self-tail call

<!-- Surface: verifiers (A4) | Severity: S0 (JVM ClassCastException and Wasm type error vs interpret) | Repro: POST /crib?modes=all&fresh=true -->

## Cross-overload method call in tail position dispatches to target overload

```babble
def C = class () (
    def f = overload (
        fn nothrow (x: int): int -> (if x == 0 then (0) else (this.f("ok"))),
        fn nothrow (s: string): int -> (42)
    )
)
assert(C().f(1) == 42)
```
