# Map Lookup Helpers: `getOrDefault`, `getOrBuild`, and `getOrFill`

Covers `getOrDefault`, `getOrBuild`, and `getOrFill` across core `map`, `sortedmap`, and `std/collections` (`LinkedHashMap`, `TreeMap`, `LruCache`, `Trie`/`MutableTrie`/`DaTrie`), 0-arg and 1-arg builders, untyped lambda inference, named arguments, null-as-absent semantics, safe navigation, tear-offs, mutable values, effect propagation, and compile-time soundness rejections.

```skip
interpreter-lean: unsupported: 'map' and 'sortedmap' lookup helpers
```

## Core `map`: `getOrDefault` and `getOrBuild`

```babble
def m = map of (string, int) ()
m.put("a", 10)
var n = 0
assert(m.getOrDefault("a", -1) == 10 and m.getOrDefault("x", -1) == -1)
assert(m.getOrBuild("a", fn () -> (n += 1; 99)) == 10 and n == 0)
assert(m.getOrBuild("b", fn () -> (n += 1; 20)) == 20 and not m.containsKey("b"))
assert(m.getOrBuild("hi", fn (k) -> (n += 1; k.length())) == 2 and n == 2 and not m.containsKey("hi"))
```

## Core `map`: `getOrFill` (0-arg and 1-arg lazy fill)

```babble
def m = map of (string, int) ()
m.put("a", 10)
var n = 0
assert(m.getOrFill("a", fn () -> (n += 1; 99)) == 10 and n == 0)
assert(m.getOrFill("b", fn () -> (n += 1; 20)) == 20 and m.get("b")! == 20)
assert(m.getOrFill("b", fn () -> (n += 1; 77)) == 20 and n == 1)
assert(m.getOrFill("hi", fn (k) -> (n += 1; k.length() * 10)) == 20)
assert(m.getOrFill("hi", fn (k) -> (n += 1; 0)) == 20 and n == 2)
```

## Core `sortedmap`: natural order

```babble
def sm = sortedmap of (string, int) ()
sm.put("m", 1)
assert(sm.getOrDefault("m", 0) == 1 and sm.getOrDefault("z", 9) == 9)
assert(sm.getOrBuild("a", fn (k) -> (k.length() + 10)) == 11 and not sm.containsKey("a"))
assert(sm.getOrFill("z", fn () -> (26)) == 26 and sm.getOrFill("a", fn (k) -> (k.length())) == 1)
assert(sm.firstKey() == "a" and sm.lastKey() == "z" and sm.size() == 3)
```

## Core `sortedmap` with custom comparator

```skip
wasm: not portable: java.util.Comparator
```

```babble
def rev = sortedmap of (int, string) (comparator: fn (a: int, b: int): int -> (b - a))
assert(rev.getOrFill(1, fn (k) -> ("k" + k)) == "k1" and rev.getOrFill(5, fn () -> ("five")) == "five")
assert(rev.getOrBuild(3, fn (k) -> ("m" + k)) == "m3" and rev.firstKey() == 5 and rev.lastKey() == 1)
assert(rev.getOrDefault(5, "") == "five" and rev.getOrDefault(3, "no") == "no")
```

## Null-value semantics (`computeIfAbsent` style) on `getOrDefault` and `getOrBuild`

```babble
def m = map of (string, int?) ()
m.put("presentNull", null)
m.put("presentVal", 7)
assert(m.containsKey("presentNull") and m.getOrDefault("presentNull", 42) == null)
assert(m.getOrDefault("absent", 42)! == 42)
assert(m.getOrBuild("presentVal", fn (): int? -> (99))! == 7)
assert(m.getOrBuild("presentNull", fn (): int? -> (42))! == 42 and m.get("presentNull") == null)
```

## Null-value semantics on `getOrFill`: builder returning `null` does not insert

```babble
def m = map of (string, int?) ()
m.put("presentNull", null)
assert(m.getOrFill("stillNull", fn (): int? -> (null)) == null and not m.containsKey("stillNull"))
assert(m.getOrFill("presentNull", fn (k): int? -> (k.length()))! == 11)
assert(m.get("presentNull")! == 11 and m.getOrFill("presentNull", fn (): int? -> (999))! == 11)
assert(m.size() == 1)
```

## Named arguments and left-to-right source evaluation order

