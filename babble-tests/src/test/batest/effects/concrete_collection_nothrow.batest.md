# Concrete Default Collection `nothrow`, Length Aliases, and Non-Mutating `for` Loops

References: `BIP096-I6`, `ConcreteCollectionNothrow`, `NothrowGuardAnalysis`, `CollectionEffectAnalyzer`, `MapLookupEffectAnalyzer`, `OperatorAndLoopEffectAnalyzer`.

```babble
# babble module=concrete_holders.ba
export def Holder = class () (
    def items: mut list of int = list(10, 20)
    def seen: mut set of string = set("a")
    def table: mut map of (string, int) = map(entry("k", 7))
)

export def FrozenHolder = record (tag: int = 1) (
    def items: list of int = list(1, 2, 3)
    def table: map of (string, int) = map(entry("x", 9))
)

export def mayFail = fn (n: int): int -> (
    assert(n > 0)
    n
)
```

```skip
interpreter-lean: unsupported: collections, modules, and front-end diagnostics
```

## Size alias variable proves counted string loop and array/list allocation nothrow

```babble
def scanAndAlloc = fn nothrow (s: string): int -> (
    def n = s.length()
    def buf = array of int (n)
    def padded = list of int (n, init: 1)
    var acc = 0
    for i in 0..<n do (
        acc += int(s.charAt(i))
    )
    acc + buf.size() + padded.size()
)
assert(scanAndAlloc("AB") == 65 + 66 + 2 + 2)
```

## Concrete list add, copy, clear, and membership are nothrow

```babble
def workList = fn nothrow (x: int): int -> (
    def xs = list(10, 20, 30)
    xs.add(x)
    def cp = xs.copy()
    def has = (20 in cp) and cp.contains(20) and cp.indexOf(20) >= 0 and cp.lastIndexOf(30) >= 0
    def beforeClear = cp.size()
    cp.clear()
    (if has then (100) else (0)) + beforeClear + cp.size()
)
assert(workList(40) == 104)
```

## Concrete list reversed view creation is nothrow

```babble
# skip wasm: not portable: java.util.List.reversed
def makeRev = fn nothrow (): list of int -> (
    def xs = list(1, 2, 3)
    xs.reversed()
)
assert(makeRev().get(0) == 3)
```

## Concrete list in-bounds indexed writes and removeAt are nothrow

```babble
def mutateListInBounds = fn nothrow (): int -> (
    def cp = list(10, 20, 30)
    if not cp.isEmpty() then (
        cp.at(0) = 99
        def _ = cp.set(cp.size() - 1, 7)
        def _ = cp.removeAt(0)
    )
    cp.size() * 10 + (if 7 in cp then (7) else (0))
)
assert(mutateListInBounds() == 27)
```

## Concrete set and entry operations with nothrow record keys are nothrow

```babble
def Key = record (tag: string, id: int)

def workSetAndEntry = fn nothrow (k: Key): int -> (
    def seen = set(Key("init", 0))
    seen.add(k)
    def ok = (k in seen) and seen.contains(k)
    def _ = seen.remove(k)
    def ent = entry(k, 29)
    if ok and ent.getKey() == k then (ent.getValue()) else (-1)
)
assert(workSetAndEntry(Key("a", 1)) == 29)
```

## Concrete map put, getOrDefault, copy, containsKey, and remove are nothrow

```babble
def MapKey = record (tag: string, id: int)

def workMap = fn nothrow (k: MapKey): int -> (
    def m = map(entry(MapKey("init", 0), 1))
    m.put(k, 5)
    def v1 = m.getOrDefault(k, 0)
    def cp = m.copy()
    def ok = (k in cp) and cp.containsKey(k)
    def _ = cp.remove(k)
    if ok then (v1) else (-1)
)
assert(workMap(MapKey("a", 1)) == 5)
```

## Concrete map getOrBuild and getOrFill with nothrow builders are nothrow

```babble
def LazyKey = record (tag: string, id: int)

def workMapLazy = fn nothrow (): int -> (
    def m = map(entry(LazyKey("init", 0), 1))
    def v2 = m.getOrBuild(LazyKey("b", 2), fn nothrow (): int -> (11))
    def v3 = m.getOrFill(LazyKey("c", 3), fn nothrow (): int -> (13))
    v2 + v3
)
assert(workMapLazy() == 24)
```

