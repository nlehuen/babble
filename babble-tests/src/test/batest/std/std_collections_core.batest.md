# Standard Library: `std/collections` Trees, Hash Tables, Lists, and Ordering (`BIP051-I3`)

Covers AVL tree growth, left/right rotations, 2-child removal, iteration, hash set/map rehashing and tombstones, deterministic hashing across primitive types, and `ArrayList` operations across JVM and portable implementations.

```babble
;; babble preamble
def col = import("std/collections")
def throws = fn io (f: fn io (): any?): bool -> (
    var ok = false
    try (f()) catch _ then (ok = true)
    ok
)
```

```skip
interpreter-lean: stuck: No such name: import; unsupported: char literal; unsupported: 'list'; unsupported: non-null assertion '!'; uns...
```

## `TreeMap` ascending and descending insertions trigger growth and rotations

```babble
def m = col.treeMap of (int, int)()
var i: int = 1
while i <= 20 then (m.put(i, i * 10); i += 1)
i = 40
while i > 20 then (m.put(i, i * 10); i -= 1)
m.put(25, 999); m.put(15, 155)
assert(m.size() == 40 and not m.isEmpty() and m.firstKey() == 1 and m.lastKey() == 40)
assert(m.get(25)! == 999 and m.getOrDefault(99, -1) == -1 and m.getOrDefault(15, -1) == 155)
```

## `TreeMap` LR/RL double rotations, 2-child removal, values, and `clear`

```babble
def m = col.treeMap of (int, string)()
for k in list(30, 10, 20, 50, 40, 60, 5, 15, 25, 35, 45) then (m.put(k, "v" + k))
assert(m.remove(20)! == "v20" and m.remove(50)! == "v50" and m.remove(5)! == "v5" and m.remove(99) == null)
assert(m.size() == 8 and m.values().size() == 8 and m.keySet().size() == 8)
m.clear()
assert(m.isEmpty() and throws(fn io (): any? -> (m.firstKey())))
```

## `TreeSet` iteration, `first`/`last`, removal, and empty errors

```babble
def s = col.treeSet of int()
for x in list(8, 3, 10, 1, 6, 14, 4, 7, 13) then (s.add(x))
assert(not s.add(6) and s.first() == 1 and s.last() == 14)
var sum: int = 0
for x in s then (sum += x)
assert(sum == 66 and s.remove(3) and not s.remove(99))
s.clear()
assert(s.isEmpty() and throws(fn io (): any? -> (s.first())) and throws(fn io (): any? -> (s.last())))
```

## `TreeSet` natural ordering across `long`, `double`, and `float`

```babble
def sl = col.treeSet of long(); sl.add(5L); sl.add(1L); sl.add(3L); assert(sl.first() == 1L and sl.last() == 5L)
def sd = col.treeSet of double(); sd.add(2.5); sd.add(-1.0); sd.add(0.5); assert(sd.first() == -1.0)
def sf = col.treeSet of float(); sf.add(float(3.0)); sf.add(float(1.0)); assert(sf.first() == float(1.0))
```

## `TreeSet` natural ordering across `char`, `bool`, and `string`

```babble
def sc = col.treeSet of char(); sc.add('z'); sc.add('a'); assert(sc.first() == 'a')
def sb = col.treeSet of bool(); sb.add(true); sb.add(false); assert(not sb.first())
def ms = col.treeMap of (string, int)()
ms.put("b", 2); ms.put("a", 1); ms.put("c", 3)
assert(ms.firstKey() == "a" and ms.lastKey() == "c")
```

## Custom reverse comparators on `TreeSet` and `TreeMap`

```babble
def rev = col.treeSet of int(fn (a: int, b: int): int -> (b - a))
rev.add(1); rev.add(5); rev.add(3)
assert(rev.first() == 5 and rev.last() == 1)
def rm = col.treeMap of (int, int)(fn (a: int, b: int): int -> (b - a))
rm.put(1, 10); rm.put(3, 30); assert(rm.firstKey() == 3)
rm.clear(); assert(throws(fn io (): any? -> (rm.lastKey())))
```

