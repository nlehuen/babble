# User implementations of the open collection interfaces (`list`, `set`, `sortedset`, `map`, `sortedmap`, `entry`)

References: `BIP106` (`BIP106-D1`–`BIP106-D9`), `BIP032`, `BIP043`, `BIP053`.

```babble
# babble module=ro_cols.ba
export def Squares = record (n: int) implements list of int (
    def size = fn (): int -> (this.n)
    def get = fn (i: int): int -> (i * i)
)
export def KV = record (k: string, v: int) implements entry of (string, int) (
    def getKey = fn (): string -> (this.k)
    def getValue = fn (): int -> (this.v)
)
export def PairSet = record (a: int, b: int) implements set of int (
    def size = fn (): int -> (if this.a == this.b then (1) else (2))
    def contains = fn (v: any?): bool -> (v == this.a or v == this.b)
    def iterator = fn (): mut borrowed Iterator of int -> (
        (if this.a == this.b then (list(this.a)) else (list(this.a, this.b))).iterator()
    )
)
```

```babble
# babble module=sorted_cols.ba
export def asAny = fn (v: any): any -> (v)
export def DescSet = class (def vals: list of int) implements sortedset of int (
    def size = fn (): int -> (this.vals.size())
    def contains = fn (v: any?): bool -> (this.vals.contains(v))
    def iterator = fn (): mut borrowed Iterator of int -> (this.vals.iterator())
    def comparator = fn nothrow (): Comparator? of int -> (fn (a: int, b: int): int -> (b - a))
)
```

```babble
# babble module=ro_map.ba
def ro = import("ro_cols.ba")
export def E = type entry of (string, int)
export def OneSet = record (k: string, v: int) implements set of E (
    def size = fn (): int -> (1)
    def contains = fn (o: any?): bool -> (o == ro.KV(this.k, this.v))
    def iterator = fn (): mut borrowed Iterator of E -> ((list of E)(ro.KV(this.k, this.v)).iterator())
)
export def SingleMap = record (k: string, v: int) implements map of (string, int) (
    def size = fn (): int -> (1)
    def containsKey = fn (k: any?): bool -> (k == this.k)
    def get = fn (k: any?): int? -> (if k == this.k then (this.v) else (null))
    def entrySet = fn nothrow (): set of E -> (OneSet(this.k, this.v))
)
```

```babble
# babble module=mut_list.ba
export def BufList = class () implements list of int (
    private def buf: mut array of int = array of int (8)
    private var len: int = 0
    def size = fn (): int -> (this.len)
    def get = fn (i: int): int -> (this.buf.at(i))
    def set = fn mut (i: int, v: int): int -> (def old = this.buf.at(i); this.buf.at(i) = v; old)
    def add = fn mut (i: int, v: int): void -> (
        var j = this.len
        while j > i do (this.buf.at(j) = this.buf.at(j - 1); j -= 1)
        this.buf.at(i) = v; this.len += 1
    )
    def removeAt = fn mut (i: int): int -> (
        def old = this.buf.at(i); var j = i
        while j + 1 < this.len do (this.buf.at(j) = this.buf.at(j + 1); j += 1)
        this.len -= 1; old
    )
)
```

```babble
# babble module=mut_set.ba
export def MiniSet = class () implements set of int (
    private var m: int = 0
    def size = fn (): int -> (var c = 0; for i in 0..<30 do (c += (this.m >>> i) & 1); c)
    def contains = fn (v: any?): bool -> (v is int and v in 0..<30 and ((this.m >>> v) & 1) != 0)
    def iterator = fn (): mut borrowed Iterator of int -> (
        def out = list of int ()
        for i in 0..<30 do (if ((this.m >>> i) & 1) != 0 then (out.add(i)))
        out.iterator()
    )
    def add = fn mut (v: int): bool -> (
        def b = 1 << v; if (this.m & b) != 0 then (false) else (this.m |= b; true)
    )
    def remove = fn mut (v: any?): bool -> (
        if v is int and v in 0..<30 and ((this.m >>> v) & 1) != 0 then (this.m &= ~(1 << v); true) else (false)
    )
)
```

```babble
# babble module=mut_map.ba
def rm = import("ro_map.ba")
export def TinyMap = class () implements map of (string, int) (
    private var k: string? = null
    private var v: int = 0
    private var es: set of rm.E = set of rm.E ()
    def size = fn (): int -> (if this.k != null then (1) else (0))
    def containsKey = fn (x: any?): bool -> (x != null and x == this.k)
    def get = fn (x: any?): int? -> (if x != null and x == this.k then (this.v) else (null))
    def put = fn mut (x: string, y: int): int? -> (
        def o = this.get(x); this.k = x; this.v = y; this.es = rm.OneSet(x, y); o
    )
    def remove = fn mut (x: any?): int? -> (
        def o = this.get(x); if o != null then (this.k = null; this.es = set of rm.E ()); o
    )
    def entrySet = fn nothrow (): set of rm.E -> (this.es)
)
```

