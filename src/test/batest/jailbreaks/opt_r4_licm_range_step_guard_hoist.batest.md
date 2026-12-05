# Jailbreak: opt R4 HirLicmPass omits .step(x) from guard-tested vars and hoists division out of 0-trip loop

<!-- Surface: opt (R4) | Severity: S0 (ArithmeticException: / by zero at -O2 vs 0 in interpret/-O0/-O1, parityDiff) | Repro: POST /crib?modes=all&fresh=true -->

At `-O2`, `HirSccpBounds.evalRangeMethod` narrows `x >= 1` after `(1..10).step(x)` and tags `20 // x`
with `Narrow(BOUNDS)` (`PURE_NOTHROW`). `HirLicmPass.collectGuardTestedVarsInTree` (`lines 931–1031`)
omits `.step(x)` from `localBoundsGuardVars`, so LICM speculatively hoists `20 // x` above a 0-trip
loop and crashes with `/ by zero` at `-O2`.

## Division guarded by range .step(x) inside a 0-trip loop must not hoist above the loop

```babble
def run = fn (n: int, x: int): int -> (
    if n < 0 then (return run(0, x))
    var i = 0; var s = 0
    while i < n then (
        def r = (1..10).step(x)
        s += (20 // x) + r.start()
        i += 1
    )
    s
)
assert(run(0, 0) == 0)
```
