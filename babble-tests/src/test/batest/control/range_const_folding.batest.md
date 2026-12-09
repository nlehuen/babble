# Range method constant folding and stepped contains deforestation

Covers `HirConstFolder.tryFoldRangeCall` across `start`, `end`, `inclusive`, `isEmpty`, `reversed`, `step`, and `contains` for `int`, `long`, `char`, and `double` ranges at `-O1`.

```skip
interpreter-lean: unsupported: char literal; unsupported: member step of range; unsupported: member isEmpty of range; unsupported: memb...
```

```babble
;; babble preamble
def ri = fn (a: int, b: int) -> (a..b)
def rxi = fn (a: int, b: int) -> (a..<b)
def rl = fn (a: long, b: long) -> (a..b)
def rxl = fn (a: long, b: long) -> (a..<b)
def rc = fn (a: char, b: char) -> (a..b)
def rxc = fn (a: char, b: char) -> (a..<b)
```

## Range start, end, inclusive, and isEmpty folding across scalar kinds

```babble
def f = fn (k: int): int -> (
    def a = (1..5).start() + (1..5).end() + (if (1..<5).inclusive() then (0) else (1))
    def b = int((2L..6L).start() + (2L..6L).end())
    def c = (if ('a'..'z').start() == 'a' and ('a'..'z').end() == 'z' then (1) else (0))
    def d = (if (1.0..3.0).start() == 1.0 and (1.0..3.0).end() == 3.0 then (1) else (0))
    a + b + c + d + k
)
assert(f(1) == 18)
```

## Range isEmpty folding for inclusive, exclusive, and dynamic bounds

```babble
def f = fn (x: int): bool -> (
    def a = ri(5, 1).isEmpty() and not (1..5).isEmpty() and rxi(1, 1).isEmpty() and not (1..<2).isEmpty()
    def b = rl(5L, 1L).isEmpty() and not (1L..5L).isEmpty() and rxl(1L, 1L).isEmpty() and not (1L..<2L).isEmpty()
    a and b and not (x..5).isEmpty() and not (1..x).isEmpty()
)
assert(f(3))
```

## Char and double range isEmpty folding for inclusive and exclusive bounds

```babble
def ok1 = rc('z', 'a').isEmpty() and not ('a'..'z').isEmpty() and rxc('a', 'a').isEmpty() and not ('a'..<'b').isEmpty()
def ok2 = (5.0..1.0).isEmpty() and not (1.0..5.0).isEmpty() and (1.0..<1.0).isEmpty() and not (1.0..<2.0).isEmpty()
assert(ok1 and ok2)
```

## Stepped and reversed range contains deforestation on int and long

```babble
def f = fn (x: int, y: long): int -> (
    def a = if (1..9).reversed().step(2).contains(x) then (1) else (0)
    def b = if (0..<10).step(3).contains(x) then (2) else (0)
    def d = if (0L..10L).step(2L).contains(y) then (4) else (0)
    def e = if (0L..<10L).reversed().step(2L).contains(y) then (8) else (0)
    a + b + d + e
)
assert(f(3, 4L) == 15 and f(2, 5L) == 0)
```

## Reversed char range contains and stepped range bailouts

```babble
def f = fn (x: int, y: long, c: char): int -> (
    def g = if ('a'..'f').reversed().contains(c) and ('a'..'z').step(2).contains(c) then (1) else (0)
    def b = if (x..9).step(2).contains(x) and (1..x).step(2).contains(1) then (2) else (0)
    def d = if not ri(5, 1).step(2).contains(x) and (-2000000000..2000000000).step(2).contains(0) then (4) else (0)
    g + b + d
)
assert(f(3, 4L, 'c') == 7)
```

## Long stepped range contains bailouts on negative and dynamic bounds

```babble
def f = fn (y: long): bool -> (
    def a = (-10L..10L).step(2L).contains(y) and not rl(10L, 1L).step(2L).contains(y)
    def b = (y..10L).step(2L).contains(y) and (0L..y).step(2L).contains(0L)
    a and b
)
assert(f(4L))
```

## Range contains folding bailouts on dynamic, zero, and double step

```babble
def f = fn (x: int, s: int): int -> (
    def a = if (1..10).step(s).contains(x) and (1..10).step(2).step(2).contains(x) then (1) else (0)
    var bad = false; try ((1..5).step(0).contains(1)) catch _ then (bad = true)
    a + (if bad then (2) else (0))
)
assert(f(5, 2) == 3)
```

## Range folding bailouts on impure bounds, non-leaf bounds, and string range

```babble
var n = 0
def bump = fn io (): int -> (n += 1; n)
def f = fn io (x: int): int -> (
    def b = if ("a".."z").contains("m") and not ((x + 1)..10).contains(x) and (1..(x + 5)).contains(x) then (2) else (0)
    b + (bump()..10).start()
)
assert(f(5) == 3)
```