```babble
# babble module=desc_map.ba
def r = import("ro_cols.ba")
def E = type entry of (string, int)
def Two = record () implements set of E (
    def size = fn (): int -> (2)
    def contains = fn (o: any?): bool -> (o == r.KV("b", 2) or o == r.KV("a", 1))
    def iterator = fn (): mut borrowed Iterator of E -> ((list of E)(r.KV("b", 2), r.KV("a", 1)).iterator())
)
export def DescMap = class () implements sortedmap of (string, int) (
    def size = fn (): int -> (2)
    def containsKey = fn (k: any?): bool -> (k == "b" or k == "a")
    def get = fn (k: any?): int? -> (if k == "b" then (2) else if k == "a" then (1) else (null))
    def entrySet = fn nothrow (): set of E -> (Two())
    def comparator = fn nothrow (): Comparator? of string -> (fn (a: string, b: string): int -> (b.compareTo(a)))
)
```

```babble
# babble module=sub_list.ba
export def LabeledList = interface extends list of int (
    def label: fn (): string
    def hasZero = fn (): bool -> (super(list).contains(0))
)
export def StepList = record (n: int, step: int) implements LabeledList (
    def label = fn (): string -> ("s:" + this.step)
    def size = fn (): int -> (this.n)
    def get = fn (i: int): int -> (i * this.step)
    def contains = fn (v: any?): bool -> (super(LabeledList).contains(v))
)
export def EchoEntry = class (def k: string, def v: int) implements entry of (string, int) (
    def getKey = fn (): string -> (this.k)
    def getValue = fn (): int -> (this.v)
    def setValue = fn (nv: int): int -> (this.v + nv)
)
```

```babble
# babble module=null_map.ba
export def E = type entry of (string, int?)
export def KVn = record (k: string, v: int?) implements entry of (string, int?) (
    def getKey = fn (): string -> (this.k)
    def getValue = fn (): int? -> (this.v)
)
export def OneNullSet = record () implements set of E (
    def size = fn (): int -> (1)
    def contains = fn (o: any?): bool -> (o == KVn("n", null))
    def iterator = fn (): mut borrowed Iterator of E -> ((list of E)(KVn("n", null)).iterator())
)
export def NullMap = record () implements map of (string, int?) (
    def size = fn (): int -> (1)
    def containsKey = fn (k: any?): bool -> (k == "n")
    def get = fn (_k: any?): int? -> (null)
    def entrySet = fn nothrow (): set of E -> (OneNullSet())
)
```

```skip
interpreter-lean: unsupported: 'import'; unsupported: open collection interfaces; expects a front-end error
```

## User read-only list: iteration, indexing, membership, and defaults

```babble
def ro = import("ro_cols.ba")
def sq: list of int = ro.Squares(4)
var sum = 0
for x in sq do (sum += x)
assert(sum == 14 and sq.at(3) == 9 and 4 in sq and 5 not in sq)
assert(sq.indexOf(4) == 2 and sq.lastIndexOf(9) == 3 and sq.getFirst() == 0 and sq.getLast() == 9)
assert(sq.subList(1, 3) == list(1, 4))
```

## User read-only list: spread and copying factories

```babble
def ro = import("ro_cols.ba")
def joinInts = fn (xs: int...): string -> (var s = ""; for x in xs do (s = s + x + ","); s)
def sq: list of int = ro.Squares(4)
assert(joinInts(...sq) == "0,1,4,9," and list(from: sq) == list(0, 1, 4, 9))
assert(sq.copy() == sq and sq.slice(1, 3) == list(1, 4) and sq.toArray() == (array of int).of(0, 1, 4, 9))
```

## User mutable list: add, set, remove, compound at, and clear

```babble
def mc = import("mut_list.ba")
def xs: mut list of int = mc.BufList()
assert(xs.add(10) and xs.add(30))
xs.add(1, 20); xs.at(1) += 5
assert(xs == list(10, 25, 30) and xs.removeAt(0) == 10 and xs.remove(int(0)) == 25)
xs.clear(); assert(xs.isEmpty() and xs == list of int ())
```

## User mutable string list: value-based `OpenList.remove` hit and miss

```babble
# babble module=mut_slist.ba
export def SB = class (var n: int, def v: string) implements list of string (
    def size = fn (): int -> (this.n); def get = fn (_i: int): string -> (this.v)
    def set = fn mut (_i: int, s: string): string -> (s); def add = fn mut (_i: int, _s: string): void -> ()
    def removeAt = fn mut (_i: int): string -> (this.n = 0; this.v)
)
```

