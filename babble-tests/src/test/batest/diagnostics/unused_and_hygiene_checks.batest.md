# Unused declarations, exposed private types, shadowing, field hiding, and call-argument checks

References: `BIP066-I4`, `BIP066-I5`, `E0125` (`ExposedPrivateType`), `W0016`–`W0019` (`UnusedDeclarationAnalyzer`), `W0020` (`GenericTypeParamAnalyzer`), `W0021`–`W0022` (`DeclarationHygieneChecks`), `W0023` (`CallArgumentBugAnalyzer`).

## Exported function exposing unexported local record reports E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Secret = record (code: int) ()
export def makeSecret = fn (c: int): Secret -> (Secret(c))
```

```error
Exported declaration 'makeSecret' exposes non-exported type 'Secret' in its public signature
```

## Exported type alias exposing unexported local class reports E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Hidden = class (def x: int) ()
export def PublicAlias = type list of Hidden
```

```error
Exported declaration 'PublicAlias' exposes non-exported type 'Hidden' in its public signature
```

## Exported class public field exposing unexported type reports E0125 while private field is clean

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def Internal = record (n: int) ()
export def Service = class () (
    private def ok = Internal(1)
    def bad = Internal(2)
    def readOk = fn (): int -> (this.ok.n)
)
```

```error
Exported declaration 'Service' exposes non-exported type 'Internal' in its public signature
```

## Exported class implementing unexported mixin interface compiles cleanly

```babble
;; skip interpreter-lean: unsupported: 'export'
def Mixin = interface (def tag = fn (): int -> (7))
export def Impl = class () implements Mixin ()
assert(Impl().tag() == 7)
```

## Unused module import and private class members emit W0016 and W0019

```babble
;; babble module=helper.ba
export def k = 1
```

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'export'
def unusedImp = import("helper.ba")
def _UnusedTop = record (a: int) ()
export def Box = class (def v: int) (
    private def unusedField = 10
    private def unusedMethod = fn (): int -> (1)
)
assert(Box(5).v == 5)
```

```stderr
Warning: Unused import 'unusedImp'
Warning: Unused private field 'unusedField'
Warning: Unused private method 'unusedMethod'
```

