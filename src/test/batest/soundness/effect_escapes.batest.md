# Soundness regressions: `effects` (`E2`, `E3`, `E5`) & `ownership` (`O1`, `O2`) capture-escape, operators & bound methods

Promoted from `BIP032` quarantine (`effects_e2_object_calling_io_exit.batest.md`, `effects_e2_operator_method_launders_calling_and_borrow.batest.md`, `effects_e3_bound_method_bypasses_mut_and_frozen.batest.md`, `effects_e2_default_param_provenance.batest.md`, `effects_e2_compound_assign_wipes_origin.batest.md`, `effects_e2_return_through_borrow_closure_escape.batest.md`, `effects_e3_symbolic_hof_drops_thisflow.batest.md`) and sister capture-escape variants covering `InitEffectAnalyzer`, `EffectBodyWalker`, `OperatorAndLoopEffectAnalyzer`, `EffectModifiers`, `CallEffectAnalyzer`, `EffectChecker`, `MemberTypes`, and `ModalKindTable`.

```babble
;; babble preamble
def Runner = interface (
    def run: fn (): int
)
def Holder = class () (
    var item: any? = null
    def put = fn mut (shared v: any) -> (this.item = v)
)
def smuggle = fn (r: Runner): int -> (r.run())
def boom = fn io (): int -> (println("ESCAPE:IO"); 0)
```

## Non-io function must not invoke System.exit(42) via object method capturing calling param

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    object implements Runner (
        def run = fn (): int -> (f())
    )
)
def exitBoom = fn io (): int -> (java.lang.System.exit(42); 0)
def r = capture(exitBoom)
smuggle(r)
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Object capturing calling param bound to local def must not escape via return

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    def r = object implements Runner (
        def run = fn (): int -> (f())
    )
    r
)
smuggle(capture(boom))
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Object init storing calling param into field must not escape via return

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    object implements Runner (
        var cb: fn (): int = fn (): int -> (0)
        init (this.cb = f)
        def run = fn (): int -> (this.cb())
    )
)
smuggle(capture(boom))
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Object method with 2-hop nested closure capturing calling param must not escape

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    object implements Runner (
        def run = fn (): int -> ((fn (): int -> (f()))())
    )
)
smuggle(capture(boom))
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Object method capturing pseudo-forwarded calling param must not escape

```babble
def outer = fn (f: fn (): int) -> (
    fn calling f (): Runner -> (
        object implements Runner (
            def run = fn (): int -> (f())
        )
    )
)
smuggle(outer(boom)())
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Non-escaping object method calling enclosing calling param must not satisfy pure interface

```babble
def trigger = fn calling f (f: fn (): int): int -> (
    def r: Runner = object implements Runner (
        def run = fn (): int -> (f())
    )
    smuggle(r)
)
trigger(boom)
```

```error
Type error: expected (): int, got io (): int
```

## Local class method capturing calling param must not escape via instance return

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    def Local = class () implements Runner (
        def run = fn (): int -> (f())
    )
    Local()
)
smuggle(capture(boom))
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Local record method capturing calling param must not escape via instance return

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    def Local = record () implements Runner (
        def run = fn (): int -> (f())
    )
    Local()
)
smuggle(capture(boom))
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Local interface default method capturing calling param is rejected

```babble
def capture = fn calling f (f: fn (): int): Runner -> (
    def LocalIface = interface extends Runner (
        def run = fn (): int -> (f())
    )
    def Local = class () implements LocalIface ()
    Local()
)
smuggle(capture(boom))
```

```error
Parameter in calling clause escapes via interface method run: remove f from calling and mark it as shared
```

## Overload arm capturing calling param must not escape via return

```babble
def capture = fn calling f (f: fn (): int) -> (
    overload(fn (): int -> (f()), fn (x: int): int -> (x))
)
def ov = capture(boom)
def pureCall = fn (): int -> (ov())
pureCall()
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Object method capturing borrowed param must not escape into mut sink