```babble
def log = list of string ()
def m = map of (string, int) ()
def kk = fn io (s: string) -> (log.add("k:" + s); s)
def f0 = fn io () -> (log.add("f0"); fn () -> (7))
def f1 = fn io () -> (log.add("f1"); fn (k: string) -> (k.length()))
assert(m.getOrBuild(builder: f0(), key: kk("a")) == 7 and m.getOrFill(builder: f1(), key: kk("ab")) == 2)
println(log)
```

```stdout
[f0, k:a, f1, k:ab]
```

## Function values and bound method builders (`DynamicCall` path)

```babble
def B = class (private def s: int) (
    def b0 = fn (): int -> (this.s * 10)
    def b1 = fn (k: string): int -> (k.length() * this.s)
)
def b = B(5)
def f0: fn (): int = b.b0
def f1: fn (string): int = b.b1
def m = map of (string, int) ()
assert(m.getOrBuild("x", f0) == 50 and m.getOrBuild("xy", f1) == 10)
assert(m.getOrFill("z", b.b0) == 50 and m.getOrFill("zz", b.b1) == 10 and m.size() == 2)
```

## Mutable values, grouping, and primitive key widening

```babble
def g = map of (string, mut list of int) ()
for n in 1..6 do (g.getOrFill(if n % 2 == 0 then ("e") else ("o"), fn () -> (list of int ())).add(n))
assert(g.get("o")!.size() == 3 and g.get("e")!.size() == 3)
def bm = map of (byte, long) ()
assert(bm.getOrFill(byte(3), fn (k: int): long -> (long(k) * 100L)) == 300L)
assert(bm.getOrBuild(byte(4), fn (): long -> (400L)) == 400L)
```

## Safe navigation `?.` short-circuits key and builder evaluation

```babble
var t = 0
def nm: mut map? of (string, int) = null
assert(nm?.getOrBuild((t += 1; "a"), fn () -> (t += 10; 1)) == null)
assert(nm?.getOrFill((t += 1; "a"), fn (k) -> (t += 10; k.length())) == null and t == 0)
def lm: mut map? of (string, int) = map of (string, int) ()
assert(lm?.getOrFill("hi", fn (k) -> (k.length()))! == 2 and lm?.getOrBuild("hi", fn () -> (99))! == 2)
```

## Builder exception leaves map unmodified

```babble
def m = map of (string, int) ()
m.put("ok", 1)
var caught = ""
try (m.getOrFill("bad", fn (k): int -> (throw exception("fail:" + k)))) catch e: exception (caught = e.getMessage()!)
assert(not m.containsKey("bad") and m.size() == 1 and caught == "fail:bad")
```

## Higher-order `calling` forwarding and `io` builders

```babble
def g0 = fn calling b (m: map of (string, int), k: string, b: fn (): int): int -> (m.getOrBuild(k, b))
def f1 = fn calling b (m: mut map of (string, int), k: string, b: fn (string): int): int -> (m.getOrFill(k, b))
def m = map of (string, int) ()
print(g0(m, "x", fn io (): int -> (print("m0:"); 4)), ",")
println(f1(m, "yy", fn io (k: string): int -> (print("m1:"); k.length())))
```

```stdout
m0:4,m1:2
```

## First-class tear-offs on `map` (JVM)

```skip
wasm: tear-off of synthetic map overload uses JVM Members dispatch
```

```babble
def m = map of (string, int) ()
m.put("k", 7)
def gb = m.getOrBuild
def gf = m.getOrFill
assert(gb("k", fn () -> (99)) == 7 and gb("m", fn () -> (11)) == 11 and not m.containsKey("m"))
assert(gb("abc", fn (k: string) -> (k.length())) == 3 and gf("m", fn () -> (12)) == 12)
assert(gf("abc", fn (k: string) -> (k.length() * 2)) == 6 and gf(builder: fn () -> (99), key: "abc") == 6)
```

## First-class tear-off with nullable `getOrFill` returning `null` (JVM)

```skip
wasm: tear-off of synthetic map overload uses JVM Members dispatch
```

```babble
def nm = map of (string, int?) ()
def ngf = nm.getOrFill
assert(ngf("n", fn (): int? -> (null)) == null and not nm.containsKey("n"))
assert(ngf("n", fn (k: string): int? -> (k.length()))! == 1 and nm.get("n")! == 1)
```

