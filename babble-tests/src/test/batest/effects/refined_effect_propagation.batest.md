# Refined Effect Propagation and Interprocedural Summary Edge Cases

References: BIP096-I3, HirEffectRefinePass, HirEffectAnalysis

```babble
# babble module=fx_mod.ba
export def pureAdd = fn (a: int, b: int): int -> ( a + b )
export def mutBump = fn (a: mut array of int): int -> ( a.set(0, a.at(0) + 1); a.at(0) )
export def withCb = fn calling f (x: int, f: fn (int): int): int -> ( f(x) + 1 )
export def G = 11
export def ExtStat = class () () static ( def inc = fn (x: int): int -> ( x + 1 ) )
var m = 2
export def incM = fn io (): int -> ( m += 1; m )
```

```babble
# babble module=fx_ext.ba
export def ov = overload (
    fn nothrow (x: int): int -> ( x + 1 ),
    fn nothrow (x: int, y: int): int -> ( x + y )
)
export def extPure = fn nothrow (x: int): int -> ( x + 1 )
export def extRefined = fn (x: int): int -> ( def d = if x != 0 then (x) else (1); 100 // d )
export def applyCb = fn calling f (x: int, f: fn (int): int): int -> ( f(x) )
export def StLib = class () () static (
    def inc = fn nothrow (x: int): int -> ( x + 1 )
    def apply = fn nothrow calling f (x: int, f: fn nothrow (int): int): int -> ( f(x) )
    def applyUnc = fn calling f (x: int, f: fn (int): int): int -> ( f(x) )
)
```

## Compound assign division, break-with-value, continue, and match guards

```babble
# skip interpreter-lean: unsupported: 'while' and 'match'
def ctrlFx = fn nothrow (x: int, k: int): int -> (
    var v = x
    v //= 2
    v %= 3
    var i = 0
    def r = while i < 4 do (
        i += 1
        if i == 1 then (continue)
        if i == 2 then (break (v + i))
    )
    def rv = r otherwise 0
    match k
        case def n if n > 0 then (n + rv)
        else (rv)
)
assert(ctrlFx(12, 5) == 7 and ctrlFx(12, 0) == 2)
```

## Try/catch Throwable, finally, and effect restoration

```babble
# skip babblebabble: uses Java classes
# skip verifier-lean: outside the fragment: typed catch
def tryCatchAll = fn nothrow (f: bool, k: int): int -> (
    var r = 0
    def a = try (if f then (10 // k) else (0)) catch _: java.lang.Throwable (2) finally (r += 1)
    a + r
)
assert(tryCatchAll(true, 0) == 3 and tryCatchAll(false, 2) == 1)
```

## Try/catch specific exception with residual throw

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: java interop
# skip wasm: not portable: java.lang.IllegalStateException
def tryCatchSpec = fn (f: bool): int -> (
    var r = 0
    def b = try (if f then (throw java.lang.IllegalStateException("b")) else (3)) catch _: java.lang.IllegalStateException (4) finally (r += 2)
    b + r
)
assert(tryCatchSpec(true) == 6 and tryCatchSpec(false) == 5)
```

## Cross-module pure, mut, callable, and exported name effects

```babble
# skip interpreter-lean: unsupported: 'import'
def fxm = import("fx_mod.ba")
def useMod = fn io (flag: bool): int -> (
    def arr = (array of int).of(5)
    def a = fxm.pureAdd(3, 4) + fxm.G
    def b = fxm.withCb(a, fn (n: int): int -> (n * 2))
    def c = if flag then (fxm.mutBump(arr)) else (fxm.incM())
    a + b + c
)
assert(useMod(true) == 61 and useMod(false) == 58)
```

## Static and this-method calls with callable params and determinism

```babble
# skip interpreter-lean: unsupported: 'class'
def Counter = class (var n: int) (
    def apply = fn mut calling f (x: int, f: fn (int): int): int -> (this.n += 1; f(x))
    def inc = fn mut (): int -> (Counter.helper(this.n))
) static (
    def helper = fn (v: int): int -> (v + 1)
)
def runCls = fn (): int -> (
    def c = Counter(4)
    c.apply(10, fn (v: int): int -> (v + 1)) + c.inc() + ("ok".length())
)
assert(runCls() == 19)
```

## Non-constant compound divide, captured var assign, and while termination bailout

```babble
def mutLoop = fn (x: int, k: int): int -> (
    var v = x
    v //= k
    var acc = 0
    def bump = fn (): int -> (acc += 1; acc)
    var i = 0
    while i < 2 do (i += 1; bump())
    v + acc
)
assert(mutLoop(10, 2) == 7)
```

## Foldable Java methods, cyclic non-terminating SCC, and match else-binding

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: java interop
def P = class () () static (
    def e = fn (n: int): int -> (if n <= 0 then (1) else (P.o(n - 1)))
    def o = fn (n: int): int -> (if n <= 0 then (0) else (P.e(n - 1)))
)
def f = fn (x: int, s: string): int -> (
    def m = match x case 1 then (10) else def z (z + 1)
    m + java.lang.Math.abs(-5) + "abc".substring(1).length() + s.length() + P.e(2)
)
assert(f(3, "hi") == 14)
```

