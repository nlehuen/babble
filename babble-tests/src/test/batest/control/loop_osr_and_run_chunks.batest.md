# Loop OSR stack normalization, top-level run$N chunking, and immutable def folding

References: `BIP064` (`HirTryNormalize`, `RunChunkEmitter`, `HirConstFolder`, `JvmOpEmitter`).

```babble
;; babble preamble
def Phase = enum (def INIT; def RUN; def DONE)
def Pair = record (a: int, b: int) ()

def TOP_BYTE: byte = byte(7)
def TOP_SHORT: short = short(300)
def TOP_INT: int = 1000
def TOP_LONG: long = 5000000000L
def TOP_FLOAT: float = 1.5f
def TOP_DOUBLE: double = 2.25
def TOP_BOOL: bool = true
def TOP_CHAR: char = 'Z'
def TOP_STR: string = "hdr"
def TOP_ALIAS: long = TOP_LONG
```

```skip
interpreter-lean: unsupported: float literal
```

## While and for loops nested inside call args, binary ops, and record constructors

```babble
var log = ""
def step = fn io (t: string, v: int): int -> (log += t; v)
def p = Pair(
    step("L", 10) + (var i = 0; var s = 0; while i < 4 then (i += 1; if i == 2 then (continue); s += i); s),
    step("R", 5) + (var a = 0; for k in 1..3 then (if k == 3 then (break); a += k); a)
)
assert(p.a == 18 and p.b == 8 and log == "LR")
```

## Loops nested inside compound assignments, short-circuit logic, and array ops

```babble
def arr: mut array of int = (array of int)(3)
arr.set(
    (var idx = 0; while idx < 1 then (idx += 1); idx),
    (var v = 1; for _ in 1..3 then (v *= 2); v)
)
var total = 2
total += (var j = 0; var s = 0; while j < 3 then (s += arr.get(1); j += 1); s)
def ok = (total == 26) and ((var c = 0; while c < 2 then (c += 1); c) == 2)
assert(ok and arr.get(1) == 8)
```

## Same-module top-level immutable def constant folding and local shadowing

```babble
def readFolded = fn (shadowed: int): string -> (
    def TOP_INT = shadowed
    if TOP_BOOL then (
        TOP_STR + ":" + string(TOP_BYTE + TOP_SHORT + TOP_INT) + ":" + string(TOP_ALIAS) + ":" + string(TOP_CHAR)
    ) else ("no")
)
def floats = fn (): double -> (double(TOP_FLOAT) + TOP_DOUBLE)
assert(readFolded(9) == "hdr:316:5000000000:Z" and floats() == 3.75)
```

## Enum equality and inequality with nullable enum values

```babble
def eqPhase = fn (a: Phase, b: Phase): bool -> (a == b and not (a != b))
def eqNullable = fn (a: Phase?, b: Phase): bool -> (a == b and a != null)
assert(eqPhase(Phase.RUN, Phase.RUN) and not eqPhase(Phase.INIT, Phase.DONE))
assert(eqNullable(Phase.DONE, Phase.DONE) and not eqNullable(null, Phase.DONE))
```

## Loops nested inside unary, if-condition, return, local assign, and field assign

```babble
def B = class (var v: int) ()
def g = fn (n: int): int -> (
    def b = B(0)
    var x = -(var i = 0; while i < n then (i += 1); i)
    if (var c = 0; while c < 1 then (c += 1); c == 1) then (
        x = (var j = 0; while j < 2 then (j += 1); j * 5)
        b.v = (var k = 0; for m in 1..n then (k += m); k)
    )
    return b.v + x + (var r = 1; while r < 3 then (r += 1); r)
)
assert(g(3) == 19)
```

## Loops nested inside field init, dynamic object assign, static call, and match

```babble
def C = class () (
    def x: int = (var i = 0; while i < 3 then (i += 1); i)
) static (
    def add = fn (a: int, b: int): int -> (a + b)
)
def o = object (var v: int = 0)
o.v = (var j = 0; while j < 2 then (j += 1); j)
def m = match (var k = 0; while k < 2 then (k += 1); k) case 2 then (5) else (0)
assert(C.add(C().x, (var z = 0; while z < 4 then (z += 1); z)) + o.v + m == 14)
```

## Top-level run$N chunk splitting and cross-chunk spilled variable handoff

```babble
;; babble large="intentionally exceeds 500 non-foldable top-level HIR nodes inside a multi-arg call to exercise RunChunkEmitter 3-chunk run$0/run$1/run$2 splitting, singleChunkVars, and sharedVars across all 8 primitive kinds + reference"
def Err = record (v: int) ()
def idInt = fn io (x: int): int -> (x)
assert(idInt(2) + (var q = 0; while q < 1 then (q += 1); q) == 3)
def checkJoined = fn (
    b: byte, s: short, i: int, l: long, f: float, d: double, ok: bool, ch: char, st: string, acc: int
): bool -> (
    def res = st + ":" + string(b + s + i + acc) + ":" + string(l) + ":" + string(d + double(f)) + ":" + string(ok) + ":" + string(ch)
    assert(res == "ok:759:5:3.0:true:A")
)
checkJoined(
    byte(idInt(2)),
    short(idInt(3)),
    idInt(4),
    long(idInt(5)),
    float(idInt(1)),
    double(idInt(2)),
    idInt(1) == 1,
    char(idInt(65)),
    "ok",
    (
        var acc = 0
        for k in 1..2 then (
            try (if idInt(k) == 9 then (throw Err(1))) catch e: Err then (acc += e.v)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
            acc += idInt(1) + idInt(2) + idInt(3) + idInt(4) + idInt(5)
        )
        acc
    )
)
```

## Flattened top-level block defs captured by closures, classes, and static blocks in a later run$N chunk

```babble
;; babble large="intentionally exceeds 500 non-foldable top-level HIR nodes so the def of y lands in run$0 while the closure, class, record, and static-block captures of y land in run$1, which must receive y through the shared handoff"
def opaq = fn io (x: int): int -> (x)
var acc = 0
(
    def y = opaq(7)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    acc += opaq(1) + opaq(2) + opaq(3) + opaq(4) + opaq(5) + opaq(6) + opaq(7) + opaq(8)
    def f = fn (): int -> (y + 1)
    def K = class () (def get = fn (): int -> (y + 2))
    def R = record (a: int) (def g = fn volatile (): int -> (this.a + y))
    def S = class () () static (def z = y + 4)
    def I = interface () static (def w = y + 5)
    assert(f() == 8 and K().get() == 9 and R(1).g() == 8 and S.z == 11 and I.w == 12)
)
assert(acc == 1080)
```
