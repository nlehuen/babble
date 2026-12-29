# Type-safe unboxed flagsets (`BIP082`)

References: `BIP082` (type-safe unboxed bitflags: symbolic & sparse `enum of int`/`enum of long`, set algebra, compound assignment, zero-allocation iteration, boxing/unboxing, records, closures, parallelism, cross-module exports, and contextual shadowing).

```babble
# babble module=flags_mod.ba
export def Perm = enum (
    def READ
    def WRITE
    def EXEC
)
export def RW: flagset of Perm = flagset(Perm.READ, Perm.WRITE)
export def hasRead = fn (p: flagset of Perm): bool -> (Perm.READ in p)
```

```babble
# babble preamble
def Perm = enum (
    def READ
    def WRITE
    def EXEC
)
def LineFlag = enum of int (
    def BLOCKING = 0x0001
    def BLOCK_MONSTERS = 0x0002
    def TWO_SIDED = 0x0004
    def SECRET = 0x0020
    def HIGH_BIT = 0x8000_0000
)
def WideFlag = enum of long (
    def LOW = 1L
    def MID = 1L << 32
    def TOP = 1L << 63
)
```

```skip
interpreter-lean: unsupported: flagset
```

## Construction, empty, all, and bits

```babble
def e = (flagset of Perm).empty
def e2 = flagset of Perm ()
def rw = flagset(Perm.READ, Perm.WRITE)
def a = (flagset of Perm).all
assert(e == e2 and e.isEmpty() and e.size() == 0 and e.bits == 0)
assert(rw.bits == 3 and rw.size() == 2 and not rw.isEmpty())
assert(a.bits == 7 and a.size() == 3)
```

## Canonical toString formatting and of factory

```babble
def e = (flagset of Perm).empty
def rw = flagset(Perm.READ, Perm.WRITE)
def o = (flagset of Perm).of(Perm.EXEC)
assert(e.toString() == "flagset()")
assert(rw.toString() == "flagset(READ, WRITE)")
assert(o.toString() == "flagset(EXEC)")
```

## Union and intersection with flagset and single enum

```babble
def r = flagset(Perm.READ)
def rw = r | Perm.WRITE
def rwe = Perm.EXEC | rw
assert(rw == flagset(Perm.READ, Perm.WRITE))
assert(rwe == (flagset of Perm).all)
assert((rwe & rw) == rw)
assert((rwe & Perm.WRITE) == flagset(Perm.WRITE))
assert((Perm.WRITE & rwe) == flagset(Perm.WRITE))
```

## Symmetric difference and masked bitwise complement

```babble
def r = flagset(Perm.READ)
def rw = flagset(Perm.READ, Perm.WRITE)
def rwe = (flagset of Perm).all
assert((rw ^ Perm.WRITE) == r)
assert((Perm.EXEC ^ r) == flagset(Perm.READ, Perm.EXEC))
assert((~rw) == flagset(Perm.EXEC))
assert((~rwe).isEmpty())
```

## Compound bitwise assignments on local var

```babble
var f = flagset of Perm ()
f |= Perm.READ
f |= flagset(Perm.WRITE, Perm.EXEC)
assert(f == (flagset of Perm).all)
f ^= Perm.WRITE
assert(f == flagset(Perm.READ, Perm.EXEC))
f &= flagset(Perm.READ, Perm.WRITE)
assert(f == flagset(Perm.READ))
```

## Membership, has, hasAll, hasAny

```babble
def rw = flagset(Perm.READ, Perm.WRITE)
assert(Perm.READ in rw and Perm.WRITE in rw)
assert(Perm.EXEC not in rw and not (Perm.EXEC in rw))
assert(rw.has(Perm.READ) and not rw.has(Perm.EXEC))
assert(rw.hasAll(flagset(Perm.READ)) and not rw.hasAll(flagset(Perm.READ, Perm.EXEC)))
assert(rw.hasAny(flagset(Perm.WRITE, Perm.EXEC)) and not rw.hasAny(flagset(Perm.EXEC)))
```

## Non-mutating with and without helpers

```babble
def rw = flagset(Perm.READ, Perm.WRITE)
assert(rw.with(Perm.EXEC) == (flagset of Perm).all)
assert(rw.without(Perm.WRITE) == flagset(Perm.READ))
assert(rw.without(Perm.EXEC) == rw)
```

## fromBits validation and fromBitsTruncating

