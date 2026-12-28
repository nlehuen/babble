# `AliasHeap` strong updates, pinning, havoc, `mayAlias`, and captured `var` soundness (`BIP053-I2`)

Tests the `BIP053-I2` abstract heap transfer rules (§5.3 rules 1–11) end-to-end across `interpret`,
JVM (`-O0`/`-O1`/`-O2`), and WebAssembly 3.0: accepted strong updates on recent unpinned locals,
weak-update fallbacks on loop summaries, `SHARED` roots, branch joins, live closures, and in-flight
operands, exceptional-edge unwinds, `mut` havoc, sound `for`-loop certification, private-field
encapsulation, and captured `var` reassignment.

```babble
# babble preamble
def Box = class (var x: int)
def Pair = class (var a: mut Box, var b: mut Box)
def swap = fn (a: mut Box, b: mut Box) -> (
    def t = a.x
    a.x = b.x
    b.x = t
)
```

## Strong update on recent unpinned local forgets prior alias

```babble
def test = fn (b: mut shared Box): int -> (
    def p = Pair(Box(1), Box(2))
    p.a = b
    p.a = Box(4)
    swap(p.a, b)
    p.a.x + b.x
)
def b = Box(10)
assert(test(b) == 14 and b.x == 4)
```

## Strong update with null clears prior alias before reassignment

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def OptPair = class (var a: mut Box?, var b: mut Box)
def test = fn (b: mut shared Box): int -> (
    def p = OptPair(null, Box(2))
    p.a = b
    p.a = null
    p.a = Box(7)
    swap(p.a!, b)
    p.a!.x + b.x
)
def b = Box(3)
assert(test(b) == 10 and b.x == 7)
```

## Freeze succeeds once frame-local capturing closure is dead

```babble
# skip interpreter-lean: stuck: No such name: freeze
def test = fn volatile (): int -> (
    def b = Box(5)
    def reader = fn volatile (): int -> (b.x)
    def v = reader()
    def fb = freeze(b)
    v + fb.x
)
assert(test() == 10)
```

## Freeze is rejected while frame-local capturing closure is still live

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn volatile (): int -> (
    def b = Box(5)
    def reader = fn volatile (): int -> (b.x)
    def fb = freeze(b)
    reader() + fb.x
)
test()
```

```diagnostic
error[E0201]: Cannot freeze b: captured by a live closure
  --> <input>:11:21
   |
11 |     def fb = freeze(b)
   |                     ^
```

## Live closure pins base and prevents strong update from dropping alias

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn volatile (b: mut shared Box): int -> (
    def p = Pair(Box(1), Box(2))
    p.a = b
    def reader = fn volatile (): int -> (p.a.x)
    p.a = Box(4)
    swap(p.a, b)
    reader()
)
test(Box(10))
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument b
  --> <input>:13:15
   |
13 |     swap(p.a, b)
   |               ^
```

## In-flight closure operand pins captured local during sibling argument evaluation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def apply2 = fn volatile calling f (f: fn volatile (): int, x: shared Box): int -> (f() + x.x)
def test = fn volatile (): int -> (
    def b = Box(1)
    apply2(fn volatile (): int -> (b.x), (b.x = 2; freeze(b)))
)
test()
```

```diagnostic
error[E0306]: Cannot freeze b: value is borrowed by an in-flight expression operand
  --> <input>:11:59
   |
11 |     apply2(fn volatile (): int -> (b.x), (b.x = 2; freeze(b)))
   |                                                           ^
```

## Locally aliased allocation demotes to SHARED and falls back to weak update

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn io (b: mut shared Box) -> (
    def p = Pair(Box(1), Box(2))
    def q = p
    q.a = b
    q.a = Box(4)
    swap(q.a, b)
)
test(Box(5))
```

```diagnostic
error[E0306]: Exclusivity error: mut target q.a aliases argument b
  --> <input>:13:15
   |
13 |     swap(q.a, b)
   |               ^
```

## Loop recency summarizes prior iteration allocation and blocks strong update

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn (b: mut shared Box) -> (
    var prev: mut Pair? = null
    for i in 0..<2 do (
        def cur = Pair(Box(1), Box(2))
        if i == 0 then (
            prev = move(cur)
            prev!.a = b
        ) else (
            prev!.a = Box(9)
            swap(prev!.a, b)
        )
    )
)
test(Box(5))
```