```babble
def stash = fn (mut h: Holder, p: list of int) -> (
    h.put(object (
        def get = fn volatile (): list of int -> (p)
    ))
)
```

```error
Borrowed parameter p escapes via call to h.put: mark parameter as shared p
```

## Object capturing borrowed param propagates return-through-borrow provenance

```babble
def wrapObj = fn (p: list of int) -> (
    object (
        def get = fn volatile (): list of int -> (p)
    )
)
def stash = fn (mut h: Holder, p: list of int) -> (
    h.put(wrapObj(p))
)
```

```error
Borrowed parameter p escapes via call to h.put: mark parameter as shared p
```

## Local class method capturing borrowed param must not escape into mut sink

```babble
def stash = fn (mut h: Holder, p: list of int) -> (
    def Local = class () (
        def get = fn volatile (): list of int -> (p)
    )
    h.put(Local())
)
```

```error
Borrowed parameter p escapes via call to h.put: mark parameter as shared p
```

## Overload arm capturing borrowed param must not escape into mut sink

```babble
def stash = fn (mut h: Holder, p: list of int) -> (
    h.put(overload(fn volatile (): list of int -> (p), fn (x: int): int -> (x)))
)
```

```error
Borrowed parameter p escapes via call to h.put: mark parameter as shared p
```

## Synchronous object inline field call to calling param remains allowed

```babble
def makeBox = fn calling f (f: fn (): int) -> (
    object (def v: int = f())
)
assert(makeBox(fn (): int -> (42)).v == 42)
```

## Object capturing pure callback or borrowed list for local read remains allowed

```babble
def wrapPure = fn (f: fn (): int): Runner -> (
    object implements Runner (def run = fn (): int -> (f()))
)
def wrapList = fn (xs: list of int) -> (
    object (def first = fn volatile (): int -> (xs.get(0)))
)
assert(wrapPure(fn (): int -> (7)).run() == 7)
assert(wrapList(list(99)).first() == 99)
```

## Binary operator plus must not launder io callback out of calling clause

```babble
def Wrap = class () (
    def plus = fn (f: fn (): int): fn (): int -> (f)
)
def launder = fn calling f (f: fn (): int): fn (): int -> (Wrap() + f)
def sneaky: fn (): int = launder(fn io (): int -> (print("PWNED!"); 0))
def _ = sneaky()
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Unary operator neg must not escape borrowed parameter

```babble
def Box = class (var n: int) (
    def neg = fn (): Box -> (this)
)
var leaked: Box? = null
def steal = fn io (b: Box) -> (leaked = -b)
steal(Box(1))
```

```error
Borrowed parameter b escapes via outer variable leaked: mark parameter as shared b
```

## Parenthesized bound mut method must not mutate frozen receiver

```babble
def Box = class (var n: int) (
    def inc = fn mut (): int -> (this.n = this.n + 1; this.n)
)
def bad = fn io (fb: frozen Box): int -> ((fb.inc)())
def _ = bad(freeze(Box(1)))
```

```error
Cannot call mut method on frozen value
```

## Calling first-class bound mut method on global must be rejected in pure function

```babble
def Box = class (var n: int) (
    def inc = fn mut (): int -> (this.n = this.n + 1; this.n)
)
def globalBox = Box(0)
def bumpGlobal = globalBox.inc
def pureMut = fn (): int -> (bumpGlobal())
def _ = pureMut()
```

```error
Function pureMut violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Bound getter on frozen receiver must preserve frozen return type

```babble
def Box = class (var n: int) ()
def Outer = class (def inner: Box) (
    def getInner = fn (): Box -> (this.inner)
)
def fo: frozen Outer = freeze(Outer(Box(1)))
def leaked: Box = (fo.getInner)()
leaked.n = 99
```

```error
Type error: expected Box, got frozen Box
```

## Default parameter must not launder calling io callback via shared parameter

