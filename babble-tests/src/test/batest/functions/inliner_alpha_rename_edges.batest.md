# Inliner alpha-renaming and single-use substitution edge cases

Covers `InlineSubstHelper.alphaRename`, `checkArgVarsSafe`, and `isSafeSingleUsePureArg` across inlined helpers with local variables, loops, try/catch, match bindings, class field reads/writes, and captured arguments.

## Inlined helpers with while and for loops

```babble
def sumLoop = fn (n: int): int -> (var s = 0; var i = 0; while i < n then (s += i; i += 1); s)
def sumFor = fn (n: int): int -> (var s = 0; for x in 1..n then (s += x); s)
assert(sumLoop(4) == 6 and sumFor(4) == 10)
```

## Inlined helpers with try/catch and match bindings

```babble
;; skip interpreter-lean: unsupported: 'match'
def safeDiv = fn (a: int, b: int): int -> (try (a // b) catch _ then (-1))
def matchBind = fn (x: int): int -> (match x case def v: int then (v * 2))
assert(safeDiv(6, 2) == 3 and safeDiv(6, 0) == -1 and matchBind(5) == 10)
```

## Inlined methods reading and writing class fields via this

```babble
def Acc = class (var total: int, def step: int) (
    def bump = fn mut (k: int): int -> (def v = this.total + k * this.step; this.total = v; v)
    def readWith = fn (x: int): int -> (def u = this.step + x; u + this.total)
)
def a = Acc(1, 3)
def r1 = a.bump(2)
def r2 = a.readWith(4)
assert(r1 == 7 and r2 == 14)
```

## Single-use substitution safety with captured, mutated, and impure args

```babble
def useOnce = fn (a: int, b: int): int -> (a + b)
def run = fn volatile (x: int): int -> (
    def cap = x
    def readCap = fn volatile (): int -> (cap)
    var m = x
    def r1 = useOnce(cap + 1, readCap())
    def r2 = useOnce(m + 1, (m = 10; m))
    r1 + r2
)
assert(run(3) == 21)
```

## Inlined helper with block, array, and record projection

```babble
;; skip interpreter-lean: unsupported: 'array'
def Pair = record (a: int, b: int) ()
def pack = fn (x: int, y: int): int -> (
    def p = Pair(x, y)
    def arr = (array of int).of(p.a, p.b)
    arr.get(0) + arr.get(1)
)
def p1 = pack(3, 4)
def p2 = pack(5, 6)
assert(p1 == 7 and p2 == 11)
```
