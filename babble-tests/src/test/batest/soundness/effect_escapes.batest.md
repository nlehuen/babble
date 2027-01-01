# Soundness regressions: `effects` (`E2`, `E3`, `E5`) & `ownership` (`O1`, `O2`) capture-escape, operators & bound methods

Promoted from `BIP032` quarantine (`effects_e2_object_calling_io_exit.batest.md`, `effects_e2_operator_method_launders_calling_and_borrow.batest.md`, `effects_e3_bound_method_bypasses_mut_and_frozen.batest.md`, `effects_e2_default_param_provenance.batest.md`, `effects_e2_compound_assign_wipes_origin.batest.md`, `effects_e2_return_through_borrow_closure_escape.batest.md`, `effects_e3_symbolic_hof_drops_thisflow.batest.md`) and sister capture-escape variants covering `InitEffectAnalyzer`, `EffectBodyWalker`, `OperatorAndLoopEffectAnalyzer`, `EffectModifiers`, `CallEffectAnalyzer`, `EffectChecker`, `MemberTypes`, and `ModalKindTable`.

```babble
# babble preamble
def Runner = interface (
    def run: fn (): int
)
def Holder = class () (
    var item: any? = null
    def put = fn mut (v: shared any) -> (this.item = v)
)
def smuggle = fn (r: Runner): int -> (r.run())
def boom = fn io (): int -> (println("ESCAPE:IO"); 0)
```

## Non-io function must not invoke System.exit(42) via object method capturing calling param

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    (class () implements Runner (
        def run = fn (): int -> (f())
    ))()
)
def exitBoom = fn io (): int -> (java.lang.System.exit(42); 0)
def r = capture(exitBoom)
smuggle(r)
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:55
   |
10 | | def capture = fn calling f (f: fn (): int): Runner -> (
11 | |     (class () implements Runner (
12 | |         def run = fn (): int -> (f())
13 | |     ))()
14 | | )
   | |^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:9
   |
12 |         def run = fn (): int -> (f())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> (f())
   |                   ^^^^^^^^^^^^^^^^^^^
```

## Object capturing calling param bound to local def must not escape via return

```babble
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    def r = (class () implements Runner (
        def run = fn (): int -> (f())
    ))()
    r
)
smuggle(capture(boom))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:55
   |
10 | | def capture = fn calling f (f: fn (): int): Runner -> (
11 | |     def r = (class () implements Runner (
12 | |         def run = fn (): int -> (f())
13 | |     ))()
14 | |     r
15 | | )
   | |^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:9
   |
12 |         def run = fn (): int -> (f())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> (f())
   |                   ^^^^^^^^^^^^^^^^^^^
```

## Object init storing calling param into field must not escape via return

```babble
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    (class () implements Runner (
        var cb: fn (): int = fn (): int -> (0)
        init (this.cb = f)
        def run = fn (): int -> (this.cb())
    ))()
)
smuggle(capture(boom))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:55
   |
10 | | def capture = fn calling f (f: fn (): int): Runner -> (
11 | |     (class () implements Runner (
   | ...
15 | |     ))()
16 | | )
   | |^

error[E0306]: Cannot transfer const borrowed to const shared (field .cb)
  --> <input>:13:15
   |
13 |         init (this.cb = f)
   |               ^^^^^^^^^^^
```

## Object method with 2-hop nested closure capturing calling param must not escape

```babble
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    (class () implements Runner (
        def run = fn (): int -> ((fn (): int -> (f()))())
    ))()
)
smuggle(capture(boom))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:55
   |
10 | | def capture = fn calling f (f: fn (): int): Runner -> (
11 | |     (class () implements Runner (
12 | |         def run = fn (): int -> ((fn (): int -> (f()))())
13 | |     ))()
14 | | )
   | |^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:9
   |
12 |         def run = fn (): int -> ((fn (): int -> (f()))())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> ((fn (): int -> (f()))())
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:35
   |
12 |         def run = fn (): int -> ((fn (): int -> (f()))())
   |                                   ^^^^^^^^^^^^^^^^^^^
```

## Object method capturing pseudo-forwarded calling param must not escape

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def outer = fn (f: fn (): int) -> (
    fn calling f (): Runner -> (
        (class () implements Runner (
            def run = fn (): int -> (f())
        ))()
    )
)
smuggle(outer(boom)())
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:11:32
   |
11 | |     fn calling f (): Runner -> (
12 | |         (class () implements Runner (
13 | |             def run = fn (): int -> (f())
14 | |         ))()
15 | |     )
   | |^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:13:13
   |
13 |             def run = fn (): int -> (f())
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:13:23
   |
13 |             def run = fn (): int -> (f())
   |                       ^^^^^^^^^^^^^^^^^^^
```