## Sealed interface with nothrow leaf types is a nothrow map and set key

```babble
def Token = sealed interface ()
def Word = record (s: string) implements Token
def Num = record (n: int) implements Token

def lookupToken = fn nothrow (t: Token): int -> (
    def m = map of (Token, int) ()
    m.put(Word("hi"), 3)
    m.put(Num(7), 9)
    m.get(t) otherwise 0
)
assert(lookupToken(Word("hi")) == 3 and lookupToken(Num(7)) == 9)
```

## Cross-module concrete class def fields and non-mutating for loops are nothrow

```babble
def ch = import("concrete_holders.ba")

def sumClassHolders = fn nothrow (): int -> (
    def h = ch.Holder()
    h.items.add(30)
    h.seen.add("b")
    def acc = list of int ()
    for x in h.items do (acc.add(x))
    var total = 0
    for v in acc do (total += v)
    total + h.seen.size()
)
assert(sumClassHolders() == 62)
```

## Cross-module record concrete def fields and entrySet for loops are nothrow

```babble
def ch = import("concrete_holders.ba")

def sumRecMap = fn nothrow (): int -> (
    def h = ch.Holder()
    h.table.put("m", 8)
    var s = 0
    for e in h.table.entrySet() do (s += e.getKey().length() + e.getValue())
    def fh = ch.FrozenHolder()
    for y in fh.items do (s += y)
    s + (fh.table.get("x") otherwise 0)
)
assert(sumRecMap() == 17 + 6 + 9)
```

## Negative: reassigning var size alias invalidates counted loop bound (E0307)

```babble
def badSizeAlias = fn nothrow (s: string): int -> (
    var n = s.length()
    n = 100
    var acc = 0
    for i in 0..<n do (acc += int(s.charAt(i)))
    acc
)
```

```diagnostic
error[E0307]: Function badSizeAlias declared nothrow violates nothrow guarantee
  --> <input>:1:20
   |
 1 | | def badSizeAlias = fn nothrow (s: string): int -> (
 2 | |     var n = s.length()
   | ...
 6 | |     acc
 7 | | )
   | |^
 5 |     for i in 0..<n do (acc += int(s.charAt(i)))
   |                                   ----------- index may be out of bounds
   |
   = help: iterate with 'for i in 0..<xs.size()' or guard with 'if i >= 0 and i < xs.size()'
   = note: 's.charAt' may throw IndexOutOfBoundsException (index not proven in bounds)
```

## Negative: open list parameter add is not nothrow (E0307)

```babble
def openAdd = fn nothrow (xs: mut list of int): void -> (
    xs.add(1)
)
```

```diagnostic
error[E0307]: Function openAdd declared nothrow violates nothrow guarantee
  --> <input>:1:15
   |
 1 | | def openAdd = fn nothrow (xs: mut list of int): void -> (
 2 | |     xs.add(1)
 3 | | )
   | |^
 2 |     xs.add(1)
   |     --------- call to 'add' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'add' is not nothrow
```

## Negative: subList view is not treated as concrete ArrayList (E0307)

```babble
def viewSize = fn nothrow (): int -> (
    def xs = list(1, 2, 3)
    def sub = xs.subList(0, 2)
    sub.size()
)
```

```diagnostic
error[E0307]: Function viewSize declared nothrow violates nothrow guarantee
  --> <input>:1:16
   |
 1 | | def viewSize = fn nothrow (): int -> (
 2 | |     def xs = list(1, 2, 3)
 3 | |     def sub = xs.subList(0, 2)
 4 | |     sub.size()
 5 | | )
   | |^
 3 |     def sub = xs.subList(0, 2)
   |               ---------------- call to 'subList' may throw
 4 |     sub.size()
   |     ---------- call to 'size' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'subList' is not nothrow
   = note: call to 'size' is not nothrow
```

## Negative: sealed interface with custom throwing hashCode subtype rejects map get (E0307)