```babble
def m = import("mut_slist.ba")
def s: mut list of string = m.SB(1, "hi")
assert(not s.remove("no") and s.remove("hi") and s.isEmpty())
```

## User read-only and mutable set implementations

```babble
def ro = import("ro_cols.ba")
def mc = import("mut_set.ba")
def ps: shared set of int = ro.PairSet(2, 5)
def ms: mut set of int = mc.MiniSet()
assert(ms.addAll(ps) and not ms.add(2) and 5 in ms and ms == set(2, 5) and set(2, 5) == ps)
assert(set(from: ps) == ms and ps.copy() == set(2, 5) and ms.remove(2) and ms == ro.PairSet(5, 5))
```

## User sortedset implementation with nothrow comparator and copying

```babble
def sc = import("sorted_cols.ba")
def hasCmp = fn nothrow (s: sortedset of int): bool -> (s.comparator() != null)
def ds: sortedset of int = sc.DescSet(list(9, 5, 1))
def cp = sortedset(from: ds)
assert(hasCmp(ds) and ds.comparator()!.compare(1, 9) == 8 and ds.first() == 9 and ds.last() == 1)
assert(sc.asAny(ds) is sortedset and "" + ds == "[9, 5, 1]" and cp == ds and ds == cp)
```

## User read-only map implementation and nothrow views

```babble
def rm = import("ro_map.ba")
def ok = fn nothrow (m: map of (string, int)): bool -> (
    def _ = m.entrySet(); def _ = m.keySet(); def _ = m.values(); true
)
def sm: map of (string, int) = rm.SingleMap("a", 10)
assert(ok(sm) and "a" in sm and sm.containsValue(10) and sm.getOrBuild("b", fn () -> (20)) == 20)
assert(sm == map(entry("a", 10)) and map(from: sm) == sm)
```

## User mutable map implementation with putAll and getOrFill

```babble
def mm = import("mut_map.ba")
def tm: mut map of (string, int) = mm.TinyMap()
tm.putAll(map(entry("a", 10)))
assert(tm.get("a") == 10 and tm.remove("a") == 10 and tm.isEmpty())
assert(tm.getOrFill("bb", fn (k: string): int -> (k.length() * 10)) == 20 and tm.get("bb") == 20)
```

## User sortedmap implementation with nothrow comparator and copying

```babble
def m = import("desc_map.ba")
def ok = fn nothrow (x: sortedmap of (string, int)): bool -> (x.comparator() != null)
def d: sortedmap of (string, int) = m.DescMap()
def c = sortedmap(from: d)
assert(ok(d) and d.comparator()!.compare("a", "b") > 0 and d.firstKey() == "b" and d.lastKey() == "a")
assert(d == map(entry("a", 1), entry("b", 2)) and "" + d == "{b=2, a=1}" and c == d and d == c)
```

## User entry implementations: symmetric equality, hash, and setValue

```babble
def ro = import("ro_cols.ba")
def sub = import("sub_list.ba")
def e1: entry of (string, int) = ro.KV("x", 7)
def e2: mut entry of (string, int) = sub.EchoEntry("x", 7)
assert(e1 == entry("x", 7) and entry("x", 7) == e1 and e2 == e1 and e1 == e2)
assert(e1.hashCode() == entry("x", 7).hashCode() and e2.setValue(2) == 9 and "" + e1 == "x=7")
```

## Interface extending an open collection, super call, and open-collection arrays

```babble
def ro = import("ro_cols.ba")
def sub = import("sub_list.ba")
def sl: shared sub.LabeledList = sub.StepList(3, 5)
def arr = (array of (list of int)).of(sl, ro.Squares(3), list(0, 5, 10))
assert(sl.label() == "s:5" and sl.hasZero() and sl.contains(10))
assert(arr.at(0) == arr.at(2) and arr.at(1) == list(0, 1, 4))
```

## Pattern matching: list sequence patterns and record destructuring

```babble
def ro = import("ro_cols.ba")
def desc = fn (xs: list of int): string -> (
    match xs
        case is list() then ("0")
        case is list(def a, def b, ...def r) then ("" + a + ":" + b + ":" + r.size())
        else ("1")
)
def raw = ro.Squares(4)
def rec = match raw case is ro.Squares(4) then (true) else (false)
assert(desc(ro.Squares(0)) == "0" and desc(raw) == "0:1:2" and rec)
```

## Symmetric content equality and map or set hashing across implementations

```babble
def ro = import("ro_cols.ba")
def u: shared list of int = ro.Squares(2)
def b = list(0, 1)
assert(u == b and b == u and u.equals(b) and u.hashCode() == b.hashCode() and u.toString() == "[0, 1]")
assert(map(entry(u, "hit")).get(b) == "hit" and set(u).contains(b))
```

## Self-referential open list cycle formatting

