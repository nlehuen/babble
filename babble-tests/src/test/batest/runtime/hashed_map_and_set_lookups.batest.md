# Map and set lookups past the hash-index threshold

References: `BIP025` (core collections on WebAssembly), `BIP011` (`map`, `set`, `sortedmap`, `sortedset`).

A `map` or `set` behaves like Java's `LinkedHashMap` / `LinkedHashSet`: a key is found when it `equals` a stored key, and iteration follows insertion order. Like Java's `HashMap`, a key keeps the hash it had when it was added. On WebAssembly an insertion-ordered `map` or `set` of 8 or more entries looks keys up through a hash index over those stored hashes, and a smaller one compares them in a scan; class instances and arrays, which `equals` only themselves, hash by identity. Every case below grows its collection well past 8 entries, so each lookup goes through that index (or its fallback) on Wasm and through Java's own collections on the JVM, and all must agree.

```babble
# babble preamble
# A fresh map of `n` int keys `0 ..< n`, each mapped to ten times itself.
def intMap = fn (n: int): mut unique map of (int, int) -> (
    def m = map of (int, int) ()
    for i in 0..<n do (m.put(i, i * 10))
    m
)

def P = record (x: int, y: int)
```

```skip
interpreter-lean: unsupported: 'map'; unsupported: float literal; unsupported: char literal
```

## Int keys are all found, and absent ones miss

```babble
def m = intMap(100)
for i in 0..<100 do (assert(m.get(i) == i * 10))
assert(m.size() == 100 and m.get(100) == null and m.get(-1) == null)
assert(not m.containsKey(100) and m.containsKey(99))
assert(m.getOrDefault(150, 7) == 7 and m.getOrDefault(15, 7) == 150)
```

## Replacing a value keeps the size and the insertion order

```babble
def m = intMap(20)
assert(m.put(5, -5) == 50)
assert(m.get(5) == -5 and m.size() == 20)
var expected = 0
for k in m.keySet() do (assert(k == expected); expected += 1)
assert(expected == 20)
```

## String keys built at run time are found by content

```babble
def m = map of (string, int) ()
for i in 0..<50 do (m.put("k" + i, i))
for i in 0..<50 do (assert(m.get("k" + i) == i))
assert(m.get("k50") == null and m.get("K1") == null and m.size() == 50)
```

## Numbers of different types are different keys

Java's `equals` never equates two boxes of different numeric types, so `1`, `1L`, `1.0`, `1f`, `byte(1)` and `short(1)` are six keys.

```babble
def m = map of (any, string) ()
for i in 10..<20 do (m.put(i, "x"))
m.put(1, "int"); m.put(1L, "long"); m.put(1.0, "double")
m.put(1f, "float"); m.put(byte(1), "byte"); m.put(short(1), "short")
assert(m.size() == 16 and m.get(1) == "int" and m.get(1L) == "long")
assert(m.get(1.0) == "double" and m.get(1f) == "float")
assert(m.get(byte(1)) == "byte" and m.get(short(1)) == "short")
```

## Signed zeros are different keys and NaN finds NaN

`Double.equals` tells `0.0` from `-0.0` and equates every `NaN`.

```babble
def m = map of (double, string) ()
for i in 1..10 do (m.put(i * 1.5, "x"))
def nan = 0.0 / 0.0
m.put(0.0, "plus"); m.put(-0.0, "minus"); m.put(nan, "nan")
assert(m.size() == 13 and m.get(0.0) == "plus" and m.get(-0.0) == "minus")
assert(m.get(nan) == "nan" and m.get(1.5) == "x" and m.get(2.0) == null)
```

## Bool, char and null keys

```babble
def m = map of (any?, int) ()
for i in 0..<10 do (m.put("s" + i, i))
m.put(true, 1); m.put(false, 0); m.put('a', 97); m.put(null, -1)
assert(m.size() == 14 and m.get(true) == 1 and m.get(false) == 0)
assert(m.get('a') == 97 and m.get('b') == null and m.get(null) == -1)
assert(m.get("s9") == 9 and m.get("a") == null)
```

## Lookups agree just below, at and just above the index threshold

```babble
for n in 6..10 do (
    def m = map of (int, int) ()
    for i in 0..<n do (m.put(i, i))
    for i in 0..<n do (assert(m.get(i) == i))
    m.remove(0); m.remove(n - 1)
    assert(m.get(0) == null and m.get(n - 1) == null and m.get(1) == 1 and m.size() == n - 2)
)
```

## Keys whose hashes collide stay distinct

`null`, every numeric zero and `false` all hash small, and `"Aa"` and `"BB"` share a Java hash code.