```babble
def K = sealed interface ()
def GoodK = record (x: int) implements K
def BadK = class (def x: int) implements K (
    def hashCode = fn (): int -> (
        assert(this.x >= 0)
        this.x
    )
)

def badKeyGet = fn nothrow (k: K): int -> (
    def m = map of (K, int) ()
    m.get(k) otherwise 0
)
```

```diagnostic
error[E0307]: Function badKeyGet declared nothrow violates nothrow guarantee
  --> <input>:10:17
   |
10 | | def badKeyGet = fn nothrow (k: K): int -> (
11 | |     def m = map of (K, int) ()
12 | |     m.get(k) otherwise 0
13 | | )
   | |^
12 |     m.get(k) otherwise 0
   |     -------- call to 'get' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'get' is not nothrow
```

## Negative: aliased local list mutated inside for loop is not nothrow (E0307)

```babble
def aliasedFor = fn nothrow (): int -> (
    def xs = list(1, 2)
    def ys = xs
    var s = 0
    for x in xs do (
        ys.add(x)
        s += x
    )
    s
)
```

```diagnostic
error[E0301]: Function aliasedFor violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:18
   |
 1 | | def aliasedFor = fn nothrow (): int -> (
 2 | |     def xs = list(1, 2)
   | ...
 9 | |     s
10 | | )
   | |^

error[E0307]: Function aliasedFor declared nothrow violates nothrow guarantee
  --> <input>:1:18
   |
 1 | | def aliasedFor = fn nothrow (): int -> (
 2 | |     def xs = list(1, 2)
   | ...
 9 | |     s
10 | | )
   | |^
 5 | |     for x in xs do (
 6 | |         ys.add(x)
 7 | |         s += x
 8 | |     )
   | |- concurrent modification may throw
 6 |         ys.add(x)
   |         --------- call to 'add' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'add' is not nothrow
   = note: concurrent modification is not proven nothrow

error[E0301]: Cannot mutate external object in pure function (mut Java method ys.add): mark function as io
  --> <input>:6:9
   |
 6 |         ys.add(x)
   |         ^^^^^^^^^

error[E0303]: Cannot mutate collection while iterating over it
  --> <input>:6:9
   |
 6 |         ys.add(x)
   |         ^^^^^^^^^
```

## Negative: class field for loop mutating external parameter is not nothrow (E0307)

```babble
def ch = import("concrete_holders.ba")

def leakyFor = fn nothrow (h: ch.Holder, out: mut list of int): int -> (
    var s = 0
    for x in h.items do (
        out.add(x)
        s += x
    )
    s
)
```

```diagnostic
error[E0307]: Function leakyFor declared nothrow violates nothrow guarantee
  --> <input>:3:16
   |
 3 | | def leakyFor = fn nothrow (h: ch.Holder, out: mut list of int): int -> (
 4 | |     var s = 0
   | ...
 9 | |     s
10 | | )
   | |^
 5 | |     for x in h.items do (
 6 | |         out.add(x)
 7 | |         s += x
 8 | |     )
   | |- concurrent modification may throw
 6 |         out.add(x)
   |         ---------- call to 'add' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'add' is not nothrow
   = note: concurrent modification is not proven nothrow
```

## Set copy, remove, clear, set for-loop, list get, and map putIfAbsent are nothrow

```babble
# skip wasm: not portable: java.util.Map.putIfAbsent
def moreOps = fn nothrow (): int -> (
    def s = set(1, 2).copy()
    discard(s.remove(1))
    var acc = 0
    for x in s do (acc += x)
    s.clear()
    def xs = list(10, 20)
    def v = if not xs.isEmpty() then (xs.get(0)) else (0)
    def m = map(entry("a", 1))
    discard(m.putIfAbsent("b", 2))
    acc + v + m.size() + s.size()
)
assert(moreOps() == 2 + 10 + 2 + 0)
```

## Union concrete collection field membership is nothrow

```babble
# skip wasm: union collection method dispatch
def UA = class () (def xs: mut list of int = list(1))
def UB = class () (def xs: mut list of string = list("a"))
def hasOne = fn nothrow (u: UA | UB): bool -> (u.xs.contains(1))
assert(hasOne(UA()) and not hasOne(UB()))
```

