# Core collections: list, set, sortedset, map, sortedmap, entry, C of T (...), variance, and is-checks

References: BIP011 (§5, BIP011-D1, BIP011-D8), BIP012 (`of` type application)

```skip
interpreter-lean: expects a front-end error; unsupported: 'list'; unsupported: 'sortedmap'; unsupported: Java interfaces; unsupported: ...
```

## Case 1

```babble
# skip babblebabble: expects front-end warnings
def a = list of int ()
a.add(10)
a.add(20)
def b = list of int? (1, null, 3)
def c: mut list of int = list()
c.add(7)
def d = list(1, 2.5)
def e = set("a", null)
def f = set(1, 2, 1)
assert(a.size() == 2 and b.get(1) == null and c.get(0) == 7)
assert(d.get(0) == 1.0 and e.size() == 2 and f.size() == 2)
```

```diagnostic
warning[W0007]: Duplicate set element in set(...): 1
  --> <input>:9:19
   |
 9 | def f = set(1, 2, 1)
   |             - first occurrence here
   |                   ^ duplicate element
```

## Case 2

```babble
def g = map(entry("x", 1), entry("y", 2))
def h = map of (string, int) ()
h.put("k", 9)
def ent = entry(value: 42, key: "ans")
assert(g.get("y") == 2 and h.get("k") == 9)
assert(ent.getKey() == "ans" and ent.getValue() == 42)
```

## Error: Missing type: cannot infer type arguments for list

```babble
# skip babblebabble: expects a front-end error
def xs = list()
```

```diagnostic
error[E0206]: Missing type: cannot infer type arguments for list
  --> <input>:1:10
   |
 1 | def xs = list()
   |          ^^^^^^
```

## Case 4

```babble
def capList: mut list of int = list(capacity: 4)
capList.add(1)
def capSet: mut set of string = set(capacity: 4)
capSet.add("hi")
def capMap: mut map of (string, int) = map(capacity: 4)
capMap.put("a", 5)
assert(capList.size() == 1 and capSet.size() == 1 and capMap.get("a") == 5)
```

## Case 5

```babble
def ints = list(1, 2, 3)
def widenedCopy: mut list of int? = list(from: ints)
widenedCopy.add(null)
def m1 = map(entry("a", 1))
def m2: mut map of (string, int?) = map(from: m1)
m2.put("b", null)
assert(widenedCopy.size() == 4 and m2.get("b") == null)
```

## Error: java.lang.IllegalArgumentException: Illegal Capacity: -1

```babble
def bad: list of int = list(capacity: -1)
```

```error
java.lang.IllegalArgumentException: Illegal Capacity: -1
```

## Case 7

```babble
# skip babblebabble: uses Java classes
def Item = record (id: int) implements java.lang.Comparable of Item (
    def compareTo = fn (other: Item): int -> ( this.id - other.id )
)
def ss1 = sortedset(3, 1, 2)
def ss2 = sortedset(Item(2), Item(1))
assert(ss1.first() == 1 and ss2.first().id == 1)
```

## Case 8

```babble
# skip wasm: not portable: java.util.Comparator
def desc = fn (x: int, y: int): int -> ( y - x )
def ssDesc = sortedset(comparator: desc)
ssDesc.add(1); ssDesc.add(3); ssDesc.add(2)
def ssFrom = sortedset(from: list(1, 3, 2), comparator: desc)
assert(ssDesc.first() == 3 and ssFrom.first() == 3)
```

## Case 9

```babble
# skip wasm: not portable: java.util.Comparator
def sm1 = sortedmap(entry("b", 2), entry("a", 1))
def smDesc = sortedmap of (string, int) (comparator: fn (x: string, y: string): int -> ( y.compareTo(x) ))
smDesc.put("a", 1)
smDesc.put("b", 2)
assert(sm1.firstKey() == "a" and smDesc.firstKey() == "b")
```

## Static Comparable check rejects nullable keys when comparator: is omitted

```babble
# skip babblebabble: expects a front-end error
def ssNull = sortedset(1, null)
```

```diagnostic
error[E0222]: Type error: int? is not Comparable (pass comparator: ...)
  --> <input>:1:14
   |
 1 | def ssNull = sortedset(1, null)
   |              ^^^^^^^^^^^^^^^^^^
```

## Static Comparable check rejects unordered class when comparator: is omitted

```babble
# skip babblebabble: expects a front-end error
def Plain = class (def n: int)
def smBad: sortedmap of (Plain, int) = sortedmap()
```