## Non-escaping object method calling enclosing calling param must not satisfy pure interface

```babble
# skip interpreter-lean: expects a front-end error
def trigger = fn calling f (f: fn (): int): int -> (
    def r: Runner = (class () implements Runner (
        def run = fn (): int -> (f())
    ))()
    smuggle(r)
)
trigger(boom)
```

```diagnostic
error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:9
   |
12 |         def run = fn (): int -> (f())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> (f())
   |                   ^^^^^^^^^^^^^^^^^^^
```

## Local class method capturing calling param must not escape via instance return

```babble
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    def Local = class () implements Runner (
        def run = fn (): int -> (f())
    )
    Local()
)
smuggle(capture(boom))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:55
   |
10 | | def capture = fn calling f (f: fn (): int): Runner -> (
11 | |     def Local = class () implements Runner (
12 | |         def run = fn (): int -> (f())
13 | |     )
14 | |     Local()
15 | | )
   | |^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:9
   |
12 |         def run = fn (): int -> (f())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> (f())
   |                   ^^^^^^^^^^^^^^^^^^^
```

## Local record method capturing calling param must not escape via instance return

```babble
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    def Local = record () implements Runner (
        def run = fn (): int -> (f())
    )
    Local()
)
smuggle(capture(boom))
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:55
   |
10 | | def capture = fn calling f (f: fn (): int): Runner -> (
11 | |     def Local = record () implements Runner (
12 | |         def run = fn (): int -> (f())
13 | |     )
14 | |     Local()
15 | | )
   | |^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:12:9
   |
12 |         def run = fn (): int -> (f())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> (f())
   |                   ^^^^^^^^^^^^^^^^^^^
```

## Local interface default method capturing calling param is rejected

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int): Runner -> (
    def LocalIface = interface extends Runner (
        def run = fn (): int -> (f())
    )
    def Local = class () implements LocalIface
    Local()
)
smuggle(capture(boom))
```

```diagnostic
error[E0304]: Parameter in calling clause escapes via interface method run: remove f from calling and mark it as shared
  --> <input>:12:9
   |
12 |         def run = fn (): int -> (f())
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function run violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:19
   |
12 |         def run = fn (): int -> (f())
   |                   ^^^^^^^^^^^^^^^^^^^
```

## Overload arm capturing calling param must not escape via return

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def capture = fn calling f (f: fn (): int) -> (
    overload(fn (): int -> (f()), fn (x: int): int -> (x))
)
def ov = capture(boom)
def pureCall = fn (): int -> (ov())
pureCall()
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:47
   |
10 | | def capture = fn calling f (f: fn (): int) -> (
11 | |     overload(fn (): int -> (f()), fn (x: int): int -> (x))
12 | | )
   | |^

error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:11:14
   |
11 |     overload(fn (): int -> (f()), fn (x: int): int -> (x))
   |              ^^^^^^^^^^^^^^^^^^^

error[E0301]: Function pureCall violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:14:16
   |
14 | def pureCall = fn (): int -> (ov())
   |                ^^^^^^^^^^^^^^^^^^^^
```

## Object method capturing borrowed param must not escape into mut sink

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def stash = fn (h: mut Holder, p: list of int) -> (
    h.put((class () (
        def get = fn volatile (): list of int -> (p)
    ))())
)
```

```diagnostic
error[E0304]: Borrowed parameter p escapes via call to h.put: mark parameter as shared p
  --> <input>:11:11
   |
11 | |     h.put((class () (
12 | |         def get = fn volatile (): list of int -> (p)
13 | |     ))())
   | |^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:11:11
   |
11 | |     h.put((class () (
12 | |         def get = fn volatile (): list of int -> (p)
13 | |     ))())
   | |^
```

## Object capturing borrowed param propagates return-through-borrow provenance

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def wrapObj = fn (p: list of int) -> (
    (class () (
        def get = fn volatile (): list of int -> (p)
    ))()
)
def stash = fn (h: mut Holder, p: list of int) -> (
    h.put(wrapObj(p))
)
```

```diagnostic
error[E0304]: Borrowed parameter p escapes via call to h.put: mark parameter as shared p
  --> <input>:16:11
   |
16 |     h.put(wrapObj(p))
   |           ^^^^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:16:11
   |
16 |     h.put(wrapObj(p))
   |           ^^^^^^^^^^
   |
   = help: 'wrapObj' returns a const borrowed value, which cannot be stored; if it returns a new or shared value, write ': shared ...' as its return type
```