```babble
def CycleList = class () implements list of any? (
    def size = fn (): int -> (1)
    def get = fn (_i: int): any? -> (this)
)
assert("" + CycleList() == "[(this Collection)]")
```

## Portable ArrayList passes directly as mut list

```babble
def col = import("std/collections")
def pushTwo = fn (xs: mut list of int): void -> (xs.add(1); xs.add(2))
def al = col.arrayList of int ()
pushTwo(al)
assert(al == list(1, 2) and list(1, 2) == al and "" + al == "[1, 2]")
```

## Portable LinkedHashSet and LinkedHashMap pass directly as mut set and mut map

```babble
def col = import("std/collections")
def fill = fn (s: mut set of string, m: mut map of (string, int)): void -> (s.add("a"); m.put("k", 42))
def lhs = col.linkedHashSet of string ()
def lhm = col.linkedHashMap of (string, int) ()
fill(lhs, lhm)
assert(lhs == set("a") and set("a") == lhs and lhm == map(entry("k", 42)) and map(entry("k", 42)) == lhm)
```

## Portable TreeSet passes directly as sortedset

```babble
def c = import("std/collections")
def firstOf = fn (s: sortedset of int): int -> (s.first())
def ts = c.treeSet of int ()
ts.add(5); ts.add(2)
assert(ts == sortedset(2, 5) and sortedset(2, 5) == ts and firstOf(ts) == 2)
```

## Portable TreeMap and MapEntry pass directly as sortedmap and entry

```babble
def c = import("std/collections")
def show = fn (m: sortedmap of (int, int), e: entry of (int, int)): string -> ("" + m.lastKey() + ":" + e)
def tm = c.treeMap of (int, int) ()
tm.put(1, 10); tm.put(9, 90)
assert(tm == sortedmap(entry(1, 10), entry(9, 90)) and show(tm, c.MapEntry(7, 8)) == "9:7=8")
```

## Adversarial negative size on open list

```babble
def NegList = record () implements list of int (
    def size = fn (): int -> (-3)
    def get = fn (_i: int): int -> (99)
)
def nl: list of int = NegList()
var n = 0
for _ in nl do (n += 1)
assert(nl.size() < 0 and n == 0 and "" + nl == "[]")
```

## Adversarial throwing get on open list

```babble
def BoomList = record () implements list of int (
    def size = fn (): int -> (1)
    def get = fn (_i: int): int -> (throw exception("boom-get"))
)
def msg = try ("" + BoomList()) catch e: exception (e.getMessage())
assert(msg == "boom-get")
```

## Adversarial lying contains vs iterator on open set

```babble
def LyingSet = record () implements set of int (
    def size = fn (): int -> (1)
    def contains = fn (_v: any?): bool -> (false)
    def iterator = fn (): mut borrowed Iterator of int -> (list(7).iterator())
)
def ls: set of int = LyingSet()
var seen = 0
for x in ls do (seen += x)
assert(7 not in ls and seen == 7)
```

## Closed built-in array cannot be implemented

```babble
def Bad = class () implements array of int ()
```

```diagnostic
error[E0122]: Cannot implement closed built-in type: array
  --> <input>:1:31
   |
 1 | def Bad = class () implements array of int ()
   |                               ^^^^^^^^^^^^
```

## Closed built-in tuple cannot be implemented

```babble
def Bad = record () implements tuple of (int, int)
```

```diagnostic
error[E0122]: Cannot implement closed built-in type: tuple
  --> <input>:1:32
   |
 1 | def Bad = record () implements tuple of (int, int)
   |                                ^^^^^^^^^^^^^^^^^^^
```

## Closed built-in tensor cannot be extended by an interface

```babble
def Bad = interface extends tensor of (float, 4) ()
```

```diagnostic
error[E0122]: Cannot extend closed built-in type: tensor
  --> <input>:1:29
   |
 1 | def Bad = interface extends tensor of (float, 4) ()
   |                             ^^^^^^^^^^^^^^^^^^^^
```

## Missing required read member on open list is rejected

```babble
def Incomplete = class () implements list of int (
    def size = fn (): int -> (0)
)
```

```diagnostic
error[E0121]: Incomplete does not implement list.get
  --> <input>:1:18
   |
 1 | | def Incomplete = class () implements list of int (
 2 | |     def size = fn (): int -> (0)
 3 | | )
   | |^
```

## Class implementing open list cannot override equals

```babble
def CustomEq = class () implements list of int (
    def size = fn (): int -> (0)
    def get = fn (i: int): int -> (i)
    def equals = fn (_o: any?): bool -> (true)
)
```