```babble
def m = map of (any?, string) ()
m.put(null, "null"); m.put(0, "int"); m.put(0L, "long"); m.put(0.0, "double")
m.put(byte(0), "byte"); m.put(short(0), "short"); m.put(0f, "float")
m.put("Aa", "Aa"); m.put("BB", "BB"); m.put(false, "false")
assert(m.size() == 10 and m.get(null) == "null" and m.get(0L) == "long")
assert(m.get("BB") == "BB" and m.get("Aa") == "Aa" and m.get(0f) == "float")
```

## A char, an int, a long and a string spelling the same thing are four keys

```babble
def m = map of (any?, string) ()
for i in 0..<8 do (m.put(i * 1000, "x"))
m.put('a', "char"); m.put(97, "int"); m.put(97L, "long"); m.put("a", "string")
assert(m.get('a') == "char" and m.get(97) == "int" and m.get(97L) == "long")
assert(m.get("a") == "string" and m.size() == 12)
```

## Interleaved puts and removes keep every lookup exact

Each `i` divisible by 3 removes key `i // 2`, which is `i` itself only when `i` is 0.

```babble
def m = map of (int, int) ()
for i in 0..<200 do (
    m.put(i, i)
    if i % 3 == 0 then (m.remove(i // 2))
    assert(m.get(i) == (if i == 0 then (null) else (i)))
)
var n = 0
for i in 0..<200 do (if m.containsKey(i) then (n += 1))
assert(n == m.size() and m.get(1) == null and m.get(199) == 199)
```

## Removing keys shifts the entries after them

```babble
def m = intMap(30)
for i in 0..<15 do (assert(m.remove(i * 2) == i * 20))
for i in 0..<30 do (assert(m.containsKey(i) == (i % 2 == 1)))
assert(m.remove(0) == null and m.size() == 15)
m.put(0, 0)
assert(m.size() == 16 and m.get(0) == 0 and m.get(29) == 290)
```

## Clearing a map forgets every key

```babble
def m = intMap(20)
m.clear()
assert(m.size() == 0 and m.get(3) == null and not m.containsKey(3))
for i in 0..<10 do (m.put(i + 100, i))
assert(m.get(105) == 5 and m.get(5) == null and m.size() == 10)
```

## Record and list keys are found by structural equality

```babble
def m = map of (any, int) ()
for i in 0..<10 do (m.put(P(i, i), i))
m.put(list(1, 2), 12)
m.put("s", 0)
assert(m.get(P(3, 3)) == 3 and m.get(list(1, 2)) == 12 and m.get("s") == 0)
assert(m.remove(P(0, 0)) == 0 and m.get(P(0, 0)) == null and m.get(P(9, 9)) == 9)
```

## Removing a record key keeps the other keys found

```babble
def m = map of (any, int) ()
m.put(P(1, 1), -1)
for i in 0..<20 do (m.put(i, i))
assert(m.get(7) == 7 and m.get(P(1, 1)) == -1)
assert(m.remove(P(1, 1)) == -1)
assert(m.get(7) == 7 and m.get(P(1, 1)) == null and m.size() == 20)
```

## A key of another kind finds nothing

```babble
def m = map of (any, int) ()
for i in 0..<20 do (m.put(i, i))
assert(m.get(P(1, 1)) == null and not m.containsKey(list(1)))
assert(m.get("1") == null and m.get(1L) == null and m.get(1.0) == null)
assert(m.get(1) == 1)
```

## An array key is found by identity after its elements change

An array `equals` only itself, so changing its elements does not lose it, and an equal-looking array is another key.

```babble
def m = map of (mut shared array of int, int) ()
for i in 0..<10 do (m.put(array of int (i), i))
def a = array of int (2)
m.put(a, 42)
a.set(0, 7)
assert(m.get(a) == 42 and m.get(array of int (2)) == null and m.size() == 11)
```

## Class instances are keys by identity

```babble
def C = class (def n: int)
def cs = list of C ()
for i in 0..<20 do (cs.add(C(i)))
def m = map of (C, int) ()
for c in cs do (m.put(c, c.n))
for c in cs do (assert(m.get(c) == c.n))
assert(m.get(C(3)) == null and m.size() == 20 and m.remove(cs.get(4)) == 4)
assert(m.get(cs.get(5)) == 5 and m.get(cs.get(4)) == null)
```

## Enum constants are keys

