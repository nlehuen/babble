# Standard Library: `std/collections` Extra Structures (`BIP051-I3`)

Covers `Deque`, `PriorityQueue` (including natural ordering across primitive types and growth), `BitSet` (word growth, `and`/`or`/`xor`, `bitAnd`/`bitOr`/`bitXor`, `clear`/`clearAll`/`flip`), and `LruCache` (eviction, promotion, removal, and `clear`).

```babble
# babble preamble
def col = import("std/collections")
def throws = fn io (f: fn io (): any?): bool -> (
    var ok = false
    try (f()) catch _ (ok = true)
    ok
)
```

```skip
interpreter-lean: unsupported: non-null assertion '!'; stuck: No such name: import; unsupported: 'array'; unsupported: char literal; un...
```

## `Deque` growth, wrap-around, `peekFirst`/`peekLast`, iteration, and `clear`

```babble
def d = col.Deque of int()
assert(d.isEmpty() and d.peekFirst() == null and d.peekLast() == null and d.popFirst() == null and d.popLast() == null)
var i: int = 0
while i < 20 do (d.pushLast(i); i += 1)
d.pushFirst(-1)
var s: int = 0
for x in d do (s += x)
assert(s == 189 and d.peekFirst()! == -1 and d.peekLast()! == 19)
assert(d.popFirst()! == -1 and d.popLast()! == 19); d.clear()
```

## `PriorityQueue` growth, custom comparator, `peek`, `pop`, and `clear`

```babble
def pq = col.PriorityQueue of int()
assert(pq.isEmpty() and pq.peek() == null and pq.pop() == null)
var i: int = 20
while i > 0 do (pq.push(i); i -= 1)
assert(pq.size() == 20 and pq.peek()! == 1 and pq.pop()! == 1 and pq.pop()! == 2)
pq.clear(); assert(pq.isEmpty())
def mq = col.PriorityQueue of int(fn (a: int, b: int): int -> (b - a))
mq.push(3); mq.push(9); mq.push(1); assert(mq.pop()! == 9)
```

## `PriorityQueue` natural ordering across `long`, `double`, and `float`

```babble
def pl = col.PriorityQueue of long(); pl.push(5L); pl.push(1L); pl.push(3L); assert(pl.pop()! == 1L)
def pd = col.PriorityQueue of double(); pd.push(2.5); pd.push(-1.0); assert(pd.pop()! == -1.0)
def pf = col.PriorityQueue of float(); pf.push(float(3.0)); pf.push(float(1.0)); assert(pf.pop()! == float(1.0))
```

## `PriorityQueue` natural ordering across `char`, `bool`, and `string` plus `Deque` iterator error

```babble
def pc = col.PriorityQueue of char(); pc.push('z'); pc.push('a'); assert(pc.pop()! == 'a')
def pb = col.PriorityQueue of bool(); pb.push(true); pb.push(false); assert(not pb.pop()!)
def ps = col.PriorityQueue of string(); ps.push("b"); ps.push("a"); assert(ps.pop()! == "a")
def it = col.Deque of int().iterator()
assert(not it.hasNext() and throws(fn io (): any? -> (it.next())))
```

## `BitSet` multi-word growth, `get`/`set`/`clear`/`flip`, `cardinality`, and `clearAll`

```babble
def bs = col.BitSet(16)
assert(bs.isEmpty() and not bs.get(0) and not bs.get(200) and bs.length() == 0)
bs.set(0); bs.set(65); bs.set(130); bs.flip(130); bs.flip(66)
assert(bs.get(0) and bs.get(65) and not bs.get(130) and bs.cardinality() == 3 and bs.length() == 67)
bs.clear(65); bs.clear(500); assert(not bs.get(65) and bs.cardinality() == 2)
bs.clearAll(); assert(bs.isEmpty())
```

## `BitSet` functional and in-place `and`, `or`, `xor` across mismatched word counts

```babble
def a = col.BitSet(64); a.set(1); a.set(2); a.set(100)
def b = col.BitSet(64); b.set(2); b.set(3); b.set(140)
assert(a.bitOr(b).cardinality() == 5 and a.bitAnd(b).cardinality() == 1 and a.bitXor(b).cardinality() == 4)
a.or(b); assert(a.get(140))
a.xor(b); assert(a.get(1) and not a.get(2))
a.and(b); assert(a.isEmpty())
```

## `BitSet` negative index rejection

```babble
def bs = col.BitSet(64)
assert(throws(fn io (): any? -> (bs.get(-1))) and throws(fn io (): any? -> (bs.set(-1))))
assert(throws(fn io (): any? -> (bs.clear(-1))) and throws(fn io (): any? -> (bs.flip(-1))))
```

## `LruCache` promotion, eviction, update, `remove`, and `clear`

```babble
def c = col.LruCache of (string, int)(2)
assert(c.capacity() == 2 and c.size() == 0 and c.get("a") == null and c.remove("a") == null)
c.put("a", 1); c.put("b", 2); assert(c.get("a")! == 1)
c.put("c", 3); assert(not c.containsKey("b") and c.containsKey("a") and c.containsKey("c"))
assert(c.put("a", 10)! == 1 and c.remove("a")! == 10)
c.clear(); assert(c.size() == 0)
```