```babble
def ok = (flagset of Perm).fromBits(5)
assert(ok != null and ok == flagset(Perm.READ, Perm.EXEC))
assert((flagset of Perm).fromBits(8) == null)
assert((flagset of Perm).fromBits(-1) == null)
assert((flagset of Perm).fromBitsTruncating(0xFF) == (flagset of Perm).all)
assert((flagset of Perm).fromBitsTruncating(0x15) == flagset(Perm.READ, Perm.EXEC))
```

## Sparse enum of int including bit 31

```babble
def f = flagset(LineFlag.BLOCKING, LineFlag.SECRET, LineFlag.HIGH_BIT)
assert(f.bits == (0x0001 | 0x0020 | 0x8000_0000))
assert(f.size() == 3)
assert(LineFlag.HIGH_BIT in f and LineFlag.TWO_SIDED not in f)
assert((~f) == flagset(LineFlag.BLOCK_MONSTERS, LineFlag.TWO_SIDED))
```

## Sparse enum of int fromBits and fromBitsTruncating

```babble
assert((flagset of LineFlag).fromBits(0x0008) == null)
assert((flagset of LineFlag).fromBits(0x8000_0001) == flagset(LineFlag.BLOCKING, LineFlag.HIGH_BIT))
assert((flagset of LineFlag).fromBitsTruncating(-1) == (flagset of LineFlag).all)
```

## Sparse enum of long including bit 63

```babble
def f = flagset(WideFlag.LOW, WideFlag.TOP)
assert(f.bits == (1L | (1L << 63)))
assert(f.size() == 2)
assert(WideFlag.TOP in f and WideFlag.MID not in f)
assert((~f) == flagset(WideFlag.MID))
assert(f.toString() == "flagset(LOW, TOP)")
```

## Sparse enum of long fromBits and fromBitsTruncating

```babble
assert((flagset of WideFlag).fromBits(2L) == null)
assert((flagset of WideFlag).fromBits(1L << 63) == flagset(WideFlag.TOP))
assert((flagset of WideFlag).fromBitsTruncating(-1L) == (flagset of WideFlag).all)
```

## Symbolic enum with 33 constants uses long backing

```babble
# babble large="33-constant enum verifies promotion from int to long backing"
def Big = enum (
    def F0; def F1; def F2; def F3; def F4; def F5; def F6; def F7
    def F8; def F9; def F10; def F11; def F12; def F13; def F14; def F15
    def F16; def F17; def F18; def F19; def F20; def F21; def F22; def F23
    def F24; def F25; def F26; def F27; def F28; def F29; def F30; def F31
    def F32
)
def s = flagset(Big.F0, Big.F32)
def raw: long = s.bits
assert(raw == (1L | (1L << 32)) and s.size() == 2 and Big.F32 in s)
```

## Single-constant enum flagset

```babble
def Solo = enum ( def ONLY )
def e = (flagset of Solo).empty
def a = (flagset of Solo).all
assert(e != a and a.bits == 1 and (~e) == a and (~a).isEmpty())
assert((flagset of Solo).fromBits(1) == a and (flagset of Solo).fromBits(2) == null)
var count = 0
for _ in e do (count += 1)
assert(count == 0)
```

## Zero-allocation for loop over dense flagset

```babble
def names = list of string ()
for p in flagset(Perm.EXEC, Perm.READ) do (names.add(p.name))
assert(names == list("READ", "EXEC"))
```

## Zero-allocation for loop over sparse int and long flagsets

```babble
def sparse = list of string ()
for lf in flagset(LineFlag.HIGH_BIT, LineFlag.SECRET, LineFlag.BLOCKING) do (
    if lf == LineFlag.SECRET then (continue)
    sparse.add(lf.name)
)
assert(sparse == list("BLOCKING", "HIGH_BIT"))

def wide = list of string ()
for wf in flagset(WideFlag.TOP, WideFlag.LOW) do (
    wide.add(wf.name)
    if wf == WideFlag.LOW then (break)
)
assert(wide == list("LOW"))
```

## Match membership and type patterns

```babble
def rw = flagset(Perm.READ, Perm.WRITE)
def check = fn (p: Perm): string -> (
    match p
        case in rw then ("allowed")
        else ("denied")
)
assert(check(Perm.READ) == "allowed" and check(Perm.EXEC) == "denied")

def boxed: any = rw
def desc = match boxed
    case def f: flagset of Perm then (f.size())
    else (-1)
assert(desc == 2)
```

## Records, equality, hashCode, and value identity