```diagnostic
error[E0222]: Type error: Plain is not Comparable (pass comparator: ...)
  --> <input>:2:40
   |
 2 | def smBad: sortedmap of (Plain, int) = sortedmap()
   |                                        ^^^^^^^^^^^
```

## Case 12

```babble
def smNullVal: mut sortedmap of (string, int?) = sortedmap()
smNullVal.put("k", null)
assert(smNullVal.containsKey("k") and smNullVal.get("k") == null)
```

## Case 13

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.ArrayDeque
def dq = java.util.ArrayDeque of string ()
dq.add("first")
def Box of T = class (def value: T)
def bx = Box of (int | string) ("hi")
def id of T = fn (x: T): T -> ( x )
def d: double = id of double (1)
def emp = java.util.Collections.emptyList of string ()
assert(dq.peek() == "first" and bx.value == "hi" and d == 1.0 and emp.size() == 0)
```

## Error: Wrong number of type arguments: expected 1, got 2

```babble
# skip babblebabble: expects a front-end error
def bad = list of (int, string) ()
```

```diagnostic
error[E0204]: Wrong number of type arguments: expected 1, got 2
  --> <input>:1:19
   |
 1 | def bad = list of (int, string) ()
   |                   ^^^^^^^^^^^^^
```

## Mutable collection invariance (BIP011-D8)

```babble
# skip babblebabble: expects a front-end error
def xs: mut list of int = list(1, 2)
def ys: mut list of int? = xs
```

```diagnostic
error[E0201]: Type error: expected list(int?), got list(int)
  --> <input>:2:28
   |
 2 | def ys: mut list of int? = xs
   |         ---------------- expected type declared here
   |                            ^^
```

## Mutable generic class invariance (BIP011-D8)

```babble
# skip babblebabble: expects a front-end error
def Box of T = class (var value: T)
def b1: mut Box of int = Box(1)
def b2: mut Box of any = b1
```

```diagnostic
error[E0201]: Type error: expected Box(any), got Box(int)
  --> <input>:3:26
   |
 3 | def b2: mut Box of any = b1
   |         -------------- expected type declared here
   |                          ^^
```

## Covariance on immutable record, const shared entry, and java.util.Optional

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.Optional.of
def Pair of (A, B) = record (a: A, b: B)
def p1: Pair of (int, string) = Pair(1, "ok")
def p2: Pair of (any, any?) = p1
def e1: entry of (string, int) = entry("k", 7)
def e2: entry of (any, int?) = e1
def o1 = java.util.Optional.of("hi")
def o2: java.util.Optional of any = o1
assert(p2.a == 1 and e2.getValue() == 7 and o2.get() == "hi")
```

## Covariance on non-mut (borrowed) collection parameter

```babble
# skip babblebabble: expects front-end warnings
def checkBorrow = fn (xs: list of any?): bool -> ( xs == xs )
def nums = list(1, 2, 3)
assert(checkBorrow(nums))
```

```diagnostic
warning[W0013]: Self-comparison using '==' ('xs')
  --> <input>:1:52
   |
 1 | def checkBorrow = fn (xs: list of any?): bool -> ( xs == xs )
   |                                                    ^^^^^^^^ both sides of '==' are identical
```

## Case 19

```babble
# skip babblebabble: expects front-end warnings
def items: list of int | string = list(10, 20)
def r1 = if items is list then ( items.get(0) ) else ( 0 )
def s: any = sortedset(1, 2)
def m: any = sortedmap(entry("a", 1))
def e: any = entry("k", 9)
assert(r1 == 10 and s is set and s is sortedset)
assert(m is map and m is sortedmap and e is entry and not ("no" is list))
```

```diagnostic
warning[W0004]: Impossible type test: string can never be list of any?
  --> <input>:7:60
   |
 7 | assert(m is map and m is sortedmap and e is entry and not ("no" is list))
   |                                                            ^^^^^^^^^^^^ always false
```

## Case 20

```babble
def hs = (set of int)(capacity: 4); hs.add(1)
def hm = (map of (string, int))(capacity: 4); hm.put("k", 2)
def ss1 = (sortedset of int)(from: list(3, 1, 2))
def sm1 = (sortedmap of (string, int))(from: map(entry("b", 2), entry("a", 1)))
assert(hs.size() == 1 and hm.get("k") == 2 and ss1.first() == 1 and sm1.firstKey() == "a")
```

## Case 21

```babble
# skip babblebabble: uses Java classes
def Score = record (n: int) implements java.lang.Comparable of Score (
    def compareTo = fn (other: Score): int -> (this.n - other.n)
)
def ss = (sortedset of Score)(from: list(Score(20), Score(10)))
def sm = (sortedmap of (Score, string))(from: map(entry(Score(2), "two"), entry(Score(1), "one")))
assert(ss.first() == Score(10) and sm.firstKey() == Score(1))
```

