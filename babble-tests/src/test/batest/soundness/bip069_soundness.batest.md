# BIP069 Soundness and Cross-Engine Parity Regression Specs

References: BIP032, BIP069-D1..D11

## Compound %= uses floored modulo across negative int and long quadrants

```babble
# skip interpreter-lean: unsupported: 'array'
var evals = 0
var a = -7
var b = 7
var c = -7
a %= 3
b %= -3
c %= -3
var wide: long = -17L
var wideNeg: long = 17L
wide %= 5L
wideNeg %= -5L
def cell = array.of(-11)
def bump = fn io (xs: mut array of int): int -> (discard(xs); evals += 1; 0)
cell.set(bump(cell), cell.get(0) % 4)
assert(a == 2 and b == -2 and c == -1)
assert(wide == 3L and wideNeg == -3L)
assert(cell.get(0) == 1 and evals == 1)
```

## Compound %= on array element and object field evaluates receiver once and preserves %= 0 throw

```babble
# skip babblebabble: catch: exception also catches run-time errors
# skip verifier-lean: outside the fragment: typed catch
def Counter = class (var hits: int = 0, var v: int = -13) (
    def self = fn mut (): mut Counter -> (this.hits += 1; this)
)
def c = Counter()
c.self().v %= 5
assert(c.v == 2 and c.hits == 1)

def zero = 0
def caught = try (
    c.self().v %= zero
    "no-throw"
) catch: exception (
    "wrong-catch"
) catch (
    "arith:" + c.hits + ":" + c.v
)
assert(caught == "arith:2:2")
```

## Union case is int | long | ... in std/collections keyEq distinguishes numeric types from objects

```babble
# skip interpreter-lean: stuck: No such name: import
def col = import("std/collections")
def Tag = record (name: string)
def cache = col.LruCache of (any, string) (8)
cache.put(Tag("a"), "tag")
cache.put(1L, "long")
cache.put(1, "int")
cache.put("1", "str")
assert(cache.get(1L) == "long" and cache.get(1) == "int")
assert(cache.get("1") == "str" and cache.get(Tag("a")) == "tag")
assert(cache.get(true) == null and cache.get(1.0) == null)
```

## Two's-complement 32-bit and 64-bit unsigned hex boundaries preserve overflow and shift semantics

```babble
def minI = fn (x: int): int -> (x)
def m = minI(0x8000_0000)
def minusOne = minI(0xFFFF_FFFF)
assert(m == -2_147_483_648 and minusOne == -1)
assert(m // -1 == -2_147_483_648 and m % -1 == 0)
assert(0xFFFF_FFFF >>> 1 == 0x7FFF_FFFF)
assert(0xFFFF_FFFFL >>> 16 == 0xFFFFL)
assert(0x8000_0000_0000_0000L + 0x7FFF_FFFF_FFFF_FFFFL == -1L)
```

## D7 bitwise-above-predicate and bitwise-above-not precedence with short-circuiting

```babble
var side = 0
def touch = fn io (): bool -> (side += 1; true)
def flags = 0xC4
assert((flags & 0xE0 == 0xC0 and touch()) == true and side == 1)
assert((flags & 0xE0 == 0x80 and touch()) == false and side == 1)
# `|` binds tighter than `not`: `not true | true` is `not (true | true) == false`
assert((not true | true) == false)
assert((not false & true) == true)
assert((not true ^ true) == true)
```

## Bare return inside try/finally executes finally block and returns null

```babble
# skip verifier-lean: outside the fragment: comparison with null
var log = ""
def run = fn io (early: bool): void -> (
    try (
        log = log + "try"
        if early then (return)
        log = log + ":late"
        null
    ) finally (
        log = log + ":fin"
    )
)
assert(run(true) == null and log == "try:fin")
assert(run(false) == null and log == "try:fintry:late:fin")
```

## Hex \xFF and astral \u{1F680} escapes preserve exact UTF-16 code units across all backends

```babble
# skip interpreter-lean: unsupported: 'string'
def hiByte = "\xFF"
def rocket = "\u{1F680}"
assert(hiByte.length() == 1 and int(hiByte.charAt(0)) == 0xFF)
assert(rocket.length() == 2)
assert(int(rocket.charAt(0)) == 0xD83D and int(rocket.charAt(1)) == 0xDE80)
```

## list(from: range) and set(from: range) with arithmetic range bounds match across JVM, Wasm, and Native

```babble
# skip interpreter-lean: unsupported: 'list'
def lo = 2
def hi = 4
assert(list(from: lo + 1..hi * 2 - 1) == list(3, 4, 5, 6, 7))
assert(set(from: lo..<lo + 3) == set(2, 3, 4))
```