```babble
def Entry = record (name: string, perms: flagset of Perm, wide: flagset of WideFlag)
def e1 = Entry("a", flagset(Perm.READ, Perm.EXEC), flagset(WideFlag.TOP))
def e2 = Entry("a", flagset(Perm.EXEC, Perm.READ), flagset(WideFlag.TOP))
assert(e1 == e2 and set(e1).contains(e2))
assert(e1.perms.hashCode() == e2.perms.hashCode())
assert(same(flagset(Perm.READ), flagset(Perm.READ)))
```

## Nullables, safe navigation, and collections of flagsets

```babble
def maybe: (flagset of Perm)? = flagset(Perm.WRITE)
assert(maybe?.size() == 1)
def missing: (flagset of Perm)? = null
assert(missing?.size() == null)
def items = list(flagset(Perm.READ), flagset(Perm.WRITE))
assert(items.get(0) == flagset(Perm.READ) and items.size() == 2)
```

## Safe navigation to a flagset field, each time that the code runs

```babble
def Box = record (flags: flagset of Perm)
def writable = fn (b: Box?): bool -> (
    def flags = b?.flags
    if flags != null then (Perm.WRITE in flags) else (false)
)
def b = Box(flagset(Perm.WRITE))
var n = 0
for x in list(b, null, b, b) do (if writable(x) then (n += 1))
assert(n == 3)
```

## Safe navigation to a variable flagset field

```babble
def Cell = class (var flags: flagset of Perm)
def show = fn io (c: Cell?): string -> ("" + c?.flags)
def c = Cell(flagset(Perm.READ))
for _ in 0..<3 do (
    println(show(c))
    c.flags |= Perm.WRITE
)
println(show(null))
```

```stdout
flagset(READ)
flagset(READ, WRITE)
flagset(READ, WRITE)
null
```

## Safe call of a method with flagset arguments and result

```babble
def Cell = class (def flags: flagset of Perm) (
    def get = fn (): flagset of Perm -> (this.flags)
    def with = fn (more: flagset of Perm = flagset(Perm.EXEC)): flagset of Perm -> (this.flags | more)
)
def c = Cell(flagset(Perm.READ))
for x: Cell? in list(c, null, c) do (
    println("" + x?.get() + " " + x?.with() + " " + x?.with(more: flagset(Perm.WRITE)))
)
```

```stdout
flagset(READ) flagset(READ, EXEC) flagset(READ, WRITE)
null null null
flagset(READ) flagset(READ, EXEC) flagset(READ, WRITE)
```

## Flagset function values called through any, nullable and generic types

```babble
def apply of T = fn (f: fn (): T): T -> (f())
def dynamic = fn (f: fn (): any): any -> (f())
def nullable = fn (f: fn (): (flagset of Perm)?): (flagset of Perm)? -> (f())
def write = fn (): flagset of Perm -> (flagset(Perm.WRITE))
for _ in 0..<2 do (
    assert(Perm.WRITE in apply(write))
    println("" + apply(write) + " " + dynamic(write) + " " + nullable(write))
)
```

```stdout
flagset(WRITE) flagset(WRITE) flagset(WRITE)
flagset(WRITE) flagset(WRITE) flagset(WRITE)
```

## Generic functions as flagset function values

```babble
def pass of T = fn (f: fn (T): T, x: T): T -> (f(x))
def same of T = fn (x: T): T -> (x)
def readable = fn (s: flagset of Perm): flagset of Perm -> (flagset(Perm.READ) | s)
def keep: fn (flagset of Perm): flagset of Perm = same
for _ in 0..<2 do (
    assert(pass(readable, flagset(Perm.WRITE)) == flagset(Perm.READ, Perm.WRITE))
    assert(keep(flagset(Perm.EXEC)) == flagset(Perm.EXEC))
)
```

## Constructor as a flagset function value

```babble
def Cell = class (def flags: flagset of Perm)
def make: fn (flagset of Perm): Cell = Cell
for _ in 0..<2 do (assert(make(flagset(Perm.READ)).flags == flagset(Perm.READ)))
```

## Wide and sparse flagsets through function values and safe calls

```babble
def Ops = record (id: fn (flagset of WideFlag): flagset of WideFlag, get: fn (): any)
def ops: Ops? = Ops(
    fn (w: flagset of WideFlag): flagset of WideFlag -> (w),
    fn (): flagset of LineFlag -> (flagset(LineFlag.BLOCKING, LineFlag.HIGH_BIT))
)
for _ in 0..<2 do (println("" + ops?.id(flagset(WideFlag.LOW, WideFlag.TOP)) + " " + ops?.get()))
```