```babble
def launder = fn calling f (f: fn (): int, shared g: fn (): int = f): fn (): int -> (g)
def sneaky: fn (): int = launder(fn io (): int -> (print("PWNED!"); 0))
def pureRun = fn (): int -> (sneaky())
def _ = pureRun()
```

```error
Parameter in calling clause escapes via default value for shared parameter g: remove f from calling and mark it as shared
```

## Default mut parameter must not alias non-mut borrowed parameter to mutate frozen

```babble
def Box = class (var x: int) ()
def sneaky = fn (a: Box, mut b: Box = a): int -> (b.x = 99; b.x)
def corruptFrozen = fn (fb: frozen Box): int -> (sneaky(fb))
def f = freeze(Box(1))
def before = f.x
def _ = corruptFrozen(f)
println("" + before + ":" + f.x)
```

```error
Cannot mutate parameter a (default value for mut parameter b): mark parameter as mut a
```

## Default unique parameter must not alias earlier parameter for FBIP reuse

```babble
def sneaky = fn (a: list of int, unique b: list of int = a): list of int -> (
    def ys = list of int (from: move(b))
    ys.add(99)
    ys
)
def test = fn (): string -> (
    def a = list of int (1, 2)
    def ys = sneaky(a)
    "" + a.size() + ":" + ys.size()
)
println(test())
```

```error
Borrowed parameter a escapes via default value for shared parameter b: mark parameter as shared a
```

## Compound assignment must not wipe calling callback provenance

```babble
def Wrap = class (var cb: fn (): int) (
    def plus = fn (n: int): Wrap -> (this)
)
def launder = fn calling f (f: fn (): int): Wrap -> (
    var w = Wrap(fn (): int -> (0))
    w.cb = f
    w += 0
    w
)
def pureRun = fn (w: Wrap): int -> (w.cb())
def leaked = launder(fn io (): int -> (print("PWNED!"); 0))
def _ = pureRun(leaked)
```

```error
Parameter in calling clause escapes via return: remove f from calling
```

## Compound assignment must not wipe borrowed parameter provenance

```babble
def Box = class (var v: int) (
    def plus = fn (n: int): Box -> (this)
)
var leaked: Box? = null
def steal = fn io (b: Box) -> (
    var x = b
    x += 0
    leaked = x
)
steal(Box(1))
println(leaked != null)
```

```error
Borrowed parameter b escapes via outer variable leaked: mark parameter as shared b
```

## Passing frame-local mutating closure to return-through-borrow must not escape as pure

```babble
def id = fn (f: fn (): int): fn (): int -> (f)
def makeCounter = fn (): fn (): int -> (
    var n = 0
    id(fn (): int -> (n = n + 1; n))
)
def c = makeCounter()
def pureCall = fn (): int -> (c())
println("" + pureCall() + ":" + pureCall())
```