```diagnostic
error[E0121]: CustomEq cannot override list.equals: collection equals is defined by contents
  --> <input>:4:5
   |
 4 |     def equals = fn (_o: any?): bool -> (true)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Record implementing open list cannot override equals

```babble
def RecEq = record () implements list of int (
    def size = fn (): int -> (0)
    def get = fn (i: int): int -> (i)
    def equals = fn (_o: any?): bool -> (true)
)
```

```diagnostic
error[E0121]: RecEq cannot override list.equals: collection equals is defined by contents
  --> <input>:4:5
   |
 4 |     def equals = fn (_o: any?): bool -> (true)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Read-only open list cannot bind to mut list variable

```babble
def RoList = class (def n: int) implements list of int (
    def size = fn (): int -> (this.n)
    def get = fn (i: int): int -> (i)
)
def xs: mut list of int = RoList(3)
```

```diagnostic
error[E0312]: Cannot use read-only list RoList as mut list: implement set, add, removeAt
  --> <input>:5:1
   |
 5 | def xs: mut list of int = RoList(3)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Read-only record open list cannot pass to mut list parameter

```babble
def ro = import("ro_cols.ba")
def push = fn (xs: mut list of int): void -> (xs.add(1); ())
push(ro.Squares(3))
```

```diagnostic
error[E0312]: Cannot use read-only list Squares as mut list: implement set, add, removeAt
  --> <input>:3:6
   |
 3 | push(ro.Squares(3))
   |      ^^^^^^^^^^^^^
```

## Read-only open map cannot call omitted put directly

```babble
# skip babblebabble: reports a different diagnostic
def rm = import("ro_map.ba")
def m = rm.SingleMap("a", 1)
m.put("b", 2)
```

```diagnostic
error[E0312]: Cannot call mut method put on read-only map SingleMap: implement put, remove
  --> <input>:3:1
   |
 3 | m.put("b", 2)
   | ^^^^^
```

## Read-only open entry cannot convert to mut entry

```babble
def ro = import("ro_cols.ba")
def e: mut entry of (string, int) = ro.KV("a", 1)
```

```diagnostic
error[E0312]: Cannot use read-only entry KV as mut entry: implement setValue
  --> <input>:2:1
   |
 2 | def e: mut entry of (string, int) = ro.KV("a", 1)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Read-only open list rejects index assignment through at

```babble
# skip babblebabble: reports a different diagnostic
def ro = import("ro_cols.ba")
def xs = ro.Squares(2)
xs.at(0) = 9
```

```diagnostic
error[E0312]: Cannot call mut method set on read-only list Squares: implement set, add, removeAt
  --> <input>:3:1
   |
 3 | xs.at(0) = 9
   | ^^^^^^^^
```

## Open entry rejects mutable field that violates Sync

```babble
def BadEntry = class (var v: int) implements entry of (string, int) (
    def getKey = fn (): string -> ("k")
    def getValue = fn (): int -> (this.v)
)
```

```diagnostic
error[E0205]: BadEntry does not satisfy Sync, declared by entry: member 'v' is not Sync
  --> <input>:1:16
   |
 1 | | def BadEntry = class (var v: int) implements entry of (string, int) (
 2 | |     def getKey = fn (): string -> ("k")
 3 | |     def getValue = fn (): int -> (this.v)
 4 | | )
   | |^
```

## Local open list capturing mutable enclosing state violates Send

```babble
# skip babblebabble: accepts an invalid program
def leak = fn (): list of int -> (
    var n = 1
    def Local = class () implements list of int (
        def size = fn (): int -> (n)
        def get = fn (_i: int): int -> (n)
    )
    Local()
)
```

```diagnostic
error[E0205]: Local does not satisfy Send, declared by list: captures enclosing state
  --> <input>:3:17
   |
 3 | |     def Local = class () implements list of int (
 4 | |         def size = fn (): int -> (n)
 5 | |         def get = fn (_i: int): int -> (n)
 6 | |     )
   | |^
```

## Open collection size is not nothrow

```babble
def len = fn nothrow (xs: list of int): int -> (xs.size())
```

```diagnostic
error[E0307]: Function len declared nothrow violates nothrow guarantee
  --> <input>:1:11
   |
 1 | def len = fn nothrow (xs: list of int): int -> (xs.size())
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                 --------- call to 'size' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'size' is not nothrow
```

## A guarded index does not prove that a user list returns, so its catch must stay

```babble
def Bad = class () implements list of int (
    def size = fn (): int -> (3)
    def get = fn (i: int): int -> (throw exception("boom"))
)
def counted = fn (xs: list of int): int -> (
    var n = 0
    for i in 0..<xs.size() do (try (n += xs.at(i)) catch (n += 100))
    n
)
assert(counted(Bad()) == 300 and counted(list(4, 5)) == 9)
```

## Direct concrete-type helper calls on open list defaults