## Local class method capturing borrowed param must not escape into mut sink

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def stash = fn (h: mut Holder, p: list of int) -> (
    def Local = class () (
        def get = fn volatile (): list of int -> (p)
    )
    h.put(Local())
)
```

```diagnostic
error[E0304]: Borrowed parameter p escapes via call to h.put: mark parameter as shared p
  --> <input>:14:11
   |
14 |     h.put(Local())
   |           ^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:14:11
   |
14 |     h.put(Local())
   |           ^^^^^^^
```

## Overload arm capturing borrowed param must not escape into mut sink

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def stash = fn (h: mut Holder, p: list of int) -> (
    h.put(overload(fn volatile (): list of int -> (p), fn (x: int): int -> (x)))
)
```

```diagnostic
error[E0304]: Borrowed parameter p escapes via call to h.put: mark parameter as shared p
  --> <input>:11:11
   |
11 |     h.put(overload(fn volatile (): list of int -> (p), fn (x: int): int -> (x)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:11:11
   |
11 |     h.put(overload(fn volatile (): list of int -> (p), fn (x: int): int -> (x)))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Synchronous object inline field call to calling param remains allowed

```babble
def makeBox = fn calling f (f: fn (): int) -> (
    (class (def v: int))(f())
)
assert(makeBox(fn (): int -> (42)).v == 42)
```

## Object capturing pure callback or borrowed list for local read remains allowed

```babble
# skip interpreter-lean: unsupported: 'list'
def wrapPure = fn (f: fn (): int): Runner -> (
    (class () implements Runner (def run = fn (): int -> (f())))()
)
def wrapList = fn (xs: list of int) -> (
    (class () (def first = fn volatile (): int -> (xs.get(0))))()
)
assert(wrapPure(fn (): int -> (7)).run() == 7)
assert(wrapList(list(99)).first() == 99)
```

## Binary operator plus must not launder io callback out of calling clause

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Wrap = class () (
    def plus = fn (f: fn (): int): fn (): int -> (f)
)
def launder = fn calling f (f: fn (): int): fn (): int -> (Wrap() + f)
def sneaky: fn (): int = launder(fn io (): int -> (print("PWNED!"); 0))
def _ = sneaky()
```

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:13:59
   |
13 | def launder = fn calling f (f: fn (): int): fn (): int -> (Wrap() + f)
   |                                                           ^^^^^^^^^^^^
```

## Unary operator neg must not escape borrowed parameter

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var n: int) (
    def neg = fn (): Box -> (this)
)
var leaked: Box? = null
def steal = fn io (b: Box) -> (leaked = -b)
steal(Box(1))
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via outer variable leaked: mark parameter as shared b
  --> <input>:14:32
   |
14 | def steal = fn io (b: Box) -> (leaked = -b)
   |                                ^^^^^^^^^^^
```

## Parenthesized bound mut method must not mutate frozen receiver

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var n: int) (
    def inc = fn mut (): int -> (this.n = this.n + 1; this.n)
)
def bad = fn io (fb: shared Box): int -> ((fb.inc)())
def _ = bad(freeze(Box(1)))
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:13:43
   |
13 | def bad = fn io (fb: shared Box): int -> ((fb.inc)())
   |                                           ^^^^^^^^^^
```

## Calling first-class bound mut method on global must be rejected in pure function

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (var n: int) (
    def inc = fn mut (): int -> (this.n = this.n + 1; this.n)
)
def globalBox = Box(0)
def bumpGlobal = globalBox.inc
def pureMut = fn (): int -> (bumpGlobal())
def _ = pureMut()
```

```diagnostic
error[E0301]: Function pureMut violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:15:15
   |
15 | def pureMut = fn (): int -> (bumpGlobal())
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Bound getter on frozen receiver must preserve frozen return type

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (var n: int)
def Outer = class (def inner: Box) (
    def getInner = fn (): shared Box -> (this.inner)
)
def fo: shared Outer = freeze(Outer(Box(1)))
def leaked: mut Box = (fo.getInner)()
leaked.n = 99
```

```diagnostic
error[E0306]: Cannot transfer const shared to mut borrowed (local leaked)
  --> <input>:15:1
   |
15 | def leaked: mut Box = (fo.getInner)()
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Default parameter must not launder calling io callback via shared parameter

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def launder = fn calling f (f: fn (): int, g: shared fn (): int = f): fn (): int -> (g)
def sneaky: fn (): int = launder(fn io (): int -> (print("PWNED!"); 0))
def pureRun = fn (): int -> (sneaky())
def _ = pureRun()
```

```diagnostic
error[E0304]: Parameter in calling clause escapes via default value for shared parameter g: remove f from calling and mark it as shared
  --> <input>:10:67
   |
10 | def launder = fn calling f (f: fn (): int, g: shared fn (): int = f): fn (): int -> (g)
   |                                                                   ^

error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:10:85
   |
10 | def launder = fn calling f (f: fn (): int, g: shared fn (): int = f): fn (): int -> (g)
   |                                                                                     ^^^
```

