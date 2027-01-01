# Loops over views of arrays and slices, in functions that are called more than once

Each function runs twice, so that `-O1` keeps it and the code that replaces its views is what runs.

References: `BIP108-D6`, `BIP108-D7`, `BIP108-D12`, `NdSeqSroaHelper`.

```babble
# babble preamble
def grid = fn (): mut unique array of (int, 3, 4) -> (
    array of int (3, 4, fn (r: int, c: int): int -> (r * 10 + c))
)
def fails = fn io (f: fn io (): any?): bool -> (try (discard(f()); false) catch (true))
```

```skip
interpreter-lean: unsupported: 'array'; unsupported: function with array
```

## A loop reads rows of an array, a slice, and a strided slice

```babble
def sum = fn (a: slice of (int, dyn, dyn)): int -> (
    var t = 0
    for i in 0..<a.dim(0) do (
        def row = a.slice(i, _)
        for j in 0..<row.size() do (t += row.at(j))
    )
    t
)
def g = grid()
assert(sum(g.asSlice()) == 138)
assert(sum(g.slice(1..<3, 2..<4)) == 70)
assert(sum(g.slice((0..<3).step(2), (0..<4).step(3))) == 46)
assert(sum(g.transpose()) == 138)
```

## A loop over one axis takes an array, a slice, and a strided slice

```babble
def weigh = fn (s: slice of (long, dyn)): long -> (
    var t = 0L
    for i in 0..<s.size() - 1 do (
        def pair = s.slice(i..<i + 2)
        t = t * 10L + pair.at(0) + pair.at(1)
    )
    t
)
def a = array of long (4, fn (i: int): long -> (long(i)))
assert(weigh(a.asSlice()) == 135L)
assert(weigh(a.slice(1..<4)) == 35L)
assert(weigh(a.slice((0..<4).step(2))) == 2L)
```

## Strided and inclusive ranges give the same elements as indices

```babble
def pick = fn (a: array of (int, dyn, dyn), lo: int, hi: int): int -> (
    def odd = a.slice((lo..hi).step(2), 1..hi)
    var t = 0
    for i in 0..<odd.dim(0) do (for j in 0..<odd.dim(1) do (t = t * 100 + odd.at(i, j)))
    t
)
def g = grid()
assert(pick(g, 0, 2) == 1022122 and pick(g, 1, 2) == 1112)
assert(fails(fn io () -> (pick(g, 0, 3))))
assert(fails(fn io () -> (pick(g, -1, 2))))
```

## sliceAxis keeps the other axis whole

```babble
def ends = fn (a: array of (int, dyn, dyn), k: int): int -> (
    def part = a.sliceAxis(-1, (0..<a.dim(1)).step(k))
    var t = 0
    for i in 0..<part.dim(0) do (t = t * 100 + part.at(i, part.dim(1) - 1))
    t
)
def g = array of int (2, 4, fn (r: int, c: int): int -> (r * 10 + c + 1))
assert(ends(g, 1) == 414 and ends(g, 3) == 414 and ends(g, 2) == 313)
```

## Writes through select and transposeMut reach the array

```babble
def paint = fn (a: mut array of (int, dyn, dyn), c: int): void -> (
    def col = a.selectMut(1, c)
    def t = a.transposeMut()
    for i in 0..<col.size() do (
        col.at(i) = i
        t.at(0, i) += col.at(i)
    )
)
def g = grid()
paint(g, 3)
paint(g, 1)
assert(string(g) == "[[0, 0, 2, 0], [12, 1, 12, 1], [24, 2, 22, 2]]")
assert(fails(fn io () -> (paint(g, 4); null)))
```

## Three axes and a partial selection

```babble
def block = fn (a: array of (double, dyn, dyn, dyn), b: int): double -> (
    def m = a.slice(b, 0..<2, _)
    def t = a.transpose(0, 2)
    var s = 0.0
    for c in 0..<m.dim(1) do (s = s * 2.0 + m.at(0, c) - t.at(c, 0, b))
    s + m.at(1, 2)
)
def a = array of double (2, 2, 3, fn (b, r, c) -> (double(b * 100 + r * 10 + c)))
assert(block(a, 0) == 12.0)
assert(block(a, 1) == 112.0)
```

## The metadata of a view needs no object

```babble
def facts = fn (a: array of (int, dyn, dyn), n: int): int -> (
    def part = a.slice(0..<n, _)
    def flip = part.transpose()
    def one = a.select(1, n)
    def w = if (part.isContiguous() and not flip.isContiguous()) then (1000) else (0)
    w + part.size() * 10 + flip.dim(0) + one.at(0)
)
def g = grid()
assert(facts(g, 2) == 1086 and facts(g, 3) == 1127)
```

## Each bounds check still throws

```babble
def read = fn (r: int, a: int, b: int, c: int): int -> (
    def row = grid().slice(r, a..<b)
    row.at(c)
)
def bad = fn io (r: int, a: int, b: int, c: int): bool -> (
    fails(fn io () -> (read(r, a, b, c)))
)
assert(read(1, 1, 3, 1) == 12)
assert(bad(3, 0, 1, 0) and bad(-1, 0, 1, 0))
assert(bad(0, 0, 5, 0) and bad(0, 2, 1, 0))
assert(bad(0, 1, 3, 2) and bad(0, 1, 3, -1))
```

## Views of short elements

```babble
def sum = fn (a: array of (short, dyn, dyn), k: int): int -> (
    def row = a.slice(k, _)
    var t = 0
    for i in 0..<row.size() do (t = t * 10 + row.at(i))
    t
)
def a = array of short (2, 2, fn (r: int, c: int): short -> (short(r - c + 1)))
assert(sum(a, 0) == 10 and sum(a, 1) == 21)
```

## Views of char elements

```babble
def spell = fn (a: array of (char, dyn, dyn), k: int): string -> (
    def column = a.slice(_, k)
    var s = ""
    for i in 0..<column.size() do (s = s + string(column.at(i)))
    s
)
def a = array of char (2, 2, fn (r: int, c: int): char -> (if (r == c) then ('x') else ('y')))
assert(spell(a, 0) == "xy" and spell(a, 1) == "yx")
```

## Views of byte and bool elements

```babble
def mark = fn (b: array of (byte, dyn, dyn), f: mut array of (bool, dyn, dyn), k: int): void -> (
    def u = b.slice(k, _)
    def v = f.sliceMut(_, k)
    for i in 0..<u.size() do (v.at(i) = u.at(i) > 0)
)
def b = array of byte (2, 2, fn (r: int, c: int): byte -> (byte(r - c)))
def f = array of bool (2, 2)
mark(b, f, 0)
mark(b, f, 1)
assert(string(f) == "[[false, true], [false, false]]")
```

## A view that a function receives keeps its object

```babble
def total = fn (s: slice of (float, dyn)): float -> (
    var t = 0.0f
    for x in s do (t += x)
    t
)
def rows = fn (a: array of (float, dyn, dyn), i: int): float -> (
    def row = a.slice(i, _)
    def kept = a.slice(i, 1..<2)
    total(row) + row.at(0) + kept.at(0)
)
def a = array of float (2, 2, fn (r, c) -> (float(r * 2 + c)))
assert(rows(a, 0) == 2.0f and rows(a, 1) == 10.0f)
```