```babble
def ro = import("ro_cols.ba"); def mc = import("mut_list.ba")
def sq = ro.Squares(3); def bl = mc.BufList()
assert(sq.toArray() == (array of int).of(0, 1, 4) and sq.slice(0, 2) == list(0, 1) and sq.copy() == list(0, 1, 4))
assert(bl.addAll(list(1, 3)) and bl.addAll(1, list(2)) and bl == list(1, 2, 3))
```

## Direct concrete-type helper calls on open set defaults

```babble
def ms = import("mut_set.ba"); def sc = import("sorted_cols.ba")
def st = ms.MiniSet(); def ds = sc.DescSet(list(9, 1))
st.add(4); st.clear(); assert(st.isEmpty() and ds.getFirst() == 9 and ds.getLast() == 1 and ds.copy() == set(9, 1))
```

## Direct concrete-type helper calls on open map defaults

```babble
def rm = import("ro_map.ba"); def mm = import("mut_map.ba")
def sm = rm.SingleMap("a", 10); def tm = mm.TinyMap(); tm.put("a", 1)
assert(sm.getOrDefault("a", 0) == 10 and sm.getOrDefault("z", 7) == 7 and sm.getOrBuild("z", fn () -> (5)) == 5)
assert(sm.keySet() == set("a") and sm.values() == list(10) and tm.getOrFill("b", fn () -> (2)) == 2)
tm.clear(); assert(tm.isEmpty())
```

## Read-only sub-interface cannot bind to mut sub-interface variable

```babble
def sub = import("sub_list.ba")
def bad: mut sub.LabeledList = sub.StepList(2, 3)
```

```diagnostic
error[E0312]: Cannot use read-only list StepList as mut list: implement set, add, removeAt
  --> <input>:2:1
   |
 2 | def bad: mut sub.LabeledList = sub.StepList(2, 3)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Read-only open list cannot bind to mut intersection target

```babble
def Tag = interface (def tag: fn (): int)
def RoTagged = record () implements Tag, list of int (
    def tag = fn (): int -> (1)
    def size = fn (): int -> (0)
    def get = fn (i: int): int -> (i)
)
def bad: mut (Tag & list of int) = RoTagged()
```

```diagnostic
error[E0312]: Cannot use read-only list RoTagged as mut list: implement set, add, removeAt
  --> <input>:7:1
   |
 7 | def bad: mut (Tag & list of int) = RoTagged()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Open map `values` indexing and `containsValue`

```babble
def rm = import("ro_map.ba")
def sm = rm.SingleMap("a", 10); def vv = sm.values()
assert(vv.get(0) == 10 and sm.containsValue(10) and not sm.containsValue(99))
def ok1 = try (vv.get(-1); false) catch (true); def ok2 = try (vv.get(2); false) catch (true)
assert(ok1 and ok2)
```

## Empty open sorted set `first` and empty open list `getFirst` throw

```babble
def ro = import("ro_cols.ba"); def sc = import("sorted_cols.ba")
def es = sc.DescSet(list()); def el = ro.Squares(0)
def ok1 = try (es.first(); false) catch (true); def ok2 = try (el.getFirst(); false) catch (true)
assert(ok1 and ok2)
```

## Open list `indexOf`, `lastIndexOf`, and `subList`

```babble
def ro = import("ro_cols.ba")
def sq = ro.Squares(4); def sub = sq.subList(1, 3)
assert(sq.indexOf(9) == 3 and sq.indexOf(99) == -1 and sq.lastIndexOf(4) == 2 and sq.lastIndexOf(99) == -1)
assert(sub.size() == 2 and sub.get(1) == 4)
```

## Open collection empty `addAll` and float/null `elemEq`

```babble
def ro = import("ro_cols.ba"); def mc = import("mut_list.ba"); def ms = import("mut_set.ba")
def bl = mc.BufList(); def st = ms.MiniSet(); def empty = list of int ()
assert(not bl.addAll(empty) and not bl.addAll(0, empty) and not st.addAll(empty))
assert(bl.addAll(ro.Squares(2)) and bl.addAll(1, ro.Squares(1)) and st.addAll(ro.Squares(2)))
st.clear(); assert(st.isEmpty())
```

## Open list `subList` bounds checks

```babble
def ro = import("ro_cols.ba")
def sq = ro.Squares(3); def sub = sq.subList(0, 2)
assert(try (sub.get(-1); false) catch (true) and try (sub.get(5); false) catch (true))
assert(try (sq.subList(-1, 1); false) catch (true) and try (sq.subList(2, 1); false) catch (true))
```

## Open map `putAll`, `clear`, and float/null `elemEq`

```babble
def rm = import("ro_map.ba"); def mm = import("mut_map.ba")
def tm = mm.TinyMap(); tm.putAll(rm.SingleMap("a", 10)); tm.clear(); assert(tm.isEmpty())
def nan = 0.0 / 0.0; def fs = list(1.5, nan)
assert(fs.contains(1.5) and fs.contains(nan) and not fs.contains(null))
```

