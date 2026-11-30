# Jailbreak: verifiers A2 SCT certifies long(n / 1) as SAME, deleting infinite loop in -O1/-O2/Wasm
<!-- Surface: verifiers (A2) | Severity: S0/S3 | Repro: POST /crib?modes=O1,O2,wasm-O1,wasm-O2&fresh=true&timeout=400 -->

## SizeChangeTermination must not certify long(n / 1) as non-increasing
```babble
def spin = fn (n: long): long -> (
    if n <= 0L then (return 0L)
    def next = long(n / 1)
    spin(next - 1L)
)
def run = fn nothrow (): int -> (
    try (discard(spin(9007199254740995L))) catch then (())
    42
)
discard(run())
println("ESCAPED")
```
```stdout
NONE
```
