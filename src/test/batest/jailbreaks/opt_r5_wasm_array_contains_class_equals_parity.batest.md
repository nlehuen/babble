# Jailbreak: opt R5 Wasm array contains invokes equals on non-value class
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## array membership on non-value class must use reference identity in Wasm as on JVM
```babble
def C = class () (
    def equals = fn (o: any?): bool -> ((1 // 0) == 0)
)
def check = fn (x: any, a: array of any): bool -> (x in a)
println(check(C(), (array of any).of(C())))
```
```stderr
Warning: equals has no effect on ==: use a value class
Warning: Division by zero: always throws java.lang.ArithmeticException
```
```stdout
false
```
