# Jailbreak: opt R5 char(0) truthiness diverges across interpret, JVM compiled, and Wasm
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## char(0) truthiness must agree across interpret, JVM, and Wasm (unboxed and boxed)
```babble
def check = fn (z: char): int -> (
    def a: any = z
    (if z then (1) else (2)) * 10 + (if a then (1) else (2))
)
println(check(char(0)))
```
```stdout
11
```
