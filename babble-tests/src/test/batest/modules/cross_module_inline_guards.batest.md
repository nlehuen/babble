# Cross-module inline exporter self-contained and pattern guards

Covers `CrossModuleInlineExporter.scanCrossModuleSelfContained`, `isPatternCrossModuleSelfContained`, and `collectCrossModuleStaticMethods` at `-O1`.

```babble
;; babble module=xm_inline_guards_a.ba
export def E = enum (def A; def B; def C)
export def Other = record (v: int) ()
export def Base = interface (def getB = fn (): int -> (4))
export def Sub = class (def x: int) implements Base (
    def viaSuper = fn (): int -> (super.getB() + 1)
    def viaThisCall = fn (): int -> (this.viaSuper())
    def initField = fn (): int -> (Other(1).v)
)
export def Box = class (var n: int) (
    def addCompound = fn mut (k: int): int -> (this.n += k)
    def copyOther = fn (o: Other): Other -> (Other(o.v + this.n))
) static (
    private def privS = fn (x: int): int -> (x)
    private def mutS = 1
    def ov = overload (fn (x: int): int -> (x + 1), fn (s: string): int -> (s.length()))
    def pubS = fn volatile (x: int): int -> (this.privS(x) + this.mutS)
)
```

```babble
;; babble module=xm_inline_guards_b.ba
def a = import("xm_inline_guards_a.ba")
var g = 0
def locFn = fn (x: int): int -> (x + 2)
def LocCls = class () () static (def s = fn (x: int): int -> (x + 3))
export def fNameAssign = fn io (): int -> (g = 5; g)
export def fDirectCall = fn (x: int): int -> (locFn(x))
export def fStaticCall = fn (x: int): int -> (LocCls.s(x))
export def fEnumConst = fn (): int -> (a.E.A.ordinal + a.E.values().size())
export def fEnumRange = fn (): int -> (var c = 0; for _ in a.E.A..a.E.B then (c += 1); c)
export def fArrCreate = fn (): int -> ((array of a.Other).of(a.Other(1)).size())
```

```babble
;; babble module=xm_inline_guards_c.ba
def a = import("xm_inline_guards_a.ba")
export def fMatchPats = fn (v: any, n: int): int -> (
    def p1 = match n case 1..3 then (1) case in list(4, 5) then (2) case < 10 | == 10 then (3) else (0)
    def p2 = match v case def s: string then (s.length()) case is tuple(def _, def _) then (1) else (0)
    p1 + p2
)
export def fMatchEnum = fn (e: a.E): int -> (
    match e case a.E.A then (1) case a.E.B..a.E.C then (2)
)
export def fMatchRec = fn (o: a.Other): int -> (
    match o case is a.Other(def k) then (k)
)
```

```skip
interpreter-lean: virtual modules
```

## Importing and calling cross-module functions with self-contained bailouts

```babble
def b = import("xm_inline_guards_b.ba")
assert(b.fNameAssign() == 5 and b.fDirectCall(3) == 5 and b.fStaticCall(4) == 7)
assert(b.fEnumConst() == 3 and b.fEnumRange() == 2 and b.fArrCreate() == 1)
```

## Importing cross-module match pattern functions

```babble
def a = import("xm_inline_guards_a.ba")
def c = import("xm_inline_guards_c.ba")
assert(c.fMatchPats("hi", 2) == 3 and c.fMatchPats(tuple(1, 2), 4) == 3)
assert(c.fMatchEnum(a.E.A) == 1 and c.fMatchEnum(a.E.B) == 2 and c.fMatchRec(a.Other(9)) == 9)
```

## Importing classes with static overloads, super calls, and compound field writes

```babble
def a = import("xm_inline_guards_a.ba")
def s = a.Sub(4)
def bx = a.Box(2)
assert(s.viaSuper() == 5 and s.viaThisCall() == 5 and s.initField() == 1)
assert(bx.addCompound(3) == 5 and bx.copyOther(a.Other(4)).v == 9)
assert(a.Box.ov(5) == 6 and a.Box.ov("abc") == 3 and a.Box.pubS(7) == 8)
```