## Case 22

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def e1 = entry(value: 9, key: "k")
def e2 = (entry of (string, int))("m", 7)
def revInt = freeze(java.util.Comparator(fn (a: int, b: int): int -> (b - a)))
def ss1 = (sortedset of int)(comparator: revInt); ss1.add(1); ss1.add(3)
def ss2 = (sortedset of int)(comparator: revInt, from: list(1, 3))
assert(e1.getKey() == "k" and e2.getValue() == 7 and ss1.first() == 3 and ss2.first() == 3)
```

## Case 23

```babble
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.*
def revStr = freeze(java.util.Comparator(fn (a: string, b: string): int -> (b.compareTo(a))))
def sm1 = (sortedmap of (string, int))(comparator: revStr); sm1.put("a", 1); sm1.put("z", 2)
def sm2 = (sortedmap of (string, int))(comparator: revStr, from: map(entry("a", 1), entry("z", 2)))
assert(sm1.firstKey() == "z" and sm2.firstKey() == "z")
```

## Error: No such parameter: capacity

```babble
# skip babblebabble: expects a front-end error
sortedmap(capacity: 4)
```

```diagnostic
error[E0220]: No such parameter: capacity
  --> <input>:1:1
   |
 1 | sortedmap(capacity: 4)
   | ^^^^^^^^^^^^^^^^^^^^^^
```

## Error: No such parameter: foo

```babble
# skip babblebabble: expects a front-end error
entry(foo: 1, bar: 2)
```

```diagnostic
error[E0220]: No such parameter: foo
  --> <input>:1:1
   |
 1 | entry(foo: 1, bar: 2)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: No such parameter: capacity (2)

```babble
# skip babblebabble: expects a front-end error
sortedset(capacity: 4)
```

```diagnostic
error[E0220]: No such parameter: capacity
  --> <input>:1:1
   |
 1 | sortedset(capacity: 4)
   | ^^^^^^^^^^^^^^^^^^^^^^
```

## Error: No such parameter: comparator

```babble
# skip babblebabble: expects a front-end error
list(comparator: null)
```

```diagnostic
error[E0220]: No such parameter: comparator
  --> <input>:1:1
   |
 1 | list(comparator: null)
   | ^^^^^^^^^^^^^^^^^^^^^^
```

## Error: No such parameter: comparator (2)

```babble
# skip babblebabble: expects a front-end error
map(comparator: null)
```

```diagnostic
error[E0220]: No such parameter: comparator
  --> <input>:1:1
   |
 1 | map(comparator: null)
   | ^^^^^^^^^^^^^^^^^^^^^
```

## Error: Type error: expected map, got int

```babble
# skip babblebabble: expects a front-end error
sortedmap(from: 123)
```

```diagnostic
error[E0201]: Type error: expected map, got int
  --> <input>:1:17
   |
 1 | sortedmap(from: 123)
   |                 ^^^
```

## Error: Type error: expected java.lang.Iterable, got int

```babble
# skip babblebabble: expects a front-end error
sortedset(from: 123)
```

```diagnostic
error[E0233]: Type error: expected java.lang.Iterable, got int
  --> <input>:1:17
   |
 1 | sortedset(from: 123)
   |                 ^^^
```

## Error: Missing parameter: key

```babble
# skip babblebabble: expects a front-end error
entry()
```

```diagnostic
error[E0220]: Missing parameter: key
  --> <input>:1:1
   |
 1 | entry()
   | ^^^^^^^
```

## Error: Missing parameter: value

```babble
# skip babblebabble: expects a front-end error
entry(1)
```

```diagnostic
error[E0220]: Missing parameter: value
  --> <input>:1:1
   |
 1 | entry(1)
   | ^^^^^^^^
```

## Error: Too many parameters: 2 declared, 3 given

```babble
# skip babblebabble: expects a front-end error
entry(1, 2, 3)
```

```diagnostic
error[E0220]: Too many parameters: 2 declared, 3 given
  --> <input>:1:1
   |
 1 | entry(1, 2, 3)
   | ^^^^^^^^^^^^^^
```

## Error: No such parameter: foo (2)

```babble
# skip babblebabble: expects a front-end error
list(foo: 1)
```

```diagnostic
error[E0220]: No such parameter: foo
  --> <input>:1:1
   |
 1 | list(foo: 1)
   | ^^^^^^^^^^^^
```