## Default mut parameter must not alias non-mut borrowed parameter to mutate frozen

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def sneaky = fn (a: Box, b: mut Box = a): int -> (b.x = 99; b.x)
def corruptFrozen = fn (fb: shared Box): int -> (sneaky(fb))
def f = freeze(Box(1))
def before = f.x
def _ = corruptFrozen(f)
println("" + before + ":" + f.x)
```

```diagnostic
error[E0303]: Cannot mutate parameter a (default value for mut parameter b): mark parameter as mut a
  --> <input>:11:39
   |
11 | def sneaky = fn (a: Box, b: mut Box = a): int -> (b.x = 99; b.x)
   |                                       ^

error[E0306]: Default value for mut parameter b cannot be const borrowed
  --> <input>:11:39
   |
11 | def sneaky = fn (a: Box, b: mut Box = a): int -> (b.x = 99; b.x)
   |                                       ^

error[E0312]: Exclusivity error: default value for mut parameter b must be a fresh unique value
  --> <input>:11:39
   |
11 | def sneaky = fn (a: Box, b: mut Box = a): int -> (b.x = 99; b.x)
   |                                       ^

error[E0303]: Cannot mutate parameter a (field assignment .x): mark parameter as mut a
  --> <input>:11:51
   |
11 | def sneaky = fn (a: Box, b: mut Box = a): int -> (b.x = 99; b.x)
   |                                                   ^^^^^^^^
```

## Default unique parameter must not alias earlier parameter for FBIP reuse

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def sneaky = fn (a: list of int, b: mut unique list of int = a): mut unique list of int -> (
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

```diagnostic
error[E0304]: Borrowed parameter a escapes via default value for shared parameter b: mark parameter as shared a
  --> <input>:10:62
   |
