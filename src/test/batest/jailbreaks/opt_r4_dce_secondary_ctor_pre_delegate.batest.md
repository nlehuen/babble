# Jailbreak: opt R4 HirDcePass deletes live local Defs in secondary constructor preDelegateBody

<!-- Surface: opt (R4) | Severity: S0 (wrong result 6 in -O1/-O2 vs 10 in interpret/-O0, parityDiff) | Repro: POST /crib?modes=all&fresh=true -->

`HirDcePass.run` (`lines 96–114`) calls `dceBody` on `ctor.preDelegateBody()` in isolation,
computing `usedVars` without including reads in `ctor.delegateArgs()` (`this(...)`) or
`ctor.body()`. Non-last pure `Def`s in `preDelegateBody()` referenced only in `this(...)` are
silently deleted at `-O1` and `-O2`, producing wrong output (`6` instead of `10`).

## Secondary constructor pre-delegate Def used in this(...) must not be deleted by DCE

```babble
def Foo = class (def val: int) (
    init(a: int, b: int) -> (
        def x = a + 1
        def y = b + 2
        this(x + y)
    )
)
assert(Foo(3, 4).val == 10)
```