```babble
def E = enum (def A; def B; def C)
def m = map of (any, int) ()
for i in 0..<10 do (m.put(i, i))
m.put(E.A, 100)
m.put(E.C, 102)
assert(m.get(E.A) == 100 and m.get(E.B) == null and m.get(E.C) == 102)
def s = set of E ()
s.add(E.B)
assert(s.contains(E.B) and not s.contains(E.A))
```

## A key changed after insertion is no longer found

As in Java's `HashMap`, a key keeps the hash it had when added: a record key whose list changes afterwards is missed by a lookup with itself.

```babble
def R = record (xs: mut shared list of int)
def xs = list of int (1)
def r = R(xs)
def small = map of (mut shared R, int) ()
small.put(r, 1)
def big = map of (mut shared R, int) ()
for i in 0..<10 do (big.put(R(list of int (i, 0)), i))
big.put(r, 1)
xs.add(2)
assert(small.get(r) == null and not small.containsKey(r))
assert(big.get(r) == null and big.get(R(list of int (3, 0))) == 3)
```

## A set adds each element once and finds it by content

```babble
def s = set of string ()
for i in 0..<40 do (assert(s.add("v" + i)))
assert(not s.add("v7") and s.size() == 40 and s.contains("v39"))
assert(s.remove("v0") and not s.remove("v0") and not s.contains("v0"))
assert(s.contains("v1") and s.size() == 39)
```

## A cleared set starts over

```babble
def s = set of int ()
for i in 0..<20 do (s.add(i))
s.clear()
assert(not s.contains(3) and s.add(3) and s.size() == 1 and s.contains(3))
```

## A set of records compares its elements structurally

```babble
def s = set of any ()
for i in 0..<20 do (s.add(P(i, 0)))
s.add(5)
assert(s.contains(P(7, 0)) and s.contains(5) and not s.contains(P(20, 0)))
assert(not s.add(P(3, 0)) and s.size() == 21)
```

## Removing through a key-set view removes from the map

```babble
def m = intMap(20)
def ks = m.keySet()
assert(ks.size() == 20 and ks.contains(19) and ks.remove(4))
assert(not m.containsKey(4) and m.size() == 19 and m.get(5) == 50)
```

## Large maps compare equal entry by entry

```babble
def a = intMap(30)
def b = intMap(30)
assert(a == b and a.hashCode() == b.hashCode())
b.put(29, 0)
assert(a != b)
```

## Sorted maps and sets keep their comparator order

```babble
def m = sortedmap of (int, string) ()
for i in 0..<20 do (m.put(19 - i, "v" + i))
assert(m.firstKey() == 0 and m.get(0) == "v19" and m.get(20) == null)
def s = sortedset of int ()
for i in 0..<20 do (s.add(19 - i))
assert(s.first() == 0 and s.remove(10) and not s.contains(10) and s.size() == 19)
```

## Hash index backward-shift deletion and tail pop stay consistent (`BIP073-D3`, `BIP073-Q6`)

```babble
def m = map of (int, int) (capacity: 32)
for i in 0..<40 do (m.put(i, i * 10))
for i in 0..<20 do (assert(m.remove(i * 2) == i * 20); assert(m.get(i * 2) == null); assert(m.get(i * 2 + 1) == (i * 2 + 1) * 10))
assert(m.remove(39) == 390 and m.size() == 19 and m.values().size() == 19 and m.entrySet().size() == 19)
assert(m.toString().startsWith("{1=10, 3=30"))
```

## Iterating `entrySet()` does not hash the values

A list that contains itself has no hash (hashing it never ends), so this loop finishes only if no value is hashed.

```babble
def l: mut shared list of mut any = list()
l.add(l)
def m: mut shared map of (string, mut any) = map()
m.put("k", l)
var n = 0
for _ in m.entrySet() do (n += 1)
assert(n == 1)
```

## A value changed after `entrySet()` is found

```babble
def m: mut shared map of (int, mut shared list of int) = map()
def xs: mut shared list of int = list(1)
for i in 0..<20 do (m.put(i, xs))
def es = m.entrySet()
xs.add(2)
var hits = 0
for e in m.entrySet() do (if es.contains(e) then (hits += 1))
assert(hits == 20)
```

## Entry sets of 8 or more entries look up and remove by key

```babble
def es = intMap(20).entrySet()
var gone = 0
for i in 0..<10 do (if es.remove(entry(i * 2, i * 20)) then (gone += 1))
assert(gone == 10 and es.size() == 10)
assert(es.contains(entry(5, 50)) and not es.contains(entry(4, 40)))
```

## `entrySet()` is a live view: map changes show in it