```diagnostic
error[E0306]: Exclusivity error: mut target prev!.a aliases argument b
  --> <input>:17:27
   |
17 |             swap(prev!.a, b)
   |                           ^
```

## Shared parameter base falls back to weak update

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn (p: mut Pair, b: mut shared Box) -> (
    p.a = b
    p.a = Box(4)
    swap(p.a, b)
)
test(Pair(Box(1), Box(2)), Box(3))
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument b
  --> <input>:11:15
   |
11 |     swap(p.a, b)
   |               ^
```

## Multi-node branch join base falls back to weak update

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn (flag: bool, b: mut shared Box) -> (
    def p = if flag then (Pair(Box(1), Box(2))) else (Pair(Box(3), Box(4)))
    p.a = b
    p.a = Box(5)
    swap(p.a, b)
)
test(true, Box(9))
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument b
  --> <input>:12:15
   |
12 |     swap(p.a, b)
   |               ^
```

## Exceptional edge before field write preserves prior alias in catch

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def mayThrow = fn (flag: bool): mut unique Box -> (
    if flag then (throw exception("boom"))
    Box(99)
)
def test = fn (flag: bool, b: mut shared Box) -> (
    def p = Pair(Box(1), Box(2))
    try (
        p.a = b
        p.a = mayThrow(flag)
    ) catch e (
        swap(p.a, b)
    )
)
test(true, Box(1))
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument b
  --> <input>:18:19
   |
18 |         swap(p.a, b)
   |                   ^
```

## Non-hermetic mut callee havocs argument and blocks freeze

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def globalBox = Box(7)
def injectGlobal = fn io (p: mut Pair) -> (p.a = globalBox)
def test = fn io (): shared Pair -> (
    def p = Pair(Box(1), Box(2))
    injectGlobal(p)
    freeze(p)
)
test()
```

```diagnostic
error[E0312]: Cannot freeze p: reaches a non-unique value
  --> <input>:13:12
   |
13 |     freeze(p)
   |            ^
```

## Pure internal-aliasing mut callee blocks freeze and detects field alias

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def aliasInside = fn (p: mut shared Pair) -> (p.b = p.a)
def test = fn (): shared Pair -> (
    def p = Pair(Box(1), Box(2))
    aliasInside(p)
    freeze(p)
)
test()
```

```diagnostic
error[E0312]: Cannot freeze mut shared value: value must be mut unique
  --> <input>:12:12
   |
12 |     freeze(p)
   |            ^
```

## Pure internal-aliasing mut callee causes swap(p.a, p.b) exclusivity error

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def aliasInside = fn (p: mut shared Pair) -> (p.b = p.a)
def test = fn io () -> (
    def p = Pair(Box(1), Box(2))
    aliasInside(p)
    swap(p.a, p.b)
)
test()
```

```diagnostic
error[E0306]: Exclusivity error: mut target p.a aliases argument p.b
  --> <input>:12:15
   |
12 |     swap(p.a, p.b)
   |               ^^^
```

## Pure primitive-only mut callee preserves uniqueness for freeze

```babble
# skip interpreter-lean: stuck: No such name: freeze
def bump = fn (b: mut Box) -> (b.x += 1)
def test = fn (): int -> (
    def b = Box(41)
    bump(b)
    def fb = freeze(b)
    fb.x
)
assert(test() == 42)
```

## Sound for-loop certification rejects locally aliased list mutation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def bad = fn (xs: mut list of int): int -> (
    def ys = xs
    for x in xs do (ys.add(x))
    xs.size()
)
bad(list(1, 2))
```

```diagnostic
error[E0303]: Cannot mutate collection while iterating over it
  --> <input>:10:21
   |
10 |     for x in xs do (ys.add(x))
   |                     ^^^^^^^^^
```

## Sound for-loop certification preserves ConcurrentModificationException on aliasing list parameters

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
# skip wasm: Wasm list runtime has no modCount check (backend_divergences.batest.md)
def loopAppend = fn (xs: list of int, ys: mut list of int) -> (
    for x in xs do (ys.add(x))
)
var g = list(1, 2)
def getG = fn io (): mut list of int -> (g)
def threw = try (loopAppend(getG(), getG()); false) catch _: java.util.ConcurrentModificationException (true)
assert(threw)
```

