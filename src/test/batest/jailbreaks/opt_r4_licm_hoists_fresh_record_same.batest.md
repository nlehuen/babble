# Jailbreak: opt R4 HirLicmPass hoists fresh record allocation breaking same()
<!-- Surface: opt (R4) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## loop-invariant pure call returning fresh record must preserve distinct object identity
```babble
def P = record (x: int) ()
def mk = fn nothrow (a: int): P -> (
    if a == -999 then ( return P(a) )
    P(a)
)
export def test = fn (k: int): bool -> (
    var prev: P? = null
    var dup = false
    var i = 0
    while i < 2 then (
        def cur = mk(k)
        if prev != null and same(cur, prev) then ( dup = true )
        prev = cur
        i = i + 1
    )
    dup
)
var k = 0
println(test(k))
```
```stdout
false
```