## Recurse expression in lambda and compound assignment operators

```babble
def recAnon = fn nothrow (x: int): int -> (
    (fn (n: int): int -> (if n <= 0 then (0) else (n + recurse(n - 1))))(x)
)
def compDiv = fn (a: int, d: int): int -> (
    var x = a; def k = if d > 0 then (d) else (1)
    x //= k; x %= (k + 1); x
)
assert(recAnon(4) == 10 and compDiv(17, 3) == 1)
```

## Parallel reduce effect analysis over array

```babble
# skip interpreter-lean: unsupported: std/parallel
def par = import("std/parallel")
def parWork = fn (xs: array of int): int -> (
    par.reduce(xs, 0, fn threadsafe (acc: int, v: int): int -> (acc + v))
)
assert(parWork(array of int (3, fn (i: int): int -> (i + 1))) == 6)
```

## Match guard, loop break and continue, and class fields

```babble
# skip interpreter-lean: unsupported: 'for' and 'match'
def Acc = class (var total: int, b0: int) (
    def bias = b0
    def run = fn mut (n: int): int -> (
        for i in 0..<n do (
            match i case 0 then (continue) else def k (if k > 3 then (break) else (this.total += k + this.bias))
        )
        this.total
    )
)
assert(Acc(0, 1).run(6) == 9)
```

## Cross-module callable and static method effects inside a loop

```babble
# skip interpreter-lean: unsupported: module imports and 'for'
def ex = import("fx_mod.ba")
def loopExt = fn (n: int, x: int): int -> (
    var s = 0
    for _ in 0..<n do (
        s += ex.withCb(x, fn (v: int): int -> (v + 1)) + ex.ExtStat.inc(x)
    )
    s
)
assert(loopExt(3, 4) == 33)
```

## Recursive lambda passed to higher-order function

```babble
def applyRec = fn (f: fn (int): int, x: int): int -> ( f(x) )
def r = applyRec(fn (n: int): int -> (if n <= 0 then (0) else (n + recurse(n - 1))), 4)
assert(r == 10)
```

## ShallowEffectOf NameAssign, FieldSet, EnumCast, and Unary Check

```babble
# skip interpreter-lean: unsupported: enum, class, mut, and cast
def Color = enum ( def Red; def Green )
var g = 1
def MutBox = class (var v: int) (
    def step = fn mut (k: int): int -> ( this.v = k; this.v += 2; this.v )
)
def castFn = fn io (x: any, c: any): int -> (
    g = g + 1; def b = (x as bool)
    if not b then (1) else (MutBox(3).step(4) + (c as Color).ordinal + g)
)
assert(castFn(true, Color.Green) == 9)
```

## Try with Finally Mutation, Throw, and Custom Catch

```babble
# skip interpreter-lean: unsupported: try/catch/finally and class
def Bad = class (m0: string) ( def msg = m0 )
def tryPaths = fn (flag: bool): int -> (
    var x = 1
    try ( if flag then (throw Bad("boom")); x = 5 ) catch e: Bad ( x = e.msg.length() ) finally ( x += 10 )
    x
)
assert(tryPaths(true) == 14 and tryPaths(false) == 15)
```

## EffectAnalysis: Java FieldGet and Tuple CoreCollection in Loop

