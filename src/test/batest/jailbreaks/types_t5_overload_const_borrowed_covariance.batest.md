# Jailbreak: types T5 OverloadCallResolver rejects const borrowed covariance for non-immutable return

<!-- Surface: types (T5) | Severity: S2 (divergent borrowReadOnly gates reject valid overloaded calls) | Repro: POST /crib?modes=all&fresh=true -->

Eight separate `borrowReadOnly` / `frozenBorrowSafe` gates across `ExpressionTyper`, `CallSolver`,
`OverloadCallResolver`, and `OverloadSolver` disagree on `BIP053-D11` read-only covariance.
`OverloadCallResolver` and `OverloadSolver` still enforce the pre-`BIP053`
`uniqueResult || isDeeplyImmutable(result)` gate, rejecting `f(list of mut Box)` on an overloaded
function returning `Box` even though the identical non-overloaded function succeeds.

## Overloaded function returning Box must allow const borrowed list covariance

```babble
def Box = class (var v: int) ()
def f = overload(
    fn (xs: list of Box): Box -> (xs.get(0)),
    fn (n: int): Box -> (Box(n))
)
def xs = list of (mut Box)(Box(7))
assert(f(xs).v == 7 and f(3).v == 3)
```