## Sound for-loop certification preserves ConcurrentModificationException on shared record fields

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
# skip wasm: Wasm list runtime has no modCount check (backend_divergences.batest.md)
def ListPair = class (def a: mut list of int, def b: mut list of int)
def loopPair = fn (p: mut ListPair) -> (
    for x in p.a do (p.b.add(x))
)
def xs = list(1, 2)
def threw = try (loopPair(ListPair(xs, xs)); false) catch _: java.util.ConcurrentModificationException (true)
assert(threw)
```

## Sound for-loop certification preserves ConcurrentModificationException on escaped local aliased via global

```babble
# skip babblebabble: uses Java classes
# skip interpreter-lean: unsupported: 'list'
# skip wasm: Wasm list runtime has no modCount check (backend_divergences.batest.md)
var leaked: mut list? of int = null
def bad = fn io () -> (
    def xs = list(1, 2)
    leaked = xs
    def ys = leaked!
    for x in xs do (ys.add(x))
)
def threw = try (bad(); false) catch _: java.util.ConcurrentModificationException (true)
assert(threw)
```

## Sound for-loop certification accepts disjoint fresh local lists

```babble
# skip interpreter-lean: unsupported: 'list'
def copyLocal = fn (): int -> (
    def xs = list(1, 2, 3)
    def ys = list of int ()
    for x in xs do (ys.add(x))
    ys.size()
)
assert(copyLocal() == 3)
```

## Shell-encapsulated private backing field keeps mut method shallow

```babble
# skip interpreter-lean: unsupported: 'list'
def Bag = class () (
    private def items: mut list of Box = list()
    def add = fn mut (b: shared Box) -> (this.items.add(b))
    def count = fn (): int -> (this.items.size())
)
def fill = fn (bag: mut Bag, b: shared Box): int -> (
    for _ in 0..<3 do (bag.add(b))
    bag.count()
)
assert(fill(Bag(), Box(1)) == 3)
```

## Leaked private backing field disqualifies shell encapsulation

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Leaky = class () (
    private def xs: mut list of mut Box = list()
    def add = fn mut (b: mut shared Box) -> (this.xs.add(b))
    def touch = fn mut () -> (this.xs.clear())
    def leak = fn mut (): mut list of mut Box -> (def t = this.xs; t)
)
def probe = fn (bag: mut Leaky, b: Box): int -> (bag.touch(); b.x)
def bag = Leaky(); def b = Box(1); bag.add(b); probe(bag, b)
```

```diagnostic
error[E0306]: Exclusivity error: mut target bag aliases argument b
  --> <input>:15:59
   |
15 | def bag = Leaky(); def b = Box(1); bag.add(b); probe(bag, b)
   |                                                           ^
```

## Frame-local closure reassigning captured var to fresh object stays pure

```babble
def test = fn (): int -> (
    var acc = Box(1)
    def replace = fn () -> (acc = Box(7))
    replace()
    acc.x += 3
    acc.x
)
assert(test() == 10)
```

## Frame-local closure reassigning captured var to parameter attributes later mutation to parameter

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def test = fn (p: Box): int -> (
    var cur = Box(1)
    def switchToParam = fn () -> (cur = p)
    switchToParam()
    cur.x = 99
    cur.x
)
test(Box(1))
```

```diagnostic
error[E0303]: Cannot mutate parameter p (field assignment .x): mark parameter as mut p
  --> <input>:12:5
   |
12 |     cur.x = 99
   |     ^^^^^^^^^^

error[E0306]: Cannot assign to field .x through const borrowed reference
  --> <input>:12:5
   |
12 |     cur.x = 99
   |     ^^^^^^^^^^