## `LinkedHashSet` growth/rehash, tombstones, iteration, and `clear`

```babble
def s = col.linkedHashSet of int()
assert(s.isEmpty())
var i: int = 0
while i < 24 then (assert(s.add(i)); i += 1)
assert(not s.add(5) and s.size() == 24 and s.remove(0) and s.remove(12) and s.remove(23) and not s.remove(99))
assert(s.add(12))
var n: int = 0
for _ in s then (n += 1)
assert(n == 22)
s.clear()
assert(s.isEmpty() and not s.contains(1))
```

## `LinkedHashMap` growth/rehash, `containsValue`, `getOrDefault`, views, and `clear`

```babble
def m = col.linkedHashMap of (int, string)()
var i: int = 0
while i < 24 then (m.put(i, "v" + i); i += 1)
assert(m.put(5, "FIVE")! == "v5" and m.containsValue("FIVE") and not m.containsValue("no"))
assert(m.getOrDefault(5, "x") == "FIVE" and m.getOrDefault(99, "x") == "x")
assert(m.keySet().size() == 24 and m.values().size() == 24 and m.remove(0)! == "v0")
m.clear(); assert(m.isEmpty())
```

## Deterministic hashing across primitive, reference, and `null` keys

```babble
def s = col.linkedHashSet of any?()
s.add(null); s.add(42); s.add(100L); s.add('k'); s.add(1.5); s.add(float(2.5)); s.add(true); s.add(false); s.add("abc")
assert(s.size() == 9 and s.contains(null) and s.contains(100L) and s.contains('k') and s.contains(1.5) and s.contains(float(2.5)))
assert(s.contains(true) and s.contains(false) and s.contains("abc") and not s.contains("missing"))
```

## `ArrayList` search, mutations, bounds errors, and `clear`

```babble
def a = col.arrayList of int()
assert(a.isEmpty())
var i: int = 0
while i < 12 then (a.add(i mod 4); i += 1)
assert(a.indexOf(2) == 2 and a.lastIndexOf(2) == 10 and a.indexOf(9) == -1 and a.lastIndexOf(9) == -1)
assert(a.contains(3) and not a.contains(9) and a.set(0, 77) == 0 and a.remove(int(0)) == 77)
assert(throws(fn io (): any? -> (a.get(-1))))
a.clear(); assert(a.isEmpty())
```

## Collection algorithms: `sort`, `binarySearch`, `reverse`, `swap`, `fill`, `copyOf`

```babble
def xs = list(5, 2, 8, 1, 9, 3, 7, 4, 6, 0)
col.sort(xs)
assert(xs.get(0) == 0 and xs.get(9) == 9 and col.binarySearch(xs, 7) == 7 and col.binarySearch(xs, 99) < 0)
col.reverse(xs); col.swap(xs, 0, 9); assert(xs.get(0) == 0)
def cp = col.copyOf(xs); col.fill(cp, 3); assert(cp.size() == 10 and cp.get(0) == 3)
```

## `sortArray` and `ArrayList.set` bounds error

```babble
def arr = array of int (3); arr.set(0, 3); arr.set(1, 1); col.sortArray(arr); assert(arr.get(0) == 0)
def a = col.arrayList of int()
assert(throws(fn io (): any? -> (a.set(0, 1))) and throws(fn io (): any? -> (a.remove(int(0)))))
```

## `TreeSet` iteration, CME, exhaustion, and `TreeMap` free-list reuse

```babble
def s = col.treeSet of int()
assert(s.isEmpty() and not s.contains(1))
s.add(20); s.add(10); s.add(30); s.add(25); s.add(22)
assert(s.size() == 5 and not s.isEmpty() and s.contains(22))
def it = s.iterator()
var sum = 0
while it.hasNext() then (sum += it.next())
assert(sum == 107 and throws(fn io (): any? -> (it.next())))
```

## `TreeSet` CME, left-only delete, and `TreeMap` reuse/compare types

```babble
def s = col.treeSet of int(); s.add(10); s.add(5); s.add(20); s.add(15); s.add(12)
def it = s.iterator(); s.add(99)
assert(throws(fn io (): any? -> (it.next())))
assert(s.remove(20) and s.remove(15) and s.remove(10) and s.add(7))
def td = col.treeSet of double(); td.add(2.0); td.add(1.0); assert(td.remove(2.0) and td.add(3.0))
```