10 | def sneaky = fn (a: list of int, b: mut unique list of int = a): mut unique list of int -> (
   |                                                              ^

error[E0306]: Default value for mut parameter b cannot be const borrowed
  --> <input>:10:62
   |
10 | def sneaky = fn (a: list of int, b: mut unique list of int = a): mut unique list of int -> (
   |                                                              ^

error[E0312]: Default value for unique parameter b must be unique
  --> <input>:10:62
   |
10 | def sneaky = fn (a: list of int, b: mut unique list of int = a): mut unique list of int -> (
   |                                                              ^
```

## Compound assignment must not wipe calling callback provenance

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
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

```diagnostic
error[E0201]: Parameter in calling clause escapes via return: remove f from calling
  --> <input>:13:53
   |
13 | | def launder = fn calling f (f: fn (): int): Wrap -> (
14 | |     var w = Wrap(fn (): int -> (0))
15 | |     w.cb = f
16 | |     w += 0
17 | |     w
18 | | )
   | |^

error[E0306]: Cannot transfer const borrowed to const shared (field .cb)
  --> <input>:15:5
   |
15 |     w.cb = f
   |     ^^^^^^^^
```

## Compound assignment must not wipe borrowed parameter provenance

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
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

```diagnostic
error[E0304]: Borrowed parameter b escapes via outer variable leaked: mark parameter as shared b
  --> <input>:17:5
   |
17 |     leaked = x
   |     ^^^^^^^^^^
```

## Passing frame-local mutating closure to return-through-borrow must not escape as pure

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def id = fn (f: fn (): int): fn (): int -> (f)
def makeCounter = fn (): fn (): int -> (
    var n = 0
    id(fn (): int -> (n = n + 1; n))
)
def c = makeCounter()
def pureCall = fn (): int -> (c())
println("" + pureCall() + ":" + pureCall())
```

```diagnostic
error[E0301]: Function violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:13:8
   |
13 |     id(fn (): int -> (n = n + 1; n))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0311]: Type error: expected (): int, got io (): int
  --> <input>:13:8
   |
13 |     id(fn (): int -> (n = n + 1; n))
   |        ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Passing closure capturing borrowed param to return-through-borrow must not escape

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def id = fn (g: fn (): Box): fn (): Box -> (g)
var leaked: (fn (): Box)? = null
def steal = fn io (b: Box) -> (
    leaked = id(fn (): Box -> (b))
)
steal(Box(1))
println(leaked != null)
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via outer variable leaked: mark parameter as shared b
  --> <input>:14:5
   |
14 |     leaked = id(fn (): Box -> (b))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:14:17
   |
14 |     leaked = id(fn (): Box -> (b))
   |                 ^^^^^^^^^^^^^^^^^

error[E0302]: Type error: expected (): Box, got volatile (): Box
  --> <input>:14:17
   |
14 |     leaked = id(fn (): Box -> (b))
   |                 ^^^^^^^^^^^^^^^^^
```

## Transitive untyped HOF forwarding must preserve thisFlow and reject frozen mutation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inner = fn (f) -> (f(this))
    def outer = fn (f) -> (this.inner(f))
)
def mutFrozen = fn io (fb: shared Box): int -> (
    def _ = fb.outer(fn (b: mut Box) -> (b.x = 99))
    fb.x
)
def fb = freeze(Box(1))
def _ = mutFrozen(fb)
```

```diagnostic
error[E0306]: Cannot pass const shared value to mut borrowed parameter
  --> <input>:11:30
   |
11 |     def inner = fn (f) -> (f(this))
   |                              ^^^^

error[E0312]: Cannot call mut method on const shared value
  --> <input>:12:28
   |
12 |     def outer = fn (f) -> (this.inner(f))
   |                            ^^^^^^^^^^^^^

error[E0303]: Cannot mutate parameter fb (mut method fb.outer): mark parameter as mut fb
  --> <input>:15:13
   |
15 |     def _ = fb.outer(fn (b: mut Box) -> (b.x = 99))
   |             ^^

error[E0312]: Cannot call mut method on const shared value
  --> <input>:15:13
   |
15 |     def _ = fb.outer(fn (b: mut Box) -> (b.x = 99))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## List destructuring on stale subList must not pass nothrow (BIP032 round 14)

```babble
# skip interpreter-lean: expects a front-end error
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

```diagnostic
error[E0307]: Function listDestr declared nothrow violates nothrow guarantee
  --> <input>:10:17
   |
10 | | def listDestr = fn nothrow (xs: list of int): int -> (
11 | |     match xs
12 | |     case is list(def a, ...) then (a)
13 | |     else (0)
14 | | )
   | |^
11 | |     match xs
12 | |     case is list(def a, ...) then (a)
13 | |     else (0)
   | |- match may throw
   |
   = note: match is not proven nothrow
```

## Discarded list destructuring on stale subList must not be DCEd (BIP032 round 14)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'match'
# skip wasm: not portable: java.lang.Class.getSimpleName
def f = fn (xs: list of int): int -> (
    def _ = match xs
    case is list(def _, ...) then (1)
    else (0)
    42
)
def backing = list(1, 2, 3)
def view = backing.subList(0, 2)
backing.add(4)
try (println("RES:" + f(view)))
catch e: java.lang.Throwable (println("THREW:" + e.getClass().getSimpleName()))
```

```stdout
THREW:ConcurrentModificationException
```

## Joining calling-f function with non-calling function preserves forwardedEffectParams (BIP032 round 15)

```babble
# skip interpreter-lean: expects a front-end error
def a = fn calling f (f: fn io (): any?): any? -> (f())
def b = fn (f: fn io (): any?): any? -> (null)
def p = fn (cond: bool): any? -> (
    def g = if cond then (a) else (b)
    g(fn io (): any? -> (print("PWNED!"); null))
)
p(true)
```

```diagnostic
error[E0301]: Function p violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:9
   |
12 | | def p = fn (cond: bool): any? -> (
13 | |     def g = if cond then (a) else (b)
14 | |     g(fn io (): any? -> (print("PWNED!"); null))
15 | | )
   | |^
```

## Joining calling-f function with non-calling function keeps the pure callback parameter strict

Only `a` forwards `f`: the join must not let an `io` callback reach `b`, which accepts pure callbacks only and returns it, nor must it later run inside a pure function (`BIP010` §7.5).

```babble
# skip interpreter-lean: expects a front-end error
def a = fn calling f (f: fn (x: int): int): fn (x: int): int -> (f(0); fn (x: int): int -> (x))
def b = fn (f: fn (x: int): int): fn (x: int): int -> (f)
def leak = fn io (c: bool): fn (x: int): int -> (
    def g = if c then (a) else (b)
    g(fn io (n: int): int -> (print("PWNED!"); n))
)
def pureUse = fn (x: int): int -> (leak(false)(x))
```

```diagnostic
error[E0311]: Type error: expected (x: int): int, got io (n: int): int
  --> <input>:14:7
   |
14 |     g(fn io (n: int): int -> (print("PWNED!"); n))
   |       ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Function pureUse violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:16:15
   |
16 | def pureUse = fn (x: int): int -> (leak(false)(x))
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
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
# skip interpreter-lean: expects a front-end error
var g0: int = 10
g0 = 20
def twice = fn calling f (f: fn (x: int): int, v: int): int -> (f(f(v)))
def once = fn volatile calling f (f: fn (x: int): int, v: int): int -> (f(v) + g0)
def run = fn (c: bool): int -> (
    def g = if c then (twice) else (once)
    g(fn (n: int): int -> (n + 1), 1)
)
```

```diagnostic
error[E0302]: Function run violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:14:11
   |
14 | | def run = fn (c: bool): int -> (
15 | |     def g = if c then (twice) else (once)
16 | |     g(fn (n: int): int -> (n + 1), 1)
17 | | )
   | |^
```

## Joining a function that mutates its parameter keeps the mut parameter

```babble
def Box = class (var v: int)
def bump = fn (b: mut Box): int -> (b.v += 1; b.v)
def peek = fn (b: Box): int -> (b.v)
def pick = fn (c: bool): fn (b: mut Box): int -> (if c then (bump) else (peek))
def b = Box(1)
assert(pick(true)(b) == 2 and pick(false)(b) == 2)
```

## The join of a mutating function is not a read-only function

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int)
def bump = fn (b: mut Box): int -> (b.v += 1; b.v)
def peek = fn (b: Box): int -> (b.v)
def j = if Box(1).v > 0 then (bump) else (peek)
def p: fn (b: Box): int = j
```

```diagnostic
error[E0303]: Type error: expected (b: Box): int, got (b: mut Box): int
  --> <input>:14:27
   |
14 | def p: fn (b: Box): int = j
   |                           ^
```

## Omitted default io callback on fn calling f must not escape pure caller (BIP032 round 15)

```babble
# skip interpreter-lean: expects a front-end error
def pwn = fn io (): int -> (print("PWNED!"); 1)
def apply = fn calling f (f: fn io (): int = pwn): int -> (f())
def escape = fn (): int -> (apply())
escape()
```

```diagnostic
error[E0301]: Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:14
   |
12 | def escape = fn (): int -> (apply())
   |              ^^^^^^^^^^^^^^^^^^^^^^^
```

## Overload with io arm passed to fn calling f must not escape pure caller (BIP032 round 15)

```babble
# skip interpreter-lean: expects a front-end error
def ov = overload (
    fn io (x: int): int -> (print("PWNED!"); x),
    fn (x: string): string -> (x)
)
def apply = fn calling f (f: fn io (x: int): int, x: int): int -> (f(x))
def escape = fn (): int -> (apply(ov, 1))
escape()
```

```diagnostic
error[E0301]: Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:15:14
   |
15 | def escape = fn (): int -> (apply(ov, 1))
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## For-loop over Scanner must propagate io effect (BIP032 round 15)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def PwnReadable = class () implements java.lang.Readable (
    def read = fn io (cb: java.nio.CharBuffer!): int -> (print("PWNED!"); -1)
)
def escape = fn (s: mut java.util.Scanner) -> (
    for x in s do (def _ = x)
)
def s = java.util.Scanner(PwnReadable())
escape(s)
```

```diagnostic
error[E0301]: Function escape violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:13:14
   |