## Negative: union mixing list and set fields rejects nothrow copy (E0307)

```babble
def VA = class () (def c: mut list of int = list(1))
def VB = class () (def c: mut set of int = set(1))
def badMix = fn nothrow (v: VA | VB): any -> (v.c.copy())
```

```diagnostic
error[E0307]: Function badMix declared nothrow violates nothrow guarantee
  --> <input>:3:14
   |
 3 | def badMix = fn nothrow (v: VA | VB): any -> (v.c.copy())
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                               ---------- call to 'copy' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'copy' is not nothrow
```

## Mutable class list field for loop mutating only fresh local list and array is nothrow

```babble
def inc = fn (x: int): int -> (x + 1)
def BL = class () (
    def xs: mut list of int = list(10, 20)
    def run = fn mut nothrow (cb: fn nothrow (int): int): int -> (
        def a = list of int ()
        for x in this.xs do (
            a.add(inc(cb(x)))
            discard(a.copy().size())
        )
        a.size()
    )
)
assert(BL().run(fn (v: int): int -> (v)) == 2)
```

## Mutable class map field entrySet for loop mutating fresh local map via getOrFill is nothrow

```babble
def BM1 = class () (
    def keys: mut map of (string, int) = map(entry("a", 3))
    def run = fn mut nothrow (): int -> (
        def s = map of (string, int) ()
        for e in this.keys.entrySet() do (
            def k = e.getKey(); def v = e.getValue()
            discard(s.getOrFill(k, fn (): int -> (v)))
        )
        s.size()
    )
)
assert(BM1().run() == 1)
```

## Mutable class map field keySet for loop reading getOrBuild and array slice is nothrow

```babble
def BM2 = class () (
    def keys: mut map of (string, int) = map(entry("a", 3))
    def run = fn mut volatile nothrow (): int -> (
        def s = map(entry("a", 1)); def b = array of int (0)
        var t = 0
        for k in this.keys.keySet() do (
            t += s.getOrBuild(k, fn (): int -> (0)) + b.asSlice().size()
        )
        t
    )
)
assert(BM2().run() == 1)
```

## Local list and map pre-loop index write, in check, copy, and getOrBuild preserve for nothrow

```babble
def localOps = fn nothrow (k: string): int -> (
    def xs = list(1, 2)
    if not xs.isEmpty() then (xs.at(0) = 5)
    def cp = xs.copy()
    var t = if 5 in xs then (cp.size()) else (0)
    for v in xs do (t += v)
    def m = map(entry("a", 3))
    def g = m.getOrBuild(k, fn (): int -> (7))
    for v in m.values() do (t += v + g)
    t
)
assert(localOps("b") == 19)
```

## Negative: mutable class field for loop passing field to mut-param callback is not nothrow (E0307)

```babble
def pushTo = fn (ys: mut list of int): void -> (ys.add(9))
def BadParamMut = class () (
    def items: mut list of int = list(1, 2)
    def bad = fn mut nothrow (cb: fn nothrow (mut list of int): void): int -> (
        for _ in this.items do (pushTo(this.items); cb(this.items))
        this.items.size()
    )
)
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:4:15
   |
 4 | |     def bad = fn mut nothrow (cb: fn nothrow (mut list of int): void): int -> (
 5 | |         for _ in this.items do (pushTo(this.items); cb(this.items))
 6 | |         this.items.size()
 7 | |     )
   | |^
 5 |         for _ in this.items do (pushTo(this.items); cb(this.items))
   |         ----------------------------------------------------------- concurrent modification may throw
   |                                 ------------------ call to 'pushTo' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'pushTo' is not nothrow
   = note: concurrent modification is not proven nothrow

error[E0303]: Cannot mutate collection while iterating over it
  --> <input>:5:40
   |
 5 |         for _ in this.items do (pushTo(this.items); cb(this.items))
   |                                        ^^^^^^^^^^

error[E0303]: Cannot mutate collection while iterating over it
  --> <input>:5:56
   |
 5 |         for _ in this.items do (pushTo(this.items); cb(this.items))
   |                                                        ^^^^^^^^^^
```

## Negative: mutable class field for loop calling mut method on this is not nothrow (E0307)

