# Concrete Collection `nothrow`, `String` Bounds, and `Slice` Sub-Range Soundness

References: `BIP032`, `BIP096-I6`, `BIP106`, `ConcreteCollectionNothrow`, `HirBoundsTransferStrings`, `HirLicmPass`, `Slice`, `WasmSliceOpsGen`.

```skip
interpreter-lean: unsupported: collections, slices, and String indexing
```

```babble
# babble module=open_cov_prim.ba
export def OpenL = record (v: int) implements list of int (
    def size = fn (): int -> (1)
    def get = fn (i: int): int -> (if i == 0 then (this.v) else (throw exception("oob")))
)
export def OpenS = record (v: int) implements set of int (
    def size = fn (): int -> (1)
    def contains = fn (x: any?): bool -> (x == this.v)
    def iterator = fn (): mut Iterator of int -> (list(this.v).iterator())
)
```

```babble
# babble module=open_cov_map.ba
def IntES = record (e: entry of (int, int)) implements set of entry of (int, int) (
    def size = fn (): int -> (1)
    def contains = fn (x: any?): bool -> (x == this.e)
    def iterator = fn (): mut Iterator of entry of (int, int) -> (list(this.e).iterator())
)
export def OpenM = record (e: entry of (int, int)) implements map of (int, int) (
    def size = fn (): int -> (1)
    def containsKey = fn (k: any?): bool -> (k == this.e.getKey())
    def get = fn (k: any?): int? -> (if k == this.e.getKey() then (this.e.getValue()) else (null))
    def entrySet = fn nothrow (): set of entry of (int, int) -> (IntES(this.e))
)
```

## Stale subList view throws after backing list mutation

```babble
def run = fn (): string -> (
    def xs = list(1, 2, 3)
    def view = xs.subList(0, 2)
    xs.clear()
    try ("" + view.size()) catch _ ("cme")
)
println(run())
```

```stdout
# stdout backend:jvm
cme
```

```stdout
# stdout backend:wasm
2
```

## Module-level list mutated during for loop throws ConcurrentModificationException

```babble
def sharedXs: mut list of int = list(1, 2, 3)

def run = fn io (): string -> (
    try (
        var s = 0
        for x in sharedXs do (
            if s == 0 then (sharedXs.add(4))
            s += x
        )
        "" + s
    ) catch _ ("cme")
)
println(run())
```

```stdout
# stdout backend:jvm
cme
```

```stdout
# stdout backend:wasm
6
```

## Class concrete def field mutated via helper method during for loop throws

```babble
def Box = class () (
    def items: mut list of int = list(1, 2)
    def pushOnce = fn mut (): void -> (
        if this.items.size() == 2 then (this.items.add(3))
    )
    def sneaky = fn mut (): int -> (
        var s = 0
        for x in this.items do (
            this.pushOnce()
            s += x
        )
        s
    )
)
def b = Box()
println(try ("" + b.sneaky()) catch _ ("cme"))
```

```stdout
# stdout backend:jvm
cme
```

```stdout
# stdout backend:wasm
3
```

## User list returning negative size throws on array allocation

```babble
# babble large="Babble class must implement all java.util.List methods"
# skip babblebabble: uses Java classes
# skip wasm: not portable: java.util.List
def LyingList = class () implements java.util.List of int (
    def size = fn (): int -> (-3)
    def isEmpty = fn (): bool -> (false)
    def get = fn (i: int): int -> (0)
    def contains = fn (o: any?): bool -> (false)
    def containsAll = fn (c: java.util.Collection of any?): bool -> (false)
    def indexOf = fn (o: any?): int -> (-1)
    def lastIndexOf = fn (o: any?): int -> (-1)
    def iterator = fn (): mut java.util.Iterator of int -> (list of int ().iterator())
    def listIterator = overload (
        fn (): mut java.util.ListIterator of int -> (list of int ().listIterator()),
        fn (i: int): mut java.util.ListIterator of int -> (list of int ().listIterator(i)),
    )
    def subList = fn (a: int, b: int): java.util.List of int -> (this)
    def toArray = overload (
        fn (): array of shared any -> ((array of any).of()),
        fn of T (a: mut array of T?): array of T? -> (a),
    )
    def add = overload (fn (e: int): bool -> (false), fn (i: int, e: int): void -> ())
    def set = fn (i: int, e: int): int -> (e)
    def remove = overload (fn (o: any?): bool -> (false), fn (i: int): int -> (0))
    def addAll = overload (
        fn (c: java.util.Collection of int): bool -> (false),
        fn (i: int, c: java.util.Collection of int): bool -> (false),
    )
    def removeAll = fn (c: java.util.Collection of any?): bool -> (false)
    def retainAll = fn (c: java.util.Collection of any?): bool -> (false)
    def clear = fn (): void -> ()
)
def allocFrom = fn (xs: list of int): int -> (
    def n = xs.size()
    (array of int (n)).size()
)
assert(try ("" + allocFrom(LyingList())) catch _ ("neg") == "neg")
```