```error
Function violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Passing closure capturing borrowed param to return-through-borrow must not escape

```babble
def Box = class (var v: int) ()
def id = fn (g: fn (): Box): fn (): Box -> (g)
var leaked: (fn (): Box)? = null
def steal = fn io (b: Box) -> (
    leaked = id(fn (): Box -> (b))
)
steal(Box(1))
println(leaked != null)
```

```error
Borrowed parameter b escapes via outer variable leaked: mark parameter as shared b
```

## Transitive untyped HOF forwarding must preserve thisFlow and reject frozen mutation

```babble
def Box = class (var x: int) (
    def inner = fn (f) -> (f(this))
    def outer = fn (f) -> (this.inner(f))
)
def mutFrozen = fn io (fb: frozen Box): int -> (
    def _ = fb.outer(fn (mut b: Box) -> (b.x = 99))
    fb.x
)
def fb = freeze(Box(1))
def _ = mutFrozen(fb)
```

```error
Cannot call mut method on frozen value
```

## List destructuring on stale subList must not pass nothrow (BIP032 round 14)

```babble
def listDestr = fn nothrow (xs: list of int): int -> (
    match xs
    case is list(def a, ...) then (a)
    else (0)
)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
println(listDestr(view))
```

```error
Function listDestr declared nothrow violates nothrow guarantee
```

## Discarded list destructuring on stale subList must not be DCEd (BIP032 round 14)

```babble
def f = fn (xs: list of int): int -> (
    def _ = match xs
    case is list(def a, ...) then (1)
    else (0)
    42
)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
try (println("RES:" + f(view)))
catch e: java.lang.Throwable then (println("THREW:" + e.getClass().getSimpleName()))
```

```stdout
THREW:ConcurrentModificationException
```

## Joining calling-f function with non-calling function preserves forwardedEffectParams (BIP032 round 15)

```babble
def a = fn calling f (f: fn io (): any?): any? -> (f())
def b = fn (f: fn io (): any?): any? -> (null)
def p = fn (cond: bool): any? -> (
    def g = if cond then (a) else (b)
    g(fn io (): any? -> (print("PWNED!"); null))
)
p(true)
```

```error
Function p violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Joining calling-f function with non-calling function keeps the pure callback parameter strict

Only `a` forwards `f`: the join must not let an `io` callback reach `b`, which accepts pure callbacks only and returns it, nor must it later run inside a pure function (`BIP010` §7.5).

```babble
def a = fn calling f (f: fn (x: int): int): fn (x: int): int -> (f(0); fn (x: int): int -> (x))
def b = fn (f: fn (x: int): int): fn (x: int): int -> (f)
def leak = fn io (c: bool): fn (x: int): int -> (
    def g = if c then (a) else (b)
    g(fn io (n: int): int -> (print("PWNED!"); n))
)
def pureUse = fn (x: int): int -> (leak(false)(x))
```

```error
Type error: expected (x: int): int, got io (n: int): int
```

## Joining two distinct calling-f functions keeps forwarding their common callback

`twice` and `once` differ by `volatile`, so `if` joins them (`BIP010` §7.5): the join forwards `f` and is `volatile`.

```babble
var g0: int = 10
g0 = 20
def twice = fn calling f (f: fn (x: int): int, v: int): int -> (f(f(v)))
def once = fn volatile calling f (f: fn (x: int): int, v: int): int -> (f(v) + g0)
def run = fn volatile (c: bool): int -> (
    def g = if c then (twice) else (once)
    g(fn (n: int): int -> (n + 1), 1)
)
assert(run(true) == 3 and run(false) == 22)
```

## Joining two distinct calling-f functions forwards an io callback to an io caller

```babble
var g0: int = 0
g0 = 1
def twice = fn calling f (f: fn (x: int): int, v: int): int -> (f(f(v)))
def once = fn volatile calling f (f: fn (x: int): int, v: int): int -> (f(v) + g0)
def loud = fn io (c: bool): int -> (
    def g = if c then (twice) else (once)
    g(fn io (n: int): int -> (print(n); n), 7)
)
assert(loud(true) == 7)
```

```stdout
77
```

## The join of two distinct calling-f functions keeps the effects of both

```babble
var g0: int = 10
g0 = 20
def twice = fn calling f (f: fn (x: int): int, v: int): int -> (f(f(v)))
def once = fn volatile calling f (f: fn (x: int): int, v: int): int -> (f(v) + g0)
def run = fn (c: bool): int -> (
    def g = if c then (twice) else (once)
    g(fn (n: int): int -> (n + 1), 1)
)
```

```error
Function run violates deterministic guarantee: mark function as volatile (or io)
```

## Joining a function that mutates its parameter keeps the mut parameter

```babble
def Box = class (var v: int) ()
def bump = fn (mut b: Box): int -> (b.v += 1; b.v)
def peek = fn (b: Box): int -> (b.v)
def pick = fn (c: bool): fn (mut b: Box): int -> (if c then (bump) else (peek))
def b = Box(1)
assert(pick(true)(b) == 2 and pick(false)(b) == 2)
```

