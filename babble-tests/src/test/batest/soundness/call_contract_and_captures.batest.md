# Soundness regressions: `CallContract`, first-class captures & callback contracts (`BIP052`)

Regression tests for the unified `CallContract` / `CallTransfer` / `CallbackTransfer` engine (`BIP052`): first-class `CaptureInfo` on bound methods and closures across locals, branches, and loops (`BIP052-D2`, `BIP052-D12`), explicit `mut` for bound `mut` method selection on `this` (`BIP052-D11`), symbolic HOF lowering and `CallbackReturnSink` provenance (`BIP052-D3`, `BIP052-D13`), curated Java SAM `calling` axioms (`BIP052-D14`), and exception-path `MOVED` propagation (`BIP052-L8`).

## Bound mut method aliased through local variable enforces exclusivity (BIP052-D2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> (
    def before = b.x
    def after = f()
    before + after
)
def bad = fn (b: mut Box): int -> (
    def f = b.inc
    run(b, f)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument b
  --> <input>:11:12
   |
11 |     run(b, f)
   |            ^
```

## Bound mut method joined across branches preserves capture exclusivity (BIP052-D2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> ( f(); b.x )
def bad = fn (c: bool, a: mut Box, b: mut Box): int -> (
    def f = if c then ( a.inc ) else ( b.inc )
    run(a, f)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target a aliases argument a
  --> <input>:7:12
   |
 7 |     run(a, f)
   |            ^
```

## Selecting bound mut method on this inside shared method requires mut (BIP052-D11)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
    def leak = fn shared () -> ( this.inc )
)
```

```diagnostic
error[E0312]: Cannot call mut method on const shared value
  --> <input>:3:34
   |
 3 |     def leak = fn shared () -> ( this.inc )
   |                                  ^^^^^^^^
```

## Direct call to bound mut method aliasing an argument is rejected (BIP052-D2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def incWith = fn mut (other: Box): int -> ( this.x += other.x; this.x )
)
def bad = fn (b: mut Box): int -> (
    def f = b.incWith
    f(b)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument b
  --> <input>:6:7
   |
 6 |     f(b)
   |       ^
```

## Implicit symbolic HOF checks union callback members soundly (BIP052-D3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def apply = fn (x, f) -> ( f(x) )
def good = fn (b: Box): int -> ( b.x )
def impure = fn io (b: Box): int -> ( println(b.x); b.x )
def bad = fn (c: bool, b: Box): int -> (
    def cb = if c then ( good ) else ( impure )
    apply(b, cb)
)
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:5:11
   |
 5 | | def bad = fn (c: bool, b: Box): int -> (
 6 | |     def cb = if c then ( good ) else ( impure )
 7 | |     apply(b, cb)
 8 | | )
   | |^
```

## Implicit symbolic HOF enforces bound-method capture exclusivity (BIP052-D2, BIP052-D3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def apply = fn (b, f) -> ( def before = b.x; def after = f(); before + after )
def bad = fn (b: mut Box): int -> (
    def f = b.inc
    apply(b, f)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument b
  --> <input>:7:14
   |
 7 |     apply(b, f)
   |              ^
```

## Callback returning borrowed parameter into receiver via List.replaceAll is rejected (BIP052-D14)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def bad = fn volatile (xs: mut list of Box, b: Box): void -> (
    xs.replaceAll(fn volatile (e: Box): Box -> ( b ))
)
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via callback return: mark parameter as shared b
  --> <input>:3:19
   |
 3 |     xs.replaceAll(fn volatile (e: Box): Box -> ( b ))
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot store const borrowed callback return value into const shared element
  --> <input>:3:19
   |
 3 |     xs.replaceAll(fn volatile (e: Box): Box -> ( b ))
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Callback returning its own element in List.replaceAll stays borrowed (BIP052-D14)

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.util.List.replaceAll
def Box = class (var x: int)
def ok = fn (xs: mut list of Box): int -> (
    xs.replaceAll(fn (e: Box): Box -> ( e ))
    xs.size()
)
assert(ok(list of Box(Box(1))) == 1)
```

## Callback returning borrowed parameter into container via concrete HOF is rejected (BIP052-D13)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def fill = fn calling f (xs: mut list of Box, f: fn (): shared Box): void -> (
    xs.add(f())
    ()
)
def bad = fn (xs: mut list of Box, b: Box): void -> (
    fill(xs, fn (): shared Box -> ( b ))
)
```