## `LruCache` middle/tail removals and invalid capacity rejection

```babble
def c = col.LruCache of (int, int)(3)
c.put(1, 10); c.put(2, 20); c.put(3, 30)
assert(c.remove(2)! == 20 and c.remove(1)! == 10 and c.remove(3)! == 30 and c.size() == 0)
assert(throws(fn io (): any? -> (col.LruCache of (int, int)(0))))
```

## `PriorityQueue` growth, scalar comparators, and non-comparable rejection

```babble
def pq = col.PriorityQueue of int()
var i = 20
while i > 0 do (pq.push(i); i -= 1)
assert(pq.size() == 20 and pq.pop() == 1)
def pf = col.PriorityQueue of float(); pf.push(float(2.0)); pf.push(float(1.0)); pf.push(float(2.0)); assert(pf.pop() == float(1.0))
def pc = col.PriorityQueue of char(); pc.push('b'); pc.push('a'); pc.push('b'); assert(pc.pop() == 'a')
```

## `PriorityQueue` `double`, `long`, and non-comparable throw

```babble
def pd = col.PriorityQueue of double(); pd.push(2.0); pd.push(1.0); pd.push(2.0); assert(pd.pop() == 1.0)
def pl = col.PriorityQueue of long(); pl.push(2L); pl.push(1L); pl.push(2L); assert(pl.pop() == 1L)
def Box = class (def x: int)
def pb = col.PriorityQueue of Box(); pb.push(Box(1))
assert(throws(fn io (): any? -> (pb.push(Box(2)))))
```

## `PriorityQueue` is unchanged when a comparison throws

```babble
def cmp = fn (a: int, b: int): int -> (
    if a == 99 or b == 99 then (throw exception("bad"))
    a - b
)
def pq = col.PriorityQueue of int(cmp)
for x in list(5, 3, 8, 1, 2) do (pq.push(x))
assert(throws(fn io (): any? -> (pq.push(99))) and pq.size() == 5 and pq.peek() == 1)
def out = list of int ()
while not pq.isEmpty() do (out.add(pq.pop()!))
assert(out == list(1, 2, 3, 5, 8))
```

## `PriorityQueue.pop` keeps every element when a comparison throws

```babble
# 2 and 3 are incomparable, which only shows when `pop` compares them.
def cmp = fn (a: int, b: int): int -> (
    if a + b == 5 then (throw exception("bad"))
    a - b
)
def pq = col.PriorityQueue of int(cmp)
for x in list(1, 2, 3) do (pq.push(x))
assert(throws(fn io (): any? -> (pq.pop())) and pq.size() == 3 and pq.peek() == 1)
pq.push(0)
assert(pq.pop() == 0 and pq.size() == 3 and pq.peek() == 1)
```

## `Deque.pushFirst` grow, `BitSet(0)`, and `LruCache` head-hit paths

```babble
def d = col.Deque of int(); assert(d.isEmpty())
var i = 0; while i < 10 do (d.pushFirst(i); i += 1)
assert(not d.isEmpty() and d.popFirst() == 9)
def b0 = col.BitSet(0); def b1 = col.BitSet(1); b1.set(0)
b1.or(b0); b1.xor(b0); assert(not b1.isEmpty() and b0.wordAt(5) == 0L)
def c = col.LruCache of (int, int)(2); c.put(1, 10); assert(c.get(1) == 10 and c.put(1, 20) == 10)
```

## `col_algos` `sortBy` empty, `binarySearch` left half, and `sortArray` int

```babble
def empty = list of int (); col.sortBy(empty, fn (a: int, b: int): int -> (a - b))
def xs = list(1, 3, 5, 7, 9)
assert(col.binarySearch(xs, 1) == 0 and col.binarySearch(xs, 2) < 0)
def i1 = array of int (1); col.sortArray(i1)
def i5 = array of int (5); i5.set(0, 3); i5.set(1, 1); i5.set(2, 5); i5.set(3, 2); i5.set(4, 4)
col.sortArray(i5); assert(i5.get(0) == 1 and i5.get(4) == 5)
```

## `col_algos` `sortArray` over `long` arrays

```babble
def l1 = array of long (1); col.sortArray(l1)
def l5 = array of long (5); l5.set(0, 3L); l5.set(1, 1L); l5.set(2, 5L); l5.set(3, 2L); l5.set(4, 4L)
col.sortArray(l5); assert(l5.get(0) == 1L and l5.get(4) == 5L)
```

## `col_algos` `sortArray` over `double` arrays

```babble
def d1 = array of double (1); col.sortArray(d1)
def d5 = array of double (5); d5.set(0, 3.0); d5.set(1, 1.0); d5.set(2, 5.0); d5.set(3, 2.0); d5.set(4, 4.0)
col.sortArray(d5); assert(d5.get(0) == 1.0 and d5.get(4) == 5.0)
```

## `col_algos` `sortArray` over `string` arrays

```babble
def s1 = array of string.of("a"); col.sortArray(s1)
def s5 = array of string.of("c", "a", "e", "b", "d")
col.sortArray(s5)
assert(s5.get(0) == "a" and s5.get(2) == "c" and s5.get(4) == "e")
```