```babble
# skip babblebabble: map views are copies, not live views
def m = map of (string, int) ()
def es = m.entrySet()
assert(es.isEmpty() and es.size() == 0 and es.toString() == "[]")
m.put("a", 1); m.put("b", 2)
assert(es.size() == 2 and es.contains(entry("b", 2)) and es.toString() == "[a=1, b=2]")
m.put("b", 3)
assert(es.contains(entry("b", 3)) and not es.contains(entry("b", 2)) and es.toString() == "[a=1, b=3]")
```

## An `entrySet()` taken early compares, hashes and iterates current entries

```babble
# skip babblebabble: map views are copies, not live views
def m = map of (string, int) ()
def es = m.entrySet()
m.put("a", 1); m.put("b", 3); m.remove("a")
assert(es.size() == 1 and es == set(entry("b", 3)) and es.hashCode() == m.hashCode())
var seen = ""
for e in es do (seen += e.getKey() + e.getValue())
assert(seen == "b3")
m.clear()
assert(es.isEmpty() and not es.contains(entry("b", 3)))
```

## Removing from or clearing `entrySet()` changes the map

```babble
# skip babblebabble: map views are copies, not live views
def m = intMap(20)
def es = m.entrySet()
assert(es.remove(entry(3, 30)) and not m.containsKey(3) and m.size() == 19 and es.size() == 19)
assert(not es.remove(entry(3, 30)) and not es.remove(entry(4, 0)) and m.get(4) == 40)
es.clear()
assert(m.isEmpty() and es.isEmpty() and m.toString() == "{}")
m.put(1, 10)
assert(es.size() == 1 and es.contains(entry(1, 10)))
```

## The `entrySet()` of a sorted map is live too

```babble
# skip babblebabble: map views are copies, not live views
def m = sortedmap of (int, string) ()
def es = m.entrySet()
m.put(2, "b"); m.put(1, "a"); m.put(3, "c")
assert(es.toString() == "[1=a, 2=b, 3=c]" and es.contains(entry(2, "b")) and not es.contains(entry(2, "x")))
assert(es.remove(entry(2, "b")) and m.toString() == "{1=a, 3=c}")
es.clear()
assert(m.isEmpty())
```

## An entry taken from `entrySet()` is found after its value changes

```babble
def m = intMap(10)
def es = m.entrySet()
var hits = 0
for e in es do (if e.getKey() == 4 then (m.put(4, 0); if es.contains(e) then (hits += 1)))
assert(hits == 1 and es.contains(entry(4, 0)) and not es.contains(entry(4, 40)))
```

## `setValue` updates the map, but does not put back a removed key

```babble
def m = intMap(3)
for e in m.entrySet() do (if e.getKey() == 1 then (e.setValue(7)))
assert(m.toString() == "{0=0, 1=7, 2=20}")
def one = map(entry(1, 10))
for e in one.entrySet() do (one.remove(1); e.setValue(5))
assert(one.isEmpty())
```

## `keySet()` does not support `add`

```babble
# skip babblebabble: map views are copies, not live views
def m = intMap(2)
def refused = try (m.keySet().add(9); false) catch _ (true)
assert(refused and m.size() == 2)
```

## `keySet()` is a live view

```babble
# skip babblebabble: map views are copies, not live views
def m = sortedmap of (int, int) ()
def ks = m.keySet()
m.put(2, 20); m.put(1, 10)
assert(list of int (from: ks) == list(1, 2) and (array of int (from: ks)).size() == 2)
assert(ks.size() == 2 and ks.contains(1) and ks.toString() == "[1, 2]" and ks == set(1, 2))
assert(ks.remove(1) and not ks.remove(7) and m.toString() == "{2=20}")
ks.clear()
assert(m.isEmpty() and ks.isEmpty())
```

## Sorted collections binary search and nested subList.clear (`BIP073-D3`)

```babble
# skip babblebabble: subList is a copy, not a live view
def sm = sortedmap of (int, int) ()
for i in 0..<30 do (sm.put(29 - i, i))
assert(sm.get(15) == 14 and sm.get(99) == null and sm.remove(0) == 29 and sm.firstKey() == 1)
def xs = list(0, 1, 2, 3, 4, 5)
xs.subList(1, 5).subList(1, 3).clear()
assert(xs == list(0, 1, 4, 5))
```

## Identity-hashed array keys share `$ArrayBase.ihash` (`BIP073-D4`)

```babble
def a1: shared array of int = array.of(1, 2)
def a2: shared array of double = array.of(1.0, 2.0)
def mk = map of (shared any, int) ()
mk.put(a1, 1); mk.put(a2, 2)
assert(mk.get(a1) == 1 and mk.get(a2) == 2 and mk.get(array.of(1, 2)) == null)
```