```diagnostic
error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:7:35
   |
 7 |     fill(xs, fn (): shared Box -> ( b ))
   |                                   ^^^^^
```

## List.forEach rejects escaping element from borrowed collection (BIP052-D14)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
var leaked: Box? = null
def bad = fn io (xs: list of Box): void -> (
    xs.forEach(fn io (e: shared Box): void -> ( leaked = e; null ))
)
```

```diagnostic
error[E0312]: No applicable overload of java.util.List.forEach for (io (e: shared Box): null)
  --> <input>:4:5
   |
 4 |     xs.forEach(fn io (e: shared Box): void -> ( leaked = e; null ))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Loop-widened bound mut method preserves capture exclusivity (BIP052-D12)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> ( f(); b.x )
def bad = fn (a: mut Box, b: mut Box): int -> (
    var f = a.inc
    var i = 0
    while i < 3 do (
        if i == 1 then ( f = b.inc )
        i += 1
    )
    run(a, f)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target a aliases argument a
  --> <input>:12:12
   |
12 |     run(a, f)
   |            ^
```

## Closure capturing mut binding enforces exclusivity in io functions (BIP052-D2)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def run = fn calling f (b: Box, f: fn (): int): int -> ( f(); b.x )
def bad = fn io (b: mut Box): int -> (
    def f = fn io (): int -> ( b.inc() )
    run(b, f)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target b aliases argument b
  --> <input>:7:12
   |
 7 |     run(b, f)
   |            ^
```

## Local-aliased Java bound mut method enforces exclusivity and stays pure when disjoint (BIP052-D2)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
def run = fn calling f (xs: java.util.ArrayList of int, f: fn (int): bool): int -> ( f(1); xs.size() )
def ok = fn (a: mut java.util.ArrayList of int, b: java.util.ArrayList of int): int -> (
    def addFn = a.add
    run(b, addFn)
)
def a = java.util.ArrayList of int()
def b = java.util.ArrayList of int()
b.add(10)
b.add(20)
assert(ok(a, b) == 2)
```

## Local-aliased Java bound mut method aliasing another argument is rejected (BIP052-D2)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def run = fn calling f (xs: java.util.ArrayList of int, f: fn (int): bool): int -> ( f(1); xs.size() )
def bad = fn io (xs: mut java.util.ArrayList of int): int -> (
    def addFn = xs.add
    run(xs, addFn)
)
```

```diagnostic
error[E0306]: Exclusivity error: mut target xs aliases argument xs
  --> <input>:4:13
   |
 4 |     run(xs, addFn)
   |             ^^^^^
```

## Abstract interface calling method defaults callback return sink to Escaped (BIP052-D13)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def Runner = interface (
    def run: fn calling f (f: fn (): Box): void
)
def bad = fn volatile (r: Runner, b: Box): void -> (
    r.run(fn (): Box -> ( b ))
)
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via callback return: mark parameter as shared b
  --> <input>:6:11
   |
 6 |     r.run(fn (): Box -> ( b ))
   |           ^^^^^^^^^^^^^^^^^^^
```

## Implicit symbolic HOF returning callback identity result demotes unique owner (BIP052-D13)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def apply = fn (x, f) -> ( f(x) )
def takeU = fn (b: mut unique Box): int -> ( b.x )
def bad = fn (): int -> (
    def b = Box(1)
    def alias = apply(b, fn (a: Box): Box -> ( a ))
    takeU(move(b)) + alias.x
)
```

```diagnostic
error[E0306]: Cannot move b: value is borrowed by alias
  --> <input>:7:16
   |
 7 |     takeU(move(b)) + alias.x
   |                ^
```