## Bound-method selection on open collection object protocol

```babble
def ro = import("ro_cols.ba")
def sq = ro.Squares(2); def eqFn = sq.equals; def hcFn = sq.hashCode; def tsFn = sq.toString
assert(eqFn(list(0, 1)) and hcFn() == list(0, 1).hashCode() and tsFn() == "[0, 1]")
```

## Entry equality, hashing, formatting, and branch join with read-only open list

```babble
def ro = import("ro_cols.ba")
def e1 = entry("a", 1); def e2 = entry("a", 2)
assert(e1 != e2 and e1.hashCode() != 0 and "" + e1 == "a=1")
assert(map(entry("k", null)) != map(entry("z", null)))
def pick = fn (c: bool): list of int -> (if c then (ro.Squares(2)) else (list(7, 8)))
assert(pick(true) == list(0, 1) and pick(false) == list(7, 8))
```

## Read-only open list rejected inside container of `mut list`

```babble
# skip babblebabble: accepts an invalid program
def ro = import("ro_cols.ba")
def xs: list of (mut list of int) = list(ro.Squares(2))
```

```diagnostic
error[E0303]: Type error: expected list(mut list(int)), got list(mut Squares)
  --> <input>:2:37
   |
 2 | def xs: list of (mut list of int) = list(ro.Squares(2))
   |                                     ^^^^^^^^^^^^^^^^^^^
```

## `removeAt` mutating stored element violates `shallow` guarantee of `list`

```babble
# skip babblebabble: reports a different diagnostic
def B = class (var v: int); def MB = type mut shared B
def Bad = class () implements list of (mut B) (
    private def b: mut B = B(1)
    def size = fn (): int -> (1); def get = fn (_i: int): MB -> (this.b)
    def set = fn mut (_i: int, _x: MB): MB -> (this.b); def add = fn mut (_i: int, _x: MB): void -> ()
    def removeAt = fn mut (_i: int): MB -> (this.b.v += 1; this.b)
)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to mut shared (return)
  --> <input>:4:65
   |
 4 |     def size = fn (): int -> (1); def get = fn (_i: int): MB -> (this.b)
   |                                                                 ^^^^^^^^

error[E0311]: Type error: expected mut (_index: int, _element: shared B): B, got mut (_i: int, _x: mut shared B): mut shared B
  --> <input>:5:5
   |
 5 |     def set = fn mut (_i: int, _x: MB): MB -> (this.b); def add = fn mut (_i: int, _x: MB): void -> ()
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: Function set violates pure guarantee of axiom java.util.List.set
  --> <input>:5:15
   |
 5 |     def set = fn mut (_i: int, _x: MB): MB -> (this.b); def add = fn mut (_i: int, _x: MB): void -> ()
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.List.set is trusted, not verified: callers rely on it for every implementation

error[E0312]: Type error: expected overload (fn mut (element: shared B): bool, fn mut (_index: int, _element: shared B): null), got overload (fn mut (element: shared B): bool, fn mut (_i: int, _x: mut shared B): null)
  --> <input>:5:57
   |
 5 |     def set = fn mut (_i: int, _x: MB): MB -> (this.b); def add = fn mut (_i: int, _x: MB): void -> ()
   |                                                         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0501]: Function add violates pure guarantee of axiom java.util.List.add
  --> <input>:5:67
   |
 5 |     def set = fn mut (_i: int, _x: MB): MB -> (this.b); def add = fn mut (_i: int, _x: MB): void -> ()
   |                                                                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.List.add is trusted, not verified: callers rely on it for every implementation

error[E0501]: Function removeAt violates shallow guarantee of axiom java.util.List.remove
  --> <input>:6:20
   |
 6 |     def removeAt = fn mut (_i: int): MB -> (this.b.v += 1; this.b)
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.List.remove is trusted, not verified: callers rely on it for every implementation
```

## Direct `OpenMap.getOrDefault` and `containsValue` on nullable-value user map

```babble
def nm = import("null_map.ba"); def rm = import("ro_map.ba")
literally (
    def m = nm.NullMap(); def sm = rm.SingleMap("a", 7)
    assert(m.getOrDefault("n", 9) == null and m.getOrDefault("z", 9) == 9)
    assert(sm.getOrDefault("a", 0) == 7 and sm.containsValue(7) and not sm.containsValue(8))
)
```

## Direct `OpenList` empty and bounds error branches

```babble
def ro = import("ro_cols.ba")
def t = fn io (f: fn io (): any?): bool -> (try (f(); false) catch (true))
literally (
    def z = ro.Squares(0)
    assert(t(fn io (): any? -> (z.getLast())) and t(fn io (): any? -> (z.iterator().next())))
    assert(t(fn io (): any? -> (ro.Squares(3).subList(2, 1))))
)
```

