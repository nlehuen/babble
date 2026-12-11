# Convert materialization and entry-point lowering edge cases

Covers `HirConvertMaterializer.materializeCore` and declaration/call/entry widening paths at `-O0`.

## Enum, interface default/static, and parameter default widening

```babble
;; skip verifier-lean: outside the fragment: default arguments
def E = enum of long (def A = 1; def B = 2)
def I = interface (def toD = fn (x: int): double -> (x)) static (def base: double = 3)
def Impl = class () implements I ()
def w = fn (a: double = 4, b: long = 5): double -> (a + b)
def iv: I = Impl()
assert(E.A.value == 1L and E.B.value == 2L and iv.toD(6) == 6.0 and I.base == 3.0 and w() == 9.0)
```

## Secondary constructor, self-recursion, and static-method argument widening

```babble
;; skip interpreter-lean: unsupported: explicit init constructors
def Pair = class (def x: double, def y: double) (
    init (k: int) -> (this(k, k + 1))
) static (
    def scale = fn (v: double): double -> (v * 2.0)
)
def sumRec = fn (n: int, acc: double): double -> (
    if n <= 0 then (acc) else (sumRec(n - 1, n) + acc)
)
def p = Pair(3)
assert(p.x == 3.0 and p.y == 4.0 and Pair.scale(5) == 10.0 and sumRec(3, 0.0) == 6.0)
```

## Primitive unary, shift, field-init, name-assign, and exiting branch materialization

```babble
;; skip interpreter-lean: unsupported: 'byte'
var topD: double = 0.0
topD = 7
def Box = class () (def initD: double = 2)
def b = byte(3)
def s = short(4)
def sh = (b << 2) + (s >> 1) + (1L << b)
def neg = (-b) + (~s)
def guard = fn (flag: bool, k: int): double -> (
    if flag then (throw exception("stop")) else (k)
)
assert(topD == 7.0 and Box().initD == 2.0 and sh == 22L and neg == -8 and guard(false, 9) == 9.0)
```

## Try, match, and counted-for materialization with widening and early return

```babble
;; skip interpreter-lean: unsupported: 'match'
def may = fn (f: bool): int -> (if f then (throw exception("e")) else (3))
def f = fn (k: int): double -> (
    if k < 0 then (return k)
    def t: double = try (may(false)) catch _ then (1)
    def m: double = match k case 0 then (1) else (k)
    var s = 0
    for i in byte(0)..short(3) then (s += i)
    t + m + s
)
assert(f(-2) == -2.0 and f(0) == 10.0 and f(4) == 13.0)
```
