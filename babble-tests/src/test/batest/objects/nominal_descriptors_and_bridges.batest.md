# BIP061 Compiler (-O0) and NominalRefTypes coverage (`BIP061-I2`–`I7`)

```babble
;; babble preamble
def tests = import("org.babblelang.tests")
def V2 = record (x: double, y: double) ()
def BaseA = interface (def eval: fn (p: V2): double)
def BaseB = interface (def eval: fn (p: V2): double)
def Diamond = interface extends BaseA, BaseB ()
def RestI = interface (def sum: fn (head: int, tail: int...): int)
```

```skip
babblebabble: uses Babble's own Java classes; uses Java classes
interpreter-lean: unsupported: 'type'; unsupported: 'array'; stuck: No such name: import; unsupported: 'list'; unsupported: variadic pa...
wasm, native: not portable: Java package import: org.babblelang.tests
```

## NominalRefTypes: type aliases and generic array descriptors

```babble
def IntAlias = type int
def StrAlias = type string
def fAlias = fn (a: array of IntAlias, b: array of StrAlias): int -> (a.get(0) + b.get(0).length())
def fGen = fn of T (xs: array of T): int -> (xs.size())
assert(fAlias((array of int).of(3), (array of string).of("hi")) == 5 and fGen((array of string).of("a", "b")) == 2)
```

## NominalRefTypes: local classes and nested local-class arrays

```babble
def mkLocal = fn (): int -> (
    def L = class (def v: int) ()
    def xs = (array of L).of(L(4))
    def mat = (array of (array of L)).of(freeze(move(xs)))
    mat.get(0).get(0).v
)
assert(mkLocal() == 4)
```

## MethodEntryEmitter.scanNeedsNamespace: JavaFieldAssign, JavaNew via local, and super

```babble
def I = interface (def ping = fn (): int -> (7))
def Sub = class () implements I (
    def run = fn (): int -> (super(I).ping())
)
def touchJava = fn io (box: mut tests.JavaClassDemo): int -> (
    box.nonNullLabel = "hello"
    def SB = java.lang.StringBuilder
    def sb = SB("ok")
    box.nonNullLabel.length() + sb.length()
)
assert(Sub().run() == 7 and touchJava(tests.JavaClassDemo("a")) == 7)
```

## LoopEmitter: indexed list for-break value, continue, and large constant range step

```babble
def findFirst = fn (xs: list of int): int? -> (
    for x in xs then (
        if x < 0 then (continue)
        if x > 5 then (break x)
    )
)
def bigStep = fn (): int -> (
    var s = 0
    for i in (0..100000).step(40000) then (s += i)
    s
)
assert(findFirst(list(-1, 2, 8, 9)) == 8 and findFirst(list(1, 2)) == null and bigStep() == 120000)
```

## InterfaceGen and ClassGen: diamond `$u0` interface, rest-param bridge, and boxed return adapt

```babble
def DiaImpl = class () implements Diamond (
    def eval = fn (p: V2): double -> (p.x + p.y)
)
def RestImpl = class () implements RestI (
    def sum = fn (head: int, tail: int...): int -> (var s = head; for x in tail then (s += x); s)
)
def d: Diamond = DiaImpl()
def r: RestI = RestImpl()
assert(d.eval(V2(1.5, 2.5)) == 4.0 and r.sum(1, 2, 3, 4) == 10)
```

## JvmNominalTypes: primitive array descriptors (byte, short, long, float)

```babble
def H1 = record (bs: array of byte, ss: array of short, ls: array of long, fs: array of float) ()
def h1 = H1((array of byte).of(byte(1)), (array of short).of(short(2)), (array of long).of(3L), (array of float).of(4.0f))
assert(h1.bs.size() + h1.ss.size() + h1.ls.size() + h1.fs.size() == 4)
```

## JvmNominalTypes: primitive and interface array descriptors (double, bool, char, interface)

```babble
def H2 = record (ds: array of double, zs: array of bool, cs: array of char, ia: array of BaseA) ()
def h2 = H2((array of double).of(5.0), (array of bool).of(true), (array of char).of('a'), (array of BaseA).of())
assert(h2.ds.size() + h2.zs.size() + h2.cs.size() == 3 and h2.ia.size() == 0)
```
