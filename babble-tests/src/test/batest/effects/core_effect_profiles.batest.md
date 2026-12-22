# Built-in core effect profiles: pure/nothrow scalars, string, entry, collections, mut/borrow, and views

References: BIP011 (§8 core effect profiles), BIP016 (pure-by-default), BIP019 (builtin axioms)

```skip
interpreter-lean: expects a front-end error; unsupported: 'list'; unsupported: char literal; unsupported: 'string'; unsupported: 'map';...
```

## Case 1

```babble
def fScalar = fn nothrow (b: byte, c: char): double -> (
    def i: int = int(b) + int(c)
    double(i) + 1.5
)
def fEntry = fn (k: string, v: int): int -> (
    def e = entry(k, v)
    e.getKey().length() + e.getValue()
)
assert(fScalar(byte(2), 'A') == 68.5 and fEntry("hi", 5) == 7)
```

## Case 2

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Locale.ROOT
def fStr = fn nothrow (s: string, l: java.util.Locale): int -> (
    def t = s.trim().toUpperCase(l)
    if t.isEmpty() or t.isBlank() then ( 0 )
    else if t.startsWith("A") then ( t.length() + string(42).length() )
    else ( t.length() )
)
assert(fStr("  abc ", java.util.Locale.ROOT) == 5)
```

## Error: Function badParse declared nothrow violates nothrow guarantee

```babble
# skip babblebabble: expects a front-end error
def badParse = fn nothrow (s: string): int -> ( int(s) )
```

```diagnostic
error[E0307]: Function badParse declared nothrow violates nothrow guarantee
  --> <input>:1:16
   |
 1 | def badParse = fn nothrow (s: string): int -> ( int(s) )
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badCharAt declared nothrow violates nothrow guarantee

```babble
# skip babblebabble: expects a front-end error
def badCharAt = fn nothrow (s: string): char -> ( s.charAt(0) )
```

```diagnostic
error[E0307]: Function badCharAt declared nothrow violates nothrow guarantee
  --> <input>:1:17
   |
 1 | def badCharAt = fn nothrow (s: string): char -> ( s.charAt(0) )
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badBang declared nothrow violates nothrow guarantee

```babble
# skip babblebabble: expects a front-end error
def badBang = fn nothrow (x: int?): int -> ( x! )
```

```diagnostic
error[E0307]: Function badBang declared nothrow violates nothrow guarantee
  --> <input>:1:15
   |
 1 | def badBang = fn nothrow (x: int?): int -> ( x! )
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Case 6

```babble
def okParse = fn (s: string): int -> ( int(s) )
def okCharAt = fn (s: string): char -> ( s.charAt(0) )
def okBang = fn (x: int?): int -> ( x! )
assert(okParse("42") == 42 and okCharAt("xy") == 'x' and okBang(7) == 7)
```

## Case 7

```babble
def buildAndRead = fn (): int -> (
    def xs = list(10, 20, 30)
    def s = set("a", "b")
    def m = map(entry("k", 7))
    xs.size() + xs.get(1) + s.size() + (m.get("k")!)
)
assert(buildAndRead() == 32)
```

## Case 8

Not `nothrow`: `size()` on a `list`, `set` or `map` throws `ConcurrentModificationException` when it is a stale `subList` view (`BIP032` round 13), and `Map.Entry.getKey` throws on a removed `IdentityHashMap` entry.

```babble
def emptyNothrow = fn (): int -> (
    def xs = list of int ()
    def s = set of string ()
    def m = map of (string, int) ()
    xs.size() + s.size() + m.size()
)
assert(emptyNothrow() == 0)
```

## Case 9

```babble
def sumSize = fn (xs: list of any): int -> ( xs.size() )
def cloneList = fn (xs: list of int): list of int -> ( list of int (from: xs) )
def nums = list(1, 2, 3)
def cloned = cloneList(nums)
assert(sumSize(nums) == 3 and cloned == list(1, 2, 3))
```

## Case 10

```babble
def readMap = fn (m: map of (string, int), k: string): int -> (
    if m.containsKey(k) then ( m.getOrDefault(k, 0) ) else ( 0 )
)
def m = map(entry("a", 9))
assert(readMap(m, "a") == 9 and readMap(m, "b") == 0)
```

## Case 11

```babble
def appendAndSet = fn (xs: mut list of int, v: int): int -> (
    xs.add(v); xs.set(0, 99); xs.size()
)
def putEntry = fn (m: mut map of (string, int), k: string, v: int): int? -> ( m.put(k, v) )
def xs = list(1, 2)
def m = map of (string, int) ()
assert(appendAndSet(xs, 3) == 3 and xs == list(99, 2, 3))
assert(putEntry(m, "x", 42) == null and m.get("x") == 42)
```

## Error: Function badPureList violates pure guarantee (performs I/O or externa...

```babble
# skip babblebabble: expects a front-end error
def g = list(1, 2)
def badPureList = fn (): list of int -> (
    g.add(3)
    g
)
```