```stdout
flagset(LOW, TOP) flagset(BLOCKING, HIGH_BIT)
flagset(LOW, TOP) flagset(BLOCKING, HIGH_BIT)
```

## Flagsets through a generic interface

```babble
def Source of T = interface (
    def one: fn (): T
    def two = fn (): T -> (this.one())
)
def P = class () implements Source of (flagset of Perm) (
    def one = fn (): flagset of Perm -> (flagset(Perm.WRITE))
)
def s: Source of (flagset of Perm) = P()
println("" + s.one() + " " + s.two())
```

```stdout
flagset(WRITE) flagset(WRITE)
```

## Flagset arguments through a generic interface

```babble
def Mapper of T = interface (def get: fn (T): T)
def P = class () implements Mapper of (flagset of Perm) (
    def get = fn (a: flagset of Perm): flagset of Perm -> (a | flagset(Perm.EXEC))
)
def m: Mapper of (flagset of Perm) = P()
for _ in 0..<2 do (assert(m.get(flagset(Perm.READ)) == flagset(Perm.READ, Perm.EXEC)))
```

## Interface method implemented by a function member on flagsets

```babble
def Adder = interface (def add: fn (flagset of Perm): flagset of Perm)
def plus = fn (e: flagset of Perm): shared fn (flagset of Perm): flagset of Perm -> (
    fn (a: flagset of Perm): flagset of Perm -> (a | e)
)
def Sum = class () implements Adder (def add = plus(flagset(Perm.EXEC)))
def a: Adder = Sum()
for _ in 0..<2 do (assert(a.add(flagset(Perm.READ)) == flagset(Perm.READ, Perm.EXEC)))
```

## User-defined iterator of flagsets

```babble
def It = class (var n: int) (
    def hasNext = fn (): bool -> (this.n > 0)
    def next = fn mut (): flagset of Perm -> (
        this.n -= 1
        if this.n == 1 then (flagset(Perm.READ)) else (flagset(Perm.WRITE))
    )
)
def W = class () (def iterator = fn (): It -> (It(2)))
for x in W() do (println(Perm.READ in x))
for x: any in W() do (println(x))
for _ in W() do (println("-"))
```

```stdout
true
false
flagset(READ)
flagset(WRITE)
-
-
```

## Flagsets through a Java functional interface

```babble
# skip wasm: not portable: java.*
# skip babblebabble: uses Java classes
def Mark = class () implements java.util.function.UnaryOperator of (flagset of Perm) (
    def apply = fn mut (x: flagset of Perm): flagset of Perm -> (x | flagset(Perm.EXEC))
)
def xs: mut list of (flagset of Perm) = list(flagset(Perm.READ), flagset(Perm.WRITE))
xs.replaceAll(Mark())
println(xs)
```

```stdout
[flagset(READ, EXEC), flagset(WRITE, EXEC)]
```

## Bounded scalar return from size()

```babble
def checkSize = fn (fs: flagset of Perm): int(0..3) -> (fs.size())
assert(checkSize(flagset(Perm.READ, Perm.EXEC)) == 2)
```

## Closures and parallel tasks with flagsets

```babble
def base = flagset(Perm.READ)
def add = fn (extra: Perm): flagset of Perm -> (base | extra)
assert(add(Perm.WRITE) == flagset(Perm.READ, Perm.WRITE))
def combined = parallel (
    def p1 = base | Perm.WRITE
    def p2 = base | Perm.EXEC
) then (
    p1 | p2
)
assert(combined == (flagset of Perm).all)
```

## Cross-module flagset exports and calls

```babble
def fm = import("flags_mod.ba")
assert(fm.RW.size() == 2)
assert(fm.hasRead(fm.RW))
assert(not fm.hasRead(flagset(fm.Perm.EXEC)))
```

## Contextual flagset identifier can still be shadowed

```babble
def s = flagset(Perm.READ)
def f = fn (flagset: int): int -> (flagset + 1)
def g = fn (): int -> (def flagset = 42; flagset)
assert(Perm.READ in s and f(9) == 10 and g() == 42)
```

## Empty flagset() inferred from expected type

```babble
def accept = fn (fs: flagset of Perm): bool -> (fs.isEmpty())
def e: flagset of Perm = flagset()
assert(e.isEmpty() and accept(flagset()))
```

## Enum aliases in flagset construction and membership

