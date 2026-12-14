# Java bridges, field assignments, and namespace-scan codegen edge cases

Covers `ClassGen.emitJavaMethodBridge`, `AssignAndMemberEmitter.emitThisFieldAssign` and `emitSimpleJavaFieldAssign`, `HirBuilder.isPureStaticJavaChain`, and `MethodEntryEmitter.scanNeedsNamespace` at `-O0`.

```babble
;; babble module=xm_field_box.ba
export def MBox = class (var n: int, var d: double, var s: string) ()
```

```skip
interpreter-lean: unsupported: Java interfaces; stuck: No such name: java; unsupported: 'array'; unsupported: 'double'; virtual modules...
```

## Local ThisFieldAssign value-needed, discarded, widening, and compound

```babble
def Loc = class (var n: int, var d: double, var s: string) (
    def setAll = fn mut (k: int): double -> (
        this.n = k; def rn = (this.n = k + 1)
        this.d = k; def rd = (this.d = double(k + 2))
        this.s = "a"; def rs = (this.s = "b")
        this.n += 3; def c1 = (this.n += 1); this.d += 2
        rn + rd + c1 + rs.length()
    )
)
assert(Loc(0, 0.0, "").setAll(2) == 15.0)
```

## Cross-module ThisFieldAssign on primitive and reference fields

```babble
def xm = import("xm_field_box.ba")
def m = xm.MBox(1, 1.0, "x")
m.n = 2; def en = (m.n = 3)
m.d = 4; def ed = (m.d = 5.0)
m.s = "p"; def es = (m.s = "q")
m.n += 4; m.d += 1
assert(en == 3 and ed == 5.0 and es == "q" and m.n == 7 and m.d == 6.0)
```

## Java instance field assignment (discarded, value-needed, and compound)

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.awt.Point
def p = java.awt.Point(1, 2)
p.x = 10
def vx = (p.x = 12)
p.y += 5
def vy = (p.y += 3)
assert(p.x == 12 and vx == 12 and p.y == 10 and vy == 10)
```

## Java DoubleBinaryOperator bridge with optional trailing param

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.function.DoubleBinaryOperator.applyAsDouble
def DAdd = class () implements java.util.function.DoubleBinaryOperator (
    def applyAsDouble = fn (a: double, b: double, c: double = 1.0): double -> (a + b + c)
)
def d: mut shared java.util.function.DoubleBinaryOperator = DAdd()
assert(d.applyAsDouble(2.0, 3.0) == 6.0)
```

## Java LongUnaryOperator bridge

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.function.LongUnaryOperator.applyAsLong
def LInc = class () implements java.util.function.LongUnaryOperator (
    def applyAsLong = fn (x: long): long -> (x + 2L)
)
def l: mut shared java.util.function.LongUnaryOperator = LInc()
assert(l.applyAsLong(5L) == 7L)
```

## Java Comparator bridge via inherited Babble interface default

```babble
;; skip babblebabble: uses Java classes
def DefCmp = interface (
    def compare = fn (a: any?, b: any?): int -> (0)
)
def UseDef = class () implements DefCmp, java.util.Comparator of any? ()
def c: mut shared java.util.Comparator of any? = UseDef()
assert(c.compare(1, 2) == 0)
```

## Java IntUnaryOperator bridge with rest parameter

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.function.IntUnaryOperator.applyAsInt
def RestRun = class () implements java.util.function.IntUnaryOperator (
    def applyAsInt = fn (xs: int...): int -> (var s = 0; for x in xs then (s += x); s)
)
def r: mut shared java.util.function.IntUnaryOperator = RestRun()
assert(r.applyAsInt(9) == 9)
```

## Static Java nested-class chain and Java field scan in method

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.*
def may = fn (b: bool): int -> (if b then (throw exception("x")) else (0))
def Scan1 = class () (
    def run = fn io (): int -> (
        def ub = java.lang.Character.UnicodeBlock.of('A')
        def p = java.awt.Point(3, 4); p.x = 5
        def t = try (may(false) + p.x + p.y) catch _ then (0) finally (p.y = 6)
        t + (if ub != null then (1) else (0))
    )
)
assert(Scan1().run() == 10)
```

## Namespace scan across local class, interface, and overload set in method

```babble
def Scan2 = class () (
    def run = fn io (): int -> (
        def Loc = class (def v: int) ()
        def I = interface (def g: fn (): int)
        def ov = overload (fn (x: int): int -> (x), fn (s: string): int -> (s.length()))
        Loc(1).v + ov(2) + ov("abc")
    )
)
assert(Scan2().run() == 6)
```

## Pure static Java chains: parenthesized, javax, local alias, dynamic receiver, and Java enum range

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.*
def getMath = fn () -> (java.lang.Math)
def run = fn io (): int -> (
    def a = (java.lang.Math).abs(-3)
    def b = javax.swing.SwingConstants.CENTER
    def m = java.lang.Math
    def c = m.abs(-4)
    def d = getMath().abs(-5)
    def r = java.time.DayOfWeek.MONDAY..java.time.DayOfWeek.WEDNESDAY
    a + b + c + d + (if java.time.DayOfWeek.TUESDAY in r then (1) else (0))
)
assert(run() == 13)
```

## Java collection array element types

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.ArrayList
def f = fn io (): int -> (
    def a1 = (array of java.util.ArrayList of int).of(java.util.ArrayList())
    def a2 = (array of java.util.TreeSet of int).of(java.util.TreeSet())
    def a3 = (array of java.util.LinkedHashSet of int).of(java.util.LinkedHashSet())
    a1.size() + a2.size() + a3.size()
)
assert(f() == 3)
```

## Java map and nested Java class array element types

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.util.TreeMap
def f = fn io (): int -> (
    def a4 = (array of java.util.TreeMap of (string, int)).of(java.util.TreeMap())
    def a5 = (array of java.util.LinkedHashMap of (string, int)).of(java.util.LinkedHashMap())
    def a6 = (array of array of java.awt.Point).of((array of java.awt.Point).of(java.awt.Point(1, 2)))
    a4.size() + a5.size() + a6.size()
)
assert(f() == 3)
```

## Java Map.Entry array element type and Java interface intersection match

```babble
;; skip babblebabble: uses Java classes
;; skip wasm, native: not portable: java.lang.Runnable
def B = class () implements java.lang.Runnable, java.io.Closeable (
    def run = fn () -> ()
    def close = fn () -> ()
)
def chk = fn io (x: any): int -> (
    def ae = (array of java.util.Map.Entry of (string, int)).of(entry("k", 1))
    ae.size() + (match x case is java.lang.Runnable & java.io.Closeable then (1) else (0))
)
assert(chk(B()) == 2 and chk(1) == 1)
```
