# Jailbreak: opt R5 MatchEmitter emits FLOAD/DLOAD + I2L on stepped float/double range pattern

<!-- Surface: opt (R5) | Severity: S0 (JVM bytecode compilation crash vs true in interpret and wasm-js, INTERNAL_CRASH) | Repro: POST /crib?modes=all&fresh=true -->

`MatchTyper` (`lines 505–528`) checks `isDiscreteRangeElement(nonNullRem)` only on the scrutinee
and then promotes `elemKind` across `(nonNullRem, lo, hi)`. Matching `x: int` against
`(1.0..10.0).step(2)` passes typechecking with `cmpKind = DOUBLE` and `stepKind = INT`, causing
`MatchEmitter` (`lines 803–805`) to emit `DLOAD` followed by `I2L` and crash ASM frame computation
in JVM `-O0`/`-O1`/`-O2`, while `WasmMatchEmitter` silently drops `.step(2)`.

## Stepped floating-point range pattern against int scrutinee must be rejected as non-discrete

```babble
def checkFloatStep = fn (x: int): bool -> (
    match x
        case (1.0..10.0).step(2) then (true)
        else (false)
)
assert(checkFloatStep(2))
```

```error
# error regex
.*Cannot step non-discrete range pattern.*
```