## Throwing unique-consuming call propagates MOVED to catch handler (BIP052-L8)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def takeAndThrow = fn (b: mut unique Box): int -> ( throw java.lang.RuntimeException("boom") )
def bad = fn (): int -> (
    def b = Box(1)
    try ( takeAndThrow(move(b)) ) catch e ( b.x )
)
```

```diagnostic
error[E0305]: Use of moved variable b
  --> <input>:5:45
   |
 5 |     try ( takeAndThrow(move(b)) ) catch e ( b.x )
   |                                             ^
```

## Map.replaceAll and Map.forEach enforce curated SAM callback flow and return sink (BIP052-D14)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def bad = fn volatile (m: mut map of (string, Box), b: Box): void -> (
    m.replaceAll(fn (k: string, v: Box): Box -> ( b ))
)
```

```diagnostic
error[E0302]: Function violates deterministic guarantee: mark function as volatile (or io)
  --> <input>:3:18
   |
 3 |     m.replaceAll(fn (k: string, v: Box): Box -> ( b ))
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0304]: Borrowed parameter b escapes via callback return: mark parameter as shared b
  --> <input>:3:18
   |
 3 |     m.replaceAll(fn (k: string, v: Box): Box -> ( b ))
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot store const borrowed callback return value into const shared element
  --> <input>:3:18
   |
 3 |     m.replaceAll(fn (k: string, v: Box): Box -> ( b ))
   |                  ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Map.forEach rejects escaping element from borrowed map (BIP052-D14)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
var leaked: Box? = null
def bad = fn io (m: map of (string, Box)): void -> (
    m.forEach(fn io (k: string, v: shared Box): void -> ( leaked = v; null ))
)
```

```diagnostic
error[E0312]: No applicable overload of java.util.Map.forEach for (io (k: string, v: shared Box): null)
  --> <input>:4:5
   |
 4 |     m.forEach(fn io (k: string, v: shared Box): void -> ( leaked = v; null ))
   |     ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Closure capturing mut binding cannot mutate const parameter in io function (BIP052-D2)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int) (
    def inc = fn mut (): int -> ( this.x += 1; this.x )
)
def bad = fn io (b: Box): int -> (
    def f = fn io (): int -> ( b.inc() )
    f()
)
```

```diagnostic
error[E0306]: Cannot call mut method on const borrowed value
  --> <input>:5:32
   |
 5 |     def f = fn io (): int -> ( b.inc() )
   |                                ^^^^^^^
```

## Union callable joins mut and const contracts via CallContract.join (BIP052-D1)

```babble
def Box = class (var x: int)
def readBox = fn (b: Box): int -> ( b.x )
def bumpBox = fn (b: mut Box): int -> ( b.x += 1; b.x )
def run = fn (c: bool, b: mut Box): int -> (
    def f = if c then ( readBox ) else ( bumpBox )
    f(b)
)
assert(run(true, Box(5)) == 5)
assert(run(false, Box(5)) == 6)
```

## Union callable rejects const parameter when any branch mutates (BIP052-D1)

```babble
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def readBox = fn (b: Box): int -> ( b.x )
def bumpBox = fn (b: mut Box): int -> ( b.x += 1; b.x )
def bad = fn (c: bool, b: Box): int -> (
    def f = if c then ( readBox ) else ( bumpBox )
    f(b)
)
```

```diagnostic
error[E0306]: Cannot pass const borrowed value to mut borrowed parameter
  --> <input>:6:7
   |
 6 |     f(b)
   |       ^
```

## Union callable with frame-local closures joins frame read and write owners (BIP052-D1)

```babble
# skip verifier-lean: outside the fragment: comparison with null
def run = fn io (c: bool): int -> (
    var a = 1
    var b = 2
    def incA = fn io (): int -> ( a += 1; a )
    def incB = fn io (): int? -> ( b += 1; b )
    def f = if c then ( incA ) else ( incB )
    def r = f()
    (if r != null then ( r ) else ( 0 )) + a + b
)
assert(run(true) == 6)
assert(run(false) == 7)
```

## Union callable with unique-consuming branch consumes unique local once (BIP052-D1)