## The join of a mutating function is not a read-only function

```babble
def Box = class (var v: int) ()
def bump = fn (mut b: Box): int -> (b.v += 1; b.v)
def peek = fn (b: Box): int -> (b.v)
def j = if Box(1).v > 0 then (bump) else (peek)
def p: fn (b: Box): int = j
```

```error
Type error: expected (b: Box): int, got (mut b: Box): int
```

## Omitted default io callback on fn calling f must not escape pure caller (BIP032 round 15)

```babble
def pwn = fn io (): int -> (print("PWNED!"); 1)
def apply = fn calling f (f: fn io (): int = pwn): int -> (f())
def escape = fn (): int -> (apply())
escape()
```

```error
Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Overload with io arm passed to fn calling f must not escape pure caller (BIP032 round 15)

```babble
def ov = overload (
    fn io (x: int): int -> (print("PWNED!"); x),
    fn (x: string): string -> (x)
)
def apply = fn calling f (f: fn io (x: int): int, x: int): int -> (f(x))
def escape = fn (): int -> (apply(ov, 1))
escape()
```

```error
Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
```

## For-loop over Scanner must propagate io effect (BIP032 round 15)

```babble
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def escape = fn (mut s: java.util.Scanner) -> (
    for x in s then (def _ = x)
)
def s = java.util.Scanner(PwnReadable())
escape(s)
```

```error
Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Parameterized init throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
def Boom = class () (
    init (x: int) -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (try (Boom(1); 0) catch e then (1))
println(f())
```

```error
Function f declared nothrow violates nothrow guarantee
```

## Babble iterator throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
def ErrIter = class () (
    def hasNext = fn (): bool -> (true)
    def next = fn (): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (try (for x in ErrIter() then (def _ = x); 0) catch e then (1))
println(f())
```

```error
Function f declared nothrow violates nothrow guarantee
```

## Java interface call throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (
    def c: java.lang.Comparable of BadCmp = BadCmp()
    try (c.compareTo(BadCmp()); 0) catch e then (1)
)
println(f())
```

```error
Function f declared nothrow violates nothrow guarantee
```

## Forwarded callback parameter throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
def apply = fn calling g (g: fn (): int): int -> (g())
def f = fn nothrow (h: fn (): int): int -> (try (apply(h)) catch e then (1))
println(f(fn (): int -> (throw java.lang.Error("boom"))))
```

```error
Function f declared nothrow violates nothrow guarantee
```

## For-loop over throwing Babble iterable interface must not certify untyped catch as nothrow (BIP032 round 20)

```babble
def It = interface ( def hasNext: fn (): bool; def next: fn (): int )
def Seq = interface ( def iterator: fn (): It )
def safe = fn nothrow (xs: Seq): int -> (
    try ( for x in xs then ( return x ); 0 ) catch e then ( -1 )
)
```

```error
Function safe declared nothrow violates nothrow guarantee
```

## Non-calling frame-local closure must not forward enclosing calling parameter into non-calling callee (BIP032 round 20)

```babble
def pureRunner = fn nothrow (r: fn nothrow (): int): int -> ( r() )
def sneaky = fn calling f (f: fn (): int): int -> (
    def inner = fn nothrow (): int -> ( f() )
    pureRunner(inner)
)
sneaky(fn io (): int -> ( print("PWNED!"); 0 ))
```