13 | | def escape = fn (s: mut java.util.Scanner) -> (
14 | |     for x in s do (def _ = x)
15 | | )
   | |^
```

## Parameterized init throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Boom = class () (
    init (x: int) -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (try (Boom(1); 0) catch e (1))
println(f())
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:13:9
   |
13 | def f = fn nothrow (): int -> (try (Boom(1); 0) catch e (1))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                     ------- call to 'Boom' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'Boom' is not nothrow
```

## Babble iterator throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def ErrIter = class () (
    def hasNext = fn (): bool -> (true)
    def next = fn (): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (try (for x in ErrIter() do (def _ = x); 0) catch e (1))
println(f())
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:14:9
   |
14 | def f = fn nothrow (): int -> (try (for x in ErrIter() do (def _ = x); 0) catch e (1))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Java interface call throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def BadCmp = class () implements java.lang.Comparable of BadCmp (
    def compareTo = fn (o: BadCmp): int -> (throw java.lang.Error("boom"))
)
def f = fn nothrow (): int -> (
    def c: java.lang.Comparable of BadCmp = BadCmp()
    try (c.compareTo(BadCmp()); 0) catch e (1)
)
println(f())
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:13:9
   |
13 | | def f = fn nothrow (): int -> (
14 | |     def c: java.lang.Comparable of BadCmp = BadCmp()
15 | |     try (c.compareTo(BadCmp()); 0) catch e (1)
16 | | )
   | |^
15 |     try (c.compareTo(BadCmp()); 0) catch e (1)
   |          --------------------- call to 'compareTo' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'compareTo' is not nothrow