## Unused local, loop, catch, pattern, and parameter bindings emit W0016

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'export'
def helper = fn (a: int, unusedParam: int): int -> (a + 1)
export def run = fn (x: int): int -> (
    def unusedLocal = 99
    var sum = 0
    for unusedIdx in 0..<2 then (sum += helper(x, 0))
    try (discard(10 // x)) catch unusedEx then (sum += 1)
    def m = match tuple(1, 2) case is tuple(def a, def unusedPat) then (a)
    sum + m
)
assert(run(1) == 5)
```

```stderr
Warning: Unused parameter 'unusedParam'
Warning: Unused local variable 'unusedLocal'
Warning: Unused loop variable 'unusedIdx'
Warning: Unused catch variable 'unusedEx'
Warning: Unused pattern binding 'unusedPat'
```

## Fresh local containers populated but never read emit W0017

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'set'
def run = fn (): int -> (
    def setA = set of int()
    setA.add(1)
    def mapA = map of (string, int)()
    mapA.put("k", 1)
    def arr = array of int(2)
    arr.set(0, 9)
    1
)
assert(run() == 1)
```

```stderr
Warning: Local set 'setA' is modified, but its contents are never read
Warning: Local map 'mapA' is modified, but its contents are never read
Warning: Local array 'arr' is modified, but its contents are never read
```

## Write-only private fields and unmutated private var fields emit W0017 and W0018

```babble
;; skip babblebabble: expects front-end warnings
def Counter = class () (
    private var writeOnly = 0
    private var readOnly = 5
    def bump = fn mut (): int -> (
        this.writeOnly += 1
        this.readOnly
    )
)
assert(Counter().bump() == 5)
```

```stderr
Warning: Private field 'writeOnly' is modified, but its value is never read
Warning: Private 'var' field 'readOnly' is never reassigned; declare it as 'private def'
```

## Write-only locals, unread fresh containers, and unmutated var bindings emit W0017 and W0018

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'list'
def run = fn (var pReadOnly: int, var pWriteOnly: int): int -> (
    pWriteOnly += 1
    var deadAcc = 0
    deadAcc += 10
    def deadList = list of int()
    deadList.add(1)
    var neverMutated = 3
    pReadOnly + neverMutated
)
assert(run(2, 4) == 5)
```

```stderr
Warning: Mutable parameter 'pReadOnly' is never reassigned; remove 'var'
Warning: Parameter 'pWriteOnly' is modified, but its updated value is never read
Warning: Variable 'deadAcc' is assigned or updated, but its value is never read
Warning: Local list 'deadList' is modified, but its contents are never read
Warning: Mutable variable 'neverMutated' is never reassigned; declare it with 'def'
```

## Unused and return-only generic type parameters emit W0020 while body-referenced type vars stay clean

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'list'
def Tag of _T = record (v: int) ()
def Bad of T = class (def x: int) ()
def badF = fn of T (x: int): int -> (x)
def retF = fn of T (x: int): T -> (throw exception("" + x))
def okF = fn of T (): bool -> ((list of T()).isEmpty())
assert(Tag of string(1).v + Bad of int(2).x + badF of string(3) == 6 and okF of int())
discard(retF)
```

```stderr
Warning: Unused type parameter 'T' on 'Bad'
Warning: Unused type parameter 'T'
Warning: Type parameter 'T' is used only as the bare return type and never in any formal parameter
```

## Type parameter shadowing enclosing type parameter or nominal type emits W0021

```babble
;; skip babblebabble: expects front-end warnings
def Item = record (v: int) ()
def Holder of T = class (def x: T) (
    def shadowTv = fn of T (y: T): T -> (y)
)
def shadowType = fn of Item (x: Item): Item -> (x)
assert(Holder(1).shadowTv("ok") == "ok" and shadowType(9) == 9)
assert(Item(4).v == 4)
```

```stderr
Warning: Type parameter 'T' shadows enclosing type parameter 'T'
Warning: Type parameter 'Item' shadows in-scope type 'Item'
```

## Inherited interface and Java constant hiding emit W0022

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: Java interfaces
;; skip wasm, native: not portable: java.io.ObjectStreamConstants
def HasId = interface (def id: int) static (def K = 1)
def Sub = class (def K: int, def id: int) implements HasId ()
def JSub = class (def STREAM_MAGIC: int) implements java.io.ObjectStreamConstants ()
assert(Sub(3, 4).K + Sub(3, 4).id + JSub(5).STREAM_MAGIC == 12)
```

```stderr
Warning: Field 'K' on 'Sub' hides inherited field 'K' of 'HasId'
Warning: Field 'STREAM_MAGIC' on 'JSub' hides inherited field 'STREAM_MAGIC' of 'ObjectStreamConstants'
```

## Nested-type field hiding enclosing field emits W0022 while interface properties stay clean

```babble
;; skip babblebabble: expects front-end warnings
def HasId = interface (def id: int)
def Out = class (def s: int, def id: int) (
    def calc = fn (): int -> (
        def Nest = record (s: int) ()
        def Impl = record (id: int) implements HasId ()
        Nest(1).s + Impl(2).id + this.s + this.id
    )
)
assert(Out(5, 6).calc() == 14)
```

```stderr
Warning: Field 's' on 'Nest' hides field 's' of enclosing type 'Out'
```

## Exported object, constructor parameter, and bounded generic exposing unexported type report E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def PrivI = interface (def tag: fn (): int)
export def badObj = object (def f: PrivI? = null)
```

```error
Exported declaration 'badObj' exposes non-exported type 'PrivI' in its public signature
```

## Generic type parameters referenced via loops, locals, and nested closures stay clean

```babble
;; skip interpreter-lean: unsupported: 'list'
def useBody = fn of (B, C, D) (xs: list of B): int -> (
    def cl = fn (): C? -> (null)
    for _: B in xs then ()
    def loc: D? = null
    discard(cl())
    if loc == null then (1) else (0)
)
assert(useBody of (string, bool, double)(list("a")) == 1)
```

## Generic type parameters referenced via destructuring patterns stay clean

```babble
;; skip interpreter-lean: unsupported: 'match'
def Box of V = record (v: V) ()
def usePats = fn of (A, B) (x: Box of A | tuple of (A, B) | int): int -> (
    match x
    case is Box(def _) then (1)
    case is tuple(def _, def _) then (2)
    else (0)
)
assert(usePats of (int, string)(Box(1)) == 1)
```

## Function type annotation shadowing enclosing type parameter and type alias shadowing emit W0021

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'type'
def Alias = type int
def Outer of T = class (def v: T) (
    def apply = fn (f: fn of T (T): T, x: T): T -> (f of T(x))
)
def useAlias = fn of Alias (x: Alias): Alias -> (x)
assert(Outer(1).apply(fn of U (u: U): U -> (u), 1) + useAlias(2) == 3)
def _a: Alias = 0
```

```stderr
Warning: Type parameter 'T' shadows enclosing type parameter 'T'
Warning: Type parameter 'Alias' shadows in-scope type 'Alias'
```

## Swapped getter/field arguments on indirect function values emit W0023

```babble
;; skip babblebabble: expects front-end warnings
def Dim = class (def width: int, def height: int) (
    def getWidth = fn (): int -> (this.width)
    def getHeight = fn (): int -> (this.height)
    def eval = fn (f: fn (width: int, height: int): int): int -> (
        f(this.height, this.width) + f(this.getHeight(), this.getWidth())
    )
)
assert(Dim(2, 5).eval(fn (w: int, h: int): int -> (w + h)) == 14)
```

```stderr
Warning: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
Warning: Arguments 'Height' and 'Width' appear swapped for parameters 'width' and 'height'
```

## Body-only generic type parameters referenced in match destructuring patterns stay clean

```babble
;; skip interpreter-lean: unsupported: 'match'
def Box of V = record (v: V) ()
def bodyPats = fn of (A, B, C) (f: bool): int -> (
    match (if f then (Box of A?(null)) else if not f then (list of B()) else (Box of C?(null)))
    case is list() | is Box(null) then (1)
    case is Box(def _) if not f then (2)
    case is list(def _) then (3)
    case is Box then (4)
    else (0)
)
assert(bodyPats of (int, string, bool)(true) == 1)
```

## Body-only generic type parameters referenced in method calls, collections, and F-bounds stay clean

```babble
;; skip interpreter-lean: unsupported: 'list'
def Helper = record () (
    def tag = fn of T (v: T?): int -> (if v == null then (1) else (2))
)
def fbound = fn of (A, B: Iterable of A) (xs: B): int -> (if xs.iterator().hasNext() then (1) else (0))
def bodyCalls = fn of (G, K) (): int -> (
    Helper().tag of G(null) + list of K().size() + fbound of (int, list of int)(list(1))
)
assert(bodyCalls of (short, float)() == 2)
```

## Body-only generic type parameters referenced in parallel, calls, collections, and nested records stay clean

```babble
;; skip interpreter-lean: unsupported: 'list'
def id = fn of U (u: U): U -> (u)
def bodyCtrl = fn of (P: Send, N, M, C) (n: int): int -> (
    def Rec = record (v: N?) ()
    def xs = try (if n < 0 then (throw exception("e")); list of C()) catch _: exception then (list of C())
    parallel ((def _p: P? = null; ()))
    discard(Rec(null))
    discard(id of (M?)(null))
    xs.size() + 1
)
assert(bodyCtrl of (int, string, bool, int)(1) == 1)
```

## Exported generic function bound exposing unexported interface reports E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def PrivI = interface (def tag: fn (): int)
export def badBound = fn of (T: PrivI) (x: T): int -> (x.tag())
```

```error
Exported declaration 'badBound' exposes non-exported type 'PrivI' in its public signature
```

## Exported class constructor parameter exposing unexported record reports E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def PrivR = record (n: int) ()
export def BadCtor = class (_: PrivR, def ok: int) ()
```

```error
Exported declaration 'BadCtor' exposes non-exported type 'PrivR' in its public signature
```

## Exported class static field exposing unexported record reports E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def PrivR = record (n: int) ()
export def BadStatic = class (def x: int) () static (def s: PrivR? = null)
```

```error
Exported declaration 'BadStatic' exposes non-exported type 'PrivR' in its public signature
```

## Nested record inside static block hiding enclosing static field emits W0022

```babble
;; skip babblebabble: expects front-end warnings
def Outer = class (def instOnly: int) () static (
    def sf = 10
    def mk = fn (): int -> (
        def Inner = record (sf: int, instOnly: int) ()
        Inner(1, 2).sf + Inner(1, 2).instOnly + this.sf
    )
)
assert(Outer(9).instOnly + Outer.mk() == 22)
```

```stderr
Warning: Field 'sf' on 'Inner' hides field 'sf' of enclosing type 'Outer'
```

## Chaining constructor ignoring matching target parameter emits W0023

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: explicit init constructors
def Rect = class (def width: int, def height: int) (
    init (width: int, height: int, _scale: int) -> (
        this(width, width)
    )
)
assert(Rect(3, 7, 1).height == 3)
```

```stderr
Warning: Chaining constructor parameter 'height' matches target 'height' but is ignored by 'this(...)'
```

## Swapped positional call arguments emit W0023 while named arguments stay clean

```babble
;; skip babblebabble: expects front-end warnings
;; skip verifier-lean: outside the fragment: named arguments
def Box = record (width: int, height: int) (
    def resize = fn (width: int, height: int): int -> (width * 10 + height)
)
def area = fn (width: int, height: int): int -> (width * 10 + height)
def width = 3; def height = 7
def b = Box(height, width)
assert(b.resize(height, width) + area(((height)), ((width))) + area(width: height, height: width) > 0)
```

```stderr
Warning: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
Warning: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
Warning: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
```

## Exported class value, type alias bound, and class bound exposing private types report E0125

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def PrivI = interface (def m: fn (): int)
def PrivR = record (x: int) ()
export def LeakVal = PrivR
export def BadAlias of (T: PrivI) = type list of T
export def BadCls of (T: PrivI) = record (v: T) ()
```

```error
Exported declaration 'BadAlias' exposes non-exported type 'PrivI' in its public signature
```

## Generic type parameters shadowing type aliases and Java class defs emit W0021 while var values do not

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'type'
;; skip wasm, native: not portable: java.*
def AliasT = type int
def JCls = java.awt.Point
var NotAType = 1
def shadowCheck = fn of (AliasT, JCls, NotAType) (a: AliasT, b: JCls, c: NotAType): int -> (
    if a == b and b == c then (1) else (2)
)
NotAType += 1
assert(shadowCheck(1, 1, 1) + NotAType == 3)
```

```stderr
Warning: Type parameter 'AliasT' shadows in-scope type 'AliasT'
Warning: Type parameter 'JCls' shadows in-scope type 'JCls'
```

## Chaining constructor assigning var parameter stays clean while unused matching parameter warns W0023

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: explicit init constructors
def Pair = class (def a: int, def b: int) (
    init (var a: int, b: int, _tag: int) -> (
        this((a = a + 1), a)
    )
)
assert(Pair(2, 9, 0).b == 3)
```

```stderr
Warning: Chaining constructor parameter 'b' matches target 'b' but is ignored by 'this(...)'
```

## Unnamed '_' bindings and rest patterns inside OR-patterns stay clean

```babble
;; skip interpreter-lean: unsupported: 'match'
def checkOr = fn (v: int | string | list of int): int -> (
    match v
    case def _: int | def _: string then (1)
    case is list(1, ...def _) | is list(2, ...def _) then (2)
    else (0)
)
assert(checkOr(list(1, 9)) + checkOr("a") == 3)
```

## Named rest binding inside OR-pattern is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = match list(1, 2)
case is list(1, ...def xs) | is list(2) then (xs.size())
else (0)
println(bad)
```

```error
Pattern binding not allowed in OR-pattern: xs
```

## Duplicate named pattern variable in destructuring is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = match tuple(1, 2)
case is tuple(def x, def x) then (x)
else (0)
println(bad)
```

```error
Duplicate pattern variable: x
```

## Unparenthesized parallel in value pattern is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = match 1
case parallel (1) then (2) then (1)
else (0)
println(bad)
```

```error
Not a value pattern: parallel. Parenthesize it or bind it with def first
```

## Unparenthesized enum in value pattern is rejected

```babble
;; skip babblebabble, interpreter-lean: expects a front-end error
def bad = match 1
case enum (def A) then (1)
else (0)
println(bad)
```

```error
Not a value pattern: enum. Parenthesize it or bind it with def first
```

## Unused type declarations, type aliases, parallel bindings, and private param var fields emit W0016/W0018/W0019

```babble
;; babble module=unused_types_mod.ba
def UnusedType = class () (private def hidden = 1)
def UnusedAlias = type int
def deadFn = fn (unusedParam: int): int -> (1)
export def ok = fn (): int -> (7)
```

```babble
;; skip babblebabble: expects front-end warnings
;; skip interpreter-lean: unsupported: 'parallel'
def m = import("unused_types_mod.ba")
def Box = class (private var x: int) (def get = fn (): int -> (this.x))
def res = parallel (
    def keep = Box(m.ok()).get()
    def drop = 9
) then (keep)
assert(res == 7)
```

```stderr
Warning: Unused private field 'hidden'
Warning: Unused type alias 'UnusedAlias'
Warning: Unused function 'deadFn'
Warning: Private 'var' field 'x' is never reassigned; declare it as 'private def'
Warning: Unused parallel branch binding 'drop'
```