```diagnostic
error[E0301]: Function badPureList violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:2:19
   |
 2 | | def badPureList = fn (): list of int -> (
 3 | |     g.add(3)
 4 | |     g
 5 | | )
   | |^

error[E0301]: Cannot mutate external object in pure function (mut Java method g.add): mark function as io
  --> <input>:3:5
   |
 3 |     g.add(3)
   |     ^^^^^^^^
```

## Error: Cannot mutate parameter xs (mut Java method xs.add): mark parameter ...

```babble
# skip babblebabble: expects a front-end error
def badMut = fn (xs: list of int) -> ( xs.add(1) )
```

```diagnostic
error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:1:40
   |
 1 | def badMut = fn (xs: list of int) -> ( xs.add(1) )
   |                                        ^^^^^^^^^
```

## Case 14

```babble
# skip babblebabble: subList is a copy, not a live view
def mutSub = fn (xs: mut list of int) -> (
    def sub = xs.subList(0, 1)
    sub.add(99)
)
def mutKeySet = fn (m: mut map of (string, int)) -> (
    def ks = m.keySet()
    ks.remove("a")
)
def xs = list(1, 2); mutSub(xs)
def m = map(entry("a", 1), entry("b", 2)); mutKeySet(m)
assert(xs == list(1, 99, 2) and m.size() == 1 and m.get("b") == 2)
```

## Error: Cannot mutate parameter xs (mut Java method sub.add): mark parameter...

```babble
# skip babblebabble: expects a front-end error
def badSubMut = fn (xs: list of int) -> (
    def sub = xs.subList(0, 1)
    sub.add(99)
)
```

```diagnostic
error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:3:5
   |
 3 |     sub.add(99)
   |     ^^^^^^^^^^^
```

## Error: Borrowed parameter xs escapes via outer variable sink: mark paramete...

```babble
# skip babblebabble: expects a front-end error
var sink: list? of int = null
def badSubEscape = fn io (xs: list of int) -> (
    sink = xs.subList(0, 1)
)
```

```diagnostic
error[E0304]: Borrowed parameter xs escapes via outer variable sink: mark parameter as shared xs
  --> <input>:3:5
   |
 3 |     sink = xs.subList(0, 1)
   |     ^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Cannot mutate parameter m (mut Java method ks.remove): mark paramete...

```babble
# skip babblebabble: expects a front-end error
def badKeySetMut = fn (m: map of (string, int)) -> (
    def ks = m.keySet()
    ks.remove("a")
)
```

```diagnostic
error[E0306]: Cannot call mut method remove on const borrowed value
  --> <input>:3:5
   |
 3 |     ks.remove("a")
   |     ^^^^^^^^^^^^^^
```

## Error: Function badGet declared nothrow violates nothrow guarantee

```babble
# skip babblebabble: expects a front-end error
def badGet = fn nothrow (xs: list of int): int -> ( xs.get(0) )
```

```diagnostic
error[E0307]: Function badGet declared nothrow violates nothrow guarantee
  --> <input>:1:14
   |
 1 | def badGet = fn nothrow (xs: list of int): int -> ( xs.get(0) )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Error: Function badCap declared nothrow violates nothrow guarantee

```babble
# skip babblebabble: expects a front-end error
def badCap = fn nothrow (): list of int -> ( list of int (capacity: 4) )
```

```diagnostic
error[E0307]: Function badCap declared nothrow violates nothrow guarantee
  --> <input>:1:14
   |
 1 | def badCap = fn nothrow (): list of int -> ( list of int (capacity: 4) )
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Mutable entry with fresh unique vs borrowed element

```babble
def Box = class (def v: int)
def mkEntry = fn (b: shared Box): entry of (string, Box) -> (
    def e1 = entry("a", Box(1))
    def e2 = entry("b", b)
    discard(e1)
    e2
)
assert(mkEntry(Box(7)).getValue().v == 7)
```

## array(from:) across list of Box and frozen array of Box (whose copied elements stay frozen)

```babble
def Box = class (var v: int)
def copyArr = fn (xs: list of mut Box, fa: shared array of Box): int -> (
    def a1 = (array of mut Box)(from: xs)
    def a2 = (array of Box)(from: fa)
    a1.size() + a2.size()
)
def b = Box(7)
assert(copyArr(list of mut Box (b), freeze((array of Box).of(Box(7)))) == 2)
```

## list(from:) with frozen and mutable sources, plus sortedset(comparator:)

```babble
# skip wasm: not portable: java.util.Comparator
def Box = class (var v: int)
def run = fn (xs: list of shared Box, fxs: shared list of int): int -> (
    def c1 = (list of Box)(from: xs)
    def c2 = (list of int)(from: fxs)
    def s = (sortedset of int)(comparator: fn (a: int, b: int): int -> ( a - b ), from: fxs)
    c1.size() + c2.size() + s.size()
)
assert(run(list(Box(1)), freeze(list(3, 1, 2))) == 7)
```