## `std/collections`: `LinkedHashMap` `getOrBuild` and `getOrFill`

```babble
def c = import("std/collections")
def m = c.linkedHashMap of (string, int) ()
assert(m.getOrDefault("a", 5) == 5 and m.getOrBuild("a", fn () -> (10)) == 10)
assert(m.getOrFill("a", fn () -> (10)) == 10 and m.getOrBuild("a", fn () -> (9)) == 10)
assert(m.getOrBuild("a", fn (k) -> (9)) == 10 and m.getOrBuild("ab", fn (k) -> (k.length())) == 2)
```

## `std/collections`: `LinkedHashMap` hits and nullable `getOrFill`

```babble
def c = import("std/collections")
def m = c.linkedHashMap of (string, int?) ()
assert(m.getOrFill("x", fn (): int? -> (null)) == null and m.getOrFill("y", fn (k): int? -> (null)) == null)
assert(m.size() == 0 and m.getOrFill("x", fn () -> (7))! == 7 and m.getOrFill("x", fn () -> (9))! == 7)
assert(m.getOrFill("y", fn (k) -> (1))! == 1 and m.getOrFill("y", fn (k) -> (9))! == 1)
```

## `std/collections`: `TreeMap` `getOrBuild` and `getOrFill`

```babble
def c = import("std/collections")
def m = c.treeMap of (string, int) ()
assert(m.getOrDefault("z", 1) == 1 and m.getOrBuild("hi", fn () -> (2)) == 2)
assert(m.getOrFill("b", fn () -> (20)) == 20 and m.getOrBuild("b", fn () -> (9)) == 20)
assert(m.getOrBuild("b", fn (k) -> (9)) == 20 and m.getOrBuild("hi", fn (k) -> (k.length())) == 2)
```

## `std/collections`: `TreeMap` hits and nullable `getOrFill`

```babble
def c = import("std/collections")
def m = c.treeMap of (string, int?) ()
assert(m.getOrFill("x", fn (): int? -> (null)) == null and m.getOrFill("y", fn (k): int? -> (null)) == null)
assert(m.size() == 0 and m.getOrFill("x", fn () -> (3))! == 3 and m.getOrFill("x", fn () -> (9))! == 3)
assert(m.getOrFill("y", fn (k) -> (1))! == 1 and m.getOrFill("y", fn (k) -> (9))! == 1)
```

## `std/collections`: `LruCache`

```babble
def col = import("std/collections")
def c = col.LruCache of (string, int) (2)
c.put("a", 1)
assert(c.getOrDefault("a", -1) == 1 and c.getOrDefault("x", -1) == -1)
assert(c.getOrBuild("a", fn () -> (9)) == 1 and c.getOrBuild("x", fn () -> (9)) == 9)
assert(c.getOrBuild("a", fn (k) -> (9)) == 1 and c.getOrBuild("bc", fn (k) -> (k.length())) == 2)
```

## `std/collections`: `LruCache` hits and nullable `getOrFill`

```babble
def col = import("std/collections")
def c = col.LruCache of (string, int?) (2)
assert(c.getOrFill("x", fn (): int? -> (null)) == null and c.getOrFill("y", fn (k): int? -> (null)) == null)
assert(c.size() == 0 and c.getOrFill("x", fn () -> (4))! == 4 and c.getOrFill("x", fn () -> (9))! == 4)
assert(c.getOrFill("y", fn (k) -> (1))! == 1 and c.getOrFill("y", fn (k) -> (9))! == 1)
```

## `std/collections`: `DaTrie` direct calls

```babble
def c = import("std/collections")
def t = c.trie of int ()
assert(t.getOrBuild("k", fn () -> (5)) == 5 and t.getOrBuild("xy", fn (k) -> (k.length())) == 2)
assert(t.getOrFill("k", fn () -> (50)) == 50 and t.getOrFill("k", fn () -> (9)) == 50)
assert(t.getOrFill("k", fn (k) -> (9)) == 50 and t.getOrBuild("k", fn () -> (0)) == 50)
assert(t.getOrBuild("k", fn (k) -> (0)) == 50)
```

## `std/collections`: `DaTrie` nullable `getOrFill`