```babble
# skip wasm, babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interop and tuple
def loopJ = fn (n: int, a: array of int): int -> (
    var acc = 0
    for _ in 0..<n do (
        def (t0, _t1) = tuple(1, 2)
        acc += t0 + a.size() + (java.lang.Integer.MIN_VALUE + java.lang.Integer.MAX_VALUE + 1)
    )
    acc
)
assert(loopJ(2, array of int (2, fn (_: int): int -> (0))) == 6)
```

## EffectAnalysis: Interface and String Length in Loop

```babble
# skip interpreter-lean: unsupported: interface and for
def Holder = interface ( def val: fn (): int )
def HV = class (x0: int) implements Holder ( def x = x0; def val = fn (): int -> ( this.x ) )
def loopI = fn (n: int, h: Holder, s: string): int -> (
    var acc = 0; for _ in 0..<n do ( acc += h.val() + s.length() ); acc
)
assert(loopI(2, HV(3), "ab") == 10)
```

## Top-Level Try, Catch, and Finally Namespace Scopes

```babble
try (
    def tx = 4
    if tx < 0 then (throw exception("x"))
    assert(tx == 4)
) catch _ ( def cx = 1; assert(cx == 1) ) finally ( def fx = 2; assert(fx == 2) )
```

## Method Pre-Init Call and Match/For Scope Rewrites

```babble
# skip interpreter-lean: unsupported: class, for, and match
def InitSelf = class (v0: int) (
    def bump = fn (x: int): int -> ( x + 1 )
    def a = this.bump(v0)
    def scan = fn (n: int): int -> (
        var s = 0; for i in 0..<n do ( s += match i case 0 then (1) else def k (this.bump(k)) ); s
    )
)
assert(InitSelf(3).a == 4 and InitSelf(0).scan(3) == 6)
```

## EffectAnalysis Match Patterns: Or, Relational, and Range in Loop

```babble
# skip interpreter-lean: unsupported: match and for
def pat = fn (v: int): int -> (
    match v case 1 or 2 then (10) case < 5 then (20) case 5..9 then (30) else (40)
)
def runPat = fn (n: int): int -> ( var s = 0; for i in 0..<n do ( s += pat(i) ); s )
assert(runPat(4) == 60)
```

## Finally Effect Upgraded to finallyNothrow via Refined and Recursive Callees

```babble
def finSafe = fn (x: int): int -> ( def d = if x != 0 then (x) else (1); 100 // d )
def sumFin = fn (n: int): int -> ( if n <= 0 then (0) else (n + recurse(n - 1)) )
def tryFin = fn (x: int): int -> (
    var res = 0
    try ( res = 100 // x ) catch _ ( res = -1 ) finally ( res += finSafe(x) + sumFin(2) )
    res
)
assert(tryFin(0) == 102 and tryFin(2) == 103)
```

## Exported Static With Callback and Match Membership

```babble
# skip interpreter-lean: unsupported: module imports and match
def ex = import("fx_ext.ba")
def seqPar = fn (n: int): int -> (
    def xs = array of int.of(1, 3); var s = 0
    for _ in 0..<2 do ( s += ex.StLib.applyUnc(n, fn (v: int): int -> (v + 1)) )
    s + (match n case in xs then (10) else (0))
)
assert(seqPar(3) == 18)
```

## Captured This and ThisFieldInit in Closure

```babble
def CapThis = class (x0: int) (
    def x = x0; def y = this.x + 1
    def fnThis = fn (): int -> ( def g = fn (): int -> ( this.x + this.y ); g() )
)
assert(CapThis(3).fnThis() == 7)
```

## Exported Nothrow Pure Functions With Callbacks and Volatile

```babble
# skip interpreter-lean: unsupported: module imports and volatile
def ex = import("fx_ext.ba")
def vfn = fn volatile (x: int): int -> ( x + 1 )
def runExt = fn volatile (n: int, k: int): int -> (
    def _ = ex.extPure(k); def _ = ex.StLib.inc(k); var s = 0
    for _ in 0..<n do (
        s += ex.extPure(k) + ex.StLib.inc(k) + ex.StLib.apply(k, fn nothrow (v: int): int -> (v + 1)) + vfn(1)
    )
    s
)
assert(runExt(2, 4) == 34)
```

## RecurseRef and Java Throwable Catch

