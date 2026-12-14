# Indexed list loops, BabbleCompiledObject, and direct instanceof checks (`BIP061-I6`)

Covers zero-allocation indexed `for x in xs` lowering over non-mutated `ArrayList`s,
fallback to `Iterable.iterator()` on non-`ArrayList` implementations (`SubList`, `LinkedList`,
`List.of`), `ConcurrentModificationException` parity when an aliased list is mutated,
`BabbleCompiledObject` runtime hooks, and direct `instanceof` type checks in `checkType`.

References: `BIP061-D5`, `LoopEmitter`, `ControlAndOpEmitter`, `BabbleCompiledObject`,
`BabbleObjects`, `OperatorAndLoopEffectAnalyzer`, `EffectEscapeRules`, `LoweringAnalyzer`.

```skip
interpreter-lean: unsupported: 'list'; unsupported: 'as'; expects a front-end error; stuck: No such name: java
```

## Indexed list loop on literal list with continue and empty list

```babble
def sumLiteral = fn (): int -> (
    var total = 0
    for x in list(10, 20, 30, 40) then (
        if x == 20 then (continue)
        total += x
    )
    total
)
assert(sumLiteral() == 80)

def empty = list of int ()
var ran = false
for _ in empty then (ran = true)
assert(not ran)
```

## Indexed list loop break-with-value returns early

```babble
def xs = list(3, 7, 11, 15)
def found = for x in xs then (
    if x > 8 then (break x * 2)
    0
)
assert(found == 22)
```

## Class field (list of int)? iterated with shallow mut parameter mutation

```babble
def A = class (var s: int) (def step = fn mut (d: int): int -> (this.s += d; this.s))
def H = class (def xs: (list of int)? = null) (
    def f = fn (a: mut A): int -> (
        def xs = this.xs; if xs == null then (return 0)
        var acc = 0; for v in xs then (if v > 0 then (acc += a.step(v))); acc
    )
)
def a = A(1); assert(H(list(2, -1, 5)).f(a) == 11 and a.s == 8)
```

## Frozen list iterated with io side effect preserves order and elements

```babble
def nums = freeze(list(1, 2, 3))
for n in nums then (println(n))
```

```stdout
1
2
3
```

## LinkedList and List.of fall back cleanly to Iterable.iterator()

```babble
;; skip babblebabble: uses Java classes
;; skip wasm: Java java.util.LinkedList and List.of interop
;; skip native: not portable: java.util.LinkedList
def linked: mut java.util.List of int = java.util.LinkedList()
linked.add(4)
linked.add(5)
var linkedSum = 0
for x in linked then (linkedSum += x)
assert(linkedSum == 9)

def imm = java.util.List.of(7, 8, 9)
var immSum = 0
for x in imm then (immSum += x)
assert(immSum == 24)
```

## ArrayList subList throws ConcurrentModificationException when stale

```babble
;; skip babblebabble: uses Java classes
;; skip wasm: Java ArrayList.subList ConcurrentModificationException interop
;; skip native: not portable: java.util.ConcurrentModificationException
def l = list(10, 20, 30)
def sub = l.subList(1, 3)
var s = 0; for x in sub then (s += x); assert(s == 50)
l.add(40)
def f = fn (v: java.util.List of int): int -> (var n = 0; for e in v then (n += e); n)
def cme = try (f(sub); false) catch _: java.util.ConcurrentModificationException then (true)
assert(cme)
```

## Direct aliased list mutation during loop throws ConcurrentModificationException

```babble
;; skip babblebabble: uses Java classes
;; skip wasm: Wasm list runtime has no ConcurrentModificationException modCount check
;; skip native: not portable: java.util.ConcurrentModificationException
def directAlias = fn (xs: list of int, ys: mut list of int) -> (
    for x in xs then (ys.add(x))
)
var g = list(1, 2)
def getG = fn io (): mut list of int -> (g)
def threw = try (directAlias(getG(), getG()); false)
    catch _: java.util.ConcurrentModificationException then (true)
assert(threw)
```

## Helper-mediated aliased list mutation throws ConcurrentModificationException

```babble
;; skip babblebabble: uses Java classes
;; skip wasm: Wasm list runtime has no ConcurrentModificationException modCount check
;; skip native: not portable: java.util.ConcurrentModificationException
def B = class (def a: mut list of int, def b: mut list of int) ()
def push = fn (b: mut B, v: int) -> (b.b.add(v))
def go = fn (b: mut B) -> (for x in b.a then (push(b, x)))
def xs = list(1, 2)
def threw = try (go(B(xs, xs)); false)
    catch _: java.util.ConcurrentModificationException then (true)
assert(threw)
```

## BabbleCompiledObject compiled class instanceof and mutable field update

```babble
def B1 = class (def s: string, var c: int) ()
def u: mut any = B1("hi", 3)
def toB1 = fn (v: mut any): mut B1 -> (v as B1)
assert(u is B1 and toB1(u).s == "hi")
def b = toB1(u)
b.c = 9
assert(b.c == 9 and b.s == "hi")
```

## Compiled Babble interface instanceof check and default method

```babble
def T = interface (def tag: fn (): string; def w = fn (): string -> ("[" + this.tag() + "]"))
def Impl = class (def s: string) implements T (def tag = fn (): string -> (this.s))
def toT = fn (v: any): T -> (v as T)
def d: any = Impl("hi")
assert(d is T and toT(d).w() == "[hi]")
```

## BabbleCompiledObject hooks on classof, records, and enums

```babble
def Pair = record (x: int, y: int) ()
def Color = enum (def RED; def GREEN)
def p1: any = Pair(1, 2)
def p2: any = Pair(1, 2)
assert(same(p1, p2) and ("" + p1) == "Pair(x: 1, y: 2)")
assert(("" + classof(p1)).contains("Pair"))
def c: any = Color.GREEN
assert((c as Color) == Color.GREEN and ("" + c) == "GREEN")
```

## Nullable compiled instanceof and scalar fast check paths

```babble
def Boxed = class (def label: string) ()
def optNull: any? = null
assert((optNull as Boxed?) == null)
def sVal: any = short(12)
assert((sVal as int) == 12)
def iVal: any = 42
assert((iVal as int) == 42)
def dVal: any = 3.5
assert((dVal as double) == 3.5)
def bVal: any = true
assert(bVal as bool)
def strVal: any = "babble"
assert((strVal as string) == "babble")
```

## Direct instanceof check error preserves exact Type error wording

```babble
def Named = interface (def name: fn (): string)
def Person = class (def v: string) implements Named (def name = fn (): string -> (this.v))
def Other = class (def x: int) ()
def bad: any = Other(1)
println(bad as Person)
```

```error
Type error: expected Person, got Other
```

## Nullable compiled instanceof check rejects wrong type

```babble
def Named = interface (def name: fn (): string)
def Other = class (def x: int) ()
def bad: any = Other(1)
def take = fn (n: Named?): string -> (if n == null then ("none") else (n.name()))
println(take(bad as Named?))
```

```error
Type error: expected Named?, got Other
```
