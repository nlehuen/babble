# Jailbreak: opt R2 HirArrayIdiomPass drops while return value in tail position

<!-- Surface: opt (R2) | Severity: S0 (O2 and wasm-O2 wrong-code parity failure) | Repro: POST /crib?modes=all&fresh=true -->

## Tail-position while fill preserves its return value at -O2

```babble
def fillAndRet = fn (arr: mut array of int, n: int): int? -> (
    var i = 0
    while i < n then (
        arr.set(i, 7)
        i += 1
    )
)
def a = array of int (3)
assert(fillAndRet(a, 3) == 3)
```