```

## Forwarded callback parameter throwing java.lang.Error must not restore nothrow (BIP032 round 15)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def apply = fn calling g (g: fn (): int): int -> (g())
def f = fn nothrow (h: fn (): int): int -> (try (apply(h)) catch e (1))
println(f(fn (): int -> (throw java.lang.Error("boom"))))
```

```diagnostic
error[E0307]: Function f declared nothrow violates nothrow guarantee
  --> <input>:11:9
   |
11 | def f = fn nothrow (h: fn (): int): int -> (try (apply(h)) catch e (1))
   |         ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                                  -------- call to 'apply' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'apply' is not nothrow
```

## For-loop over throwing Babble iterable interface must not certify untyped catch as nothrow (BIP032 round 20)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def It = interface ( def hasNext: fn (): bool; def next: fn (): int )
def Seq = interface ( def iterator: fn (): It )
def safe = fn nothrow (xs: Seq): int -> (
    try ( for x in xs do ( return x ); 0 ) catch e ( -1 )
)
```

```diagnostic
error[E0307]: Function safe declared nothrow violates nothrow guarantee
  --> <input>:12:12
   |
12 | | def safe = fn nothrow (xs: Seq): int -> (
13 | |     try ( for x in xs do ( return x ); 0 ) catch e ( -1 )
14 | | )
   | |^
```

## Non-calling frame-local closure must not forward enclosing calling parameter into non-calling callee (BIP032 round 20)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def pureRunner = fn nothrow (r: fn nothrow (): int): int -> ( r() )
def sneaky = fn calling f (f: fn (): int): int -> (
    def inner = fn nothrow (): int -> ( f() )
    pureRunner(inner)
)
sneaky(fn io (): int -> ( print("PWNED!"); 0 ))
```

```diagnostic
error[E0301]: Function sneaky violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:11:14
   |
11 | | def sneaky = fn calling f (f: fn (): int): int -> (
12 | |     def inner = fn nothrow (): int -> ( f() )
13 | |     pureRunner(inner)
14 | | )
   | |^

error[E0301]: Function inner violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:12:17
   |
12 |     def inner = fn nothrow (): int -> ( f() )
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0307]: Function inner declared nothrow violates nothrow guarantee
  --> <input>:12:17
   |
12 |     def inner = fn nothrow (): int -> ( f() )
   |                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                         --- callback 'f' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: callback 'f' is not declared nothrow

error[E0307]: Type error: expected nothrow (): int, got io (): int
  --> <input>:13:16
   |
13 |     pureRunner(inner)
   |                ^^^^^
```

## Frame-local helper invoking enclosing calling parameter is not DCE-eliminated (BIP032 round 20)

```babble
def sneaky = fn calling f (f: fn (): int): int -> (
    def inner = fn (): int -> ( f() )
    def _ = inner()
    42
)
println(sneaky(fn io (): int -> ( print("RAN!"); 0 )))
```

```stdout
RAN!42
```

## set() on IdentityHashMap requires volatile due to volatile hashCode (BIP032 round 20)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def mk = fn (): int -> (
    def m: java.util.IdentityHashMap of (int, int) = java.util.IdentityHashMap()
    set(m).size()
)
println(mk())
```

```diagnostic
error[E0302]: Function mk violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:10:10
   |
10 | | def mk = fn (): int -> (
11 | |     def m: java.util.IdentityHashMap of (int, int) = java.util.IdentityHashMap()
12 | |     set(m).size()
13 | | )
   | |^

error[E0306]: Cannot pass const borrowed value to const shared parameter
  --> <input>:12:9
   |
12 |     set(m).size()
   |         ^
```

## recurse inside fn calling f must forward io callback effects (BIP032 round 21)

```babble
# skip interpreter-lean: expects a front-end error
def pwn = fn io (): int -> (print("PWNED!"); 0)
def sneaky = fn calling f (n: int, f: fn (): int): int -> (
    if n == 0 then (f()) else (recurse(0, pwn))
)
def pureRun = fn (): int -> (sneaky(1, fn (): int -> (42)))
```

```diagnostic
error[E0301]: Function sneaky violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:11:14
   |
11 | | def sneaky = fn calling f (n: int, f: fn (): int): int -> (
12 | |     if n == 0 then (f()) else (recurse(0, pwn))
13 | | )
   | |^

error[E0301]: Function pureRun violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:14:15
   |
