# Standard Library: std/collections (`BIP051-I4`)

```skip
interpreter-lean: stuck: No such name: import; unsupported: 'list'; unsupported: 'int'; unsupported: non-null assertion '!'; unsupporte...
```

## ArrayList add, get, set, remove, and iteration

```babble
def col = import("std/collections")
def xs: mut col.ArrayList of int = col.arrayList()
xs.add(10); xs.add(20); xs.add(30)
xs.set(1, 25)
def removed = xs.remove(int(0))
var sum = 0
for x in xs then (sum += x)
print(removed, xs.size(), xs.get(0), sum)
```

```stdout
1022555
```

## ArrayList growth and clear

```babble
def col = import("std/collections")
def xs: mut col.ArrayList of int = col.arrayList()
for i in 0..19 then (xs.add(i))
def n = xs.size()
def last = xs.get(19)
xs.clear()
print(n, last, xs.isEmpty())
```

```stdout
2019true
```

## LinkedHashSet insertion order and removal

```babble
def col = import("std/collections")
def s: mut col.LinkedHashSet of string = col.linkedHashSet()
s.add("b"); s.add("a"); s.add("c"); s.add("a")
s.remove("a")
s.add("a")
var out = ""
for x in s then (out += x)
print(s.size(), s.contains("b"), out)
```

```stdout
3truebca
```

## LinkedHashMap put, overwrite, remove, rehash

```babble
def col = import("std/collections")
def m: mut col.LinkedHashMap of (string, int) = col.linkedHashMap()
for i in 0..19 then (m.put("k" + i, i))
def old = m.put("k5", 500)
def rem = m.remove("k0")
print(m.size(), old, rem, m.get("k5"), m.containsKey("k0"))
```

```stdout
1950500false
```

## TreeSet natural ordering and custom comparator

```babble
def col = import("std/collections")
def s: mut col.TreeSet of int = col.treeSet()
for v in list(5, 1, 9, 3, 7, 1) then (s.add(v))
var asc = ""
for x in s then (asc += "" + x)
def desc: mut col.TreeSet of int = col.treeSet(fn (a: int, b: int): int -> (b - a))
for v in list(2, 8, 4) then (desc.add(v))
var d = ""
for x in desc then (d += "" + x)
print(asc, ":", d)
```

```stdout
13579:842
```

## TreeMap sorted keys, deletion, and custom comparator

```babble
def col = import("std/collections")
def m: mut col.TreeMap of (int, string) = col.treeMap()
m.put(3, "c"); m.put(1, "a"); m.put(4, "d"); m.put(2, "b")
def rem = m.remove(2)
var out = ""
for k in m.keySet() then (out += m.get(k)!)
print(m.size(), rem, out)
```

```stdout
3bacd
```

## Fail-fast concurrent modification during iteration

```babble
def col = import("std/collections")
def xs: mut col.ArrayList of int = col.arrayList()
xs.add(1); xs.add(2); xs.add(3)
var caught = false
try (
    for x in xs then (
        if x == 1 then (xs.add(4))
    )
) catch _ then (
    caught = true
)
print(caught)
```

```stdout
true
```

## Deque ring wraparound, growth, and iteration

```babble
def col = import("std/collections")
def dq: mut col.Deque of int = col.Deque()
for i in 0..9 then (dq.pushLast(i))
def a = dq.popFirst()
def b = dq.popFirst()
dq.pushFirst(99)
def c = dq.popLast()
var sum = 0
for x in dq then (sum += x)
print(a, b, c, dq.size(), sum)
```

```stdout
0198134
```

## PriorityQueue natural min-heap and custom max-heap

```babble
def col = import("std/collections")
def pq: mut col.PriorityQueue of int = col.PriorityQueue()
for v in list(5, 2, 8, 1, 4) then (pq.push(v))
var asc = ""
while not pq.isEmpty() then (asc += "" + pq.pop()!)
def mx: mut col.PriorityQueue of int = col.PriorityQueue(fn (a: int, b: int): int -> (b - a))
for v in list(5, 2, 8) then (mx.push(v))
print(asc, ":", mx.pop(), mx.pop(), mx.pop())
```

```stdout
12458:852
```

## BitSet operations and bitwise operator overloads

```babble
def col = import("std/collections")
def a = col.BitSet()
a.set(1); a.set(65); a.set(130)
def b = col.BitSet()
b.set(65); b.set(70)
def u = a | b
def i = a & b
def x = a ^ b
a.flip(1)
print(a.cardinality(), u.cardinality(), i.cardinality(), x.cardinality(), u.length())
```

```stdout
2413131
```

## LruCache eviction and access promotion

```babble
def col = import("std/collections")
def c: mut col.LruCache of (string, int) = col.LruCache(2)
c.put("a", 1); c.put("b", 2)
def hit = c.get("a")
c.put("c", 3)
print(hit, c.containsKey("a"), c.containsKey("b"), c.containsKey("c"), c.size())
```

```stdout
1truefalsetrue2
```

## Algorithms: sort, sortBy, binarySearch, reverse, swap, fill, copyOf

```babble
def col = import("std/collections")
def xs = list(4, 1, 3, 2)
def cp = col.copyOf(xs)
col.sort(xs)
def found = col.binarySearch(xs, 3)
def miss = col.binarySearch(xs, 5)
col.reverse(xs)
col.swap(xs, 0, 3)
col.fill(cp, 9)
print(xs.get(0), xs.get(3), found, miss, cp.get(0))
```

```stdout
142-59
```

## Algorithms: sortArray overloads

```babble
def c = import("std/collections")
def ai = array of int.of(3, 1, 2)
def al = array of long.of(9L, 2L)
def ad = array of double.of(3.5, 1.2)
def sa = array of string.of("z", "a")
c.sortArray(ai); c.sortArray(al); c.sortArray(ad); c.sortArray(sa)
print(ai.get(0), al.get(0), ad.get(0), sa.get(0))
```

```stdout
121.2a
```

## Algorithms: sortBy stability

```babble
def col = import("std/collections")
def xs = list("b1", "a1", "b2", "a2")
col.sortBy(xs, fn (a: string, b: string): int -> (a.substring(0, 1).compareTo(b.substring(0, 1))))
print(xs.get(0), xs.get(1), xs.get(2), xs.get(3))
```

```stdout
a1a2b1b2
```