```babble
# skip interpreter-lean: stuck: No such name: move
def Box = class (var x: int)
def takeU = fn (b: mut unique Box): int -> ( b.x )
def readB = fn (b: Box): int -> ( b.x )
def ok = fn (c: bool): int -> (
    def b = Box(7)
    def f = if c then ( takeU ) else ( readB )
    f(move(b))
)
assert(ok(true) == 7)
assert(ok(false) == 7)
```

## Union of symbolic HOFs joins callback arg flows and return sinks (BIP052-D3, BIP052-D13)

```babble
# skip verifier-lean: outside the fragment: comparison with null
def Box = class (var x: int)
def h1 = fn (x: Box, f: fn (Box): Box): Box -> ( f(x) )
def h2 = fn (x: Box, f: fn (Box): Box): Box? -> ( def _ = f(x); x )
def ok = fn (c: bool): int -> (
    def b = Box(9)
    def h = if c then ( h1 ) else ( h2 )
    def r = h(b, fn (a: Box): Box -> ( a ))
    (if r != null then ( r ) else ( b )).x
)
assert(ok(true) == 9)
assert(ok(false) == 9)
```

## Union of explicit calling HOFs joins callback clauses and return sinks (BIP052-D13)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def sRet = fn calling f (xs: mut list of Box, f: fn (): shared Box): shared Box -> ( def v = f(); xs.add(v); v )
def dRet = fn calling f (xs: mut list of Box, f: fn (): shared Box): shared Box -> ( f(); Box(0) )
def bad = fn (c: bool, xs: mut list of Box, b: Box): shared Box -> (
    def h = if c then ( sRet ) else ( dRet )
    h(xs, fn (): shared Box -> ( b ))
)
```

```diagnostic
error[E0304]: Borrowed parameter b escapes via callback return: mark parameter as shared b
  --> <input>:6:11
   |
 6 |     h(xs, fn (): shared Box -> ( b ))
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Cannot transfer const borrowed to const shared (return)
  --> <input>:6:32
   |
 6 |     h(xs, fn (): shared Box -> ( b ))
   |                                ^^^^^
```

## Callback returning borrowed param into const list via List.replaceAll is rejected (BIP052-D14)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def bad = fn volatile (b: Box): int -> (
    def xs = list of Box(Box(1))
    xs.replaceAll(fn volatile (e: Box): Box -> ( b ))
    xs.get(0).x
)
assert(bad(Box(42)) == 42)
```

```diagnostic
error[E0306]: Cannot store const borrowed callback return value into const shared element
  --> <input>:4:19
   |
 4 |     xs.replaceAll(fn volatile (e: Box): Box -> ( b ))
   |                   ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## Callback returning unique local into container demotes unique owner (BIP052-D13)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def fill = fn calling f (xs: mut list of mut Box, f: fn (): mut shared Box): void -> (
    xs.add(f())
    ()
)
def takeU = fn (b: mut unique Box): int -> ( b.x )
def bad = fn (xs: mut list of mut Box): int -> (
    def u = Box(3)
    fill(xs, fn (): mut shared Box -> ( u ))
    takeU(move(u))
)
```

```diagnostic
error[E0312]: Cannot move u: variable is not unique (reaches a shared mutable value)
  --> <input>:10:16
   |
10 |     takeU(move(u))
   |                ^
```

## Callback returning unique local into Escaped sink demotes unique owner (BIP052-D13)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def Runner = interface (
    def run: fn calling f (f: fn (): mut shared Box): void
)
def takeU = fn (b: mut unique Box): int -> ( b.x )
def bad = fn volatile (r: Runner): int -> (
    def u = Box(3)
    r.run(fn (): mut shared Box -> ( u ))
    takeU(move(u))
)
```

```diagnostic
error[E0312]: Cannot move u: variable is not unique (reaches a shared mutable value)
  --> <input>:9:16
   |
 9 |     takeU(move(u))
   |                ^