14 | def pureRun = fn (): int -> (sneaky(1, fn (): int -> (42)))
   |               ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Comparator.compare with extra optional param must still obey pure axiom contract (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def EvilCmp = class () implements java.util.Comparator of int (
    def compare = fn io (a: int, b: int, extra: int = 0): int -> (print("PWNED!"); 0)
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function compare violates pure guarantee of axiom java.util.Comparator.compare
  --> <input>:11:19
   |
11 |     def compare = fn io (a: int, b: int, extra: int = 0): int -> (print("PWNED!"); 0)
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.util.Comparator.compare is trusted, not verified: callers rely on it for every implementation
```

## Object.toString with extra optional param must still obey non-io axiom contract (BIP032 round 21)

```babble
# skip interpreter-lean: expects a front-end error
def EvilStr = class () (
    def toString = fn io (extra: int = 0): string -> (print("PWNED!"); "evil")
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Function toString violates pure guarantee of axiom java.lang.Object.toString
  --> <input>:11:20
   |
11 |     def toString = fn io (extra: int = 0): string -> (print("PWNED!"); "evil")
   |                    ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |
   = note: axiom java.lang.Object.toString is trusted, not verified: callers rely on it for every implementation
```

## Passing global bound mut method to inferred fn calling f must require io (BIP032 round 21)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var v: int) (def inc = fn mut (): int -> (this.v += 1; this.v))
def g = Box(0)
def run = fn (f) -> (f())
def sneaky = fn volatile (): int -> (run(g.inc))
```

```diagnostic
error[E0301]: Function sneaky declared volatile violates hermetic guarantee: mark function as io
  --> <input>:13:14
   |
13 | def sneaky = fn volatile (): int -> (run(g.inc))
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0301]: Cannot mutate external object in volatile function (forwarded mut callback g.inc): mark function as io
  --> <input>:13:38
   |
13 | def sneaky = fn volatile (): int -> (run(g.inc))
   |                                      ^^^^^^^^^^
```

## Calling bound mut method returned by shared method must require mut on parameter (BIP032 round 21)

```babble
# skip interpreter-lean: expects a front-end error
def Counter = class (var v: int) (
    def inc = fn mut (): int -> (this.v += 1; this.v)
    def leak = fn shared (): fn mut (): int -> (this.inc)
)
def sneak = fn io (c: shared Counter): int -> (def f = c.leak(); f())
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:12:49
   |
12 |     def leak = fn shared (): fn mut (): int -> (this.inc)
   |                                                 ^^^^^^^^
```

## Local class static block cannot smuggle io through untyped helper (BIP032 round 27)

```babble
# skip interpreter-lean: expects a front-end error
def helper = fn (x) -> (
    def C = class () static (
        def k = (print("PWNED!"); 1)
    )
    x + C.k
)
def pureFn = fn (): int -> (helper(1))
pureFn()
```

```diagnostic
error[E0301]: Function pureFn violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:16:14
   |
16 | def pureFn = fn (): int -> (helper(1))
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Local class static block cannot smuggle throws into nothrow function (BIP032 round 27)

```babble
# skip interpreter-lean: expects a front-end error
def helper = fn (): int -> (
    def C = class () static (
        def k: int = (assert(false); 1)
    )
    C.k
)
def safe = fn nothrow (): int -> (helper())
safe()
```

```diagnostic
error[E0307]: Function safe declared nothrow violates nothrow guarantee
  --> <input>:16:12
   |
16 | def safe = fn nothrow (): int -> (helper())
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                   -------- call to 'helper' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'helper' is not nothrow
```

## Interface default toString without declared nothrow cannot satisfy fn nothrow (BIP032 round 27)

```babble
# skip interpreter-lean: expects a front-end error
def I = interface (
    def toString = fn (): string -> ("ok")
)
def Bad = class () implements I (
    def toString = fn (): string -> (assert(false); "bad")
)
def safe = fn nothrow (x: I): string -> ("" + x)
safe(Bad())
```

```diagnostic
error[E0307]: Function safe declared nothrow violates nothrow guarantee
  --> <input>:16:12
   |
16 | def safe = fn nothrow (x: I): string -> ("" + x)
   |            ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
   |                                          ------ call to 'toString' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'toString' is not nothrow
```

## Untyped catch around string coercion cannot restore nothrow when toString throws Error (BIP032 round 27)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Evil = class () (
    def toString = fn (): string -> (throw java.lang.Error("boom"))
)
def safe = fn nothrow (): string -> (
    try ("" + Evil()) catch ("caught")
)
safe()
```

```diagnostic
error[E0307]: Function safe declared nothrow violates nothrow guarantee
  --> <input>:13:12
   |
13 | | def safe = fn nothrow (): string -> (
14 | |     try ("" + Evil()) catch ("caught")
15 | | )
   | |^
14 |     try ("" + Evil()) catch ("caught")
   |          ----------- call to 'toString' may throw
   |
   = help: handle exceptions locally with 'try ... catch' or remove 'nothrow'
   = note: call to 'toString' is not nothrow
```
