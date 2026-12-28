# JVM bridge synthesis and external Java caller contracts for open collections

References: `BIP106-D2`, `BIP106-D4`, `OpenCollectionBridges`, `OpenCollectionBridgeGen`.

```babble
# babble module=jvm_open_impls.ba
export def Squares = record (n: int) implements list of int (
    def size = fn (): int -> (this.n)
    def get = fn (i: int): int -> (i * i)
)
export def KV = record (k: string, v: int) implements entry of (string, int) (
    def getKey = fn (): string -> (this.k)
    def getValue = fn (): int -> (this.v)
)
export def PairSet = record (a: int, b: int) implements set of int (
    def size = fn (): int -> (2)
    def contains = fn (v: any?): bool -> (v == this.a or v == this.b)
    def iterator = fn (): mut borrowed Iterator of int -> (list(this.a, this.b).iterator())
)
```

```babble
# babble module=jvm_mut_list.ba
export def BufList = class () implements list of int (
    private def xs: mut list of int = list of int ()
    def size = fn (): int -> (this.xs.size())
    def get = fn (i: int): int -> (this.xs.get(i))
    def set = fn mut (i: int, v: int): int -> (this.xs.set(i, v))
    def add = fn mut (i: int, v: int): void -> (this.xs.add(i, v))
    def removeAt = fn mut (i: int): int -> (this.xs.removeAt(i))
)
```

```babble
# babble module=jvm_open_sorted.ba
export def BitSet30 = class () implements sortedset of int (
    private def s: mut sortedset of int = sortedset of int ()
    def size = fn (): int -> (this.s.size())
    def contains = fn (v: any?): bool -> (this.s.contains(v))
    def iterator = fn (): mut borrowed Iterator of int -> (list(from: this.s).iterator())
    def comparator = fn nothrow (): Comparator? of int -> (null)
    def add = fn mut (v: int): bool -> (this.s.add(v))
    def remove = fn mut (v: any?): bool -> (this.s.remove(v))
)
```

```babble
# babble module=jvm_ro_sset.ba
export def DescSet = record () implements sortedset of int (
    def size = fn (): int -> (3)
    def contains = fn (v: any?): bool -> (v == 9 or v == 5 or v == 1)
    def iterator = fn (): mut borrowed Iterator of int -> (list(9, 5, 1).iterator())
    def comparator = fn nothrow (): Comparator? of int -> (fn (a: int, b: int): int -> (b - a))
)
```

```babble
# babble module=jvm_ro_map.ba
def im = import("jvm_open_impls.ba")
def E = type entry of (string, int)
def OneSet = record (k: string, v: int) implements set of E (
    def size = fn (): int -> (1)
    def contains = fn (o: any?): bool -> (o == im.KV(this.k, this.v))
    def iterator = fn (): mut borrowed Iterator of E -> ((list of E)(im.KV(this.k, this.v)).iterator())
)
export def RoMap = record () implements map of (string, int) (
    def size = fn (): int -> (1)
    def containsKey = fn (k: any?): bool -> (k == "a")
    def get = fn (k: any?): int? -> (if k == "a" then (10) else (null))
    def entrySet = fn nothrow (): set of E -> (OneSet("a", 10))
)
```

```babble
# babble module=jvm_ro_smap.ba
def im = import("jvm_open_impls.ba")
def E = type entry of (string, int)
def TwoSet = record () implements set of E (
    def size = fn (): int -> (2)
    def contains = fn (o: any?): bool -> (o == im.KV("b", 2) or o == im.KV("a", 1))
    def iterator = fn (): mut borrowed Iterator of E -> ((list of E)(im.KV("b", 2), im.KV("a", 1)).iterator())
)
export def RoSortedMap = record () implements sortedmap of (string, int) (
    def size = fn (): int -> (2)
    def containsKey = fn (k: any?): bool -> (k == "b" or k == "a")
    def get = fn (k: any?): int? -> (if k == "b" then (2) else if k == "a" then (1) else (null))
    def entrySet = fn nothrow (): set of E -> (TwoSet())
    def comparator = fn nothrow (): Comparator? of string -> (fn (a: string, b: string): int -> (b.compareTo(a)))
)
```

```babble
# babble module=jvm_snap.ba
def E = type entry of (string, int)
export def snap = fn (m: sortedmap of (string, int)): shared set of E -> (
    def s = set of E ()
    for k in m.keySet() do (s.add(entry(k, m.get(k)!)))
    freeze(s)
)
```

```babble
# babble module=jvm_mut_smap.ba
def sn = import("jvm_snap.ba")
def E = type entry of (string, int)
export def MutSm = class () implements sortedmap of (string, int) (
    private def m: mut sortedmap of (string, int) = sortedmap of (string, int) ()
    private var es: set of E = set of E ()
    def size = fn (): int -> (this.m.size())
    def containsKey = fn (k: any?): bool -> (this.m.containsKey(k))
    def get = fn (k: any?): int? -> (this.m.get(k))
    def comparator = fn nothrow (): Comparator? of string -> (null)
    def entrySet = fn nothrow (): set of E -> (this.es)
    def put = fn mut (k: string, v: int): int? -> (def r = this.m.put(k, v); this.es = sn.snap(this.m); r)
    def remove = fn mut (k: any?): int? -> (def r = this.m.remove(k); this.es = sn.snap(this.m); r)
)
```

```skip
babblebabble: uses Babble's own Java classes; uses Java classes
interpreter-lean: unsupported: 'import'
wasm: not portable: Java package import: org
```

## External Java callers on read-only and mutable open list

```babble
def org = import("org")
def im = import("jvm_open_impls.ba")
def ml = import("jvm_mut_list.ba")
def fix = org.babblelang.tests.OpenCollectionJavaFixture
assert(fix.exerciseReadOnlyList(im.Squares(4)))
assert(fix.exerciseMutableList(ml.BufList()))
assert(fix.exerciseJavaObjectWrapperEquality(java.util.ArrayList()))
```

## External Java callers on read-only and mutable open set, sortedset, and entry

```babble
def org = import("org")
def im = import("jvm_open_impls.ba")
def sc = import("jvm_open_sorted.ba")
def ds = import("jvm_ro_sset.ba")
def fix = org.babblelang.tests.OpenCollectionJavaFixture
assert(fix.exerciseReadOnlySetAndEntry(im.PairSet(2, 5), im.KV("k", 7)))
assert(fix.exerciseMutableSet(sc.BitSet30()))
assert(fix.exerciseSortedSetViews(ds.DescSet(), sc.BitSet30()))
```

## External Java callers on read-only and mutable open map and sortedmap

```babble
def org = import("org")
def rm = import("jvm_ro_map.ba")
def rs = import("jvm_ro_smap.ba")
def sm = import("jvm_mut_smap.ba")
def fix = org.babblelang.tests.OpenCollectionJavaFixture
assert(fix.exerciseMapAndSortedMapViews(rm.RoMap(), rs.RoSortedMap(), sm.MutSm()))
```

## Bound `list.removeAt` and `SortedMap.copy` on JVM open collections

```babble
def org = import("org")
def rs = import("jvm_ro_smap.ba")
def xs = list(10, 20, 30); def rmFn = xs.removeAt
assert(rmFn(1) == 20 and xs == list(10, 30) and org.babblelang.tests.OpenCollectionJavaFixture.exerciseJavaObjectWrapperEquality(list()))
assert(rs.RoSortedMap().copy() == map(entry("b", 2), entry("a", 1)))
```
