# Exception order soundness: nothing dropped, nothing speculated

References: BIP032, BIP096-D4, BIP096-D6

Each case would print something else if an optimizer dropped an exception, raised one that the program
cannot raise, or showed a partial effect of a loop that never ran.

```babble
# babble preamble
def a = fn (x: int): int -> (
    if x < 0 then (throw exception("A")) else if x == 0 then (1) else (a(x - 1) * 3 % 1001)
)
def b = fn (x: int): int -> (
    if x < 0 then (throw exception("B")) else if x == 0 then (1) else (b(x - 1) * 5 % 1001)
)
def msg = fn (k: fn (): int): string -> (
    try (string(k())) catch e: exception (e.getMessage()!)
)
```

```skip
interpreter-lean: unsupported: 'string'
```

## Absorbed and cancelled operands still throw

```babble
def f = fn (x: int): int -> (a(x) * 0 + (a(x) - a(x)))
def g = fn (x: int, y: int): int -> ((a(x) + b(y)) - (b(y) + a(x)))
println(msg(fn () -> (f(1))))
println(msg(fn () -> (f(-1))))
println(msg(fn () -> (g(1, 1))))
println(msg(fn () -> (g(-1, 1))))
println(msg(fn () -> (g(1, -1))))
```

```stdout
0
A
0
A
B
```

## A diverging operand never moves behind or before a throw

```babble
def spin = fn (x: int): int -> (
    var i = x
    while i != 0 do (i = i - 2)
    x
)
def f = fn (x: int, y: int): int -> ((spin(x) + b(y)) * (b(y) + spin(x)))
def g = fn (x: int, y: int): int -> (b(y) + spin(x) + b(y))
println(f(4, 2))
println(msg(fn () -> (f(4, -1))))
println(msg(fn () -> (g(1, -1))))
```

```stdout
841
B
B
```

## Literally keeps the leftmost exception inside try

```babble
def f = fn (x: int, y: int): int -> (literally (a(x) + b(y)))
def g = fn (x: int, y: int): int -> (literally (b(y) + a(x)))
println(msg(fn () -> (f(-1, -1) + g(-1, -1))))
println(msg(fn () -> (g(-1, -1) + f(-1, -1))))
```

```stdout
A
B
```

## Literally on the consumer loop keeps the producer first

```babble
def f = fn (n: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(a(3 - x)))
    var s = 0
    literally (for y in tmp do (s += b(2 - y)))
    s
)
println(msg(fn () -> (f(6))))
```

```stdout
A
```

## Literally on both loops keeps the producer first

```babble
def f = fn (n: int): int -> (
    literally (
        def tmp = list of int ()
        for x in 0..<n do (tmp.add(a(3 - x)))
        var s = 0
        for y in tmp do (s += b(2 - y))
        s
    )
)
println(msg(fn () -> (f(6))))
```

```stdout
A
```

## An enclosing try never sees a partial accumulator

```babble
def f = fn (n: int): int -> (
    var s = 0
    try (
        def tmp = list of int ()
        for x in 0..<n do (tmp.add(100 // (3 - x)))
        for y in tmp do (s += y)
    ) catch _ (())
    s
)
println(f(3))
println(f(5))
```

```stdout
183
0
```

## A finally block never sees a partial accumulator

```babble
def f = fn io (n: int): int -> (
    var s = 0
    try (
        def tmp = list of int ()
        for x in 0..<n do (tmp.add(100 // (3 - x)))
        for y in tmp do (s += y)
    ) finally (println(s))
    s
)
println(f(2))
println(try (f(5)) catch _ ("caught"))
```

```stdout
83
83
0
caught
```

## A caller's list never receives part of a failed producer

```babble
def f = fn (n: int, out: mut list of int): void -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(100 // (3 - x)))
    for y in tmp do (out.add(y))
)
def out = list of int ()
try (f(5, out)) catch _ (())
println(out.size())
f(2, out)
println(out.size())
```

