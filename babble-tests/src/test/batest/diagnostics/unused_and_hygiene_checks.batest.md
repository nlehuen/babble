# Unused declarations, exposed private types, shadowing, field hiding, and call-argument checks

References: `BIP066-I4`, `BIP066-I5`, `E0125` (`ExposedPrivateType`), `W0016`–`W0019` (`UnusedDeclarationAnalyzer`), `W0020` (`GenericTypeParamAnalyzer`), `W0021`–`W0022` (`DeclarationHygieneChecks`), `W0023` (`CallArgumentBugAnalyzer`).

## Exported function exposing unexported local record reports E0125

```babble
# skip interpreter-lean: expects a front-end error
def Secret = record (code: int)
export def makeSecret = fn (c: int): Secret -> (Secret(c))
```

```diagnostic
error[E0125]: Exported declaration 'makeSecret' exposes non-exported type 'Secret' in its public signature
  --> <input>:2:1
   |
 1 | def Secret = record (code: int)
   |              ------------------ 'Secret' is declared here without 'export'
 2 | export def makeSecret = fn (c: int): Secret -> (Secret(c))
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'Secret'
   |
   = help: export 'Secret' as well or widen the signature to an exported interface or type
```

## Exported type alias exposing unexported local class reports E0125

```babble
# skip interpreter-lean: expects a front-end error
def Hidden = class (def x: int)
export def PublicAlias = type list of Hidden
```

```diagnostic
error[E0125]: Exported declaration 'PublicAlias' exposes non-exported type 'Hidden' in its public signature
  --> <input>:2:1
   |
 1 | def Hidden = class (def x: int)
   |              ------------------ 'Hidden' is declared here without 'export'
 2 | export def PublicAlias = type list of Hidden
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'Hidden'
   |
   = help: export 'Hidden' as well or widen the signature to an exported interface or type
```