```

## Constant-indexed array strong update clears null and keeps distinct indices disjoint

```babble
# skip interpreter-lean: unsupported: 'array'
def test = fn (): int -> (
    def arr = (array of mut Box?)(2)
    arr.set(0, Box(1))
    arr.set(0, null)
    arr.set(0, Box(3))
    arr.set(1, Box(4))
    swap(arr.get(0)!, arr.get(1)!)
    arr.get(0)!.x * 10 + arr.get(1)!.x
)
assert(test() == 43)
```

## Pinned array evicts constant-indexed precision while capturing closure is live

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn volatile (): int -> (
    def arr = (array of mut Box?)(2)
    arr.set(0, Box(1))
    arr.set(1, Box(2))
    def reader = fn volatile (): int -> (arr.get(0)!.x)
    arr.set(0, Box(3))
    swap(arr.get(0)!, arr.get(1)!)
    reader()
)
test()
```

```diagnostic
error[E0306]: Exclusivity error: mut target arr.get(0)! aliases argument arr.get(1)!
  --> <input>:14:23
   |
14 |     swap(arr.get(0)!, arr.get(1)!)
   |                       ^^^^^^^^^^^
```

## Frame-local closure with branching captured-var reassignment merges parameter and fresh effects

```babble
# skip babblebabble: reports a different diagnostic
# skip interpreter-lean: expects a front-end error
def test = fn (flag: bool, p: Box): int -> (
    var cur = Box(1)
    def setter = fn () -> (
        if flag then (cur = p) else (cur = Box(9))
    )
    setter()
    cur.x = 7
    cur.x
)
test(true, Box(2))
```

```diagnostic
error[E0303]: Cannot mutate parameter p (field assignment .x): mark parameter as mut p
  --> <input>:14:5
   |
14 |     cur.x = 7
   |     ^^^^^^^^^

error[E0306]: Cannot assign to field .x through const borrowed reference
  --> <input>:14:5
   |
14 |     cur.x = 7
   |     ^^^^^^^^^
```

## Loop-allocated object captured by closure variable remaps through loop recency

```babble
# skip interpreter-lean: unsupported: non-null assertion '!'
def test = fn volatile (): int -> (
    var total = 0
    var reader: (fn volatile (): int)? = null
    for i in 0..<3 do (
        def b = Box(i + 1)
        reader = fn volatile (): int -> (b.x)
        total += reader!()
    )
    total + reader!()
)
assert(test() == 9)
```

## Deep field projection under unique parameter collapses cleanly past depth 3

```babble
def L3 = class (var d: mut Box)
def L2 = class (var c: mut L3)
def L1 = class (var b: mut L2)
def L0 = class (var a: mut L1)
def bumpDeep = fn (root: mut unique L0): int -> (
    root.a.b.c.d.x += 5
    root.a.b.c.d.x
)
assert(bumpDeep(L0(L1(L2(L3(Box(37)))))) == 42)
```

## Joined closures capturing same local in read and mut modes preserve mut capture

```babble
def test = fn io (flag: bool, a: mut shared Box, b: mut shared Box): int -> (
    def f = if flag then (fn io (): int -> (a.x)) else (fn io (): int -> (a.x = 2; b.x))
    def g = if flag then (fn io (): int -> (b.x = 3; a.x)) else (fn io (): int -> (b.x))
    f() + g()
)
assert(test(true, Box(5), Box(4)) == 10 and test(false, Box(5), Box(4)) == 8)
```

## Shared this receiver falls back to weak update on field overwrite

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def Holder = class (var a: mut Box) (
    def test = fn mut (b: mut shared Box) -> (
        this.a = b
        this.a = Box(4)
        swap(this.a, b)
    )
)
Holder(Box(1)).test(Box(2))
```

```diagnostic
error[E0306]: Exclusivity error: mut target this.a aliases argument b
  --> <input>:12:22
   |
12 |         swap(this.a, b)
   |                      ^
```

## Live closure capturing nested field pins parent graph and blocks freeze

```babble
# skip babblebabble: accepts an invalid program
# skip interpreter-lean: expects a front-end error
def test = fn volatile (): int -> (
    def p = Pair(Box(1), Box(2))
    def reader = fn volatile (): int -> (p.a.x)
    def fp = freeze(p)
    reader() + fp.a.x
)
test()
```

```diagnostic
error[E0201]: Cannot freeze p: captured by a live closure
  --> <input>:11:21
   |
11 |     def fp = freeze(p)
   |                     ^
```
