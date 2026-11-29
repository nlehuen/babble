# Jailbreak: opt R5 stale range symbolicArrVarId after array reassignment
<!-- Surface: opt (R5) | Severity: S0 | Repro: POST /crib?modes=all&fresh=true -->

## reassigned array must invalidate saved range symbolic array length
```babble
export def staleRangeArr = fn (n: int, i: int): int -> (
    var a = (array of int)(n)
    def r = 0..<a.size()
    a = (array of int)(1)
    if r.contains(i) then (
        def _ = a.get(i)
        1
    ) else (0)
)
try (println("RES:" + staleRangeArr(5, 3)))
catch e: java.lang.Exception then (println("CAUGHT"))
```
```stdout
CAUGHT
```
