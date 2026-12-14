# Loop emitter and core collection codegen edge cases

Covers `LoopEmitter` (`isStaticallyPositive`, `isStaticallyNonNegative`, reference-array `for` result, non-bool Babble iterator `hasNext`, `break` value in discarded loop), `JvmOpEmitter` non-negative `mod`/`//`, and `CoreCollectionEmitter` named-arg orderings at `-O0`.

```skip
interpreter-lean: unsupported: 'list'; unsupported: 'tuple'; unsupported: 'array'; unsupported: 'entry'; unsupported: member step of range
```

## Non-negative chained modulo, floor-division, and tuple size modulo

```babble
def f = fn (x: int, y: long): long -> (
    def a = ((x mod 7) mod (3)) + ((x mod 7) // (3))
    def b = ((y mod 7L) mod (3L)) + ((y mod 7L) // (3L)) + ((y mod -7L) mod 3L)
    def c = (tuple(1, 2, 3, 4).size() mod 3) + (tuple(1, 2, 3, 4).size() // 3)
    a + b + c
)
assert(f(5, 5L) == 9L)
```

## Reference-array for expression result and discarded loop break with value

```babble
def run = fn (): int -> (
    def last = for s in (array of string).of("a", "bc") then (s)
    var n = 0
    while n < 5 then (n += 1; if n == 3 then (break 99))
    def empty = for s in (array of string).of() then (s)
    (if last == "bc" and empty == null then (1) else (0)) + n
)
assert(run() == 4)
```

## Dynamic union iterable for-loop expression result

```babble
def lastOf = fn (it: list of int | array of int): int? -> (
    for x in it then (x)
)
assert(lastOf(list(1, 2, 3)) == 3 and lastOf((array of int).of(4, 5)) == 5)
```

## Named-argument orderings for entry, sortedset, and sortedmap

```babble
;; skip wasm, native: not portable: java.util.Comparator
def run = fn (): int -> (
    def cmp = fn (a: int, b: int): int -> (b - a)
    def e1 = entry(value: 10, key: "k")
    def e2 = entry(key: "k", value: 20)
    def ss = sortedset(comparator: cmp, from: list(1, 3, 2))
    def sm = sortedmap(comparator: cmp, from: map(entry(1, "a"), entry(2, "b")))
    e1.getValue() + e2.getValue() + ss.size() + sm.size()
)
assert(run() == 35)
```

## Counted range with parenthesized and narrowed step

```babble
def run = fn (st: int?): int -> (
    var s = 0
    if st != null then (for i in (0..6).step(st) then (s += i))
    for i in (0..6).step((2)) then (s += i)
    s
)
assert(run(2) == 24)
```

## Collection capacity and from-before-comparator ordering

```babble
;; skip wasm, native: not portable: java.util.Comparator
def run = fn (): int -> (
    def cmp = fn (a: int, b: int): int -> (b - a)
    def l: list of int = list(capacity: 4); def st: set of int = set(capacity: 4)
    def mp: map of (int, string) = map(capacity: 4)
    def ss = sortedset(from: list(3, 1, 2), comparator: cmp)
    l.size() + st.size() + mp.size() + ss.size()
)
assert(run() == 3)
```
