# Jailbreak: opt R5 HirPipelineLifter hoists volatile top-level var read in -O2 and wasm-O2
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## Pipeline lifter must not hoist volatile function reading mutated top-level var
```babble
var limit = 10
def getLimit = fn volatile nothrow (): int -> (
    var x = limit
    if x > 1000 then (x += 1)
    if x > 2000 then (x += 1)
    if x > 3000 then (x += 1)
    if x > 4000 then (x += 1)
    if x > 5000 then (x += 1)
    if x > 6000 then (x += 1)
    if x > 7000 then (x += 1)
    if x > 8000 then (x += 1)
    x
)
def run = fn io (): int -> (
    var sum = 0
    for i in 0..<20 then (
        if i < getLimit() then (
            sum += i
            if i == 2 then (limit = 1)
        )
    )
    sum
)
println(run())
```
```stdout
3
```