```babble
def col = import("std/collections")
def tr = col.trie of int? ()
assert(tr.getOrFill("x", fn (): int? -> (null)) == null and not tr.containsKey("x"))
assert(tr.getOrFill("y", fn (k: string): int? -> (null)) == null and not tr.containsKey("y"))
assert(tr.getOrFill("x", fn (): int? -> (8))! == 8 and tr.getOrFill("y", fn (k): int? -> (k.length()))! == 1)
```

## `std/collections`: `Trie` and `MutableTrie` interface dispatch

```babble
def col = import("std/collections")
def tr = col.trie of int ()
tr.put("k", 50)
def rT = fn (t: col.Trie of int): int -> (t.getOrBuild("k", fn () -> (0)) + t.getOrBuild("ab", fn (k) -> (k.length())))
def fT = fn (t: mut col.MutableTrie of int): int -> (t.getOrFill("n1", fn () -> (7)) + t.getOrFill("n2", fn (k) -> (k.length())))
assert(rT(tr) == 52 and fT(tr) == 9 and tr.get("n1")! == 7)
```

## Default-arg and non-`calling` builders

```babble
def m = map of (string, double) ()
assert(m.getOrBuild("a", fn (): double -> (3)) == 3.0 and m.getOrFill("b", fn (k: string, s: int = 2): double -> (k.length() * s)) == 2.0)
def run0 = fn (x: map of (string, double), b: fn (): double): double -> (x.getOrBuild("c", b))
assert(run0(m, fn () -> (2.5)) == 2.5 and m.getOrBuild(key: "b", builder: fn () -> (9.0)) == 2.0)
```

## Mutable keys and non-lambda builder returning `mut` object

```babble
def Box = class (var x: int)
def m = map of (Box, mut Box) ()
def mk: fn (): mut Box = fn () -> (Box(9))
def k = Box(1)
def v = m.getOrBuild(k, mk)
assert(v.x == 9 and not m.containsKey(k))
```

## Java map subtypes: `ConcurrentHashMap` and `WeakHashMap` (JVM)

```skip
wasm: uses Java classes
babblebabble: uses Java classes
```

```babble
def cm: mut java.util.concurrent.ConcurrentHashMap of (string, int) = java.util.concurrent.ConcurrentHashMap()
assert(cm.getOrBuild("a", fn () -> (1)) == 1 and cm.getOrFill("a", fn (k) -> (k.length())) == 1)
def wm: mut java.util.WeakHashMap of (string, int) = java.util.WeakHashMap()
assert(wm.getOrBuild("k", fn () -> (2)) == 2 and wm.getOrFill("k", fn () -> (3)) == 3)
```

## Java map subtype: `java.util.LinkedHashMap` (JVM)

```skip
wasm: uses Java classes
babblebabble: uses Java classes
```

```babble
def lhm: mut java.util.LinkedHashMap of (string, int) = java.util.LinkedHashMap()
assert(lhm.getOrFill("x", fn () -> (4)) == 4 and lhm.getOrBuild("x", fn () -> (9)) == 4)
```

## Torn-off `getOrBuild` with bound method and overload set (JVM)

```skip
wasm: tear-off of synthetic map overload uses JVM Members dispatch
```

```babble
def Maker = class (def n: int) (def make = fn (): int -> (this.n))
def ov = overload (fn (): int -> (7), fn (n: int): int -> (n))
def ov1 = overload (fn (k: string): int -> (k.length()), fn (n: int): int -> (n))
def m = map of (string, int) ()
def gb = m.getOrBuild
assert(gb("a", Maker(5).make) == 5 and gb("b", ov) == 7 and gb("xyz", ov1) == 3)
```

## Core `map` and `sortedmap`: in-place growth, null replacement, and ordering

```babble
def m = map of (int, int?) ()
def sm = sortedmap of (int, int?) ()
for k in list(5, 1, 8, 3, 7, 2, 6, 4, 9, 0) do (
    assert(m.getOrFill(k, fn (x) -> (x * 10))! == k * 10)
    assert(sm.getOrFill(k, fn (x) -> (x * 10))! == k * 10)
)
sm.put(4, null)
assert(sm.getOrFill(4, fn () -> (44))! == 44 and sm.firstKey() == 0 and sm.lastKey() == 9 and sm.size() == 10)
```

## Single-lookup `getOrFill` on `col.linkedHashMap`: tombstones, null fill, and rehash