## `TreeSet` across `float`, `char`, and `bool`

```babble
def tf = col.treeSet of float(); tf.add(float(2.0)); tf.add(float(1.0)); tf.add(float(3.0)); tf.add(float(2.0))
def tc = col.treeSet of char(); tc.add('b'); tc.add('a'); tc.add('c'); tc.add('b')
def tb = col.treeSet of bool(); tb.add(true); tb.add(false); tb.add(true)
assert(tf.first() == float(1.0) and tc.last() == 'c' and not tb.first())
```

## `MapEntry`, non-comparable `TreeSet`, and `ArrayList` iterator exhaustion

```babble
def me = col.MapEntry("k", 7); assert(me.getKey() == "k" and me.getValue() == 7)
def Box = class (def x: int) ()
def bad = col.treeSet of Box()
assert(throws(fn io (): any? -> (bad.add(Box(1)); bad.add(Box(2)))))
def a = col.arrayList of int(); a.add(10); a.add(20)
def it = a.iterator(); assert(it.next() == 10 and it.next() == 20 and throws(fn io (): any? -> (it.next())))
```

## `LinkedHashSet` iterators, CME, and exhaustion

```babble
def s = col.linkedHashSet of int(); s.add(1); s.add(2)
def it: mut borrowed Iterator of int = s.iterator(); assert(it.next() == 1); s.add(3)
assert(throws(fn io (): any? -> (it.next())))
def it2: mut borrowed Iterator of int = s.iterator(); it2.next(); it2.next(); it2.next()
assert(throws(fn io (): any? -> (it2.next())))
```

## `LinkedHashMap` empty checks, head/middle/tail removal, and slot reuse

```babble
def m = col.linkedHashMap of (int, int)()
assert(m.isEmpty() and m.get(1) == null and m.remove(1) == null and not m.containsKey(1))
var i = 0; while i < 12 then (m.put(i, i * 10); i += 1)
assert(not m.isEmpty() and m.containsKey(5) and m.remove(0) == 0 and m.remove(6) == 60 and m.remove(11) == 110)
m.put(0, 1); m.put(12, 120); assert(m.get(0) == 1 and m.size() == 11)
```

## Hash set keys of different numeric kinds stay distinct like java.util (BIP032 round 23)

The portable hash tables compared keys with Babble's numeric `==`, merging `1`, `1L`, `byte(1)` and `1.0` on WebAssembly; they now compare like `Object.equals` (`col_list.keyEq`).

```babble
def s = col.linkedHashSet of any()
s.add(1); s.add(1L); s.add(byte(1)); s.add(short(1)); s.add(1.0f); s.add(1.0); s.add(0); s.add(0.0)
assert(s.size() == 8)
```

## Hash map keys of different numeric kinds stay distinct like java.util (BIP032 round 23)

```babble
def m = col.linkedHashMap of (any, int)()
m.put(1, 1); m.put(1L, 2)
assert(m.size() == 2 and m.get(1) == 1 and m.get(1L) == 2)
```

## List search matches neither another numeric kind nor -0.0 for 0.0, but matches NaN (BIP032 round 23)

```babble
def l = col.arrayList of any?()
def nan = 0.0 / 0.0
l.add(1); l.add(1.0); l.add(-0.0); l.add(nan)
assert(l.indexOf(1L) == -1 and not l.contains(1.0f) and l.indexOf(1.0) == 1)
assert(l.indexOf(0.0) == -1 and l.indexOf(nan) == 3 and not l.contains(null))
```

## Hash set holds one NaN, and 0.0 apart from -0.0 (BIP032 round 23)

```babble
def s = col.linkedHashSet of any?()
def nan = 0.0 / 0.0
s.add(nan); s.add(nan); s.add(0.0); s.add(-0.0); s.add(null); s.add(null); s.add("1"); s.add('1')
assert(s.size() == 6 and s.contains(nan) and not s.contains(1))
```