## Sealed interface subtype implementing open list with throwing size throws on map lookup

```babble
def K = sealed interface ()
def BadK = class (def x: int) implements K, list of int (
    def size = fn (): int -> (if this.x < 0 then (throw exception("e")) else (0))
    def get = fn (i: int): int -> (0)
)
def run = fn (k: K): string -> (
    def m = map of (K, int) ()
    m.put(BadK(5), 0)
    try (m.put(k, 1); "" + m.size()) catch _ ("e")
)
assert(run(BadK(-1)) == "e" and run(BadK(5)) == "1")
```

## Slice sub-range out-of-bounds element read inside larger backing array throws

```babble
def readSubInt = fn (a: array of int, idx: int): string -> (
    def sl = a.slice(2, 4)
    try ("" + sl.at(idx)) catch _ ("oob")
)
def ints = (array of int).of(10, 20, 30, 40, 50, 60)
assert(readSubInt(ints, 1) == "40" and readSubInt(ints, 2) == "oob" and readSubInt(ints, -1) == "oob")
```

## Slice sub-range out-of-bounds endian read inside larger backing array throws

```babble
def readSubLE = fn (b: array of byte, idx: int): string -> (
    def sl = b.slice(2, 6)
    try ("" + sl.getI32LE(idx)) catch _ ("oob")
)
def bytes = (array of byte).of(1, 2, 3, 4, 5, 6, 7, 8)
assert(readSubLE(bytes, 0) == "100992003" and readSubLE(bytes, 1) == "oob" and readSubLE(bytes, -1) == "oob")
```

## Loop-internal guards on empty Slice and empty String are never hoisted

```babble
def run = fn (sl: slice of int, s: string): int -> (
    var acc = 0
    var k = 0
    while k < 3 do (
        if sl.size() > 0 then (acc += sl.at(0))
        if not s.isEmpty() then (acc += int(s.charAt(0)))
        k += 1
    )
    acc
)
def arr = (array of int).of(1, 2, 3, 4)
assert(run(arr.slice(2, 2), "") == 0 and run(arr.slice(2, 2), "A") == 195)
```

## Loop-internal guard on CSE'd nullable record is never hoisted

```babble
def Rec = record (name: string)

def guardedNullableRecord = fn (r: Rec?): int -> (
    def pre = if r != null then (r.name.length()) else (0)
    var acc = pre
    var k = 0
    while k < 3 do (
        if r != null then (acc += r.name.length())
        k += 1
    )
    acc
)
assert(guardedNullableRecord(null) == 0 and guardedNullableRecord(Rec("xy")) == 2 + 3 * 2)
```

## Side-effecting String and index reassignments inside charAt and substring arguments throw

```babble
def reassignRecv = fn (): string -> (
    var s = ""
    try (s.substring((s = "hi"; 5))) catch _ ("oob1")
)
def reassignStart = fn (s: string, k: int): string -> (
    if s.length() >= 4 and k >= 1 and k <= 3 then (
        var i = k
        try (s.substring(i, (i = 0; i))) catch _ ("oob2")
    ) else ("skip")
)
assert(reassignRecv() == "oob1" and reassignStart("hello", 2) == "oob2")
```

## Open list copying into built-in list factory preserves elements

```babble
def OL = record (v: int) implements list of int (
    def size = fn (): int -> (1)
    def get = fn (i: int): int -> (this.v)
)
assert(list(from: OL(7)).at(0) == 7)
```

## Open set copying into built-in set factory preserves elements

```babble
def OS = record (v: int) implements set of int (
    def size = fn (): int -> (1)
    def contains = fn (x: any?): bool -> (x == this.v)
    def iterator = fn (): mut Iterator of int -> (list(this.v).iterator())
)
assert(set(from: OS(9)).contains(9))
```

## Comparable Babble record keys sort identically in sortedset and sortedmap

```babble
def K = record (v: int) implements Comparable of K (
    def compareTo = fn (o: K): int -> (this.v - o.v)
)
def a = sortedset(K(2), K(1))
def b = sortedset(from: list(K(3), K(1)))
def c = sortedmap(entry(K(2), 2), entry(K(1), 1))
def d = sortedmap(from: map(entry(K(3), 3), entry(K(1), 1)))
assert(a.first() == K(1) and b.first() == K(1) and c.firstKey() == K(1) and d.firstKey() == K(1))
```

## Built-in scalar sortedset and sortedmap from-copying sorts keys

```babble
def ss = sortedset(from: list(2, 1))
def sm = sortedmap(from: map(entry(2, 20), entry(1, 10)))
assert(ss.first() == 1 and sm.firstKey() == 1)
```