## Direct empty `OpenSortedSet.last` error branch

```babble
def sc = import("sorted_cols.ba")
def t = fn io (f: fn io (): any?): bool -> (try (f(); false) catch (true))
literally (assert(t(fn io (): any? -> (sc.DescSet(list of int ()).last()))))
```

## Direct `OpenList.indexOf` and `lastIndexOf` non-inlined search branches

```babble
def ro = import("ro_cols.ba")
literally (
    def q = ro.Squares(3)
    assert(q.indexOf(1) == 1 and q.lastIndexOf(4) == 2 and q.lastIndexOf(9) == -1)
)
```

## Direct `OpenSet.addAll`/`clear` and `OpenMap.putAll`/`clear` defaults

```babble
def ms = import("mut_set.ba"); def mm = import("mut_map.ba")
literally (
    def s = ms.MiniSet(); assert(s.addAll(list(1, 2, 1)) and not s.addAll(list(1)))
    s.clear(); assert(s.isEmpty())
    def m = mm.TinyMap(); m.putAll(map(entry("k", 3))); assert(m.get("k") == 3)
    m.clear(); assert(m.isEmpty())
)
```

## Partially mutable open list with own `set` and sub-interface intersection narrowing

```babble
def s = import("sub_list.ba"); def Tag = interface (def tag: fn (): int)
def OwnSet = class () implements list of int (
    def size = fn (): int -> (1); def get = fn (_i: int): int -> (0)
    def set = fn mut (_i: int, v: int): int -> (v)
)
def f = fn (v: mut any): int -> (if v is s.LabeledList and v is Tag then (v.tag()) else (9))
def os = OwnSet(); assert(os.set(0, 7) == 7 and f(os) == 9)
```

## Nullable read-only open list rejected as `mut`

```babble
def ro = import("ro_cols.ba")
def q: ro.Squares? = ro.Squares(2); def b1: mut (list? of int) = q
def b3: (mut list of int)? = q; b3!.add(1)
```

```diagnostic
error[E0312]: Cannot use read-only list Squares as mut list: implement set, add, removeAt
  --> <input>:2:37
   |
 2 | def q: ro.Squares? = ro.Squares(2); def b1: mut (list? of int) = q
   |                                     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot call mut method add on const borrowed value
  --> <input>:3:33
   |
 3 | def b3: (mut list of int)? = q; b3!.add(1)
   |                                 ^^^^^^^^^^
```

## Sub-interface intersection of read-only open list rejected as `mut`

```babble
def s = import("sub_list.ba"); def Tag = interface (def tag: fn (): int)
def RS = record () implements s.LabeledList, Tag (
    def label = fn (): string -> (""); def tag = fn (): int -> (1)
    def size = fn (): int -> (0); def get = fn (_i: int): int -> (0)
)
def b2: mut (s.LabeledList & Tag) = RS()
```

```diagnostic
error[E0312]: Cannot use read-only list RS as mut list: implement set, add, removeAt
  --> <input>:6:1
   |
 6 | def b2: mut (s.LabeledList & Tag) = RS()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Distinct indices on user `list` of `mut` elements are not assumed disjoint (`BIP106-D5`)

```babble
# skip babblebabble: reports a different diagnostic
def B = class (var x: int); def MB = type mut shared B
def Dup = class (def b: MB) implements list of (mut B) (
    def size = fn (): int -> (2); def get = fn (_i: int): MB -> (this.b)
)
def swap = fn (a: mut B, b: mut B): void -> (def t = a.x; a.x = b.x; b.x = t)
def xs: list of (mut B) = Dup(B(1)); swap(xs.get(0), xs.get(1))
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to mut shared (return)
  --> <input>:3:65
   |
 3 |     def size = fn (): int -> (2); def get = fn (_i: int): MB -> (this.b)
   |                                                                 ^^^^^^^^

error[E0306]: Cannot pass const borrowed value to mut borrowed parameter
  --> <input>:6:43
   |
 6 | def xs: list of (mut B) = Dup(B(1)); swap(xs.get(0), xs.get(1))
   |                                           ^^^^^^^^^

error[E0306]: Cannot pass const borrowed value to mut borrowed parameter
  --> <input>:6:54
   |
 6 | def xs: list of (mut B) = Dup(B(1)); swap(xs.get(0), xs.get(1))
   |                                                      ^^^^^^^^^

error[E0306]: Exclusivity error: mut target xs.get(0) aliases argument xs.get(1)
  --> <input>:6:54
   |
 6 | def xs: list of (mut B) = Dup(B(1)); swap(xs.get(0), xs.get(1))
   |                                                      ^^^^^^^^^
```