```babble
def c = import("std/collections")
def m = c.linkedHashMap of (int, int?) ()
for i in 0..<18 do (assert(m.getOrFill(i, fn (k) -> (k * 2))! == i * 2))
m.remove(3); m.put(5, null)
assert(m.getOrFill(3, fn () -> (30))! == 30 and m.getOrFill(5, fn () -> (50))! == 50)
assert(m.size() == 18 and m.get(3)! == 30 and m.get(5)! == 50)
```

## Single-lookup `getOrFill` on `col.treeMap`: AVL balance and null replacement

```babble
def c = import("std/collections")
def m = c.treeMap of (int, int?) ()
for k in list(10, 5, 15, 2, 7, 12, 20, 1, 3, 6, 8) do (assert(m.getOrFill(k, fn (x) -> (x * 3))! == k * 3))
m.put(7, null)
assert(m.getOrFill(7, fn (): int? -> (null)) == null and m.getOrFill(7, fn () -> (77))! == 77)
assert(m.size() == 11 and m.firstKey() == 1 and m.lastKey() == 20)
```

## Single-lookup `getOrFill` on `col.LruCache`: null replacement, promotion, and eviction

```babble
def c = import("std/collections")
def l = c.LruCache of (string, int?) (2)
l.put("a", null); l.put("b", 2)
assert(l.getOrFill("a", fn (): int? -> (null)) == null and l.getOrFill("a", fn () -> (1))! == 1)
assert(l.getOrFill("b", fn () -> (9))! == 2 and l.getOrFill("c", fn () -> (3))! == 3)
assert(not l.containsKey("a") and l.get("b")! == 2 and l.get("c")! == 3)
```

## Single-lookup `getOrFill` on `col.DaTrie`: branch, exact leaf, tail match, and tail split

```babble
def c = import("std/collections")
def t = c.trie of int? ()
assert(t.getOrFill("alpha", fn () -> (1))! == 1 and t.getOrFill("alps", fn (): int? -> (null)) == null)
assert(t.getOrFill("alps", fn () -> (2))! == 2 and t.getOrFill("alp", fn () -> (3))! == 3)
t.put("alpha", null); t.put("alp", null)
assert(t.getOrFill("alpha", fn () -> (10))! == 10 and t.getOrFill("alp", fn () -> (30))! == 30)
```

## Single-lookup `getOrFill` comparator count proof on `col.treeMap`

```babble
def c = import("std/collections")
var cmps = 0
def m = c.treeMap of (int, int) (fn axiom pure (a: int, b: int): int -> (cmps += 1; a - b))
for k in list(4, 2, 6, 1, 3, 5, 7) do (m.put(k, k))
cmps = 0
assert(m.getOrFill(8, fn () -> (80)) == 80)
assert(cmps <= 4)
```

## Compile-time rejection: `getOrFill` on `const` map

```babble
# skip babblebabble: expects a front-end error
def m = freeze(map of (string, int) ())
m.getOrFill("a", fn () -> (1))
```

```diagnostic
error[E0312]: Cannot call mut method getOrFill on const unique value
  --> <input>:2:1
   |
 2 | m.getOrFill("a", fn () -> (1))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Compile-time rejection: `io` builder in pure function via `getOrBuild`

```babble
# skip babblebabble: expects a front-end error
def f = fn (m: map of (string, int)): int -> (
    m.getOrBuild("a", fn io (): int -> (print("PWNED!"); 1))
)
print(f(map of (string, int) ()))
```

```diagnostic
error[E0301]: Function f violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:9
   |
 1 | | def f = fn (m: map of (string, int)): int -> (
 2 | |     m.getOrBuild("a", fn io (): int -> (print("PWNED!"); 1))
 3 | | )
   | |^
```

## Compile-time rejection: mutating `getOrBuild` result from `const map of (string, mut Box)`

```babble
# skip babblebabble: expects a front-end error
def Box = class (var x: int)
def f = fn (m: map of (string, mut Box)): int -> (
    def b = m.getOrBuild("a", fn () -> (Box(1)))
    b.x = 2
    b.x
)
print(f(map of (string, mut Box) ()))
```

```diagnostic
error[E0303]: Cannot mutate parameter m (field assignment .x): mark parameter as mut m
  --> <input>:4:5
   |
 4 |     b.x = 2
   |     ^^^^^^^

error[E0306]: Cannot assign to field .x through const borrowed reference
  --> <input>:4:5
   |
 4 |     b.x = 2
   |     ^^^^^^^
```