## Slice copyTo into array and slice targets and cross-type equality

```babble
# skip babblebabble: behaves differently at run time: float16 and bfloat16 slice domain equality
def src = (array of int).of(4, 5).asSlice()
def dstA = array of int (2)
def dstS = array of int (2).sliceMut(0, 2)
src.copyTo(dstA, 0)
src.copyTo(dstS, 0)
def s16: any = (array of float16).of(1.0f16).asSlice()
def sbf: any = (array of bfloat16).of(1.0bf16).asSlice()
assert(dstA.at(1) == 5 and dstS.at(0) == 4 and s16 != sbf and s16 != "x")
```

## Signed or zero-offset String substring under i + 1 <= s.length() throws when negative

```babble
def signedSub = fn (s: string, i: int): string -> (
    if i + 1 <= s.length() then (
        try (s.substring(i + 0) + s.substring(i + 1)) catch _ ("neg")
    ) else ("skip")
)
assert(signedSub("abc", -5) == "neg" and signedSub("abc", 1) == "bcc")
```

## Dynamic and negative String substring start and end offsets throw cleanly

```babble
def subA = fn (s: string, i: int(0..9), k: int): int -> (
    if i + 2 <= s.length() then (
        (try (s.substring(i + k).length()) catch _ (-1)) + (try (s.substring(i, i + k).length()) catch _ (-1)) + (try (s.substring(i, i + (-1)).length()) catch _ (-1))
    ) else (0)
)
assert(subA("abcd", 1, 5) == -3 and (try (list(1, 2).slice(-1, 1).size()) catch _ (-5)) == -5)
```

## Dynamic length-relative and side-effecting String substring ranges throw cleanly

```babble
def subB = fn (s: string, i: int(0..9), k: int): int -> (
    var r = 0; def n = s.length()
    if i + 2 <= n then (
        (try (s.substring(i, n - k).length()) catch _ (-1)) + (try (s.substring(i, n - 0).length()) catch _ (-1)) + (try (s.substring(k, n).length()) catch _ (-1)) + (try (s.substring(i + 1, (r = 1; i)).length()) catch _ (-1)) + r
    ) else (0)
)
assert(subB("abcd", 1, 5) == 1)
```

## Wrapping 32-bit int addition i + 2 <= s.length() at INT_MAX still throws on charAt

```babble
def wrapMargin = fn (s: string, i: int): string -> (
    if i >= 0 and i + 2 <= s.length() then (
        try ("" + s.charAt(i)) catch _ ("oob")
    ) else ("skip")
)
assert(wrapMargin("ABCD", 2147483647) == "oob" and wrapMargin("ABCD", 1) == "B")
```

## String bounds transfer handles clobbered receivers and start arguments

```babble
def strClobber = fn (s: string): string -> (
    var mutS = s; var idx = 1
    def subClobber = (try (mutS.substring((mutS = "xy"; 1))) catch _ ("err")) + mutS.substring(1)
    def subStartMod = (try (s.substring(idx + 0, (idx = 0; 0))) catch _ ("bad")) + s.substring(idx, 0)
    subClobber + "," + subStartMod
)
assert(strClobber("abc") == "bcy,bad" and strClobber("") == "erry,bad")
```

## String bounds transfer handles length-alias end bounds and margin shortfalls

```babble
def strMargin = fn (s: string): string -> (
    def n = s.length(); var out = ""
    for i in 0..<n do (
        out += s.substring(i + 1, n) + s.substring(i + 1) + (try (s.substring(i + 2)) catch _ ("w"))
    )
    out
)
assert(strMargin("abc") == "bcbccccw" and strMargin("") == "")
```

## Moving unique open list into list factory materializes a concrete default list

```babble
def p = import("open_cov_prim.ba")
def mvL = fn volatile (ul: unique list of int): int -> (
    def xs: shared list of int = list(from: move(ul))
    def readNt = fn nothrow (): int -> (var r = 0; for x in xs do (r += x); r)
    readNt()
)
assert(mvL(p.OpenL(5)) == 5 and mvL(list(5)) == 5)
```

## Moving unique open set into set factory materializes a concrete default set

```babble
def p = import("open_cov_prim.ba")
def mvS = fn volatile (us: unique set of int): int -> (
    def st: shared set of int = set(from: move(us))
    def readNt = fn nothrow (): int -> (if st.contains(7) then (10) else (0))
    readNt()
)
assert(mvS(p.OpenS(7)) == 10 and mvS(set(7)) == 10)
```

## Moving unique open map into map factory materializes a concrete default map