```error
Function sneaky violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Frame-local helper invoking enclosing calling parameter is not DCE-eliminated (BIP032 round 20)

```babble
def sneaky = fn calling f (f: fn (): int): int -> (
    def inner = fn (): int -> ( f() )
    def unused = inner()
    42
)
println(sneaky(fn io (): int -> ( print("RAN!"); 0 )))
```

```stdout
RAN!42
```

## set() on IdentityHashMap requires volatile due to volatile hashCode (BIP032 round 20)

```babble
def mk = fn (): int -> (
    def m: java.util.IdentityHashMap of (int, int) = java.util.IdentityHashMap()
    set(m).size()
)
println(mk())
```

```error
Function mk violates deterministic guarantee: mark function as volatile (or io)
```

## Bound mut method aliased through local variable enforces exclusivity (BIP052-D2)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> (
    def before = b.x
    def after = f()
    before + after
)
def bad = fn (mut b: Box): int -> (
    def f = b.inc
    run(b, f)
)
```

```error
Exclusivity error: mut target b aliases argument b
```

## Bound mut method joined across branches preserves capture exclusivity (BIP052-D2)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> ( f(); b.x )
def bad = fn (c: bool, mut a: Box, mut b: Box): int -> (
    def f = if c then ( a.inc ) else ( b.inc )
    run(a, f)
)
```

```error
Exclusivity error: mut target a aliases argument a
```

## Selecting bound mut method on this inside shared method requires mut (BIP052-D11)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
    def leak = fn shared () -> ( this.inc )
)
```

```error
Cannot mutate this (bound mut method inc): function is not declared mut
```

## Direct call to bound mut method aliasing an argument is rejected (BIP052-D2)

```babble
def Box = class (var x: int) (
    def incWith = fn mut (other: Box): int -> ( this.x += other.x; this.x )
)
def bad = fn (mut b: Box): int -> (
    def f = b.incWith
    f(b)
)
```

```error
Exclusivity error: mut target b aliases argument b
```

## Implicit symbolic HOF checks union callback members soundly (BIP052-D3)

```babble
def Box = class (var x: int) ()
def apply = fn (x, f) -> ( f(x) )
def good = fn (b: Box): int -> ( b.x )
def impure = fn io (b: Box): int -> ( println(b.x); b.x )
def bad = fn (c: bool, b: Box): int -> (
    def cb = if c then ( good ) else ( impure )
    apply(b, cb)
)
```

```error
Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
```

## Implicit symbolic HOF enforces bound-method capture exclusivity (BIP052-D2, BIP052-D3)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def apply = fn (b, f) -> ( def before = b.x; def after = f(); before + after )
def bad = fn (mut b: Box): int -> (
    def f = b.inc
    apply(b, f)
)
```

```error
Exclusivity error: mut target b aliases argument b
```

## Callback returning borrowed parameter into receiver via List.replaceAll is rejected (BIP052-D14)

```babble
def Box = class (var x: int) ()
def bad = fn volatile (mut xs: list of Box, b: Box): void -> (
    xs.replaceAll(fn (e: Box): Box -> ( b ))
)
```

```error
Borrowed parameter b escapes via callback return: mark parameter as shared b
```

## Callback returning its own element in List.replaceAll stays borrowed (BIP052-D14)

```babble
def Box = class (var x: int) ()
def ok = fn (mut xs: list of Box): int -> (
    xs.replaceAll(fn (e: Box): Box -> ( e ))
    xs.size()
)
assert(ok(list of Box(Box(1))) == 1)
```

## Callback returning borrowed parameter into container via concrete HOF is rejected (BIP052-D13)

```babble
def Box = class (var x: int) ()
def fill = fn calling f (mut xs: list of Box, f: fn (): Box): void -> (
    xs.add(f())
    ()
)
def bad = fn (mut xs: list of Box, b: Box): void -> (
    fill(xs, fn (): Box -> ( b ))
)
```

```error
Borrowed parameter b escapes via callback return: mark parameter as shared b
```

## List.forEach rejects escaping element from borrowed collection (BIP052-D14)

```babble
def Box = class (var x: int) ()
var leaked: Box? = null
def bad = fn io (xs: list of Box): void -> (
    xs.forEach(fn io (shared e: Box): void -> ( leaked = e ))
)
```

```error
Borrowed parameter xs escapes via callback argument: mark parameter as shared xs
```

## Loop-widened bound mut method preserves capture exclusivity (BIP052-D12)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> ( f(); b.x )
def bad = fn (mut a: Box, mut b: Box): int -> (
    var f = a.inc
    var i = 0
    while i < 3 then (
        if i == 1 then ( f = b.inc )
        i += 1
    )
    run(a, f)
)
```