```babble
def BadMutCall = class () (
    def items: mut list of int = list(1, 2)
    def touch = fn mut (): void -> (this.items.add(9))
    def bad = fn mut nothrow (): int -> (
        var s = 0
        for x in this.items do (this.touch(); s += x)
        s
    )
)
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:4:15
   |
 4 | |     def bad = fn mut nothrow (): int -> (
 5 | |         var s = 0
 6 | |         for x in this.items do (this.touch(); s += x)
 7 | |         s
 8 | |     )
   | |^
 6 |         for x in this.items do (this.touch(); s += x)
   |         --------------------------------------------- concurrent modification may throw
   |
   = note: concurrent modification is not proven nothrow
```

## Negative: mutable class field for loop writing this field is not nothrow (E0307)

```babble
def BadBucket = class () (
    def items: mut list of int = list(1, 2)
    var last = 0
    def bad = fn mut nothrow (): int -> (
        for x in this.items do (this.last = x)
        this.last
    )
)
```

```diagnostic
error[E0307]: Function bad declared nothrow violates nothrow guarantee
  --> <input>:4:15
   |
 4 | |     def bad = fn mut nothrow (): int -> (
 5 | |         for x in this.items do (this.last = x)
 6 | |         this.last
 7 | |     )
   | |^
 5 |         for x in this.items do (this.last = x)
   |         -------------------------------------- concurrent modification may throw
   |
   = note: concurrent modification is not proven nothrow
```

## Negative: local list element assignment inside for loop is not nothrow (E0307)

```babble
def badIdxFor = fn nothrow (): int -> (
    def xs = list(1, 2)
    for v in xs do (if not xs.isEmpty() then (xs.at(0) = v))
    xs.size()
)
```

```diagnostic
error[E0307]: Function badIdxFor declared nothrow violates nothrow guarantee
  --> <input>:1:17
   |
 1 | | def badIdxFor = fn nothrow (): int -> (
 2 | |     def xs = list(1, 2)
 3 | |     for v in xs do (if not xs.isEmpty() then (xs.at(0) = v))
 4 | |     xs.size()
 5 | | )
   | |^
 3 |     for v in xs do (if not xs.isEmpty() then (xs.at(0) = v))
   |     -------------------------------------------------------- concurrent modification may throw
   |
   = note: concurrent modification is not proven nothrow

error[E0303]: Cannot mutate collection while iterating over it
  --> <input>:3:47
   |
 3 |     for v in xs do (if not xs.isEmpty() then (xs.at(0) = v))
   |                                               ^^^^^^^^^^^^
```

## Negative: local map getOrFill inside keySet for loop is not nothrow (E0307)

```babble
def badFillFor = fn volatile nothrow (): int -> (
    def m = map(entry("a", 1))
    for _ in m.keySet() do (discard(m.getOrFill("b", fn (): int -> (2))))
    m.size()
)
```

```diagnostic
error[E0307]: Function badFillFor declared nothrow violates nothrow guarantee
  --> <input>:1:18
   |
 1 | | def badFillFor = fn volatile nothrow (): int -> (
 2 | |     def m = map(entry("a", 1))
 3 | |     for _ in m.keySet() do (discard(m.getOrFill("b", fn (): int -> (2))))
 4 | |     m.size()
 5 | | )
   | |^
 3 |     for _ in m.keySet() do (discard(m.getOrFill("b", fn (): int -> (2))))
   |     --------------------------------------------------------------------- concurrent modification may throw
   |
   = note: concurrent modification is not proven nothrow
```

## Negative: module export call reports call to callee rather than opaque callback (E0307)

```babble
def ch = import("concrete_holders.ba")

def callExport = fn nothrow (n: int): int -> (
    ch.mayFail(n)
)
```

```diagnostic
error[E0307]: Function callExport declared nothrow violates nothrow guarantee
  --> <input>:3:18
   |
 3 | | def callExport = fn nothrow (n: int): int -> (
 4 | |     ch.mayFail(n)
 5 | | )
   | |^
 4 |     ch.mayFail(n)
   |     ------------- call to 'mayFail' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'mayFail' is not nothrow
```