```babble
def m = import("open_cov_map.ba")
def mvM = fn volatile (um: unique map of (int, int)): int -> (
    def mp: shared map of (int, int) = map(from: move(um))
    def readNt = fn nothrow (): int -> (mp.getOrDefault(3, 0))
    readNt()
)
assert(mvM(m.OpenM(entry(3, 20))) == 20 and mvM(map(entry(3, 20))) == 20)
```

## Widening typed int list into nullable long and float arrays preserves elements

```babble
def ints: list of int = list(1, 2)
def al = (array of long?)(from: ints)
def af = (array of float?)(from: ints)
assert(al.at(1) == 2L and af.at(1) == 2.0f)
```

## Membership checks on numeric arrays with dynamic needle types remain sound

```babble
def checkInNum = fn (v: any): bool -> (
    v in (array of int).of(1) or v in (array of long).of(1L) or v in (array of double).of(1.0) or v in (array of float).of(1.0f)
)
assert(checkInNum(1) and not checkInNum(2) and not checkInNum("x"))
```

## Membership checks on byte, short, bool, and char arrays with dynamic needle types remain sound

```babble
def checkInSmall = fn (v: any): bool -> (
    v in (array of byte).of(byte(1)) or v in (array of short).of(short(1)) or v in (array of bool).of(true) or v in (array of char).of('a')
)
assert(checkInSmall(true) and checkInSmall('a') and not checkInSmall(2) and not checkInSmall("x"))
```

## Proven in-bounds double and long Slice reads and writes round-trip

```babble
def rtDl = fn (d: mut slice of double, l: mut slice of long): string -> (
    if d.size() > 0 and l.size() > 0 then (
        d.at(0) = d.at(0) + 0.5; l.at(0) = l.at(0) + 5L
        "" + d.at(0) + "," + l.at(0)
    ) else ("")
)
assert(rtDl((array of double).of(1.5).sliceMut(0, 1), (array of long).of(10L).sliceMut(0, 1)) == "2.0,15")
```

## Proven in-bounds short and char Slice reads and writes round-trip

```babble
def rtSc = fn (sh: mut slice of short, c: mut slice of char): string -> (
    if sh.size() > 0 and c.size() > 0 then (
        sh.at(0) = short(7); c.at(0) = 'z'
        "" + sh.at(0) + "," + c.at(0)
    ) else ("")
)
assert(rtSc((array of short).of(short(2)).sliceMut(0, 1), (array of char).of('a').sliceMut(0, 1)) == "7,z")
```

## Proven in-bounds bool and string Slice reads and writes round-trip

```babble
def rtBs = fn (bl: mut slice of bool, st: slice of string): string -> (
    if bl.size() > 0 and st.size() > 0 then (
        bl.at(0) = not bl.at(0)
        "" + bl.at(0) + "," + st.at(0)
    ) else ("")
)
assert(rtBs((array of bool).of(false).sliceMut(0, 1), (array of string).of("x").asSlice()) == "true,x")
```

## Proven in-bounds integer endian Slice reads and writes round-trip

```babble
def roundTripIntEndian = fn (sl: mut slice of byte): long -> (
    if sl.size() >= 8 then (
        sl.setI32LE(0, 0x0102_0304)
        sl.setI64LE(0, 0x0102_0304_0506_0708L)
        long(sl.getU16LE(0) + sl.getU16BE(0)) + (sl.getI64LE(0) & 0xFFL)
    ) else (0L)
)
assert(roundTripIntEndian(array of byte (8).sliceMut(0, 8)) == 0x0708L + 0x0807L + 8L)
```

## Proven in-bounds float and double endian Slice reads and writes round-trip

```babble
def fpEnd = fn (s: mut slice of byte): int -> (
    if s.size() >= 16 then (
        s.setF32LE(0, 1.5f); s.setF32BE(4, 2.5f); s.setF64LE(8, 3.5)
        def a = int(s.getF32LE(0) * 2.0f) + int(s.getF32BE(4) * 2.0f) + int(s.getF64LE(8) * 2.0)
        s.setF64BE(8, 4.5); a + int(s.getF64BE(8) * 2.0)
    ) else (0)
)
assert(fpEnd(array of byte (16).sliceMut(0, 16)) == 24)
```

## Strided byte slice preserves in-bounds element and getU8 reads while DCE keeps multi-byte stride failure

```babble
# skip babblebabble: rejects a valid program: strided slice
def checkStrided = fn (s: slice of byte): int -> (
    if s.size() >= 3 then (
        def ok = int(s.at(0)) + s.getU8(2)
        def _ = s.getI16LE(0)
        ok
    ) else (0)
)
def raw = (array of byte).of(byte(10), byte(20), byte(30), byte(40), byte(50), byte(60))
def even = raw.slice((0..<6).step(2))
assert(even.getU8(2) == 50 and (try (checkStrided(even)) catch _ (-9)) == -9)
```
