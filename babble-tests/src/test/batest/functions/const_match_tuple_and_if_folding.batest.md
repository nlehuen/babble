# Constant match, tuple core-method, and if-branch folding edge cases

Covers `HirConstFolder.tryFoldCoreMethodCall`, `tryFoldConstMatch`, `matchConstPattern`, `adaptIfBranch`, and `tryFoldConvert` lossless widening chains at `-O1`.

```skip
interpreter-lean: unsupported: 'match'; unsupported: 'tuple'; unsupported: char literal; unsupported: non-null assertion '!'; unsupport...
```

## Tuple literal size and get folding on pure literals

```babble
def f = fn (i: int): int -> (
    def a = tuple(10, 20).size()
    def b = tuple(10, "hi").get(0)
    def c: any = tuple(10, "hi").get(1)
    def d = tuple(10, 20).get(i)
    def s = tuple(1, 2).toString()
    a + b + d + (if s.length() > 0 and c == "hi" then (1) else (0))
)
assert(f(1) == 33)
```

## Tuple literal folding bailouts on spread, impure elements, and OOB

```babble
var ticks = 0
def bump = fn io (): int -> (ticks += 1; ticks)
def t = tuple(1, 2)
def e = tuple(...t, 3).size()
def g = tuple(bump(), 7).size() + tuple(bump(), 8).get(1)
def idx = 4 + 5
var oob = false; try (tuple(1, 2).get(idx)) catch _ then (oob = true)
assert(e == 3 and g == 10 and ticks == 2 and oob)
```

## Constant match folding with unannotated bind, else-bind, and partial pruning

```babble
def m1 = match 3 case def v: int then (v + 1)
def m2 = match 3 case 1 then (0) else def v then (v + 2)
def partial = fn (x: int, fl: bool): int -> (
    def a = match 3 case 1 then (0) case (x + 1) then (1) else (2)
    def b = match 3 case 3 if fl then (10) else (20)
    def c = match 3 case 1 then (0.5) else (1.5)
    a + b + int(c)
)
assert(m1 == 4 and m2 == 5 and partial(2, true) == 12)
```

## Constant match relational equality and ordering

```babble
def r1 = match 3 case == 3 then (1) else (0)
def r2 = match 3 case != 3 then (0) else (2)
def r3 = match 3 case <= 3 then (4) else (0)
def r4 = match 3 case > 2 then (8) else (0)
def r5 = match 3 case >= 3 then (16) else (0)
assert(r1 + r2 + r3 + r4 + r5 == 31)
```

## Constant match OR-patterns with unknown alternatives

```babble
def mOr = fn (x: int): int -> (
    def r6 = match 3 case (x) | 3 then (32) else (0)
    def r7 = match 3 case (x) | 1 then (64) else (0)
    r6 + r7
)
assert(mOr(3) == 96 and mOr(9) == 32)
```

## Constant match relational with unknown RHS and string/char comparisons

```babble
def relUnk = fn (x: int): int -> (
    def a = match 3 case == (x) then (1) else (0)
    def b = match 3 case < (x) then (2) else (0)
    def c = match "m" case < "z" then (4) else (0)
    def d = match "m" case >= "a" then (8) else (0)
    def e = match 'm' case <= 'z' then (16) else (0)
    a + b + c + d + e
)
assert(relUnk(5) == 30 and relUnk(3) == 29)
```

## Constant if-branch pruning across widening, nullable, and boxed joins

```babble
def f = fn (y: int): double -> (
    def a: double = if true then (1) else (2.5)
    def b: double = if false then (1) else (2.5)
    def c: double = if true then (y) else (2.5)
    def d: int? = if true then (7)
    def e: int? = if false then (7)
    def g: any = if true then (5) else ("s")
    a + b + c + d! + (if e == null then (1) else (0)) + (g as int)
)
assert(f(3) == 19.5)
```

## Lossless primitive convert chains and foldable string methods

```babble
def chain = fn (x: byte): double -> (double(int(short(x))) + double(long(int(x))))
def s1 = "abc".toUpperCase()
def s2 = "  hi  ".trim()
def s3 = "abc".toLowerCase()
assert(chain(byte(2)) == 4.0 and s1 == "ABC" and s2 == "hi" and s3 == "abc")
assert("abc".length() == 3 and not "abc".isEmpty())
```
