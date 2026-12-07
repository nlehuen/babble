# Stdlib collections, func, and sys edge cases

Covers `LinkedHashMap` key/value views, `PriorityQueue` growth and `Comparable` items, `BitSet`/`LruCache`/`Deque` edge paths, `std/func` `distinct`/`chunked`, and `std/sys` `Lcg32`/`BumpArena`/`Rng`/`HeapMemoryBuffer`/`SysErrorKind` paths.

```babble
;; babble preamble
def col = import("std/collections")
def sys = import("std/sys")
def K = class (def v: int) implements Comparable of K (
    def compareTo = fn (other: K): int -> (this.v - other.v)
)
```

## LinkedHashMap keySet, values, and TreeMap Comparable keys

```babble
def m = col.linkedHashMap of (string, int)()
m.put("a", 1); m.put("b", 2)
assert(m.keySet().size() == 2 and m.values().size() == 2)
def tm = col.treeMap of (K, int)()
tm.put(K(2), 20); tm.put(K(1), 10); tm.put(K(3), 30)
assert(tm.size() == 3 and tm.get(K(2))! == 20)
```

## PriorityQueue growth and Comparable ordering

```babble
def pq = col.PriorityQueue of int()
assert(pq.isEmpty() and pq.size() == 0)
var i = 20
while i > 0 then (pq.push(i); i -= 1)
assert(not pq.isEmpty() and pq.size() == 20 and pq.pop() == 1)
def pk = col.PriorityQueue of K()
pk.push(K(5)); pk.push(K(2)); pk.push(K(2))
assert(pk.pop()!.v == 2)
```

## Deque and LruCache accessors

```babble
def dq = col.Deque of int()
assert(dq.isEmpty() and dq.size() == 0)
dq.pushLast(1); assert(not dq.isEmpty() and dq.size() == 1)
def lru = col.LruCache of (int, int)(2)
lru.put(1, 10); lru.put(2, 20); lru.put(1, 11)
assert(lru.capacity() == 2 and lru.size() == 2 and lru.get(1)! == 11)
```

## BitSet mismatched widths

```babble
def b1 = col.BitSet(16); b1.set(1); b1.set(10)
def b2 = col.BitSet(140); b2.set(1); b2.set(130)
def ba = b2.bitAnd(b1)
b1.or(b2); assert(b1.get(130) and ba.get(1) and not ba.get(130))
b1.xor(b2); assert(not b1.get(130) and b1.get(10))
```

## Lcg32 and Rng nextBool

```babble
def lcg = sys.Lcg32(42)
var ok = lcg.nextInt() != 0
var i = 0
while i < 20 then (
    def d = lcg.nextDouble(); def r = lcg.nextRange(1.0, 2.0)
    if d < 0.0 or r < 1.0 or r > 2.0 then (ok = false)
    i += 1
)
def rng = sys.Rng(7L)
var bt = false; var bf = false; i = 0
while i < 20 then (if rng.nextBool() then (bt = true) else (bf = true); i += 1)
assert(ok and bt and bf)
```

## BumpArena used and SysErrorKind valueOf

```babble
def alloc = sys.SystemAllocator()
def arena = sys.BumpArena(alloc.alloc(64))
assert(arena.used() == 0)
assert(sys.SysErrorKind.valueOf("NOT_FOUND") == sys.SysErrorKind.NOT_FOUND)
assert(sys.SysErrorKind.valueOf("OTHER") == sys.SysErrorKind.OTHER)
```

## HeapMemoryBuffer copyTo and copyFrom bounds

```babble
def b1 = sys.SystemAllocator().alloc(4)
def buf = array of byte(4)
var e1 = false; try (b1.copyTo(-1, buf, 0, 1)) catch e then (e1 = true)
var e2 = false; try (b1.copyFrom(0, buf, -1, 1)) catch e then (e2 = true)
var e3 = false; try (b1.copyTo(0, buf, 0, 5)) catch e then (e3 = true)
var e4 = false; try (b1.copyFrom(0, buf, 0, 5)) catch e then (e4 = true)
assert(e1 and e2 and e3 and e4)
```

## std/func distinct on float/null and exact-multiple chunked

```babble
def fnMod = import("std/func")
def d = fnMod.distinct(list of any?(1.5f, 1.5f, null, null, 2.5f))
def s = fnMod.seq(list(1, 2, 3, 4)).chunked(2).toList()
def noneOk = fnMod.seq(list(1, 2, 3)).none(fn (x: int): bool -> (x > 5))
assert(d.size() == 3 and s.size() == 2 and noneOk)
```