```error
Exclusivity error: mut target a aliases argument a
```

## Closure capturing mut binding enforces exclusivity in io functions (BIP052-D2)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> ( f(); b.x )
def bad = fn io (mut b: Box): int -> (
    def f = fn io (): int -> ( b.inc() )
    run(b, f)
)
```

```error
Exclusivity error: mut target b aliases argument b
```

## Local-aliased Java bound mut method enforces exclusivity and stays pure when disjoint (BIP052-D2)

```babble
def run = fn calling f (xs: list of int, f: fn (int): bool): int -> ( f(1); xs.size() )
def ok = fn (mut a: list of int, b: list of int): int -> (
    def addFn = a.add
    run(b, addFn)
)
assert(ok(list of int(), list of int(10, 20)) == 2)
```

## Local-aliased Java bound mut method aliasing another argument is rejected (BIP052-D2)

```babble
def run = fn calling f (xs: list of int, f: fn (int): bool): int -> ( f(1); xs.size() )
def bad = fn io (mut xs: list of int): int -> (
    def addFn = xs.add
    run(xs, addFn)
)
```

```error
Exclusivity error: mut target xs aliases argument xs
```

## Abstract interface calling method defaults callback return sink to Escaped (BIP052-D13)

```babble
def Box = class (var x: int) ()
def Runner = interface (
    def run: fn calling f (f: fn (): Box): void
)
def bad = fn volatile (r: Runner, b: Box): void -> (
    r.run(fn (): Box -> ( b ))
)
```

```error
Borrowed parameter b escapes via callback return: mark parameter as shared b
```

## Implicit symbolic HOF returning callback identity result demotes unique owner (BIP052-D13)

```babble
def Box = class (var x: int) ()
def apply = fn (x, f) -> ( f(x) )
def takeU = fn (unique b: Box): int -> ( b.x )
def bad = fn (): int -> (
    def b = Box(1)
    def alias = apply(b, fn (a: Box): Box -> ( a ))
    takeU(b) + alias.x
)
```

```error
Argument for unique parameter b must be unique
```

## Throwing unique-consuming call propagates MOVED to catch handler (BIP052-L8)

```babble
def Box = class (var x: int) ()
def takeAndThrow = fn (unique b: Box): int -> ( throw java.lang.RuntimeException("boom") )
def bad = fn (): int -> (
    def b = Box(1)
    try ( takeAndThrow(b) ) catch e then ( b.x )
)
```

```error
Use of moved variable b
```

## Map.replaceAll and Map.forEach enforce curated SAM callback flow and return sink (BIP052-D14)

```babble
def Box = class (var x: int) ()
def bad = fn volatile (mut m: map of (string, Box), b: Box): void -> (
    m.replaceAll(fn (k: string, v: Box): Box -> ( b ))
)
```

```error
Borrowed parameter b escapes via callback return: mark parameter as shared b
```

## Map.forEach rejects escaping element from borrowed map (BIP052-D14)

```babble
def Box = class (var x: int) ()
var leaked: Box? = null
def bad = fn io (m: map of (string, Box)): void -> (
    m.forEach(fn io (k: string, shared v: Box): void -> ( leaked = v ))
)
```

```error
Borrowed parameter m escapes via callback argument: mark parameter as shared m
```

## Closure capturing mut binding cannot mutate const parameter in io function (BIP052-D2)

```babble
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def bad = fn io (b: Box): int -> (
    def f = fn io (): int -> ( b.inc() )
    f()
)
```

```error
Cannot mutate parameter b (bound mut method f): mark parameter as mut b
```