```babble
# skip wasm, babblebabble: uses Java classes
# skip interpreter-lean: unsupported: Java interop and try/catch
def sumRec = fn (n: int): int -> ( if n <= 0 then (0) else (n + recurse(n - 1)) )
def throwAll = fn (flag: bool): int -> (
    try ( if flag then (throw java.lang.RuntimeException("e")) else (1) ) catch _: java.lang.Throwable ( 2 )
)
assert(sumRec(3) + throwAll(true) == 8)
```

## Iterable For-Loop, Non-Var Scrutinee Match, and Exception

```babble
# skip interpreter-lean: unsupported: list, for, match, and exception
def iterMatch = fn (xs: list of int, f: fn (int): int): int -> (
    var acc = 0
    for x in xs do (
        def _ = list(x); if x < 0 then (throw exception("neg"))
        acc += match f(x) + 1 case 1 then (0) else def m ( m * 2 )
    )
    acc
)
assert(iterMatch(list(1, 2), fn (v: int): int -> (v + 1)) == 14)
```

## Mutable ThisFieldInit and Class Loop Member

```babble
def InitBox = class (v0: int) (
    def x = v0; var y = this.x + 1
    def run = fn mut (n: int): int -> (
        var s = 0; for _ in 0..<n do ( s += this.x ); this.y += s; this.y
    )
)
assert(InitBox(3).run(2) == 10)
```

## SelfTailCall, Literally, and Record Omitted Field

```babble
# skip verifier-lean: outside the fragment: default arguments
def PR = record (a: int, b: int = 2)
def tailRec = fn (n: int, acc: int): int -> ( if n <= 0 then (acc) else (recurse(n - 1, acc + n)) )
def useLit = fn (x: int): int -> ( def r = PR(x); literally ( r.a + r.b + tailRec(3, 0) ) )
assert(useLit(4) == 12)
```

## Counted Step Loop and Exported Overload

```babble
# skip interpreter-lean: unsupported: module imports and step ranges
def ex = import("fx_ext.ba")
def forStep = fn (n: int, s: int): int -> (
    var tot = 0
    for i in (0..<n).step(2) do ( tot += ex.ov(i) )
    if s > 0 then ( for i in (0..<n).step(s) do ( tot += i ) )
    tot
)
assert(forStep(3, 2) == 6)
```

## FlagSet For and Nullable Array For

```babble
# skip interpreter-lean: unsupported: flagset, for, and array
def F = enum ( def A; def B )
def forMisc = fn (arr: (array of int)?): int -> (
    var tot = 0
    for f in flagset(F.A, F.B) do ( tot += f.ordinal )
    if arr != null then ( for v in arr do ( tot += v ) )
    tot
)
assert(forMisc((array of int).of(1, 2)) == 4)
```

## FunctionRef, Non-Inlined HOF, and Empty Collection

```babble
# skip interpreter-lean: unsupported: list and exception
def add1 = fn (x: int): int -> ( x + 1 )
def apply2 = fn calling cb (x: int, cb: fn (int): int): int -> (
    def a = cb(x); def b = cb(a); def c = b + 1
    if c < 0 then (throw exception("e")) else (b)
)
def callRef = fn (n: int): int -> ( def xs = list(n); apply2(xs.at(0), add1) )
assert(callRef(3) == 5)
```