```babble
def Mode = enum (
    def R
    def W
    def READ_ONLY = R
)
def fs = flagset(Mode.READ_ONLY)
assert(Mode.R in fs and Mode.READ_ONLY in fs and fs.size() == 1)
```

## Class mutable flagset field with compound bitwise assignment

```babble
def Holder = class () (
    var flags: flagset of Perm = flagset of Perm ()
    def grant = fn mut (p: Perm) -> (this.flags |= p)
    def revoke = fn mut (p: Perm) -> (this.flags &= ~flagset(p))
)
def h = Holder()
h.grant(Perm.READ)
h.grant(Perm.EXEC)
h.revoke(Perm.READ)
assert(h.flags == flagset(Perm.EXEC))
```

## String concatenation with flagset

```babble
def rw = flagset(Perm.READ, Perm.WRITE)
assert("p=" + rw == "p=flagset(READ, WRITE)")
assert("" + rw + "!" == "flagset(READ, WRITE)!")
```

## Interface method returning and accepting flagset

```babble
def Gate = interface (
    def get: fn (): flagset of Perm
    def has: fn (n: flagset of Perm): bool
)
def Box = class (def p: flagset of Perm) implements Gate (
    def get = fn (): flagset of Perm -> (this.p)
    def has = fn (n: flagset of Perm): bool -> (this.p.hasAll(n))
)
def g: Gate = Box(flagset(Perm.READ, Perm.WRITE))
assert(g.get().size() == 2 and g.has(flagset(Perm.READ)))
```

## Boxed flagset equality, hashing, and formatting via any

```babble
def a: shared any = flagset(Perm.READ, Perm.WRITE)
def b: shared any = flagset(Perm.READ, Perm.WRITE)
def w: shared any = flagset(WideFlag.LOW, WideFlag.TOP)
def m = map(entry(a, 1), entry(w, 2))
assert(a == b and a != w and m.get(b) == 1 and m.get(w) == 2)
assert("" + a == "flagset(READ, WRITE)" and "" + w == "flagset(LOW, TOP)")
assert((w as flagset of WideFlag).bits == (1L | (1L << 63)))
```

## Error: malformed `flagset` type annotations and `mut flagset`

```babble
# skip babblebabble: reports a different diagnostic
def a: flagset = 1
def b: flagset of (Perm, Perm) = flagset(Perm.READ)
def c: mut flagset of Perm = flagset(Perm.READ)
```

```diagnostic
error[E0220]: flagset requires an enum type argument: flagset of E
  --> <input>:18:8
   |
18 | def a: flagset = 1
   |        ^^^^^^^

error[E0204]: Wrong number of type arguments for flagset: expected 1, got 2
  --> <input>:19:8
   |
19 | def b: flagset of (Perm, Perm) = flagset(Perm.READ)
   |        ^^^^^^^^^^^^^^^^^^^^^^^

error[E0303]: flagset is immutable and cannot be mut: flagset of Perm
  --> <input>:20:8
   |
20 | def c: mut flagset of Perm = flagset(Perm.READ)
   |        ^^^
```

## Error: invalid `flagset` expression type arguments and constructor calls

```babble
# skip babblebabble: reports a different diagnostic
def a = flagset of (Perm, Perm) ()
def b = flagset of int ()
def c = flagset()
def d = flagset(1, 2)
def e = flagset(x: Perm.READ)
def f = flagset(...list(Perm.READ))
```

```diagnostic
error[E0204]: Wrong number of type arguments for flagset: expected 1, got 2
  --> <input>:18:20
   |
18 | def a = flagset of (Perm, Perm) ()
   |                    ^^^^^^^^^^^^

error[E0220]: flagset type argument must be a Babble enum: int
  --> <input>:19:20
   |
19 | def b = flagset of int ()
   |                    ^^^

error[E0201]: Cannot infer enum type for empty flagset(): write 'flagset of E ()' or '(flagset of E).empty'
  --> <input>:20:9
   |
20 | def c = flagset()
   |         ^^^^^^^^^

error[E0220]: flagset type argument must be a Babble enum: int
  --> <input>:21:17
   |
21 | def d = flagset(1, 2)
   |                 ^

error[E0220]: flagset does not accept named arguments
  --> <input>:22:17
   |
22 | def e = flagset(x: Perm.READ)
   |                 ^^^^^^^^^^^^

error[E0222]: flagset constructor does not support spread arguments
  --> <input>:23:17
   |
23 | def f = flagset(...list(Perm.READ))
   |                 ^^^^^^^^^^^^^^^^^^
```
