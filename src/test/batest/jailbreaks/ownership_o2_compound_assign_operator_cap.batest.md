# Jailbreak: ownership O2 compound assignment checks rhs cap and operator method drops return cap

<!-- Surface: ownership (O2) | Severity: S2 (compound assign bypasses operator return cap; operator + drops mut unique return) | Repro: POST /crib?modes=all&fresh=true -->

`OperatorAndLoopEffectAnalyzer.checkCompoundAssignEffects` returns only a `ValueRef` without
recording the operator method's return capability. `CoreEffectAnalyzer.evalVarAssign` and
`evalMemberAssign` then check `capOf(assign.rhs())` (`1` = `CONST_SHARED`) instead of the operator's
return capability, letting `cur += 1` overwrite a `shared Box` with a `mut shared Box`. Similarly,
binary operator `+` misses `setCap` on its return value, degrading a `: mut unique Box` result to
`const borrowed`.

## Compound assignment must check operator return capability instead of rhs

```babble
def Box = class (var v: int) (
    def plus = fn io (n: int): mut shared Box -> (sharedMutable)
)
def sharedMutable: mut shared Box = Box(1)
def f = fn io (): shared Box -> (
    var cur: shared Box = freeze(Box(0))
    cur += 1
    cur
)
def leaked = f()
sharedMutable.v = 99
assert(leaked.v == 1)
```

```error
# error regex
.*Cannot transfer mut shared to const shared.*
```

## Binary operator method must preserve mut unique return capability

```babble
def Box = class (var v: int) (
    def plus = fn (d: int): mut unique Box -> (Box(this.v + d))
)
def f = fn (): shared Box -> (
    def a = Box(1)
    def b = a + 2
    freeze(move(b))
)
assert(f().v == 3)
```