## BoxFlagSet and Java Math Helper in Loop

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: flagset and Java interop
def Flags = enum ( def X; def Y )
def absHelper = fn (v: int): int -> ( java.lang.Math.abs(v) )
def fxLoop = fn (n: int, k: int): int -> (
    def fs = flagset(Flags.X); def boxed: (flagset of Flags)? = fs; var s = 0
    for _ in 0..<n do ( s += absHelper(k) + (if boxed != null then (boxed.size()) else (0)) ); s
)
assert(fxLoop(2, -3) == 8)
```

## Safe Navigation, SelfRecurse in Mutable Class, and Throw Guard

```babble
# skip interpreter-lean: unsupported: class, mut, and safe navigation
def MutRec = class (var total: int) (
    def rec = fn (n: int): int -> ( if n <= 0 then (0) else (n + recurse(n - 1)) )
)
def safeLen = fn (s: string?): int -> ( s?.length() otherwise 0 )
def runAll = fn (s: string?): int -> (
    var tot = 0; for _ in 0..<2 do ( tot += MutRec(1).rec(3) + safeLen(s) ); tot
)
assert(runAll("hi") == 16 and runAll(null) == 12)
```

## Cross-Module Refined Function Tightening

```babble
# skip interpreter-lean: unsupported: module imports
def ex = import("fx_ext.ba")
def callRefined = fn (k: int): int -> ( ex.extRefined(k) )
assert(callRefined(4) == 25)
```

## ShallowEffectOf Inside Loops: Is, Literally, Break, Continue, Return, RecordReuse

```babble
# skip interpreter-lean: unsupported: record, is, literally, for, break, continue
def Pt = record (x: int, y: int)
def loopShallow1 = fn (v: any, n: int): int -> (
    var s = 0; var p = Pt(1, 2)
    for i in 0..<n do (
        if i == 5 then (break)
        if i == 1 then (p = Pt(3, p.y); continue)
        if v is int then (s += v)
        literally (s += 1)
        if i == 9 then (return s)
    )
    s + p.x
)
assert(loopShallow1(4, 3) == 13)
```

## ShallowEffectOf Inside Loops: Overload, Parallel, SelfTailCall

```babble
# skip interpreter-lean: unsupported: overload, parallel, and recurse
def tailSum = fn (n: int, acc: int): int -> ( if n <= 0 then (acc) else (recurse(n - 1, acc + n)) )
def loopShallow2 = fn (n: int): int -> (
    var s = 0; def ov = overload (fn (a: int): int -> (a), fn (a: int, b: int): int -> (a + b))
    for i in 0..<n do (s += ov(i))
    s + parallel (def a = tailSum(2, 0); def b = 3) then (a + b)
)
assert(loopShallow2(3) == 9)
```

## Inside-Function Try/Catch/Finally Namespace Scopes

```babble
def fnTryNs = fn (flag: bool): int -> (
    var res = 0
    try ( def TR = record (v: int); if flag then (throw exception("e")); res = TR(5).v )
    catch _ ( def CR = record (v: int); res = CR(2).v )
    finally ( def FR = record (v: int); res += FR(10).v )
    res
)
assert(fnTryNs(true) == 12 and fnTryNs(false) == 15)
```

## External Callback Bailouts and Non-Deterministic Child Binary

```babble
# skip interpreter-lean: unsupported: module imports and volatile
def ex = import("fx_ext.ba")
def vf = fn volatile (x: int): int -> ( x + 1 )
def runMixed = fn volatile (n: int): int -> (
    var s = 0
    for _ in 0..<2 do (
        def _ = ex.applyCb(n, fn (v: int): int -> (10 // v))
        def _ = ex.StLib.applyUnc(n, fn (v: int): int -> (10 // v))
        s += vf(n) + 1
    )
    s
)
assert(runMixed(2) == 8)
```

## Catch Binding and Untyped Catch

```babble
# skip interpreter-lean: unsupported: try/catch and is
def catchAny = fn (f: bool): int -> (
    def r1 = try (if f then (throw exception("e")); 1) catch e ( if e is string then (1) else (2) )
    def r2 = try (if f then (throw exception("e")); 1) catch ( 3 )
    r1 + r2
)
assert(catchAny(true) == 5 and catchAny(false) == 2)
```

## Captured For and Match Bound Vars

```babble
# skip interpreter-lean: unsupported: for, match, and closures
def capBound = fn (k: int): int -> (
    var s = 0
    for i in 0..<2 do ( def c = i; def _ = fn (): int -> (c); s += c )
    s + (match k case 0 then (0) else def m ( def _ = fn (): int -> (m); m ))
)
assert(capBound(4) == 5)
```

## Enum, Match, External Refined Call, and Recursive Finally

```babble
# skip interpreter-lean: unsupported: enum, match, try/catch, and module imports
def ex = import("fx_ext.ba")
def E = enum (def A; def B)
def pid = fn (x: int): int -> (if x <= 0 then (1) else (recurse(x - 1)))
def refEnum = fn (n: int, e: E): int -> (
    var s = ex.extPure(n)
    try (if n < 0 then (throw exception("e")); for i in 0..<n do (s += match e case E.A then (i) else (1)))
    catch (s = -1) finally (s += pid(1))
    s
)
assert(refEnum(2, E.A) == 5)
```
