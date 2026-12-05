# Jailbreak: ownership O3 evalIf restores savedNarrowCaps in finally before taking afterThen snapshot

<!-- Surface: ownership (O3) | Severity: S2 (reassigned mut shared variable restored to mut unique and frozen) | Repro: POST /crib?modes=all&fresh=true -->

For erased/covariant `is` tests (`xs is array of Box`), `CoreEffectAnalyzer.evalIf` writes
`CONST_BORROWED` into `flow.bindingCaps` and restores `savedNarrowCaps` in `finally` before
snapshotting `afterThen = flow.snapshot()`. Reassigning `xs = g()` (returning `mut shared`) inside
the `then` branch is clobbered back to `MUT_UNIQUE`, letting `freeze(move(xs))` succeed on a
`mut shared` array.

## Reassigning a narrowed var to mut shared inside if-then must prevent freeze

```babble
def Box = class (var item: int) ()
def g = fn (): mut shared array of any -> (
    def a = (array of any).of(Box(2))
    def b = a; discard(b); a
)
def f = fn (): int -> (
    var xs = (array of any).of(Box(1))
    if xs is array of Box then (xs = g())
    def frozen = freeze(move(xs))
    frozen.size()
)
assert(f() == 1)
```

```error
# error regex
.*Cannot freeze mut shared value.*
```
