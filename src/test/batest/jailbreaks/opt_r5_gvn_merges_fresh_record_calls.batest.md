# Jailbreak: opt R5 -O2 value numbering merges two calls that each return a fresh record
<!-- Surface: opt (R5) | Severity: S0 (parity divergence) | Repro: POST /crib?modes=all&fresh=true | Observed: interpret/-O0/-O1/wasm-O1 print false, -O2 and wasm-O2 print true -->

Records compare by value but have identity (`same(Point(1, 2), Point(1, 2))` is `false`, and -O2 keeps two direct constructions apart). A pure function that returns a new record is still an allocation: `-O2` numbers `mk(1)` and `mk(1)` as one value and reuses the first result, so `same` sees one object.

## Two calls of a pure function returning a fresh record are distinct objects

```babble
def P = record (x: int) ()
def mk = fn (a: int): P -> (P(a))
println(same(mk(1), mk(1)))
```

```stdout
false
```

## Two calls of a pure function returning a fresh frozen list are distinct objects

```babble
def mk = fn (): frozen list of int -> (freeze(list(1)))
println(same(mk(), mk()))
```

```stdout
false
```

## A loop-carried fresh record is never the previous iteration's

```babble
def P = record (x: int) ()
def mk = fn (a: int): P -> (P(a))
var prev = mk(0)
var cnt = 0
for i in 0..<3 then (
    def cur = mk(0)
    if same(cur, prev) then (cnt += 1)
    prev = cur
)
println(cnt)
```

```stdout
0
```