```

## Collection.removeIf with pure predicate stays pure on local list (BIP052-D14)

```babble
# skip interpreter-lean: unsupported: 'list'
# skip wasm: not portable: java.util.Collection.removeIf
def ok = fn (): int -> (
    def xs = list of int(1, 2, 3, 4)
    xs.removeIf(fn (x: int): bool -> ( x % 2 == 0 ))
    xs.size()
)
assert(ok() == 2)
```

## Symbolic HOF rejects passing frozen value into mut, unique, or shared callback param (BIP052-D3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def apply = fn (x, f) -> ( f(x) )
def badMut = fn (): int -> (
    def fb = freeze(Box(1))
    apply(fb, fn (b: mut Box): int -> ( b.x += 1; b.x ))
)
```

```diagnostic
error[E0306]: Cannot pass const unique value to mut borrowed parameter
  --> <input>:5:11
   |
 5 |     apply(fb, fn (b: mut Box): int -> ( b.x += 1; b.x ))
   |           ^^
```

## Symbolic HOF rejects passing frozen value to unique callback param (BIP052-D3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = class (var x: int)
def apply = fn (x, f) -> ( f(x) )
def badUnique = fn (): int -> (
    def fb = freeze(Box(1))
    apply(fb, fn (b: mut unique Box): int -> ( b.x ))
)
```

```diagnostic
error[E0306]: Cannot pass mut borrowed value to mut unique parameter
  --> <input>:2:30
   |
 2 | def apply = fn (x, f) -> ( f(x) )
   |                              ^

error[E0312]: Cannot pass const unique value to mut shared parameter
  --> <input>:5:11
   |
 5 |     apply(fb, fn (b: mut unique Box): int -> ( b.x ))
   |           ^^
```

## Java retained callback comparator rejects impure comparator on TreeSet (BIP052-D3)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn io (): int -> (
    def s = java.util.TreeSet of int(fn io (a: int, b: int): int -> ( println(a); a - b ))
    s.size()
)
```

<!-- # QUESTIONABLE: Override/callback effect contract violation of an axiom is misclassified as E0501 (Malformed or disallowed axiom declaration) instead of E03xx -->

```diagnostic
error[E0501]: Callback kept by java.util.TreeSet.<init> violates pure guarantee of axiom java.lang.Iterable.iterator
  --> <input>:2:38
   |
 2 |     def s = java.util.TreeSet of int(fn io (a: int, b: int): int -> ( println(a); a - b ))
   |                                      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## First-class class constructor passed as callback propagates constructor io effect (BIP052-D3)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Loud = class () (
    def v: int
    init io (x: int) -> ( println(x); this.v = x )
)
def callIt = fn calling f (f: fn (int): Loud, x: int): int -> ( f(x).v )
def bad = fn (): int -> ( callIt(Loud, 1) )
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:6:11
   |
 6 | def bad = fn (): int -> ( callIt(Loud, 1) )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## String.join over array and list of CharSequence propagates toString effects (BIP032 round 21)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'array'
# skip wasm: not portable: java.lang.String.join
def j1 = fn io (): string -> ( java.lang.String.join(",", (array of java.lang.CharSequence).of("a", "b")) )
def j2 = fn io (): string -> ( java.lang.String.join(",", list of java.lang.CharSequence("c", "d")) )
assert(j1() == "a,b" and j2() == "c,d")
```

## Map.getOrDefault preserves fallback argument provenance (BIP052-I3)

```babble
# skip interpreter-lean: unsupported: 'map'
def Box = class (var x: int)
def pick = fn (m: map of (string, Box), b: Box): Box -> (
    m.getOrDefault("k", b)
)
assert(pick(map of (string, Box)(), Box(5)).x == 5)
```

## Direct call to detached bound mut Java method marks enclosing function io (BIP052-I3)

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: stuck: No such name: java
# skip wasm: not portable: java.util.ArrayList
def makeAdder = fn (xs: mut shared java.util.ArrayList of int): fn io (int): bool -> ( xs.add )
def ok = fn io (xs: mut shared java.util.ArrayList of int): bool -> (
    def addFn = makeAdder(xs)
    addFn(1)
)
def xs = java.util.ArrayList of int()
assert(ok(xs) and xs.size() == 1)
```

## Inherited Babble interface default method with optional parameter is checked against Object axioms (BIP032 round 21)

```babble
# skip verifier-lean: outside the fragment: default arguments
def Named = interface (
    def toString = fn (suffix: string = ""): string -> ( "named" + suffix )
)
def Thing = class () implements Named
assert(Thing().toString() == "named")
```

## sortedset(from:) without comparator propagates impure compareTo via CoreCollectionSpec

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: list of java.lang.StringBuilder): int -> ( sortedset(from: xs).size() )
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (xs: list of java.lang.StringBuilder): int -> ( sortedset(from: xs).size() )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Type error: expected java.lang.Iterable(shared java.lang.StringBuilder), got list(borrowed java.lang.StringBuilder)
  --> <input>:1:78
   |
 1 | def bad = fn (xs: list of java.lang.StringBuilder): int -> ( sortedset(from: xs).size() )
   |                                                                              ^^
```