```stdout
0
2
```

## Printing waits for a producer that may throw

```babble
def f = fn io (n: int): void -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(100 // (3 - x)))
    for y in tmp do (println(y))
)
try (f(5)) catch _ (println("caught"))
f(2)
```

```stdout
caught
33
50
```

## A consumer that returns early does not hide a later throw

```babble
def f = fn (n: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(100 // (3 - x)))
    for y in tmp do (if y > 40 then (return y))
    0
)
println(f(3))
println(try (f(5)) catch _ ("caught"))
```

```stdout
50
caught
```

## A consumer that breaks does not hide a later throw

```babble
def f = fn (n: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(100 // (3 - x)))
    var s = 0
    for y in tmp do (
        if y > 40 then (break)
        s += y
    )
    s
)
println(f(3))
println(try (f(5)) catch _ ("caught"))
```

```stdout
33
caught
```

## A filter does not skip the elements its map throws on

```babble
def scale = fn axiom pure monotone injective (x: int): double -> (
    if x == 3 then (throw exception("three")) else (x * 10.0 + 5.0)
)
def f = fn (n: int): double -> (
    var total = 0.0
    for x in 0..n do (
        def y = scale(x)
        if y > scale(4) then (total += y)
    )
    total
)
println(f(2))
println(try (f(7)) catch _ ("caught"))
```

```stdout
0.0
caught
```

## Locals and short circuits keep their steps

```babble
def f = fn (x: int, y: int): int -> (
    var seen = 0
    try (
        def p = a(x)
        seen = 1
        def q = b(y)
        seen = 2
        (p + q) * (q + p)
    ) catch _ (seen)
)
def g = fn (x: int, y: int): bool -> (100 // x > 1 and 100 // y > 1)
println(f(-1, 1), f(1, -1), f(1, 1))
println(g(100, 0))
println(try (g(0, 100)) catch _ ("caught"))
```

```stdout
0164
false
caught
```

## A consumer filter does not skip an element its guard rejects

```babble
def f = fn (n: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (
        if x == 3 then (throw exception("three"))
        tmp.add(x)
    )
    var s = 0
    for y in tmp do (if y < 3 then (s += y))
    s
)
println(f(3))
println(msg(fn () -> (f(5))))
```

```stdout
3
three
```

## A producer filter runs before its guard

```babble
def f = fn (n: int, bad: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (
        if x != 3 then (
            if x == bad then (throw exception("bad " + x))
            tmp.add(10 // (x - 3))
        )
    )
    var s = 0
    for y in tmp do (s += y)
    s
)
println(f(5, 3))
println(msg(fn () -> (f(5, 4))))
```

```stdout
-9
bad 4
```

## An enclosing try never sees what a guard interrupted

```babble
def f = fn (n: int): int -> (
    var s = 0
    try (
        def tmp = list of int ()
        for x in 0..<n do (
            if x > 3 then (throw exception("big"))
            tmp.add(x)
        )
        for y in tmp do (s += y)
    ) catch _ (())
    s
)
println(f(4))
println(f(9))
```

```stdout
6
0
```

## Printing waits for a producer that throws

```babble
def f = fn io (n: int): void -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(if x > 1 then (throw exception("big")) else (x)))
    for y in tmp do (println(y))
)
try (f(3)) catch e: exception (println(e.getMessage()!))
f(2)
```

```stdout
big
0
1
```

## A thrown record holds the accumulator of its own step

```babble
def Full = record (sum: int, at: int)
def f = fn (n: int): int -> (
    def tmp = list of int ()
    for x in 0..<n do (tmp.add(x * 3))
    var s = 0
    for y in tmp do (
        s += y
        if y > 5 then (throw Full(s, y))
    )
    s
)
println(f(2))
println(try (f(9)) catch e: Full (e.sum * 100 + e.at))
```

```stdout
3
906
```