## Exported class public field exposing unexported type reports E0125 while private field is clean

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Internal = record (n: int)
export def Service = class () (
    private def ok = Internal(1)
    def bad = Internal(2)
    def readOk = fn (): int -> (this.ok.n)
)
```

```diagnostic
error[E0125]: Exported declaration 'Service' exposes non-exported type 'Internal' in its public signature
  --> <input>:4:5
   |
 1 | def Internal = record (n: int)
   |                --------------- 'Internal' is declared here without 'export'
 2 | export def Service = class () (
 3 |     private def ok = Internal(1)
 4 |     def bad = Internal(2)
   |     ^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'Internal'
   |
   = help: export 'Internal' as well or widen the signature to an exported interface or type
```

## Exported class implementing unexported mixin interface compiles cleanly

```babble
# skip interpreter-lean: unsupported: 'export'
def Mixin = interface (def tag = fn (): int -> (7))
export def Impl = class () implements Mixin
assert(Impl().tag() == 7)
```

## Unused module import and private class members emit W0016 and W0019

```babble
# babble module=helper.ba
export def k = 1
```

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'export'
def unusedImp = import("helper.ba")
def _UnusedTop = record (a: int)
export def Box = class (def v: int) (
    private def unusedField = 10
    private def unusedMethod = fn (): int -> (1)
)
assert(Box(5).v == 5)
```

```diagnostic
warning[W0019]: Unused import 'unusedImp'
  --> <input>:1:1
   |
 1 | def unusedImp = import("helper.ba")
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ imported module or package is never used
   |
   = help: remove the unused import or bind to '_' if imported for side effects

warning[W0016]: Unused private field 'unusedField'
  --> <input>:4:5
   |
 4 |     private def unusedField = 10
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ private field is never read
   |
   = help: remove the unused private field or prefix its name with '_'

warning[W0019]: Unused private method 'unusedMethod'
  --> <input>:5:5
   |
 5 |     private def unusedMethod = fn (): int -> (1)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ private method is never called or referenced
   |
   = help: remove the unused private method or prefix its name with '_'
```

## Unused local, loop, catch, pattern, and parameter bindings emit W0016

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'export'
def helper = fn (a: int, unusedParam: int): int -> (a + 1)
export def run = fn (x: int): int -> (
    def unusedLocal = 99
    var sum = 0
    for unusedIdx in 0..<2 do (sum += helper(x, 0))
    try (discard(10 // x)) catch unusedEx (sum += 1)
    def m = match tuple(1, 2) case is tuple(def a, def unusedPat) then (a)
    sum + m
)
assert(run(1) == 5)
```

```diagnostic
warning[W0016]: Unused parameter 'unusedParam'
  --> <input>:1:26
   |
 1 | def helper = fn (a: int, unusedParam: int): int -> (a + 1)
   |                          ^^^^^^^^^^^^^^^^ parameter is never read
   |
   = help: rename to '_' or '_unusedParam' if the parameter slot is required

warning[W0016]: Unused local variable 'unusedLocal'
  --> <input>:3:5
   |
 3 |     def unusedLocal = 99
   |     ^^^^^^^^^^^^^^^^^^^^ local variable is never read
   |
   = help: remove the unused declaration or bind to '_' / '_unusedLocal'

warning[W0016]: Unused loop variable 'unusedIdx'
  --> <input>:5:5
   |
 5 |     for unusedIdx in 0..<2 do (sum += helper(x, 0))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ loop variable is never read
   |
   = help: replace 'unusedIdx' with '_' in 'for _ in ...'

warning[W0016]: Unused catch variable 'unusedEx'
  --> <input>:6:28
   |
 6 |     try (discard(10 // x)) catch unusedEx (sum += 1)
   |                            ^^^^^^^^^^^^^^^^^^^^^^^^^ caught exception binding is never read
   |
   = help: replace 'catch unusedEx' with 'catch _' or omit the binding name

warning[W0016]: Unused pattern binding 'unusedPat'
  --> <input>:7:52
   |
 7 |     def m = match tuple(1, 2) case is tuple(def a, def unusedPat) then (a)
   |                                                    ^^^^^^^^^^^^^ matched binding is never read
   |
   = help: replace 'def unusedPat' with '_' if the matched value is not needed
```

## Fresh local containers populated but never read emit W0017

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'set'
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

```diagnostic
warning[W0017]: Local set 'setA' is modified, but its contents are never read
  --> <input>:2:5
   |
 2 |     def setA = set of int()
   |     ^^^^^^^^^^^^^^^^^^^^^^^ populated or mutated locally and never read

warning[W0017]: Local map 'mapA' is modified, but its contents are never read
  --> <input>:4:5
   |
 4 |     def mapA = map of (string, int)()
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ populated or mutated locally and never read

warning[W0017]: Local array 'arr' is modified, but its contents are never read
  --> <input>:6:5
   |
 6 |     def arr = array of int(2)
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^ populated or mutated locally and never read
```

## Write-only private fields and unmutated private var fields emit W0017 and W0018

```babble
# skip babblebabble: reports a different diagnostic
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

```diagnostic
warning[W0017]: Private field 'writeOnly' is modified, but its value is never read
  --> <input>:2:5
   |
 2 |     private var writeOnly = 0
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^ modified but never read

warning[W0018]: Private 'var' field 'readOnly' is never reassigned; declare it as 'private def'
  --> <input>:3:5
   |
 3 |     private var readOnly = 5
   |     ^^^^^^^^^^^^^^^^^^^^^^^^ never reassigned after initialization
   |
   = help: declare 'readOnly' as 'private def'
```

## Write-only locals, unread fresh containers, and unmutated var bindings emit W0017 and W0018

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'list'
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

```diagnostic
warning[W0018]: Mutable parameter 'pReadOnly' is never reassigned; remove 'var'
  --> <input>:1:15
   |
 1 | def run = fn (var pReadOnly: int, var pWriteOnly: int): int -> (
   |               ^^^^^^^^^^^^^^^^^^ never reassigned
   |
   = help: remove the 'var' modifier on parameter 'pReadOnly'

warning[W0017]: Parameter 'pWriteOnly' is modified, but its updated value is never read
  --> <input>:1:35
   |
 1 | def run = fn (var pReadOnly: int, var pWriteOnly: int): int -> (
   |                                   ^^^^^^^^^^^^^^^^^^^ updated parameter value is never read

warning[W0017]: Variable 'deadAcc' is assigned or updated, but its value is never read
  --> <input>:3:5
   |
 3 |     var deadAcc = 0
   |     ^^^^^^^^^^^^^^^ modified but never read

warning[W0017]: Local list 'deadList' is modified, but its contents are never read
  --> <input>:5:5
   |
 5 |     def deadList = list of int()
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^ populated or mutated locally and never read

warning[W0018]: Mutable variable 'neverMutated' is never reassigned; declare it with 'def'
  --> <input>:7:5
   |
 7 |     var neverMutated = 3
   |     ^^^^^^^^^^^^^^^^^^^^ never reassigned after initialization
   |
   = help: replace 'var neverMutated' with 'def neverMutated'
```

## Unused and return-only generic type parameters emit W0020 while body-referenced type vars stay clean

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'list'
def Tag of _T = record (v: int)
def Bad of T = class (def x: int)
def badF of T = fn (x: int): int -> (x)
def retF of T = fn (x: int): T -> (throw exception("" + x))
def okF of T = fn (): bool -> ((list of T()).isEmpty())
assert(Tag of string(1).v + Bad of int(2).x + badF of string(3) == 6 and okF of int())
discard(retF)
```

```diagnostic
warning[W0020]: Unused type parameter 'T' on 'Bad'
  --> <input>:2:16
   |
 2 | def Bad of T = class (def x: int)
   |                ^^^^^^^^^^^^^^^^^^ type parameter 'T' is never referenced
   |
   = help: remove 'T' or prefix with '_T' if used as a phantom tag

warning[W0020]: Unused type parameter 'T'
  --> <input>:3:17
   |
 3 | def badF of T = fn (x: int): int -> (x)
   |                 ^^^^^^^^^^^^^^^^^^^^^^^ type parameter 'T' is never referenced
   |
   = help: remove unused type parameter 'T'

warning[W0020]: Type parameter 'T' is used only as the bare return type and never in any formal parameter
  --> <input>:4:17
   |
 4 | def retF of T = fn (x: int): T -> (throw exception("" + x))
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ return-only type parameter 'T' cannot be constrained by arguments
```

## Type parameter shadowing enclosing type parameter or nominal type emits W0021

```babble
# skip babblebabble: reports a different diagnostic
def Item = record (v: int)
def Holder of T = class (def x: T) (
    def shadowTv of T = fn (y: T): T -> (y)
)
def shadowType of Item = fn (x: Item): Item -> (x)
assert(Holder(1).shadowTv("ok") == "ok" and shadowType(9) == 9)
assert(Item(4).v == 4)
```

```diagnostic
warning[W0021]: Type parameter 'T' shadows enclosing type parameter 'T'
  --> <input>:3:21
   |
 3 |     def shadowTv of T = fn (y: T): T -> (y)
   |                     ^ shadows enclosing type parameter 'T'
   |
   = help: rename this type parameter so 'T' stays distinct

warning[W0021]: Type parameter 'Item' shadows in-scope type 'Item'
  --> <input>:5:19
   |
 1 | def Item = record (v: int)
   | -------------------------- type 'Item' is declared here
 2 | def Holder of T = class (def x: T) (
 3 |     def shadowTv of T = fn (y: T): T -> (y)
 4 | )
 5 | def shadowType of Item = fn (x: Item): Item -> (x)
   |                   ^^^^ shadows type 'Item'
   |
   = help: choose a distinct type parameter name
```

## Inherited interface and Java constant hiding emit W0022

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interfaces
# skip wasm: not portable: java.io.ObjectStreamConstants
def HasId = interface (def id: int) static (def K = 1)
def Sub = class (def K: int, def id: int) implements HasId
def JSub = class (def STREAM_MAGIC: int) implements java.io.ObjectStreamConstants
assert(Sub(3, 4).K + Sub(3, 4).id + JSub(5).STREAM_MAGIC == 12)
```

```diagnostic
warning[W0022]: Field 'K' on 'Sub' hides inherited field 'K' of 'HasId'
  --> <input>:2:18
   |
 2 | def Sub = class (def K: int, def id: int) implements HasId
   |                  ^^^^^^^^^^ hides 'HasId.K'
   |
   = help: rename 'K' to avoid hiding the inherited field

warning[W0022]: Field 'STREAM_MAGIC' on 'JSub' hides inherited field 'STREAM_MAGIC' of 'ObjectStreamConstants'
  --> <input>:3:19
   |
 3 | def JSub = class (def STREAM_MAGIC: int) implements java.io.ObjectStreamConstants
   |                   ^^^^^^^^^^^^^^^^^^^^^ hides 'ObjectStreamConstants.STREAM_MAGIC'
   |
   = help: rename 'STREAM_MAGIC' to avoid hiding the inherited field
```

## Nested-type field hiding enclosing field emits W0022 while interface properties stay clean

```babble
# skip babblebabble: reports a different diagnostic
def HasId = interface (def id: int)
def Out = class (def s: int, def id: int) (
    def calc = fn (): int -> (
        def Nest = record (s: int)
        def Impl = record (id: int) implements HasId
        Nest(1).s + Impl(2).id + this.s + this.id
    )
)
assert(Out(5, 6).calc() == 14)
```

```diagnostic
warning[W0022]: Field 's' on 'Nest' hides field 's' of enclosing type 'Out'
  --> <input>:4:28
   |
 4 |         def Nest = record (s: int)
   |                            ^^^^^^ hides enclosing field 'Out.s'
   |
   = help: rename 's' so the enclosing field stays unambiguous
```

## Exported class exposing unexported field type reports E0125

```babble
# skip interpreter-lean: expects a front-end error
def PrivI = interface (def tag: fn (): int)
export def BadObj = class () (def f: PrivI? = null)
```

```diagnostic
error[E0125]: Exported declaration 'BadObj' exposes non-exported type 'PrivI' in its public signature
  --> <input>:2:31
   |
 1 | def PrivI = interface (def tag: fn (): int)
   |             ------------------------------- 'PrivI' is declared here without 'export'
 2 | export def BadObj = class () (def f: PrivI? = null)
   |                               ^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'PrivI'
   |
   = help: export 'PrivI' as well or widen the signature to an exported interface or type
```

## Exported immediately-invoked anonymous class reports E0125

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
export def leaked = (class () (def k = 1))()
```

```diagnostic
error[E0125]: Exported declaration 'leaked' exposes non-exported type 'class' in its public signature
  --> <input>:1:1
   |
 1 | export def leaked = (class () (def k = 1))()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'class'
   |                      -------------------- 'class' is declared here without 'export'
   |
   = help: export 'class' as well or widen the signature to an exported interface or type
```

## Generic type parameters referenced via loops, locals, and nested closures stay clean

```babble
# skip interpreter-lean: unsupported: 'list'
def useBody of (B, C, D) = fn (xs: list of B): int -> (
    def cl = fn (): C? -> (null)
    for _: B in xs do ()
    def loc: D? = null
    discard(cl())
    if loc == null then (1) else (0)
)
assert(useBody of (string, bool, double)(list("a")) == 1)
```

## Generic type parameters referenced via destructuring patterns stay clean

```babble
# skip interpreter-lean: unsupported: 'match'
def Box of V = record (v: V)
def usePats of (A, B) = fn (x: Box of A | tuple of (A, B) | int): int -> (
    match x
    case is Box(def _) then (1)
    case is tuple(def _, def _) then (2)
    else (0)
)
assert(usePats of (int, string)(Box(1)) == 1)
```

## Function type annotation shadowing enclosing type parameter and type alias shadowing emit W0021

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'type'
def Alias = type int
def Outer of T = class (def v: T) (
    def apply = fn (f: fn of T (T): T, x: T): T -> (f of T(x))
)
def useAlias of Alias = fn (x: Alias): Alias -> (x)
assert(Outer(1).apply(fn of U (u: U): U -> (u), 1) + useAlias(2) == 3)
def _a: Alias = 0
```

```diagnostic
warning[W0021]: Type parameter 'T' shadows enclosing type parameter 'T'
  --> <input>:3:30
   |
 3 |     def apply = fn (f: fn of T (T): T, x: T): T -> (f of T(x))
   |                              ^ shadows enclosing type parameter 'T'
   |
   = help: rename this type parameter so 'T' stays distinct

warning[W0021]: Type parameter 'Alias' shadows in-scope type 'Alias'
  --> <input>:5:17
   |
 1 | def Alias = type int
   | -------------------- type 'Alias' is declared here
 2 | def Outer of T = class (def v: T) (
 3 |     def apply = fn (f: fn of T (T): T, x: T): T -> (f of T(x))
 4 | )
 5 | def useAlias of Alias = fn (x: Alias): Alias -> (x)
   |                 ^^^^^ shadows type 'Alias'
   |
   = help: choose a distinct type parameter name
```

## Swapped getter/field arguments on indirect function values emit W0023

```babble
# skip babblebabble: reports a different diagnostic
def Dim = class (def width: int, def height: int) (
    def getWidth = fn (): int -> (this.width)
    def getHeight = fn (): int -> (this.height)
    def eval = fn (f: fn (width: int, height: int): int): int -> (
        f(this.height, this.width) + f(this.getHeight(), this.getWidth())
    )
)
assert(Dim(2, 5).eval(fn (w: int, h: int): int -> (w + h)) == 14)
```

```diagnostic
warning[W0023]: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
  --> <input>:5:9
   |
 5 |         f(this.height, this.width) + f(this.getHeight(), this.getWidth())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^ 'height' passed to 'width' and 'width' passed to 'height'
   |
   = help: reorder the arguments or pass them by name ('width: ..., height: ...')

warning[W0023]: Arguments 'Height' and 'Width' appear swapped for parameters 'width' and 'height'
  --> <input>:5:38
   |
 5 |         f(this.height, this.width) + f(this.getHeight(), this.getWidth())
   |                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ 'Height' passed to 'width' and 'Width' passed to 'height'
   |
   = help: reorder the arguments or pass them by name ('width: ..., height: ...')
```

## Body-only generic type parameters referenced in match destructuring patterns stay clean

```babble
# skip interpreter-lean: unsupported: 'match'
def Box of V = record (v: V)
def bodyPats of (A, B, C) = fn (f: bool): int -> (
    match (if f then (Box of A?(null)) else if not f then (list of B()) else (Box of C?(null)))
    case is list() or is Box(null) then (1)
    case is Box(def _) if not f then (2)
    case is list(def _) then (3)
    case is Box then (4)
    else (0)
)
assert(bodyPats of (int, string, bool)(true) == 1)
```

## Body-only generic type parameters referenced in method calls, collections, and F-bounds stay clean

```babble
# skip interpreter-lean: unsupported: 'list'
def Helper = record () (
    def tag of T = fn (v: T?): int -> (if v == null then (1) else (2))
)
def fbound of (A, B: Iterable of A) = fn (xs: B): int -> (if xs.iterator().hasNext() then (1) else (0))
def bodyCalls of (G, K) = fn (): int -> (
    Helper().tag of G(null) + list of K().size() + fbound of (int, list of int)(list(1))
)
assert(bodyCalls of (short, float)() == 2)
```

## Body-only generic type parameters referenced in parallel, calls, collections, and nested records stay clean

```babble
# skip interpreter-lean: unsupported: 'list'
def id of U = fn (u: U): U -> (u)
def bodyCtrl of (P: Send, N, M, C) = fn (n: int): int -> (
    def Rec = record (v: N?)
    def xs = try (if n < 0 then (throw exception("e")); list of C()) catch _: exception (list of C())
    parallel ((def _p: P? = null; ()))
    discard(Rec(null))
    discard(id of (M?)(null))
    xs.size() + 1
)
assert(bodyCtrl of (int, string, bool, int)(1) == 1)
```

## Exported generic function bound exposing unexported interface reports E0125

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def PrivI = interface (def tag: fn (): int)
export def badBound of (T: PrivI) = fn (x: T): int -> (x.tag())
```

```diagnostic
error[E0125]: Exported declaration 'badBound' exposes non-exported type 'PrivI' in its public signature
  --> <input>:2:1
   |
 1 | def PrivI = interface (def tag: fn (): int)
   |             ------------------------------- 'PrivI' is declared here without 'export'
 2 | export def badBound of (T: PrivI) = fn (x: T): int -> (x.tag())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'PrivI'
   |
   = help: export 'PrivI' as well or widen the signature to an exported interface or type
```

## Exported class constructor parameter exposing unexported record reports E0125

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def PrivR = record (n: int)
export def BadCtor = class (_: PrivR, def ok: int)
```

```diagnostic
error[E0125]: Exported declaration 'BadCtor' exposes non-exported type 'PrivR' in its public signature
  --> <input>:2:29
   |
 1 | def PrivR = record (n: int)
   |             --------------- 'PrivR' is declared here without 'export'
 2 | export def BadCtor = class (_: PrivR, def ok: int)
   |                             ^^^^^^^^ exposes non-exported type 'PrivR'
   |
   = help: export 'PrivR' as well or widen the signature to an exported interface or type
```

## Exported class static field exposing unexported record reports E0125

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def PrivR = record (n: int)
export def BadStatic = class (def x: int) static (def s: PrivR? = null)
```

```diagnostic
error[E0125]: Exported declaration 'BadStatic' exposes non-exported type 'PrivR' in its public signature
  --> <input>:2:51
   |
 1 | def PrivR = record (n: int)
   |             --------------- 'PrivR' is declared here without 'export'
 2 | export def BadStatic = class (def x: int) static (def s: PrivR? = null)
   |                                                   ^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'PrivR'
   |
   = help: export 'PrivR' as well or widen the signature to an exported interface or type
```

## Nested record inside static block hiding enclosing static field emits W0022

```babble
# skip babblebabble: reports a different diagnostic
def Outer = class (def instOnly: int) static (
    def sf = 10
    def mk = fn (): int -> (
        def Inner = record (sf: int, instOnly: int)
        Inner(1, 2).sf + Inner(1, 2).instOnly + this.sf
    )
)
assert(Outer(9).instOnly + Outer.mk() == 22)
```

```diagnostic
warning[W0022]: Field 'sf' on 'Inner' hides field 'sf' of enclosing type 'Outer'
  --> <input>:4:29
   |
 4 |         def Inner = record (sf: int, instOnly: int)
   |                             ^^^^^^^ hides enclosing field 'Outer.sf'
   |
   = help: rename 'sf' so the enclosing field stays unambiguous
```

## Chaining constructor ignoring matching target parameter emits W0023

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: explicit init constructors
def Rect = class (def width: int, def height: int) (
    init (width: int, height: int, _scale: int) -> (
        this(width, width)
    )
)
assert(Rect(3, 7, 1).height == 3)
```

```diagnostic
warning[W0023]: Chaining constructor parameter 'height' matches target 'height' but is ignored by 'this(...)'
  --> <input>:2:23
   |
 2 |     init (width: int, height: int, _scale: int) -> (
   |                       ^^^^^^^^^^^ parameter is never forwarded to 'this(...)'
   |
   = help: forward 'height' to 'this(...)' or rename it to '_height' if intentionally ignored
```

## Swapped positional call arguments emit W0023 while named arguments stay clean

```babble
# skip babblebabble: reports a different diagnostic
# skip verifier-lean: outside the fragment: named arguments
def Box = record (width: int, height: int) (
    def resize = fn (width: int, height: int): int -> (width * 10 + height)
)
def area = fn (width: int, height: int): int -> (width * 10 + height)
def width = 3; def height = 7
def b = Box(height, width)
assert(b.resize(height, width) + area(((height)), ((width))) + area(width: height, height: width) > 0)
```

```diagnostic
warning[W0023]: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
  --> <input>:6:9
   |
 6 | def b = Box(height, width)
   |         ^^^^^^^^^^^^^^^^^^ 'height' passed to 'width' and 'width' passed to 'height'
   |
   = help: reorder the arguments or pass them by name ('width: ..., height: ...')

warning[W0023]: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
  --> <input>:7:8
   |
 7 | assert(b.resize(height, width) + area(((height)), ((width))) + area(width: height, height: width) > 0)
   |        ^^^^^^^^^^^^^^^^^^^^^^^ 'height' passed to 'width' and 'width' passed to 'height'
   |
   = help: reorder the arguments or pass them by name ('width: ..., height: ...')

warning[W0023]: Arguments 'height' and 'width' appear swapped for parameters 'width' and 'height'
  --> <input>:7:34
   |
 7 | assert(b.resize(height, width) + area(((height)), ((width))) + area(width: height, height: width) > 0)
   |                                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^ 'height' passed to 'width' and 'width' passed to 'height'
   |
   = help: reorder the arguments or pass them by name ('width: ..., height: ...')
```

## Exported class value, type alias bound, and class bound exposing private types report E0125

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def PrivI = interface (def m: fn (): int)
def PrivR = record (x: int)
export def LeakVal = PrivR
export def BadAlias of (T: PrivI) = type list of T
export def BadCls of (T: PrivI) = record (v: T)
```

```diagnostic
error[E0125]: Exported declaration 'BadAlias' exposes non-exported type 'PrivI' in its public signature
  --> <input>:4:1
   |
 1 | def PrivI = interface (def m: fn (): int)
   |             ----------------------------- 'PrivI' is declared here without 'export'
 2 | def PrivR = record (x: int)
 3 | export def LeakVal = PrivR
 4 | export def BadAlias of (T: PrivI) = type list of T
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'PrivI'
   |
   = help: export 'PrivI' as well or widen the signature to an exported interface or type

error[E0125]: Exported declaration 'BadCls' exposes non-exported type 'PrivI' in its public signature
  --> <input>:5:1
   |
 1 | def PrivI = interface (def m: fn (): int)
   |             ----------------------------- 'PrivI' is declared here without 'export'
 2 | def PrivR = record (x: int)
 3 | export def LeakVal = PrivR
 4 | export def BadAlias of (T: PrivI) = type list of T
 5 | export def BadCls of (T: PrivI) = record (v: T)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ exposes non-exported type 'PrivI'
   |
   = help: export 'PrivI' as well or widen the signature to an exported interface or type
```

## Generic type parameters shadowing type aliases and Java class defs emit W0021 while var values do not

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'type'
# skip wasm: not portable: java.*
def AliasT = type int
def JCls = java.awt.Point
var NotAType = 1
def shadowCheck of (AliasT, JCls, NotAType) = fn (a: AliasT, b: JCls, c: NotAType): int -> (
    if a == b and b == c then (1) else (2)
)
NotAType += 1
assert(shadowCheck(1, 1, 1) + NotAType == 3)
```

```diagnostic
warning[W0021]: Type parameter 'AliasT' shadows in-scope type 'AliasT'
  --> <input>:4:21
   |
 1 | def AliasT = type int
   | --------------------- type 'AliasT' is declared here
 2 | def JCls = java.awt.Point
 3 | var NotAType = 1
 4 | def shadowCheck of (AliasT, JCls, NotAType) = fn (a: AliasT, b: JCls, c: NotAType): int -> (
   |                     ^^^^^^ shadows type 'AliasT'
   |
   = help: choose a distinct type parameter name

warning[W0021]: Type parameter 'JCls' shadows in-scope type 'JCls'
  --> <input>:4:29
   |
 2 | def JCls = java.awt.Point
   | ------------------------- type 'JCls' is declared here
 3 | var NotAType = 1
 4 | def shadowCheck of (AliasT, JCls, NotAType) = fn (a: AliasT, b: JCls, c: NotAType): int -> (
   |                             ^^^^ shadows type 'JCls'
   |
   = help: choose a distinct type parameter name
```

## Chaining constructor assigning var parameter stays clean while unused matching parameter warns W0023

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: explicit init constructors
def Pair = class (def a: int, def b: int) (
    init (var a: int, b: int, _tag: int) -> (
        this((a = a + 1), a)
    )
)
assert(Pair(2, 9, 0).b == 3)
```

```diagnostic
warning[W0023]: Chaining constructor parameter 'b' matches target 'b' but is ignored by 'this(...)'
  --> <input>:2:23
   |
 2 |     init (var a: int, b: int, _tag: int) -> (
   |                       ^^^^^^ parameter is never forwarded to 'this(...)'
   |
   = help: forward 'b' to 'this(...)' or rename it to '_b' if intentionally ignored
```

## Unnamed '_' bindings and rest patterns inside OR-patterns stay clean

```babble
# skip interpreter-lean: unsupported: 'match'
def checkOr = fn (v: int | string | list of int): int -> (
    match v
    case def _: int or def _: string then (1)
    case is list(1, ...def _) or is list(2, ...def _) then (2)
    else (0)
)
assert(checkOr(list(1, 9)) + checkOr("a") == 3)
```

## Named rest binding inside OR-pattern is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def bad = match list(1, 2)
case is list(1, ...def xs) or is list(2) then (xs.size())
else (0)
println(bad)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Pattern binding not allowed in OR-pattern: xs
  --> <input>:2
   |
 2 | case is list(1, ...def xs) or is list(2) then (xs.size())
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Duplicate named pattern variable in destructuring is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = match tuple(1, 2)
case is tuple(def x, def x) then (x)
else (0)
println(bad)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0102]: Duplicate pattern variable: x
  --> <input>:2
   |
 2 | case is tuple(def x, def x) then (x)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unparenthesized parallel in value pattern is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = match 1
case parallel (1) then (2) then (1)
else (0)
println(bad)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: parallel. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 | case parallel (1) then (2) then (1)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unparenthesized enum in value pattern is rejected

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = match 1
case enum (def A) then (1)
else (0)
println(bad)
```

<!-- # QUESTIONABLE: Diagnostic span omits column number (line-only) and highlights the entire line -->

```diagnostic
error[E0412]: Not a value pattern: enum. Parenthesize it or bind it with def first
  --> <input>:2
   |
 2 | case enum (def A) then (1)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Unused type declarations, type aliases, parallel bindings, and private param var fields emit W0016/W0018/W0019

```babble
# babble module=unused_types_mod.ba
def UnusedType = class () (private def hidden = 1)
def UnusedAlias = type int
def deadFn = fn (unusedParam: int): int -> (1)
export def ok = fn (): int -> (7)
```

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: unsupported: 'parallel'
def m = import("unused_types_mod.ba")
def Box = class (private var x: int) (def get = fn (): int -> (this.x))
def res = parallel (
    def keep = Box(m.ok()).get()
    def drop = 9
) then (keep)
assert(res == 7)
```

```diagnostic
warning[W0016]: Unused private field 'hidden'
  --> unused_types_mod.ba:1:28
   |
 1 | def UnusedType = class () (private def hidden = 1)
   |                            ^^^^^^^^^^^^^^^^^^^^^^ private field is never read
   |
   = help: remove the unused private field or prefix its name with '_'

warning[W0019]: Unused type alias 'UnusedAlias'
  --> unused_types_mod.ba:2:1
   |
 2 | def UnusedAlias = type int
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^ type alias is never referenced
   |
   = help: remove the unused type alias or prefix its name with '_'

warning[W0019]: Unused function 'deadFn'
  --> unused_types_mod.ba:3:1
   |
 3 | def deadFn = fn (unusedParam: int): int -> (1)
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^ function is never called or referenced
   |
   = help: remove the unused function or prefix its name with '_'

warning[W0018]: Private 'var' field 'x' is never reassigned; declare it as 'private def'
  --> <input>:2:18
   |
 2 | def Box = class (private var x: int) (def get = fn (): int -> (this.x))
   |                  ^^^^^^^^^^^^^^^^^^ never reassigned after initialization
   |
   = help: declare 'x' as 'private def'

warning[W0016]: Unused parallel branch binding 'drop'
  --> <input>:5:5
   |
 5 |     def drop = 9
   |     ^^^^^^^^^^^^ parallel branch result is never read
   |
   = help: omit 'def drop = ' if running for effects, or prefix with '_'
```