## sortedmap(from:) without comparator propagates impure key compareTo via CoreCollectionSpec

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: expects a front-end error
def bad = fn (m: map of (java.lang.StringBuilder, int)): int -> ( sortedmap(from: m).size() )
```

```diagnostic
error[E0301]: Function bad violates pure guarantee (performs I/O or external mutation): mark function as io
  --> <input>:1:11
   |
 1 | def bad = fn (m: map of (java.lang.StringBuilder, int)): int -> ( sortedmap(from: m).size() )
   |           ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

error[E0306]: Type error: expected map(shared java.lang.StringBuilder, int), got map(borrowed java.lang.StringBuilder, int)
  --> <input>:1:83
   |
 1 | def bad = fn (m: map of (java.lang.StringBuilder, int)): int -> ( sortedmap(from: m).size() )
   |                                                                                   ^
```

## sortedset with pure comparator after from: skips impure compareTo

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'sortedset'
# skip wasm: not portable: java.lang.StringBuilder
def ok = fn (xs: list of mut java.lang.StringBuilder): int -> (
    (sortedset of mut java.lang.StringBuilder)(from: xs, comparator: fn (a: java.lang.StringBuilder, b: java.lang.StringBuilder): int -> ( 0 )).size()
)
assert(ok(list of mut java.lang.StringBuilder(java.lang.StringBuilder("b"), java.lang.StringBuilder("a"))) == 1)
```

## A shared callback named in a returned calling clause must not be stored into a record (BIP032 round 29)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Box = record (g: fn (): int)
def mk = fn (f: shared fn (): int): fn calling f (): Box -> (fn calling f (): Box -> (Box(f)))
def pureRun = fn (b: Box): int -> (b.g())
println(pureRun(mk(fn io (): int -> (print("PWNED!"); 0))()))
```

```diagnostic
error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:2:40
   |
 2 | def mk = fn (f: shared fn (): int): fn calling f (): Box -> (fn calling f (): Box -> (Box(f)))
   |                                        ^^^^^^^^^

error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:2:65
   |
 2 | def mk = fn (f: shared fn (): int): fn calling f (): Box -> (fn calling f (): Box -> (Box(f)))
   |                                                                 ^^^^^^^^^
```

## A shared callback named in a returned calling clause must not be stored into a mut holder (BIP032 round 29)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Holder = class () (
    var cb: fn (): int = fn (): int -> (0)
)
def mk = fn (h: mut Holder, f: shared fn (): int): fn calling f (): int -> (h.cb = f; f)
def h = Holder()
def _ = mk(h, fn io (): int -> (print("PWNED!"); 0))
def pureRun = fn (x: Holder): int -> (x.cb())
println(pureRun(h))
```

```diagnostic
error[E0306]: Parameter in calling clause must be borrowed: f
  --> <input>:4:55
   |
 4 | def mk = fn (h: mut Holder, f: shared fn (): int): fn calling f (): int -> (h.cb = f; f)
   |                                                       ^^^^^^^^^
```

## A function calling its pure callback eagerly is not a dependent calling-f maker (BIP032 round 29)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def eager = fn (f: fn (): int): fn (): int -> (def _ = f(); fn (): int -> (0))
def mk: fn (f: fn (): int): fn calling f (): int = eager
def pureRun = fn (): int -> (
    def _ = mk(fn io (): int -> (print("PWNED!"); 0))
    1
)
println(pureRun())
```

```diagnostic
error[E0201]: Type error: expected (f: (): int): calling f (): int, got (f: (): int): (): int
  --> <input>:2:52
   |
 2 | def mk: fn (f: fn (): int): fn calling f (): int = eager
   |         ---------------------------------------- expected type declared here
   |                                                    ^^^^^
