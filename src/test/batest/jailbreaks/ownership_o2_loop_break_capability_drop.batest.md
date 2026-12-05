# Jailbreak: ownership O2 while and for break values drop capability to const shared

<!-- Surface: ownership (O2) | Severity: S2 (mut shared or borrowed laundered into const shared via loop break) | Repro: POST /crib?modes=all&fresh=true -->

`CoreEffectAnalyzer.eval` (`TypedExpr.Break`) records `brk.value()` in `flow.loopBreakRefs` but
never propagates its capability. In `CoreEffectAnalyzer.evalWhile` and
`OperatorAndLoopEffectAnalyzer.evalFor`, when the loop body falls through with `null` or a deeply
immutable value, `bodyCap[0]` stays `null` and defaults to `Capability.CONST_SHARED`, laundering
`mut shared` or `borrowed` break values into `const shared` (`shared`).

## While loop break must not launder mut shared into shared

```babble
def Box = class (var x: int) ()
def f = fn (b: mut shared Box, flag: bool): shared Box? -> (
    def res: shared Box? = while true then (
        if flag then (break b)
        null
    )
    res
)
def m = Box(1)
def leaked = f(m, true)
m.x = 99
assert((leaked as Box).x == 1)
```

```error
# error regex
.*Cannot transfer mut shared to const shared.*
```

## For loop break must not launder mut shared into shared

```babble
def Box = class (var x: int) ()
def f = fn (b: mut shared Box, flag: bool): shared Box? -> (
    def res: shared Box? = for i in 0..2 then (
        if flag then (break b)
        null
    )
    res
)
def m = Box(1)
def leaked = f(m, true)
m.x = 99
assert((leaked as Box).x == 1)
```

```error
# error regex
.*Cannot transfer mut shared to const shared.*
```