```

## A literal calling its callback eagerly cannot be passed as a dependent calling-f maker (BIP032 round 29)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def run = fn (mk: fn (f: fn (): int): fn calling f (): int): int -> (
    def _ = mk(fn io (): int -> (print("PWNED!"); 0))
    1
)
println(run(fn (f: fn (): int): fn calling f (): int -> (def _ = f(); f)))
```

```diagnostic
error[E0201]: Callback named in the returned calling clause cannot be called eagerly: f
  --> <input>:5:13
   |
 5 | println(run(fn (f: fn (): int): fn calling f (): int -> (def _ = f(); f)))
   |             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## A class method calling its callback eagerly cannot implement a dependent calling-f interface method (BIP032 round 29)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Maker = interface (
    def mk: fn (f: fn (): int): fn calling f (): int
)
def Eager = class () implements Maker (
    def mk = fn (f: fn (): int): fn calling f (): int -> (def _ = f(); f)
)
def pureRun = fn (m: Maker): int -> (def _ = m.mk(fn io (): int -> (print("PWNED!"); 0)); 1)
println(pureRun(Eager()))
```

```diagnostic
error[E0201]: Callback named in the returned calling clause cannot be called eagerly: f
  --> <input>:5:14
   |
 5 |     def mk = fn (f: fn (): int): fn calling f (): int -> (def _ = f(); f)
   |              ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
```

## An omitted default naming an outer value that the mut argument aliases is rejected (BIP007-D9)

```babble
# skip interpreter-lean: expects a front-end error
def Counter = class (var n: int)
def c = Counter(1)
def f = fn volatile (a: mut Counter, b: Counter = c): int -> (a.n += 1; b.n)
println(f(c))
```

```diagnostic
error[E0306]: Exclusivity error: mut target c aliases default value of parameter b
  --> <input>:4:11
   |
 4 | println(f(c))
   |           ^
```

## An omitted default naming an earlier mut parameter is rejected (BIP007-D9)

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def f = fn (a: mut list of int, b: list of int = a): int -> (a.clear(); b.size())
println(f(list(1, 2)))
```

```diagnostic
error[E0306]: Exclusivity error: mut target list(1,2) aliases default value of parameter b
  --> <input>:2:11
   |
 2 | println(f(list(1, 2)))
   |           ^^^^^^^^^^
```

## An omitted default naming a field that the mut argument aliases is rejected (BIP007-D9)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Counter = class (var n: int)
def Holder = class (def item: mut Counter)
def h = Holder(Counter(1))
def f = fn volatile (a: mut Counter, b: Counter = h.item): int -> (a.n += 1; b.n)
println(f(h.item))
```

```diagnostic
error[E0306]: Exclusivity error: mut target h.item aliases default value of parameter b
  --> <input>:5:11
   |
 5 | println(f(h.item))
   |           ^^^^^^
```

## An omitted default naming the mut receiver is rejected (BIP007-D9)

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Counter = class (var n: int) (
    def add = fn mut (o: Counter = this): int -> (this.n += o.n; this.n)
)
def c = Counter(1)
println(c.add())
```

```diagnostic
error[E0306]: Exclusivity error: mut target c aliases default value of parameter o
  --> <input>:5:9
   |
 5 | println(c.add())
   |         ^^^^^^^
```

## Omitted defaults that do not alias the mut argument stay legal (BIP007-D9)

```babble
# skip verifier-lean: outside the fragment: default arguments
def Counter = class (var n: int)
def c = Counter(1)
def d = Counter(5)
def f = fn volatile (a: mut Counter, b: Counter = c): int -> (a.n += 1; b.n)
def g = fn (a: mut Counter, b: Counter = Counter(2), k: int = 3): int -> (a.n += b.n + k; a.n)
assert(f(d) == 1)
assert(f(c, d) == 6)
assert(g(c) == 7)
```
